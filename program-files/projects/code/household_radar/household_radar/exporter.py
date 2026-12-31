"""Export safe metadata deterministically in the core JSONL format."""

from __future__ import annotations

import json
import os
import tempfile
from datetime import date
from pathlib import Path
from typing import Any, Optional

from .service import HouseholdRadar
from .storage import check_destination
from .validation import (
    iso_midnight, minor_to_money, parse_date, validate_metadata, validate_secure_ref,
    validate_text,
)


SOURCE = "household_radar"
SCHEMA_VERSION = "1.0"


def _record(
    *,
    kind: str,
    external_id: str,
    record_type: str,
    title: str,
    occurred_on: Optional[str],
    recorded_at: str,
    payload: dict[str, Any],
) -> dict[str, Any]:
    # Use midnight for calendar dates. Keep exact registration times unchanged.
    occurred_at = recorded_at
    if occurred_on is not None:
        occurred_at = iso_midnight(occurred_on)
        payload = {**payload, "time_precision": "day", "day_offset_known": False}
    else:
        payload = {**payload, "day_offset_known": True}
    return {
        "schema_version": SCHEMA_VERSION,
        "kind": kind,
        "source": SOURCE,
        "external_id": external_id,
        "domain": "home",
        "type": record_type,
        "title": title,
        "occurred_at": occurred_at,
        "recorded_at": recorded_at,
        "payload": payload,
    }


def _cost(row: dict[str, Any]) -> Optional[dict[str, str]]:
    if row["cost_minor"] is None:
        return None
    return {
        "amount": minor_to_money(row["cost_minor"]),
        "currency": row["currency"],
    }


def export_records(
    radar: HouseholdRadar, *, as_of: str, within_days: Optional[int] = None
) -> list[dict[str, Any]]:
    """Build document, event, metric and observation records with stable IDs."""
    db = radar.store.connection
    if db.in_transaction:
        return _collect(radar, as_of, within_days)
    # Pin all table reads to one snapshot, including the deadline calculation.
    with db:
        db.execute("BEGIN")
        return _collect(radar, as_of, within_days)


def _collect(radar: HouseholdRadar, as_of: str, within_days: Optional[int]) -> list[dict[str, Any]]:
    as_of_date = parse_date(as_of, "as_of")
    inactive = radar.inactive_deadlines(as_of_date)
    deadline_map = {
        (item["source_kind"], item["id"]): item
        for item in radar.radar(as_of=as_of, within_days=within_days)
    }
    assets = {row["id"]: row for row in radar.list("assets")}
    records: list[dict[str, Any]] = []

    for row in radar.list("assets"):
        record = _record(
            kind="document",
            external_id=f"asset:{row['id']}",
            record_type=f"asset_{row['category']}",
            title=row["title"],
            occurred_on=row["purchased_on"],
            recorded_at=row["created_at"],
            payload={"category": row["category"], "metadata": row["metadata"]},
        )
        if row["purchased_on"]:
            record["payload"]["purchased_on"] = row["purchased_on"]
        if row["secure_ref"]:
            record["secure_ref"] = row["secure_ref"]
        record["status"] = "registered"
        records.append(record)

    for row in radar.list("documents"):
        record = _record(
            kind="document",
            external_id=f"document:{row['id']}",
            record_type=row["category"],
            title=row["title"],
            occurred_on=row["issued_on"],
            recorded_at=row["created_at"],
            payload={"category": row["category"], "metadata": row["metadata"]},
        )
        record["secure_ref"] = row["secure_ref"]
        if row["asset_id"]:
            record["entity_ids"] = [f"asset:{row['asset_id']}"]
        state = inactive.get(("document", row["id"]))
        if state:
            record["payload"]["deadline_state"] = state
            record["status"] = state
        elif row["expires_on"]:
            record["due_at"] = iso_midnight(row["expires_on"])
            record["payload"].update(due_on=row["expires_on"],
                                     due_lead_days=row["lead_days"] if within_days is None else within_days)
            deadline = deadline_map.get(("document", row["id"]))
            if deadline:
                record["attention"] = deadline["attention"]
                record["status"] = deadline["status"]
            else:
                record["status"] = (
                    "expired" if parse_date(row["expires_on"]) < as_of_date else "active"
                )
        else:
            record["status"] = "active"
        records.append(record)

    for row in radar.list("maintenance"):
        record = _record(
            kind="event",
            external_id=f"maintenance:{row['id']}",
            record_type="maintenance",
            title=row["title"],
            occurred_on=row["performed_on"],
            recorded_at=row["created_at"],
            payload={"metadata": row["metadata"]},
        )
        record["entity_ids"] = [f"asset:{row['asset_id']}"]
        cost = _cost(row)
        if cost:
            record["payload"]["cost"] = cost
        state = inactive.get(("maintenance", row["id"]))
        if state:
            record["payload"]["deadline_state"] = state
        elif row["next_due_on"]:
            record["due_at"] = iso_midnight(row["next_due_on"])
            record["payload"].update(due_on=row["next_due_on"],
                                     due_lead_days=row["lead_days"] if within_days is None else within_days)
            deadline = deadline_map.get(("maintenance", row["id"]))
            if deadline:
                record["attention"] = deadline["attention"]
        record["status"] = "completed"
        records.append(record)

    for row in radar.list("repairs"):
        record = _record(
            kind="event",
            external_id=f"repair:{row['id']}",
            record_type=row["action"],
            title=row["title"],
            occurred_on=row["performed_on"],
            recorded_at=row["created_at"],
            payload={"metadata": row["metadata"]},
        )
        record["entity_ids"] = [f"asset:{row['asset_id']}"]
        record["status"] = "completed"
        if row["part"]:
            record["payload"]["part"] = row["part"]
        if row["secure_ref"]:
            record["secure_ref"] = row["secure_ref"]
        cost = _cost(row)
        if cost:
            record["payload"]["cost"] = cost
        records.append(record)

    for row in radar.list("meters"):
        record = _record(
            kind="observation",
            external_id=f"meter:{row['id']}",
            record_type="meter_definition",
            title=row["name"],
            occurred_on=None,
            recorded_at=row["created_at"],
            payload={"unit": row["unit"], "metadata": row["metadata"]},
        )
        record["entity_ids"] = [f"asset:{row['asset_id']}", f"meter:{row['id']}"]
        record["status"] = "active"
        records.append(record)

    synthetic_readings = set()
    for row in radar.list("readings"):
        if row["metadata"].get("synthetic") is True:
            synthetic_readings.add(row["id"])
        meter = radar.get("meters", row["meter_id"])
        entity_ids = [f"meter:{row['meter_id']}", f"asset:{meter['asset_id']}"]
        cost = _cost(row)
        observation = _record(
            kind="observation",
            external_id=f"reading:{row['id']}",
            record_type="meter_reading",
            title=f"Reading · {meter['name']}",
            occurred_on=row["read_on"],
            recorded_at=row["created_at"],
            payload={
                "value": row["value"],
                "unit": meter["unit"],
                "metadata": row["metadata"],
            },
        )
        observation["entity_ids"] = entity_ids
        if cost:
            observation["payload"]["cost"] = cost
        records.append(observation)

        value_metric = _record(
            kind="metric",
            external_id=f"reading:{row['id']}:value",
            record_type="meter_value",
            title=f"Value · {meter['name']}",
            occurred_on=row["read_on"],
            recorded_at=row["created_at"],
            payload={"reading_id": row["id"], "meter_id": row["meter_id"]},
        )
        value_metric.update(
            {
                "value": row["value"],
                "unit": meter["unit"],
                "entity_ids": entity_ids,
            }
        )
        records.append(value_metric)

        if cost:
            cost_metric = _record(
                kind="metric",
                external_id=f"reading:{row['id']}:cost",
                record_type="utility_cost",
                title=f"Cost · {meter['name']}",
                occurred_on=row["read_on"],
                recorded_at=row["created_at"],
                payload={"reading_id": row["id"], "meter_id": row["meter_id"]},
            )
            cost_metric.update(
                {
                    "value": row["cost_minor"] / 100,
                    "unit": row["currency"],
                    "entity_ids": entity_ids,
                }
            )
            records.append(cost_metric)

    # Older databases may predate checks on compound field names.
    for record in records:
        payload = record["payload"]
        if "metadata" in payload:
            validate_metadata(payload["metadata"])
        validate_text(record["title"], "title")
        for field in ("part", "unit"):
            if field in payload:
                validate_text(payload[field], field)
        if "secure_ref" in record:
            validate_secure_ref(record["secure_ref"])
        if (payload.get("metadata", {}).get("synthetic") is True
                or payload.get("reading_id") in synthetic_readings):
            payload["synthetic"] = True
            record["tags"] = ["synthetic"]

    return sorted(
        records, key=lambda row: (row["kind"], row["type"], row["external_id"])
    )


def write_jsonl(
    records: list[dict[str, Any]], output: str | Path, *, database: str | Path | None = None
) -> Path:
    """Replace JSONL atomically so incomplete exports never appear."""
    destination = Path(output)
    source = Path(database) if database is not None else None
    check_destination(destination, source)
    destination.parent.mkdir(parents=True, exist_ok=True)
    descriptor, temporary_name = tempfile.mkstemp(
        prefix=destination.name + ".", suffix=".tmp", dir=destination.parent
    )
    try:
        with os.fdopen(descriptor, "w", encoding="utf-8", newline="\n") as stream:
            for record in records:
                stream.write(
                    json.dumps(
                        record,
                        ensure_ascii=False,
                        sort_keys=True,
                        separators=(",", ":"),
                        allow_nan=False,
                    )
                    + "\n"
                )
            stream.flush()
            os.fsync(stream.fileno())
        check_destination(destination, source)
        os.replace(temporary_name, destination)
    except Exception:
        try:
            os.unlink(temporary_name)
        except FileNotFoundError:
            pass
        raise
    return destination
