#!/usr/bin/env python3
"""Local digital asset tracker using the Python standard library.

Read only supplied observations and metadata. Never execute commands, probe
external resources or change operating system services or scheduled jobs.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import math
import os
import re
import shutil
import sqlite3
import sys
import tempfile
import uuid
from contextlib import closing, contextmanager
from datetime import datetime, timedelta
from pathlib import Path
from typing import Any, Dict, Iterable, List, Optional, Tuple, Union

from export_paths import check_output

SCHEMA_VERSION = "1.0"
MODULE_ID = "digital_household"
DOMAIN = "digital"
BASE_DIR = Path(__file__).resolve().parent
DEFAULT_STATE = BASE_DIR / "data" / "state.json"
DEFAULT_EXPORT = BASE_DIR / "exports" / "core.jsonl"

DEFAULT_SETTINGS: Dict[str, Any] = {
    "backup_max_age_days": 7,
    "min_disk_free_percent": 15.0,
    "expiry_warning_days": 30,
    "repeat_error_threshold": 2,
}

IDENTIFIER_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9_.-]{0,63}$")
REQUIRED_RECORD_FIELDS = {
    "schema_version",
    "kind",
    "source",
    "external_id",
    "domain",
    "type",
    "title",
    "occurred_at",
}
ALLOWED_KINDS = {"document", "event", "entity", "metric", "observation"}
ALLOWED_ATTENTION = {"high", "medium", "low", "none"}


def parse_datetime(value: str) -> datetime:
    """Parse ISO 8601 and require a time zone."""
    if not isinstance(value, str) or not value.strip():
        raise ValueError("Supply a nonempty ISO 8601 timestamp")
    normalized = value.strip()
    if normalized.endswith("Z"):
        normalized = normalized[:-1] + "+00:00"
    try:
        parsed = datetime.fromisoformat(normalized)
    except ValueError as exc:
        raise ValueError(f"Invalid ISO 8601 timestamp {value}") from exc
    if parsed.tzinfo is None or parsed.utcoffset() is None:
        raise ValueError("Timestamp requires a time zone")
    return parsed


def format_datetime(value: datetime) -> str:
    if value.tzinfo is None or value.utcoffset() is None:
        raise ValueError("Cannot format a time without a time zone")
    # Keep the existing string and measurement key for whole seconds. Preserve microseconds for fractional times.
    return value.isoformat(timespec="auto")


def current_datetime() -> datetime:
    return datetime.now().astimezone()


def resolve_now(value: Optional[str] = None, state: Optional[Dict[str, Any]] = None) -> datetime:
    candidate = value
    if candidate is None and state is not None:
        candidate = state.get("as_of")
    return parse_datetime(candidate) if candidate else current_datetime()


def clean_text(value: Any, field: str, maximum: int = 500) -> str:
    if not isinstance(value, str):
        raise ValueError(f"{field} must be a string")
    cleaned = value.strip()
    if not cleaned:
        raise ValueError(f"{field} cannot be blank")
    if len(cleaned) > maximum:
        raise ValueError(f"{field} exceeds {maximum} characters")
    if "<" in cleaned or ">" in cleaned:
        raise ValueError(f"{field} cannot contain HTML")
    if any(ord(char) < 32 and char not in "\t\n\r" for char in cleaned):
        raise ValueError(f"{field} contains control characters")
    return cleaned


def clean_identifier(value: str, field: str = "id") -> str:
    cleaned = clean_text(value, field, 64)
    if not IDENTIFIER_RE.fullmatch(cleaned):
        raise ValueError(
            f"Use only ASCII letters, digits, dots, underscores or hyphens in {field}"
        )
    return cleaned


def digest_id(*parts: str) -> str:
    serialized = json.dumps(parts, ensure_ascii=False, separators=(",", ":"))
    return hashlib.sha256(serialized.encode("utf-8")).hexdigest()[:20]


class _LoadedState(dict):
    """Keep the file and version in memory separately from JSON fields."""

    path: Optional[Path] = None
    snapshot: Optional[bytes] = None


def initial_state(now: Optional[datetime] = None) -> _LoadedState:
    timestamp = format_datetime(now or current_datetime())
    return _LoadedState({
        "state_version": "1.0",
        "created_at": timestamp,
        "updated_at": timestamp,
        "settings": dict(DEFAULT_SETTINGS),
        "backups": [],
        "disk_checks": [],
        "metadata": [],
        "services": [],
        "jobs": [],
        "errors": [],
    })


_REQUIRED = {
    "backups": ("id", "title", "backed_up_at", "checked_at", "path_exists"),
    "disk_checks": ("id", "title", "checked_at", "free_percent", "free_bytes", "total_bytes", "used_bytes"),
    "metadata": ("id", "title", "updated_at", "category", "status"),
    "services": ("id", "title", "reported_at", "status"),
    "jobs": ("id", "title", "reported_at", "status"),
    "errors": ("event_id", "module", "code", "message", "occurred_at"),
}
_RESULT_STATUSES = {
    "service": {"healthy", "degraded", "failed", "stopped", "unknown"},
    "job": {"succeeded", "failed", "running", "unknown"},
}


def _validate_item(section: str, item: Any) -> None:
    if not isinstance(item, dict):
        raise ValueError("expected an object")
    for field in _REQUIRED[section]:
        if field not in item:
            raise ValueError(f"missing field {field}")
        value = item[field]
        if field.endswith("_at"):
            parse_datetime(value)
        elif field.endswith("_bytes"):
            if type(value) is not int or value < 0:
                raise ValueError(f"{field} must be a nonnegative integer")
        elif field == "free_percent":
            if type(value) not in (int, float) or not 0 <= value <= 100:
                raise ValueError("free_percent must be between 0 and 100")
        elif field == "path_exists":
            if not isinstance(value, bool):
                raise ValueError("path_exists must be a boolean")
        elif field in {"id", "event_id", "module", "code"}:
            clean_identifier(value, field)
        else:
            clean_text(value, field)
    if section == "metadata" and item["category"] not in {"update", "domain", "certificate"}:
        raise ValueError("unknown category")
    if section in {"services", "jobs"} and item["status"] not in _RESULT_STATUSES[section[:-1]]:
        raise ValueError("unknown status")
    if item.get("expires_at") is not None:
        parse_datetime(item["expires_at"])
    for field in ("version", "issuer", "summary"):
        if item.get(field) is not None:
            clean_text(item[field], field)


def normalize_state(state: Dict[str, Any]) -> Dict[str, Any]:
    if not isinstance(state, dict):
        raise ValueError("State file must contain a JSON object")
    state.setdefault("state_version", "1.0")
    state.setdefault("settings", {})
    settings = state["settings"]
    if not isinstance(settings, dict):
        raise ValueError("settings must be an object")
    for key, value in DEFAULT_SETTINGS.items():
        current = settings.setdefault(key, value)
        if type(current) not in (int, float) or not 0 <= current <= 999999999:
            raise ValueError(f"Invalid settings.{key} value")
        if key in {"expiry_warning_days", "repeat_error_threshold"} and type(current) is not int:
            raise ValueError(f"settings.{key} must be an integer")
    if settings["min_disk_free_percent"] > 100 or settings["repeat_error_threshold"] < 1:
        raise ValueError("Check the free space threshold and repeat count")
    for section in _REQUIRED:
        state.setdefault(section, [])
        if not isinstance(state[section], list):
            raise ValueError(f"Section {section} must be an array")
        for index, item in enumerate(state[section]):
            try:
                _validate_item(section, item)
            except ValueError as exc:
                raise ValueError(f"{section}[{index}]: {exc}") from exc
    return state


class StateConflict(ValueError):
    pass


@contextmanager
def _atomic_text(path: Path):
    path.parent.mkdir(parents=True, exist_ok=True)
    handle = tempfile.NamedTemporaryFile("w", dir=path.parent, encoding="utf-8", newline="\n", delete=False)
    temporary = Path(handle.name)
    try:
        with handle:
            yield handle
        temporary.replace(path)
    finally:
        temporary.unlink(missing_ok=True)


def load_state(path: Union[os.PathLike, str]) -> _LoadedState:
    state_path = Path(path).resolve()
    snapshot = state_path.read_bytes() if state_path.exists() else None
    state = initial_state() if snapshot is None else _LoadedState(normalize_state(json.loads(snapshot)))
    state.path = state_path
    state.snapshot = snapshot
    return state


def save_state(state: Dict[str, Any], path: Union[os.PathLike, str]) -> None:
    state_path = Path(path).resolve()
    state_path.parent.mkdir(parents=True, exist_ok=True)
    text = json.dumps(normalize_state(state), ensure_ascii=False, indent=2, allow_nan=False) + "\n"
    # SQLite serializes snapshot checks and file replacements on Windows and POSIX.
    with closing(sqlite3.connect(str(state_path) + ".lock")) as lock:
        lock.execute("BEGIN IMMEDIATE")
        # Without a snapshot of this exact file, only creating a new journal is allowed.
        expected = state.snapshot if isinstance(state, _LoadedState) and state.path == state_path else None
        current = state_path.read_bytes() if state_path.exists() else None
        if current != expected:
            raise StateConflict("The state changed. Retry with the latest version")
        with _atomic_text(state_path) as handle:
            handle.write(text)
        if isinstance(state, _LoadedState):
            state.path = state_path
            state.snapshot = text.encode("utf-8")


def upsert_by_id(items: List[Dict[str, Any]], record: Dict[str, Any]) -> None:
    for index, existing in enumerate(items):
        if existing.get("id") == record["id"]:
            items[index] = record
            return
    items.append(record)


def record_backup(
    state: Dict[str, Any],
    item_id: str,
    title: str,
    path: str,
    backed_up_at: str,
    checked_at: datetime,
) -> Dict[str, Any]:
    """Record a backup date. Only check whether the supplied path exists."""
    normalize_state(state)
    item_id = clean_identifier(item_id)
    title = clean_text(title, "title", 200)
    path = clean_text(path, "path", 1000)
    backup_time = format_datetime(parse_datetime(backed_up_at))
    record = {
        "id": item_id,
        "title": title,
        "path": path,
        "path_exists": os.path.exists(path),
        "backed_up_at": backup_time,
        "checked_at": format_datetime(checked_at),
    }
    upsert_by_id(state["backups"], record)
    return record


def record_disk_usage(
    state: Dict[str, Any],
    item_id: str,
    title: str,
    path: str,
    checked_at: datetime,
) -> Dict[str, Any]:
    """Read aggregate disk usage through shutil.disk_usage without opening files."""
    normalize_state(state)
    item_id = clean_identifier(item_id)
    title = clean_text(title, "title", 200)
    path = clean_text(path, "path", 1000)
    usage = shutil.disk_usage(path)
    if usage.total <= 0:
        raise ValueError("The file system reported zero total space")
    free_percent = usage.free / usage.total * 100.0
    record = {
        "id": item_id,
        "title": title,
        "path": path,
        "total_bytes": int(usage.total),
        "used_bytes": int(usage.used),
        "free_bytes": int(usage.free),
        "free_percent": round(free_percent, 2),
        "checked_at": format_datetime(checked_at),
    }
    upsert_by_id(state["disk_checks"], record)
    return record


class _Omitted:
    """Distinguish a missing option from an explicit reset to None."""


_OMITTED = _Omitted()


def set_metadata(
    state: Dict[str, Any],
    category: str,
    item_id: str,
    title: str,
    updated_at: datetime,
    version: Union[str, None, _Omitted] = _OMITTED,
    issuer: Union[str, None, _Omitted] = _OMITTED,
    status: Optional[str] = None,
    expires_at: Union[str, None, _Omitted] = _OMITTED,
) -> Dict[str, Any]:
    """Update only supplied fields. Pass None to remove version, issuer or expiry."""
    normalize_state(state)
    if category not in {"update", "domain", "certificate"}:
        raise ValueError("Use update, domain or certificate as category")
    item_id = clean_identifier(item_id)
    items = state["metadata"]
    index = next((i for i, item in enumerate(items)
                  if item["id"] == item_id and item["category"] == category), len(items))
    previous = items[index] if index < len(items) else {}
    record = {
        "id": item_id,
        "category": category,
        "title": clean_text(title, "title", 200),
        "status": previous.get("status", "unknown") if status is None else clean_text(status, "status", 100),
        "updated_at": format_datetime(updated_at),
    }
    for field, value in (("version", version), ("issuer", issuer), ("expires_at", expires_at)):
        if value is _OMITTED:
            record[field] = previous.get(field)
        elif value is None:
            record[field] = None
        elif field == "expires_at":
            record[field] = format_datetime(parse_datetime(value))
        else:
            record[field] = clean_text(value, field, 200 if field == "issuer" else 100)
    if index == len(items):
        items.append(record)
    else:
        items[index] = record
    return record


def record_result(
    state: Dict[str, Any],
    result_kind: str,
    item_id: str,
    title: str,
    status: str,
    reported_at: datetime,
    summary: Optional[str] = None,
) -> Dict[str, Any]:
    """Store the supplied result without running any commands or checks."""
    normalize_state(state)
    allowed = _RESULT_STATUSES
    if result_kind not in allowed:
        raise ValueError("Use service or job as result_kind")
    status = clean_text(status, "status", 50)
    if status not in allowed[result_kind]:
        raise ValueError(
            f"Invalid {result_kind} status. Choose from {', '.join(sorted(allowed[result_kind]))}"
        )
    record = {
        "id": clean_identifier(item_id),
        "title": clean_text(title, "title", 200),
        "status": status,
        "summary": clean_text(summary, "summary", 500) if summary else None,
        "reported_at": format_datetime(reported_at),
        "result_origin": "explicitly_reported",
    }
    upsert_by_id(state[result_kind + "s"], record)
    return record


def add_error(
    state: Dict[str, Any],
    module: str,
    code: str,
    message: str,
    occurred_at: datetime,
    *,
    event_id: Optional[str] = None,
) -> Dict[str, Any]:
    normalize_state(state)
    module = clean_identifier(module, "module")
    code = clean_identifier(code, "code")
    message = clean_text(message, "message", 500)
    timestamp = format_datetime(occurred_at)
    record = {
        "event_id": clean_identifier(event_id, "event_id") if event_id is not None else uuid.uuid4().hex,
        "module": module,
        "code": code,
        "message": message,
        "occurred_at": timestamp,
    }
    for existing in state["errors"]:
        if existing["event_id"] == record["event_id"]:
            if existing != record:
                raise ValueError("event_id already belongs to a different error")
            return existing
    state["errors"].append(record)
    return record


def attention(level: str, reason: str, action: str, change: Optional[str] = None) -> Dict[str, str]:
    result = {"level": level, "reason": reason, "action": action}
    if change is not None:
        result["change"] = change
    return result


def base_record(
    kind: str,
    external_id: str,
    record_type: str,
    title: str,
    occurred_at: str,
    summary: str,
    status: str,
    tags: Iterable[str],
    payload: Optional[Dict[str, Any]] = None,
) -> Dict[str, Any]:
    return {
        "schema_version": SCHEMA_VERSION,
        "kind": kind,
        "source": MODULE_ID,
        "external_id": external_id,
        "domain": DOMAIN,
        "type": record_type,
        "title": title,
        "occurred_at": occurred_at,
        "summary": summary,
        "status": status,
        "tags": list(tags),
        "payload": payload or {},
    }


def backup_records(state: Dict[str, Any], now: datetime) -> List[Dict[str, Any]]:
    records = []
    maximum_age = float(state["settings"]["backup_max_age_days"])
    for item in state["backups"]:
        backed_up = parse_datetime(item["backed_up_at"])
        age_days = max(0.0, (now - backed_up).total_seconds() / 86400.0)
        exists = bool(item.get("path_exists"))
        stale = age_days > maximum_age
        status = "missing" if not exists else "stale" if stale else "ok"
        record = base_record(
            "entity",
            f"backup:{item['id']}",
            "backup",
            f"Backup · {item['title']}",
            item["backed_up_at"],
            f"Backup date {item['backed_up_at']}. Local path exists · {'yes' if exists else 'no'}.",
            status,
            ("backup",),
            {
                "path_exists": exists,
                "checked_at": item["checked_at"],
                "age_days": round(age_days, 2),
                "max_age_days": maximum_age,
            },
        )
        if not exists:
            record["attention"] = attention(
                "high",
                "The specified local backup path does not exist.",
                "Check the journal path and register a current backup.",
            )
        elif stale:
            record["attention"] = attention(
                "medium",
                f"Backup exceeds the age limit of {maximum_age:g} days.",
                "Create a backup outside this module and record its new date.",
                f"{age_days:.1f} days",
            )
        records.append(record)
    return records


def disk_records(state: Dict[str, Any]) -> List[Dict[str, Any]]:
    records = []
    minimum = float(state["settings"]["min_disk_free_percent"])
    for item in state["disk_checks"]:
        free_percent = float(item["free_percent"])
        low = free_percent < minimum
        record = base_record(
            "metric",
            f"disk:{item['id']}:{digest_id(item['checked_at'])}",
            "disk_free",
            f"Free space · {item['title']}",
            item["checked_at"],
            f"Free space is {free_percent:.2f}% ({item['free_bytes']} bytes).",
            "low" if low else "ok",
            ("disk", "capacity"),
            {
                "total_bytes": item["total_bytes"],
                "used_bytes": item["used_bytes"],
                "free_bytes": item["free_bytes"],
                "minimum_free_percent": minimum,
            },
        )
        record["value"] = free_percent
        record["unit"] = "%"
        if low:
            level = "high" if free_percent < 5.0 else "medium"
            record["attention"] = attention(
                level,
                f"Free space is {free_percent:.2f}%, below the {minimum:g}% threshold.",
                "Free up storage outside this module and repeat the measurement.",
                f"{free_percent:.2f}%",
            )
        records.append(record)
    return records


def metadata_records(state: Dict[str, Any], now: datetime) -> List[Dict[str, Any]]:
    records = []
    warning_days = int(state["settings"]["expiry_warning_days"])
    for item in state["metadata"]:
        expires_at = item.get("expires_at")
        status = item["status"]
        record = base_record(
            "entity",
            f"metadata:{item['category']}:{item['id']}",
            f"metadata_{item['category']}",
            item["title"],
            item["updated_at"],
            f"{item['category']} metadata · {status}.",
            status,
            ("metadata", item["category"]),
            {
                "category": item["category"],
                "version": item.get("version"),
                "issuer": item.get("issuer"),
            },
        )
        if expires_at:
            expiry = parse_datetime(expires_at)
            days_left = (expiry - now).total_seconds() / 86400.0
            record["due_at"] = expires_at
            record["payload"]["days_left"] = round(days_left, 2)
            # Retain the original expiry for history. An explicitly retired item
            # no longer needs a renewal signal, even at the exact boundary.
            if status.strip().casefold() in {"archived", "closed", "cancelled", "canceled"}:
                records.append(record)
                continue
            if expiry <= now:
                record["status"] = "expired"
                record["attention"] = attention(
                    "high",
                    f"Expired on {expires_at}.",
                    "Renew the item outside the module and submit the updated metadata.",
                    f"{days_left:.1f} days",
                )
            elif expiry - now <= timedelta(days=warning_days):
                record["status"] = "expiring"
                record["attention"] = attention(
                    "medium",
                    f"Expires on {expires_at}.",
                    "Schedule renewal and submit the new metadata afterwards.",
                    f"{days_left:.1f} days",
                )
        records.append(record)
    return records


def result_records(state: Dict[str, Any], result_kind: str) -> List[Dict[str, Any]]:
    records = []
    section = result_kind + "s"
    label = "Service" if result_kind == "service" else "Job"
    for item in state[section]:
        summary = item.get("summary") or "The user supplied the result explicitly."
        record = base_record(
            "entity",
            f"{result_kind}:{item['id']}",
            f"{result_kind}_reported_state",
            f"{label}: {item['title']}",
            item["reported_at"],
            summary,
            item["status"],
            (result_kind, "explicitly_reported"),
            {"result_origin": "explicitly_reported"},
        )
        if item["status"] == "failed":
            record["attention"] = attention(
                "high",
                f"Reported failure for {item['title']}.",
                "Investigate outside this module and submit the new result.",
            )
        elif item["status"] in {"degraded", "stopped"}:
            record["attention"] = attention(
                "medium",
                f"Reported status for {item['title']} is {item['status']}.",
                "Check the item outside this module and submit the new result.",
            )
        records.append(record)
    return records


def error_records(state: Dict[str, Any]) -> List[Dict[str, Any]]:
    records = []
    grouped: Dict[Tuple[str, str], List[Dict[str, Any]]] = {}
    for item in state["errors"]:
        record = base_record(
            "event",
            f"error:{item['event_id']}",
            "module_error",
            f"Error {item['module']}/{item['code']}",
            item["occurred_at"],
            item["message"],
            "reported",
            ("error", item["module"]),
            {"module": item["module"], "code": item["code"]},
        )
        records.append(record)
        grouped.setdefault((item["module"], item["code"]), []).append(item)

    threshold = int(state["settings"]["repeat_error_threshold"])
    for (module, code), items in grouped.items():
        if len(items) < threshold:
            continue
        items.sort(key=lambda entry: parse_datetime(entry["occurred_at"]))
        latest = items[-1]
        record = base_record(
            "observation",
            f"error-pattern:{digest_id(module, code)}",
            "repeated_module_error",
            f"Repeated error {module}/{code}",
            latest["occurred_at"],
            f"Received {len(items)} events with the same module and code.",
            "repeated",
            ("error", "repeated", module),
            {
                "module": module,
                "code": code,
                "count": len(items),
                "threshold": threshold,
                "first_occurred_at": items[0]["occurred_at"],
            },
        )
        record["attention"] = attention(
            "medium",
            f"Error {module}/{code} occurred {len(items)} times against a threshold of {threshold}.",
            "Investigate the common cause outside this module and submit updated results.",
            f"{len(items)} events",
        )
        records.append(record)
    return records


def export_records(state: Dict[str, Any], now: Optional[str] = None) -> List[Dict[str, Any]]:
    normalize_state(state)
    moment = resolve_now(now, state)
    records: List[Dict[str, Any]] = []
    records.extend(backup_records(state, moment))
    records.extend(disk_records(state))
    records.extend(metadata_records(state, moment))
    records.extend(result_records(state, "service"))
    records.extend(result_records(state, "job"))
    records.extend(error_records(state))
    records.sort(key=lambda item: (item["kind"], item["type"], item["external_id"]))
    for record in records:
        validate_record(record)
    return records


def validate_record(record: Dict[str, Any]) -> None:
    missing = REQUIRED_RECORD_FIELDS - set(record)
    if missing:
        raise ValueError(f"Missing record fields {', '.join(sorted(missing))}")
    if record["schema_version"] != SCHEMA_VERSION:
        raise ValueError("Unsupported schema_version")
    if record["kind"] not in ALLOWED_KINDS:
        raise ValueError("Invalid kind")
    if record["source"] != MODULE_ID or record["domain"] != DOMAIN:
        raise ValueError("Invalid source or domain")
    parse_datetime(record["occurred_at"])
    for field in ("recorded_at", "due_at"):
        if field in record:
            parse_datetime(record[field])
    if record["kind"] == "metric":
        if "value" not in record or "unit" not in record:
            raise ValueError("A metric requires value and unit")
        if isinstance(record["value"], bool) or not isinstance(record["value"], (int, float)):
            raise ValueError("Metric value must be numeric")
        if not math.isfinite(record["value"]):
            raise ValueError("Metric value must be finite")
        if not isinstance(record["unit"], str):
            raise ValueError("Metric unit must be a string")
    if "attention" in record:
        signal = record["attention"]
        if signal.get("level") not in ALLOWED_ATTENTION - {"none"}:
            raise ValueError("Use high, medium or low as the attention level")
        if not signal.get("reason") or not signal.get("action"):
            raise ValueError("attention requires reason and action")


def write_jsonl(
    records: Iterable[Dict[str, Any]],
    output: Union[os.PathLike, str],
    *,
    source: Optional[Union[os.PathLike, str]] = None,
) -> int:
    check_output(output, source)
    output_path = Path(output)
    count = 0
    with _atomic_text(output_path) as handle:
        for record in records:
            validate_record(record)
            handle.write(
                json.dumps(record, ensure_ascii=False, separators=(",", ":"), allow_nan=False)
            )
            handle.write("\n")
            count += 1
    return count


def status_view(state: Dict[str, Any], now: Optional[str] = None) -> Dict[str, Any]:
    records = export_records(state, now)
    signals = [
        {
            "external_id": record["external_id"],
            "title": record["title"],
            **record["attention"],
        }
        for record in records
        if "attention" in record
    ]
    return {
        "as_of": format_datetime(resolve_now(now, state)),
        "counts": {
            section: len(state[section])
            for section in ("backups", "disk_checks", "metadata", "services", "jobs", "errors")
        },
        "export_records": len(records),
        "attention": signals,
    }


def print_json(value: Any, stream: Any = None) -> None:
    if stream is None:
        stream = sys.stdout
    print(json.dumps(value, ensure_ascii=False, indent=2, allow_nan=False), file=stream)


def command_backup_add(args: argparse.Namespace) -> int:
    state = load_state(args.state)
    now = resolve_now(args.now, state)
    record = record_backup(state, args.id, args.title, args.path, args.backed_up_at, now)
    state["updated_at"] = format_datetime(now)
    save_state(state, args.state)
    print_json(record)
    return 0


def command_disk_check(args: argparse.Namespace) -> int:
    state = load_state(args.state)
    now = resolve_now(args.now, state)
    record = record_disk_usage(state, args.id, args.title, args.path, now)
    state["updated_at"] = format_datetime(now)
    save_state(state, args.state)
    print_json(record)
    return 0


def command_metadata_set(args: argparse.Namespace) -> int:
    state = load_state(args.state)
    now = resolve_now(args.now, state)
    record = set_metadata(
        state,
        args.category,
        args.id,
        args.title,
        now,
        version=args.version,
        issuer=args.issuer,
        status=args.status,
        expires_at=args.expires_at,
    )
    state["updated_at"] = format_datetime(now)
    save_state(state, args.state)
    print_json(record)
    return 0


def command_result_report(args: argparse.Namespace, result_kind: str) -> int:
    state = load_state(args.state)
    now = resolve_now(args.now, state)
    reported_at = parse_datetime(args.reported_at) if args.reported_at else now
    record = record_result(
        state,
        result_kind,
        args.id,
        args.title,
        args.status,
        reported_at,
        summary=args.summary,
    )
    state["updated_at"] = format_datetime(now)
    save_state(state, args.state)
    print_json(record)
    return 0


def command_error_add(args: argparse.Namespace) -> int:
    state = load_state(args.state)
    now = resolve_now(args.now, state)
    occurred_at = parse_datetime(args.occurred_at) if args.occurred_at else now
    record = add_error(state, args.module, args.code, args.message, occurred_at, event_id=args.event_id)
    state["updated_at"] = format_datetime(now)
    save_state(state, args.state)
    print_json(record)
    return 0


def command_status(args: argparse.Namespace) -> int:
    state = load_state(args.state)
    print_json(status_view(state, args.now))
    return 0


def command_export(args: argparse.Namespace) -> int:
    state = load_state(args.state)
    records = export_records(state, args.now)
    count = write_jsonl(records, args.output, source=args.state)
    print_json({"output": str(args.output), "records": count})
    return 0


def add_id_title(parser: argparse.ArgumentParser) -> None:
    parser.add_argument("--id", required=True, help="Stable ASCII identifier")
    parser.add_argument("--title", required=True, help="Display title")


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description="Offline digital asset journals without system changes"
    )
    parser.add_argument("--state", default=str(DEFAULT_STATE), help="Path to the JSON state file")
    parser.add_argument("--now", help="Current ISO 8601 timestamp with time zone")
    subparsers = parser.add_subparsers(dest="command", required=True)

    backup = subparsers.add_parser("backup", help="Backup date journal")
    backup_commands = backup.add_subparsers(dest="backup_command", required=True)
    backup_add = backup_commands.add_parser("add", help="Add or update a backup")
    add_id_title(backup_add)
    backup_add.add_argument("--path", required=True, help="Local path, checked for existence only")
    backup_add.add_argument("--backed-up-at", required=True, help="ISO 8601 backup date")
    backup_add.set_defaults(handler=command_backup_add)

    disk = subparsers.add_parser("disk", help="Free space measurements")
    disk_commands = disk.add_subparsers(dest="disk_command", required=True)
    disk_check = disk_commands.add_parser("check", help="Measure with shutil.disk_usage")
    add_id_title(disk_check)
    disk_check.add_argument("--path", required=True, help="Existing path on a local disk")
    disk_check.set_defaults(handler=command_disk_check)

    metadata = subparsers.add_parser("metadata", help="Updates, domains and certificates")
    metadata_commands = metadata.add_subparsers(dest="metadata_command", required=True)
    metadata_set = metadata_commands.add_parser("set", help="Add or update metadata")
    metadata_set.add_argument(
        "--category", required=True, choices=("update", "domain", "certificate")
    )
    add_id_title(metadata_set)
    metadata_set.add_argument("--status", help="Status, defaults to the previous status or unknown for a new item")
    for option, label in (("version", "Update version"), ("issuer", "Issuer or registrar"),
                          ("expires-at", "ISO 8601 expiry timestamp with time zone")):
        group = metadata_set.add_mutually_exclusive_group()
        group.add_argument("--" + option, default=_OMITTED, help=label)
        group.add_argument("--clear-" + option, dest=option.replace("-", "_"), action="store_const",
                           const=None, default=_OMITTED, help="Clear field " + option)
    metadata_set.set_defaults(handler=command_metadata_set)

    for result_kind, statuses in (
        ("service", ("healthy", "degraded", "failed", "stopped", "unknown")),
        ("job", ("succeeded", "failed", "running", "unknown")),
    ):
        result_parser = subparsers.add_parser(
            result_kind, help="Manually supplied states" if result_kind == "service" else "Manually supplied results"
        )
        result_commands = result_parser.add_subparsers(dest=result_kind + "_command", required=True)
        report = result_commands.add_parser("report", help="Log a result without running commands")
        add_id_title(report)
        report.add_argument("--status", required=True, choices=statuses)
        report.add_argument("--reported-at", help="ISO 8601 result time")
        report.add_argument("--summary", help="Short description without secrets")
        report.set_defaults(handler=command_result_report, result_kind=result_kind)

    error = subparsers.add_parser("error", help="Shared module error log")
    error_commands = error.add_subparsers(dest="error_command", required=True)
    error_add = error_commands.add_parser("add", help="Add a manually reported error")
    error_add.add_argument("--module", required=True, help="ASCII module ID")
    error_add.add_argument("--code", required=True, help="ASCII error code")
    error_add.add_argument("--message", required=True, help="Plain description without HTML or secrets")
    error_add.add_argument("--occurred-at", help="ISO 8601 error time")
    error_add.add_argument("--event-id", help="Stable ID for repeated delivery of the same event")
    error_add.set_defaults(handler=command_error_add)

    status = subparsers.add_parser("status", help="Summary and alerts")
    status.set_defaults(handler=command_status)

    export = subparsers.add_parser("export", help="Export state to JSONL")
    export.add_argument("--output", default=str(DEFAULT_EXPORT), help="JSONL path")
    export.set_defaults(handler=command_export)
    return parser


def main(argv: Optional[List[str]] = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    try:
        handler = args.handler
        arguments = (args, args.result_kind) if getattr(args, "result_kind", None) else (args,)
        try:
            return handler(*arguments)
        except StateConflict:
            # The initial save failed. Retry with a fresh snapshot.
            return handler(*arguments)
    except (ValueError, OSError, sqlite3.Error) as exc:
        print_json({"error": str(exc)}, stream=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
