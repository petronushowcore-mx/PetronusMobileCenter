"""Export only approved aggregate fields in JSON Lines format."""

from __future__ import annotations

import hashlib
import json
import math
from contextlib import contextmanager
from pathlib import Path
from tempfile import NamedTemporaryFile
from typing import Iterable

from .export_paths import check_output

SOURCE = "navigation"
SCHEMA_VERSION = "1.0"


def distance_band(distance_m: float) -> str:
    if distance_m < 10_000:
        return "under 10 km"
    if distance_m < 50_000:
        return "10-50 km"
    if distance_m < 200_000:
        return "50-200 km"
    if distance_m < 500_000:
        return "200-500 km"
    return "over 500 km"


def _base(kind: str, external_id: str, record_type: str, title: str, occurred_at: str, payload: dict) -> dict:
    return {
        "schema_version": SCHEMA_VERSION,
        "kind": kind,
        "source": SOURCE,
        "external_id": external_id,
        "domain": "navigation",
        "type": record_type,
        "title": title,
        "occurred_at": occurred_at,
        "status": "OK",
        "tags": ["aggregates-only", "local-analysis"],
        "payload": payload,
    }


def _direction(dynamic: dict) -> str:
    if dynamic["metric"] == "TRAVEL_TIME":
        return "LONGER" if dynamic["direction"] > 0 else "FASTER"
    return "FASTER" if dynamic["direction"] > 0 else "SLOWER"


def build_core_records(report: dict, *, synthetic: bool = False) -> list[dict]:
    occurred_at = report["period"]["ended_at"]
    records = [
        _base(
            "observation",
            "history-summary",
            "history_summary",
            "Trip history summary",
            occurred_at,
            {
                "trip_count": report["trip_count"],
                "total_duration_s": report["total_duration_s"],
                "distance_band": distance_band(report["total_distance_m"]),
            },
        )
    ]
    style_label = report["style_summary"]["latest_label"]
    if style_label in {"SMOOTHER THAN USUAL", "AS USUAL", "SHARPER THAN USUAL"}:
        records.append(
            _base(
                "observation",
                "style-summary",
                "style_summary",
                "Driving style compared with personal history",
                occurred_at,
                {"style_label": style_label},
            )
        )
    for dynamic in report["dynamics"]:
        if dynamic["deviation_class"] == "NONE":
            continue
        opaque_id = hashlib.sha256(
            f"{dynamic['route_index']}:{dynamic['segment_index']}:{dynamic['bucket']}:{dynamic['metric']}".encode("ascii")
        ).hexdigest()[:20]
        records.append(
            _base(
                "observation",
                f"segment-dynamics-{opaque_id}",
                "segment_dynamics",
                f"Trends for route {dynamic['route_index']}, segment {dynamic['segment_index']}",
                occurred_at,
                {
                    "route_label": dynamic["route_label"],
                    "segment_index": dynamic["segment_index"],
                    "deviation_class": dynamic["deviation_class"],
                    "k": dynamic["k"],
                    "n_window": dynamic["n_window"],
                    "freq_share": dynamic["freq_share"],
                    "count_28d": dynamic["count_28d"],
                    "direction": _direction(dynamic),
                    "delta_pct": dynamic["delta_pct"],
                },
            )
        )
    for record in records:
        if synthetic:
            record["payload"]["synthetic"] = True
            record["tags"].append("synthetic")
        assert_safe_record(record)
    return records


def assert_safe_record(record: dict) -> None:
    required = {"schema_version", "kind", "source", "external_id", "domain", "type", "title", "occurred_at"}
    missing = required - set(record)
    if missing:
        raise ValueError(f"Missing core record fields {sorted(missing)}")
    if record["schema_version"] != "1.0" or record["source"] != SOURCE or record["domain"] != "navigation":
        raise ValueError("Invalid core record identity")
    if record["kind"] == "metric":
        if not isinstance(record.get("value"), (int, float)) or not math.isfinite(record["value"]):
            raise ValueError("Core metric value must be finite")
        if "unit" not in record:
            raise ValueError("Core metric requires a unit")
    payload = record.get("payload")
    if not isinstance(payload, dict):
        raise ValueError("payload must be an object")
    allowed = {
        "history_summary": {"trip_count", "total_duration_s", "distance_band"},
        "style_summary": {"style_label"},
        "segment_dynamics": {
            "route_label", "segment_index", "deviation_class", "k", "n_window",
            "freq_share", "count_28d", "direction", "delta_pct",
        },
    }.get(record["type"])
    if "synthetic" in payload and payload["synthetic"] is not True:
        raise ValueError("Invalid synthetic data marker")
    if allowed is None or set(payload) - allowed - {"synthetic"}:
        raise ValueError(f"Invalid payload fields for {record['type']}")
    forbidden_everywhere = {
        "lat", "lon", "latitude", "longitude", "lat_e7", "lon_e7", "coordinates", "geometry",
        "points", "track", "raw_track", "trip_id", "device_id", "distance_m", "start_ms", "end_ms",
        "last_dev_ms", "change_ms", "started_at", "ended_at", "start_place_id", "end_place_id",
    }
    for key in record:
        if key != "payload" and key in forbidden_everywhere:
            raise ValueError(f"Restricted core field {key}")


@contextmanager
def atomic_text_output(path: str | Path):
    """Publish output only after successfully writing and closing the file."""
    check_output(path)
    target = Path(path)
    target.parent.mkdir(parents=True, exist_ok=True)
    stream = NamedTemporaryFile("w", dir=target.parent, encoding="utf-8", newline="\n", delete=False)
    temporary = Path(stream.name)
    try:
        with stream:
            yield stream
        temporary.replace(target)
    finally:
        temporary.unlink(missing_ok=True)


def write_jsonl(records: Iterable[dict], path: str | Path) -> None:
    with atomic_text_output(path) as handle:
        for record in records:
            assert_safe_record(record)
            handle.write(json.dumps(record, ensure_ascii=False, sort_keys=True, separators=(",", ":"), allow_nan=False))
            handle.write("\n")


def write_core_export(report: dict, path: str | Path, *, synthetic: bool = False) -> list[dict]:
    records = build_core_records(report, synthetic=synthetic)
    write_jsonl(records, path)
    return records
