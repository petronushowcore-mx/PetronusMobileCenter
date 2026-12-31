#!/usr/bin/env python3
"""Offline export of local news data to Core JSON Lines (contract 1.0)."""
from __future__ import annotations

import argparse
import hashlib
import json
import math
import os
import re
import sqlite3
import sys
import tempfile
import urllib.parse
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Iterable
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from news_core import CoreError, clean_text, report_guard
from export_paths import check_output

ROOT = Path(__file__).resolve().parent
DEFAULT_DB = ROOT / "news_data" / "news.db"
DEFAULT_DIGEST = ROOT / "news_data" / "latest.json"
DEFAULT_OUTPUT = ROOT / "exports" / "core.jsonl"
SOURCE = "news"
UTC = timezone.utc
KINDS = {"document", "event", "entity", "metric", "observation"}
DOMAINS = {"news", "finance", "projects", "home", "health", "learning", "digital", "navigation", "nutrition", "typing"}
COMMON_FIELDS = {
    "schema_version", "kind", "source", "external_id", "domain", "type", "title",
    "occurred_at", "recorded_at", "summary", "entity_ids", "tags", "url", "secure_ref",
    "status", "due_at", "value", "unit", "payload", "attention",
}
REQUIRED_FIELDS = {"schema_version", "kind", "source", "external_id", "domain", "type", "title", "occurred_at"}
URL_RE = re.compile(r"https?://[^\s<>\"']+", re.IGNORECASE)
SECRET_RE = re.compile(
    r"(?i)\b((?:[\w-]*[_-])?(?:token|accessToken|api[_-]?key|password|passwd|secret|clientSecret|authorization))"
    r"\s*[:=]\s*(?:bearer\s+|basic\s+)?([^\s&;]+)"
)


class ExportError(RuntimeError):
    """Input data cannot be exported without ambiguity or contract violations."""


def parse_instant(value: datetime | str, field: str) -> datetime:
    if isinstance(value, datetime):
        parsed = value
    elif isinstance(value, str) and value.strip():
        try:
            parsed = datetime.fromisoformat(value.strip().replace("Z", "+00:00"))
        except ValueError as exc:
            raise ExportError(f"Invalid time in {field} ({value!r})") from exc
    else:
        raise ExportError(f"Missing time in {field}")
    if parsed.tzinfo is None or parsed.utcoffset() is None:
        raise ExportError(f"The timestamp in {field} must include a time zone")
    offset = parsed.utcoffset().total_seconds()
    if offset % 60 or not -720 * 60 <= offset <= 840 * 60:
        raise ExportError(f"Invalid time offset in {field}")
    try:
        parsed.astimezone(UTC)
    except OverflowError as exc:
        raise ExportError(f"Time outside the UTC range in {field}") from exc
    return parsed


def utc_instant(value: datetime | str, field: str) -> str:
    """Preserve the observation clock independently of the second-based IDs."""
    return parse_instant(value, field).astimezone(UTC).isoformat().replace("+00:00", "Z")


def iso_time(value: datetime | str, field: str = "occurred_at") -> str:
    """Keep the original UTC seconds representation for stable snapshot and window IDs."""
    return parse_instant(value, field).astimezone(UTC).isoformat(timespec="seconds").replace("+00:00", "Z")


def event_time(value: datetime | str, field: str, zone: ZoneInfo | None) -> str:
    instant = parse_instant(value, field)
    # The news store normalizes publications to UTC. The digest zone is the
    # display calendar. Without one, retain the input's own explicit offset.
    if zone is not None:
        try:
            instant = instant.astimezone(zone)
        except OverflowError as exc:
            raise ExportError(f"Date outside the calendar range in {field}") from exc
        parse_instant(instant, field)
    return instant.isoformat().replace("+00:00", "Z")


def stable_hash(value: Any, length: int = 16) -> str:
    encoded = json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":"), allow_nan=False).encode("utf-8")
    return hashlib.sha256(encoded).hexdigest()[:length]


def sanitize_error(value: Any) -> str:
    """Keep a useful local diagnostic while removing URL queries and common secrets."""
    text = clean_text(value, 1000)

    def clean_url(match: re.Match[str]) -> str:
        raw = match.group(0)
        try:
            parts = urllib.parse.urlsplit(raw)
            host = parts.hostname or ""
            if not host:
                return "[link redacted]"
            try:
                port = parts.port
            except ValueError:
                port = None
            netloc = (f"[{host}]" if ":" in host else host) + (f":{port}" if port else "")
            path = parts.path or "/"
            return urllib.parse.urlunsplit((parts.scheme.lower(), netloc, path, "", ""))
        except (ValueError, UnicodeError):
            return "[link redacted]"

    text = URL_RE.sub(clean_url, text)
    return SECRET_RE.sub(lambda match: match.group(1) + "=[redacted]", text)


def read_database(path: Path) -> dict[str, Any]:
    """Read only this module's SQLite database; a missing database is an empty snapshot."""
    empty: dict[str, Any] = {"articles": 0, "latest_published_at": "", "feeds": []}
    if not path.exists():
        return empty
    if not path.is_file():
        raise ExportError(f"Database path {path} is not a file")
    try:
        connection = sqlite3.connect(path.resolve().as_uri() + "?mode=ro", uri=True)
    except sqlite3.Error as exc:
        raise ExportError(f"Could not open local database {path} ({exc})") from exc
    try:
        connection.row_factory = sqlite3.Row
        connection.execute("BEGIN")
        tables = {
            row[0] for row in connection.execute("SELECT name FROM sqlite_master WHERE type='table'")
        }
        if "articles" in tables:
            row = connection.execute("SELECT COUNT(*) AS count, MAX(published_at) AS latest FROM articles").fetchone()
            empty["articles"] = int(row["count"])
            empty["latest_published_at"] = row["latest"] or ""
        if "feed_state" in tables:
            empty["feeds"] = [
                dict(row) for row in connection.execute("SELECT * FROM feed_state ORDER BY source_id")
            ]
        return empty
    except sqlite3.Error as exc:
        raise ExportError(f"Could not read local database {path} ({exc})") from exc
    finally:
        connection.close()


def read_digest(path: Path) -> dict[str, Any] | None:
    try:
        with report_guard(path.parent):
            return _read_digest(path)
    except (OSError, sqlite3.Error, CoreError) as exc:
        raise ExportError(f"Could not read the edition ({exc})") from exc


def _read_digest(path: Path) -> dict[str, Any] | None:
    if not path.exists():
        return None
    try:
        payload = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, UnicodeError, json.JSONDecodeError) as exc:
        raise ExportError(f"Could not read digest {path} ({exc})") from exc
    if not isinstance(payload, dict) or not isinstance(payload.get("events", []), list):
        raise ExportError(f"Digest {path} must contain an object with an events array")
    return payload


def public_http_url(value: Any) -> str:
    if not isinstance(value, str):
        return ""
    try:
        parts = urllib.parse.urlsplit(value)
    except ValueError:
        return ""
    if parts.scheme not in {"http", "https"} or not parts.hostname or parts.username or parts.password:
        return ""
    return value[:4000]


def count_field(value: Any, name: str) -> int:
    if type(value) is int and value >= 0:
        return value
    if isinstance(value, str) and value.isascii() and value.isdigit() and len(value) <= 18:
        return int(value)
    raise ExportError(f"{name} must be a nonnegative integer")


def event_records(digest: dict[str, Any], exported_at: str) -> list[dict[str, Any]]:
    report_date = str(digest.get("report_date") or "undated")
    zone_name = digest.get("timezone")
    try:
        zone = ZoneInfo(zone_name) if zone_name is not None else None
    except (TypeError, ValueError, ZoneInfoNotFoundError) as exc:
        raise ExportError("Invalid digest time zone") from exc
    generated = digest.get("generated_at") or digest.get("window_end") or exported_at
    generated_at = utc_instant(generated, "digest.generated_at")
    records = []
    for index, event in enumerate(digest.get("events", [])):
        if not isinstance(event, dict):
            raise ExportError(f"Digest event {index + 1} must be an object")
        event_id = str(event.get("id") or "").strip()
        title = clean_text(event.get("title"), 1000)
        if not event_id or not title:
            raise ExportError(f"Digest event {index + 1} lacks an id or title")
        published = event.get("published_at")
        missing = published is None or published == ""
        estimated = event.get("published_estimated", False)
        if type(estimated) is not bool:
            raise ExportError(f"events[{index}].published_estimated must be a boolean")
        occurred_at = event_time(generated if missing else published, f"events[{index}].published_at", zone)
        links = event.get("links") if isinstance(event.get("links"), list) else []
        url = next((public_http_url(link.get("url")) for link in links if isinstance(link, dict) and public_http_url(link.get("url"))), "")
        topics = event.get("topics") if isinstance(event.get("topics"), list) else []
        tags = list(dict.fromkeys(
            [str(event.get("category") or "news")]
            + [str(topic) for topic in topics if str(topic).strip()]
        ))
        payload: dict[str, Any] = {
            "report_date": report_date,
            "category": str(event.get("category") or ""),
            "region": str(event.get("region") or ""),
            "source_count": count_field(event.get("source_count", 0), "source_count"),
            "published_estimated": missing or estimated,
            "day_offset_known": True,
            "sources": [str(item) for item in event.get("sources", [])] if isinstance(event.get("sources"), list) else [],
            "analysis": str(event.get("analysis") or digest.get("analysis") or ""),
        }
        score = event.get("score")
        if isinstance(score, (int, float)) and not isinstance(score, bool) and math.isfinite(score):
            payload["score"] = score
        record: dict[str, Any] = {
            "schema_version": "1.0",
            "kind": "event",
            "source": SOURCE,
            "external_id": f"digest:{report_date}:event:{event_id}",
            "domain": "news",
            "type": "news_event",
            "title": title,
            "occurred_at": occurred_at,
            "recorded_at": generated_at,
            "summary": clean_text(event.get("summary"), 10000),
            "tags": tags,
            "payload": payload,
        }
        if url:
            record["url"] = url
        records.append(record)

    window_start = iso_time(digest.get("window_start") or generated_at, "digest.window_start")
    window_end = iso_time(digest.get("window_end") or generated_at, "digest.window_end")
    window_id = stable_hash({"start": window_start, "end": window_end}, 12)
    count = digest.get("articles_in_window", 0)
    if isinstance(count, bool) or not isinstance(count, (int, float)) or not math.isfinite(count) or count < 0:
        raise ExportError("digest.articles_in_window must be finite and nonnegative")
    records.append({
        "schema_version": "1.0",
        "kind": "metric",
        "source": SOURCE,
        "external_id": f"digest:{report_date}:articles:{window_id}",
        "domain": "news",
        "type": "digest_articles",
        "title": f"Articles in the {report_date} digest",
        "occurred_at": event_time(digest.get("window_end") or generated, "digest.window_end", zone),
        "recorded_at": generated_at,
        "summary": f"The digest window contains {count} articles.",
        "value": count,
        "unit": "materials",
        "payload": {"report_date": report_date, "window_start": window_start, "window_end": window_end,
                    "day_offset_known": True},
    })
    return records


def database_records(stats: dict[str, Any], exported_at: str) -> list[dict[str, Any]]:
    count = count_field(stats["articles"], "articles")
    latest = stats.get("latest_published_at") or ""
    if latest:
        latest = iso_time(latest, "articles.latest_published_at")
    snapshot_id = stable_hash({"articles": count, "latest_published_at": latest})
    records: list[dict[str, Any]] = [{
        "schema_version": "1.0",
        "kind": "metric",
        "source": SOURCE,
        "external_id": f"database:articles:{snapshot_id}",
        "domain": "news",
        "type": "stored_articles",
        "title": "Articles in local storage",
        "occurred_at": exported_at,
        "recorded_at": exported_at,
        "summary": f"The local SQLite database contained {count} articles at export time.",
        "status": "empty" if count == 0 else "available",
        "value": count,
        "unit": "materials",
        "payload": {"scope": "database_total", "latest_published_at": latest},
    }]
    feeds = stats.get("feeds", [])
    if not feeds:
        records.append({
            "schema_version": "1.0",
            "kind": "observation",
            "source": SOURCE,
            "external_id": "crawl_status:no_attempts",
            "domain": "news",
            "type": "crawl_status",
            "title": "Feed collection status",
            "occurred_at": exported_at,
            "recorded_at": exported_at,
            "summary": "The local database has no feed collection records.",
            "status": "no_data",
            "payload": {"feed_states": 0},
        })
        return records

    for index, feed in enumerate(feeds):
        source_id = str(feed.get("source_id") or "").strip()
        if not source_id:
            raise ExportError(f"Row {index + 1} in feed_state lacks source_id")
        attempted_raw = feed.get("last_attempt_at") or feed.get("last_success_at") or exported_at
        attempted_at = iso_time(attempted_raw, f"feed_state[{source_id}].last_attempt_at")
        status = str(feed.get("last_status") or "unknown")
        error = sanitize_error(feed.get("last_error") or "")
        item_count = count_field(feed.get("item_count", 0), "item_count")
        summary = f"The latest check of feed {source_id} returned {status}. The last full response contained {item_count} articles."
        if error:
            summary += f" Details · {error}"
        success_at = feed.get("last_success_at") or ""
        if success_at:
            success_at = iso_time(success_at, f"feed_state[{source_id}].last_success_at")
        record: dict[str, Any] = {
            "schema_version": "1.0",
            "kind": "observation",
            "source": SOURCE,
            "external_id": f"feed:{source_id}:attempt:{attempted_at}",
            "domain": "news",
            "type": "feed_crawl",
            "title": f"Feed check for {source_id}",
            "occurred_at": attempted_at,
            "recorded_at": exported_at,
            "summary": summary,
            "status": status,
            "payload": {
                "source_id": source_id,
                "item_count": item_count,
                "last_success_at": success_at,
                "has_error": bool(error),
            },
        }
        if status == "error" or error:
            reason = f"The latest check of feed {source_id} failed."
            if error:
                reason += f" Details · {error}"
            record["attention"] = {
                "level": "medium",
                "reason": reason[:2000],
                "action": "Check the RSS feed URL and availability, then retry collection locally.",
            }
        records.append(record)
    return records


def validate_record(record: dict[str, Any]) -> None:
    missing = REQUIRED_FIELDS - record.keys()
    extra = record.keys() - COMMON_FIELDS
    if missing or extra:
        raise ExportError(f"Record {record.get('external_id')!r} is missing {sorted(missing)} and has unexpected fields {sorted(extra)}")
    if record["schema_version"] != "1.0" or record["kind"] not in KINDS or record["domain"] not in DOMAINS:
        raise ExportError(f"Record {record.get('external_id')!r} has an unsupported schema_version, kind or domain")
    if not isinstance(record["source"], str) or not re.fullmatch(r"[a-z][a-z0-9_-]{0,63}", record["source"]):
        raise ExportError("Invalid source")
    for field, limit in (("external_id", 512), ("type", 128), ("title", 1000)):
        if not isinstance(record[field], str) or not record[field] or len(record[field]) > limit:
            raise ExportError(f"Invalid {field} field in record {record['external_id']!r}")
    for field in ("occurred_at", "recorded_at", "due_at"):
        if field in record:
            iso_time(record[field], field)
    if "summary" in record and (not isinstance(record["summary"], str) or len(record["summary"]) > 10000):
        raise ExportError("summary must be a string of at most 10000 characters")
    for field in ("tags", "entity_ids"):
        if field in record:
            values = record[field]
            if not isinstance(values, list) or any(not isinstance(item, str) for item in values) or len(values) != len(set(values)):
                raise ExportError(f"{field} must be an array of unique strings")
    if "payload" in record and not isinstance(record["payload"], dict):
        raise ExportError("payload must be an object")
    if record["kind"] == "metric":
        value = record.get("value")
        if isinstance(value, bool) or not isinstance(value, (int, float)) or not math.isfinite(value) or "unit" not in record:
            raise ExportError(f"Metric {record['external_id']!r} requires a finite value and a unit")
        if not isinstance(record["unit"], str) or len(record["unit"]) > 64:
            raise ExportError("Invalid unit")
    attention = record.get("attention")
    if attention is not None:
        if not isinstance(attention, dict) or set(attention) - {"level", "reason", "change", "action"}:
            raise ExportError("Invalid attention")
        if attention.get("level") not in {"high", "medium", "low", "none"}:
            raise ExportError("Invalid attention.level")
        if not isinstance(attention.get("reason"), str) or not attention["reason"].strip():
            raise ExportError("attention requires a reason")
        if not isinstance(attention.get("action"), str) or not attention["action"].strip():
            raise ExportError("attention requires a specific action")


def deduplicate(records: Iterable[dict[str, Any]]) -> list[dict[str, Any]]:
    result = []
    seen: dict[tuple[str, str, str], dict[str, Any]] = {}
    for record in records:
        validate_record(record)
        key = (record["source"], record["kind"], record["external_id"])
        if key in seen:
            if seen[key] != record:
                raise ExportError(f"Conflicting records share source/kind/external_id {key}")
            continue
        seen[key] = record
        result.append(record)
    return result


def _check_destination(output: Path, *inputs: Path) -> None:
    try:
        check_output(output, *inputs)
    except (OSError, ValueError) as exc:
        raise ExportError(str(exc)) from exc


def write_jsonl(records: list[dict[str, Any]], output: Path, *inputs: Path) -> None:
    _check_destination(output, *inputs)
    temporary_name = ""
    try:
        output.parent.mkdir(parents=True, exist_ok=True)
        with tempfile.NamedTemporaryFile(
            mode="w", encoding="utf-8", newline="\n", prefix=".core-", suffix=".jsonl.tmp",
            dir=output.parent, delete=False,
        ) as handle:
            temporary_name = handle.name
            for record in records:
                handle.write(json.dumps(record, ensure_ascii=False, separators=(",", ":"), allow_nan=False) + "\n")
            handle.flush()
            os.fsync(handle.fileno())
        check_output(output, *inputs)
        os.replace(temporary_name, output)
    except (OSError, ValueError, TypeError) as exc:
        if temporary_name:
            try:
                Path(temporary_name).unlink(missing_ok=True)
            except OSError:
                pass
        raise ExportError(f"Could not write export {output} ({exc})") from exc


def export_core(db_path: Path, digest_path: Path, output_path: Path, now: datetime | None = None,
                *, synthetic: bool = False) -> list[dict[str, Any]]:
    exported_at = utc_instant(now or datetime.now(UTC), "exported_at")
    _check_destination(output_path, db_path, digest_path)
    try:
        with report_guard(digest_path.parent):
            stats = read_database(db_path)
            digest = _read_digest(digest_path)
    except (OSError, sqlite3.Error, CoreError) as exc:
        raise ExportError(f"Could not read the edition ({exc})") from exc
    records = database_records(stats, exported_at)
    if digest is not None:
        records = event_records(digest, exported_at) + records
    if synthetic:
        for record in records:
            record.setdefault("payload", {})["synthetic"] = True
            tags = record.setdefault("tags", [])
            if "synthetic" not in tags:
                tags.append("synthetic")
    records = deduplicate(records)
    write_jsonl(records, output_path, db_path, digest_path)
    return records


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description="Offline news digest export to Core JSONL 1.0")
    parser.add_argument("--synthetic", action="store_true", help="Mark the entire sample dataset as synthetic")
    parser.add_argument("--db", type=Path, default=DEFAULT_DB, help="Local SQLite database for this module")
    parser.add_argument("--digest", type=Path, default=DEFAULT_DIGEST, help="Latest digest JSON (latest.json)")
    parser.add_argument("--output", type=Path, default=DEFAULT_OUTPUT, help="Output JSONL path")
    return parser


def main(argv: list[str] | None = None) -> int:
    args = build_parser().parse_args(argv)
    try:
        records = export_core(args.db, args.digest, args.output, synthetic=args.synthetic)
    except ExportError as exc:
        print(f"Export failed ({exc})", file=sys.stderr)
        return 2
    counts: dict[str, int] = {}
    for record in records:
        counts[record["kind"]] = counts.get(record["kind"], 0) + 1
    print(json.dumps({"output": str(args.output), "records": len(records), "kinds": counts}, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
