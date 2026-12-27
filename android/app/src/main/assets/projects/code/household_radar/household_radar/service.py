"""Household tracker operations and deadline calculations."""

from __future__ import annotations

import json
import uuid
from datetime import date
from typing import Any, Optional

from .storage import Store
from .validation import (
    ValidationError,
    finite_nonnegative,
    metadata_json,
    money_to_minor,
    parse_date,
    require_title,
    utc_now,
    validate_currency,
    validate_id,
    validate_lead_days,
    validate_secure_ref,
    validate_text,
)


ASSET_CATEGORIES = ("housing", "vehicle", "appliance", "equipment", "other")
DOCUMENT_CATEGORIES = (
    "document",
    "insurance",
    "warranty",
    "certificate",
    "domain",
    "renewal",
)


def _public_row(row: Any) -> dict[str, Any]:
    result = dict(row)
    result["metadata"] = json.loads(result.pop("metadata_json"))
    return result


def _attention_level(days_left: int) -> str:
    if days_left < 0 or days_left <= 7:
        return "high"
    if days_left <= 30:
        return "medium"
    return "low"


def make_deadline(
    *,
    source_kind: str,
    record_id: str,
    title: str,
    due_on: str,
    as_of: date,
    lead_days: int,
    within_days: Optional[int],
    action: str,
) -> Optional[dict[str, Any]]:
    """Return deadlines within the alert window and all overdue deadlines."""
    days_left = (parse_date(due_on) - as_of).days
    window = lead_days if within_days is None else within_days
    if days_left >= 0 and days_left > window:
        return None
    level = _attention_level(days_left)
    if days_left < 0:
        reason = f"Due on {due_on}, overdue by {-days_left} days"
        status = "overdue"
    else:
        reason = f"Due on {due_on} in {days_left} days"
        status = "due_soon"
    return {
        "source_kind": source_kind,
        "id": record_id,
        "title": title,
        "due_on": due_on,
        "days_left": days_left,
        "status": status,
        "attention": {
            "level": level,
            "reason": reason,
            "action": action,
        },
    }


class HouseholdRadar:
    def __init__(self, store: Store):
        self.store = store
        self.store.initialize()

    @staticmethod
    def _id(record_id: Optional[str]) -> str:
        return validate_id(record_id) if record_id else uuid.uuid4().hex

    def _require_asset(self, asset_id: str) -> None:
        row = self.store.connection.execute(
            "SELECT 1 FROM assets WHERE id = ?", (asset_id,)
        ).fetchone()
        if row is None:
            raise ValidationError(f"asset {asset_id} not found")

    def _require_meter(self, meter_id: str) -> None:
        row = self.store.connection.execute(
            "SELECT 1 FROM meters WHERE id = ?", (meter_id,)
        ).fetchone()
        if row is None:
            raise ValidationError(f"meter {meter_id} not found")

    def add_asset(
        self,
        *,
        category: str,
        title: str,
        secure_ref: Optional[str] = None,
        purchased_on: Optional[str] = None,
        metadata: Optional[dict[str, Any]] = None,
        record_id: Optional[str] = None,
    ) -> dict[str, Any]:
        if category not in ASSET_CATEGORIES:
            raise ValidationError(f"asset category must be one of {ASSET_CATEGORIES}")
        record_id = self._id(record_id)
        title = require_title(title)
        secure_ref = validate_secure_ref(secure_ref, required=False)
        purchased_on = parse_date(purchased_on).isoformat() if purchased_on else None
        now = utc_now()
        with self.store.transaction():
            self.store.connection.execute(
                """INSERT INTO assets
                   (id, category, title, secure_ref, purchased_on, metadata_json,
                    created_at, updated_at)
                   VALUES (?, ?, ?, ?, ?, ?, ?, ?)""",
                (
                    record_id,
                    category,
                    title,
                    secure_ref,
                    purchased_on,
                    metadata_json(metadata),
                    now,
                    now,
                ),
            )
        return self.get("assets", record_id)

    def _links(self, kind: str) -> dict[str, tuple[str, str]]:
        db = self.store.connection
        if not db.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='deadline_links'").fetchone():
            return {}
        return {r[0]: (r[1], r[2]) for r in db.execute(
            "SELECT previous_id, successor_id, effective_on FROM deadline_links WHERE kind=?", (kind,))}

    def link_deadline(self, kind: str, previous_id: str, successor_id: str, *, undo: bool = False) -> dict[str, Any]:
        """Only an explicit pair of IDs can retire a deadline. Original rows are immutable."""
        if kind not in ("document", "maintenance"):
            raise ValidationError("unknown deadline type")
        validate_id(previous_id)
        validate_id(successor_id)
        if previous_id == successor_id:
            raise ValidationError("a record cannot replace itself")
        table, day, due = (("documents", "issued_on", "expires_on") if kind == "document"
                           else ("maintenance", "performed_on", "next_due_on"))
        pair = (kind, previous_id, successor_id)
        with self.store.transaction() as db:
            prior, current = self.get(table, previous_id), self.get(table, successor_id)
            links = self._links(kind)
            existing = links.get(previous_id)
            if undo:
                if not existing or existing[0] != successor_id:
                    raise ValidationError("link not found")
                db.execute("DELETE FROM deadline_links WHERE kind=? AND previous_id=? AND successor_id=?", pair)
                state = "unlinked"
            elif existing and existing[0] == successor_id:
                state = "unchanged"
            else:
                if prior["asset_id"] != current["asset_id"] or prior.get("category") != current.get("category"):
                    raise ValidationError("assets or categories differ")
                if (prior["metadata"].get("synthetic") is True) != (current["metadata"].get("synthetic") is True):
                    raise ValidationError("record origins differ")
                if not prior[due] or not current[day]:
                    raise ValidationError("previous deadline and new record date required")
                effective = parse_date(current[day])
                if prior[day] and effective < parse_date(prior[day]):
                    raise ValidationError("new record predates the prior record")
                if existing or any(link[0] == successor_id for link in links.values()):
                    raise ValidationError("conflict with existing deadline link")
                # Same-day replacements are valid, cycles are not.
                seen = {previous_id}
                cursor = successor_id
                while cursor in links:
                    if cursor in seen:
                        raise ValidationError("deadline replacement cycle")
                    seen.add(cursor)
                    cursor = links[cursor][0]
                if cursor == previous_id:
                    raise ValidationError("deadline replacement cycle")
                db.execute("""CREATE TABLE IF NOT EXISTS deadline_links (
                    kind TEXT NOT NULL CHECK(kind IN ('document','maintenance')),
                    previous_id TEXT NOT NULL, successor_id TEXT NOT NULL, effective_on TEXT NOT NULL,
                    PRIMARY KEY(kind, previous_id), UNIQUE(kind, successor_id), CHECK(previous_id<>successor_id))""")
                db.execute("INSERT INTO deadline_links(kind,previous_id,successor_id,effective_on) VALUES(?,?,?,?)",
                           (*pair, effective.isoformat()))
                state = "linked"
        return dict(kind=kind, previous_id=previous_id, successor_id=successor_id, state=state)

    def inactive_deadlines(self, as_of: date) -> dict[tuple[str, str], str]:
        result = {}
        for kind in ("document", "maintenance"):
            for old, (new, effective) in self._links(kind).items():
                if parse_date(effective) <= as_of:
                    result[kind, old] = "superseded"
                else:
                    result[kind, new] = "pending"
        return result

    def add_document(
        self,
        *,
        category: str,
        title: str,
        secure_ref: str,
        issued_on: Optional[str] = None,
        expires_on: Optional[str] = None,
        asset_id: Optional[str] = None,
        lead_days: int = 30,
        metadata: Optional[dict[str, Any]] = None,
        record_id: Optional[str] = None,
        replaces: Optional[str] = None,
    ) -> dict[str, Any]:
        if category not in DOCUMENT_CATEGORIES:
            raise ValidationError(
                f"document category must be one of {DOCUMENT_CATEGORIES}"
            )
        record_id = self._id(record_id)
        title = require_title(title)
        secure_ref = validate_secure_ref(secure_ref)
        issued = parse_date(issued_on).isoformat() if issued_on else None
        expires = parse_date(expires_on).isoformat() if expires_on else None
        if issued and expires and expires < issued:
            raise ValidationError("expires_on cannot precede issued_on")
        lead_days = validate_lead_days(lead_days)
        safe_metadata = metadata_json(metadata)
        now = utc_now()
        with self.store.transaction():
            if asset_id:
                self._require_asset(asset_id)
            self.store.connection.execute(
                """INSERT INTO documents
                   (id, category, title, secure_ref, issued_on, expires_on,
                    asset_id, lead_days, metadata_json, created_at, updated_at)
                   VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                (
                    record_id,
                    category,
                    title,
                    secure_ref,
                    issued,
                    expires,
                    asset_id,
                    lead_days,
                    safe_metadata,
                    now,
                    now,
                ),
            )
            if replaces is not None:
                self.link_deadline("document", replaces, record_id)
        return self.get("documents", record_id)

    def add_maintenance(
        self,
        *,
        asset_id: str,
        title: str,
        performed_on: str,
        next_due_on: Optional[str] = None,
        cost: Optional[Any] = None,
        currency: str = "PLN",
        lead_days: int = 30,
        metadata: Optional[dict[str, Any]] = None,
        record_id: Optional[str] = None,
        replaces: Optional[str] = None,
    ) -> dict[str, Any]:
        record_id = self._id(record_id)
        title = require_title(title)
        performed = parse_date(performed_on).isoformat()
        next_due = parse_date(next_due_on).isoformat() if next_due_on else None
        if next_due and next_due < performed:
            raise ValidationError("next_due_on cannot precede performed_on")
        cost_minor = money_to_minor(cost) if cost is not None else None
        currency = validate_currency(currency)
        lead_days = validate_lead_days(lead_days)
        safe_metadata = metadata_json(metadata)
        now = utc_now()
        with self.store.transaction():
            self._require_asset(asset_id)
            self.store.connection.execute(
                """INSERT INTO maintenance
                   (id, asset_id, title, performed_on, next_due_on, cost_minor,
                    currency, lead_days, metadata_json, created_at, updated_at)
                   VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                (
                    record_id,
                    asset_id,
                    title,
                    performed,
                    next_due,
                    cost_minor,
                    currency,
                    lead_days,
                    safe_metadata,
                    now,
                    now,
                ),
            )
            if replaces is not None:
                self.link_deadline("maintenance", replaces, record_id)
        return self.get("maintenance", record_id)

    def add_repair(
        self,
        *,
        asset_id: str,
        title: str,
        action: str,
        performed_on: str,
        cost: Optional[Any] = None,
        currency: str = "PLN",
        part: Optional[str] = None,
        secure_ref: Optional[str] = None,
        metadata: Optional[dict[str, Any]] = None,
        record_id: Optional[str] = None,
    ) -> dict[str, Any]:
        if action not in ("repair", "replacement"):
            raise ValidationError("action must be repair or replacement")
        record_id = self._id(record_id)
        title = require_title(title)
        performed = parse_date(performed_on).isoformat()
        cost_minor = money_to_minor(cost) if cost is not None else None
        currency = validate_currency(currency)
        if part is not None:
            part = validate_text(part.strip(), "part")[:200]
        secure_ref = validate_secure_ref(secure_ref, required=False)
        safe_metadata = metadata_json(metadata)
        now = utc_now()
        with self.store.transaction():
            self._require_asset(asset_id)
            self.store.connection.execute(
                """INSERT INTO repairs
                   (id, asset_id, title, action, performed_on, cost_minor,
                    currency, part, secure_ref, metadata_json, created_at, updated_at)
                   VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                (
                    record_id,
                    asset_id,
                    title,
                    action,
                    performed,
                    cost_minor,
                    currency,
                    part,
                    secure_ref,
                    safe_metadata,
                    now,
                    now,
                ),
            )
        return self.get("repairs", record_id)

    def add_meter(
        self,
        *,
        asset_id: str,
        name: str,
        unit: str,
        metadata: Optional[dict[str, Any]] = None,
        record_id: Optional[str] = None,
    ) -> dict[str, Any]:
        record_id = self._id(record_id)
        name = require_title(name)
        if not isinstance(unit, str) or not unit.strip() or len(unit.strip()) > 32:
            raise ValidationError("unit must be a nonempty string up to 32 characters")
        unit = validate_text(unit.strip(), "unit")
        safe_metadata = metadata_json(metadata)
        now = utc_now()
        with self.store.transaction():
            self._require_asset(asset_id)
            self.store.connection.execute(
                """INSERT INTO meters
                   (id, asset_id, name, unit, metadata_json, created_at, updated_at)
                   VALUES (?, ?, ?, ?, ?, ?, ?)""",
                (
                    record_id,
                    asset_id,
                    name,
                    unit,
                    safe_metadata,
                    now,
                    now,
                ),
            )
        return self.get("meters", record_id)

    def add_reading(
        self,
        *,
        meter_id: str,
        read_on: str,
        value: Any,
        cost: Optional[Any] = None,
        currency: str = "PLN",
        metadata: Optional[dict[str, Any]] = None,
        record_id: Optional[str] = None,
    ) -> dict[str, Any]:
        record_id = self._id(record_id)
        read_on = parse_date(read_on).isoformat()
        value = finite_nonnegative(value)
        cost_minor = money_to_minor(cost) if cost is not None else None
        currency = validate_currency(currency)
        safe_metadata = metadata_json(metadata)
        now = utc_now()
        with self.store.transaction():
            self._require_meter(meter_id)
            self.store.connection.execute(
                """INSERT INTO readings
                   (id, meter_id, read_on, value, cost_minor, currency,
                    metadata_json, created_at, updated_at)
                   VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                (
                    record_id,
                    meter_id,
                    read_on,
                    value,
                    cost_minor,
                    currency,
                    safe_metadata,
                    now,
                    now,
                ),
            )
        return self.get("readings", record_id)

    def get(self, table: str, record_id: str) -> dict[str, Any]:
        allowed = {
            "assets",
            "documents",
            "maintenance",
            "repairs",
            "meters",
            "readings",
        }
        if table not in allowed:
            raise ValueError("unknown table")
        row = self.store.connection.execute(
            f"SELECT * FROM {table} WHERE id = ?", (record_id,)
        ).fetchone()
        if row is None:
            raise ValidationError(f"record {table}/{record_id} not found")
        return _public_row(row)

    def list(self, table: str) -> list[dict[str, Any]]:
        allowed = {
            "assets": "created_at, id",
            "documents": "created_at, id",
            "maintenance": "performed_on, id",
            "repairs": "performed_on, id",
            "meters": "created_at, id",
            "readings": "read_on, id",
        }
        if table not in allowed:
            raise ValidationError(f"unknown list {table}")
        rows = self.store.connection.execute(
            f"SELECT * FROM {table} ORDER BY {allowed[table]}"
        ).fetchall()
        return [_public_row(row) for row in rows]

    def radar(
        self, *, as_of: str, within_days: Optional[int] = None
    ) -> list[dict[str, Any]]:
        """Upcoming document and maintenance deadlines sorted by date."""
        as_of_date = parse_date(as_of, "as_of")
        if within_days is not None:
            within_days = validate_lead_days(within_days)
        inactive = self.inactive_deadlines(as_of_date)
        deadlines: list[dict[str, Any]] = []
        assets = {row["id"]: row["title"] for row in self.list("assets")}

        for row in self.list("documents"):
            if not row["expires_on"] or ("document", row["id"]) in inactive:
                continue
            item = make_deadline(
                source_kind="document",
                record_id=row["id"],
                title=row["title"],
                due_on=row["expires_on"],
                as_of=as_of_date,
                lead_days=row["lead_days"],
                within_days=within_days,
                action="Check the document through secure_ref and renew it.",
            )
            if item:
                item["category"] = row["category"]
                item["secure_ref"] = row["secure_ref"]
                deadlines.append(item)

        for row in self.list("maintenance"):
            if not row["next_due_on"] or ("maintenance", row["id"]) in inactive:
                continue
            asset_title = assets.get(row["asset_id"], row["asset_id"])
            item = make_deadline(
                source_kind="maintenance",
                record_id=row["id"],
                title=f"{row['title']} - {asset_title}",
                due_on=row["next_due_on"],
                as_of=as_of_date,
                lead_days=row["lead_days"],
                within_days=within_days,
                action="Schedule maintenance and record completion afterwards.",
            )
            if item:
                item["asset_id"] = row["asset_id"]
                deadlines.append(item)

        return sorted(deadlines, key=lambda item: (item["due_on"], item["id"]))

    def counts(self) -> dict[str, int]:
        return {
            table: int(
                self.store.connection.execute(
                    f"SELECT COUNT(*) FROM {table}"
                ).fetchone()[0]
            )
            for table in (
                "assets",
                "documents",
                "maintenance",
                "repairs",
                "meters",
                "readings",
            )
        }
