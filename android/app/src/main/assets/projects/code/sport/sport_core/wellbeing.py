"""Local CSV import and descriptive statistics for sleep and wellbeing."""

import csv
import hashlib
import json
import math
import statistics
from collections import defaultdict
from datetime import date, timedelta
from pathlib import Path

from .storage import parse_instant


class CsvFormatError(ValueError):
    pass


KINDS = {
    "sleep": {"label": "Sleep", "unit": "min", "threshold": 30.0},
    "steps": {"label": "Steps", "unit": "count", "threshold": 1000.0},
    "workout": {"label": "Workouts", "unit": "min", "threshold": 20.0},
    "weight": {"label": "Weight", "unit": "kg", "threshold": 1.0},
    "energy": {"label": "Self-reported energy", "unit": "score", "threshold": 0.5},
    "mood": {"label": "Self-reported mood", "unit": "score", "threshold": 0.5},
}
EXPECTED_UNITS = {"steps": "count", "workout": "min", "weight": "kg", "energy": "score", "mood": "score"}
HEADERS = ["day", "kind", "value", "unit", "start_at", "end_at", "text"]


def _number(value: str, line_number: int) -> float:
    try:
        result = float(value)
    except ValueError as exc:
        raise CsvFormatError(f"Line {line_number} requires a numeric value") from exc
    if not math.isfinite(result):
        raise CsvFormatError(f"Line {line_number} requires a finite value")
    return result


def _record_id(row: dict) -> str:
    canonical = json.dumps(row, ensure_ascii=False, sort_keys=True, separators=(",", ":"))
    return hashlib.sha256(canonical.encode("utf-8")).hexdigest()[:24]


def read_csv(path) -> list:
    """Validate the entire file before writing to the journal. Preserve the text field verbatim."""
    source = Path(path)
    rows = []
    with source.open("r", encoding="utf-8-sig", newline="") as handle:
        reader = csv.DictReader(handle)
        if reader.fieldnames != HEADERS:
            raise CsvFormatError("CSV header must match " + ",".join(HEADERS))
        for line_number, raw in enumerate(reader, 2):
            if None in raw or any(raw.get(name) is None for name in HEADERS):
                raise CsvFormatError(f"Wrong number of fields on line {line_number}")
            kind = raw["kind"].strip().lower()
            if kind not in KINDS:
                raise CsvFormatError(f"Unknown kind {kind!r} on line {line_number}")
            try:
                day = date.fromisoformat(raw["day"].strip())
            except ValueError as exc:
                raise CsvFormatError(f"Use YYYY-MM-DD for day on line {line_number}") from exc
            text = raw["text"]
            start_at = raw["start_at"].strip()
            end_at = raw["end_at"].strip()
            if kind == "sleep":
                if raw["value"].strip() or raw["unit"].strip() not in {"", "min"}:
                    raise CsvFormatError(f"Leave sleep value blank and use min or a blank unit on line {line_number}")
                if not start_at or not end_at:
                    raise CsvFormatError(f"Sleep requires start_at and end_at on line {line_number}")
                try:
                    start = parse_instant(start_at)
                    end = parse_instant(end_at)
                except ValueError as exc:
                    raise CsvFormatError(f"Use ISO 8601 sleep times with offsets on line {line_number}") from exc
                minutes = (end - start).total_seconds() / 60.0
                if minutes <= 0:
                    raise CsvFormatError(f"Sleep must end after it starts on line {line_number}")
                if end.date() != day:
                    raise CsvFormatError(f"Sleep day must match the end_at wake-up date on line {line_number}")
                value = minutes
                unit = "min"
            else:
                if start_at or end_at:
                    raise CsvFormatError(f"Only sleep allows start_at and end_at on line {line_number}")
                if raw["unit"].strip() != EXPECTED_UNITS[kind]:
                    raise CsvFormatError(f"Use {EXPECTED_UNITS[kind]} for {kind} on line {line_number}")
                value = _number(raw["value"].strip(), line_number)
                unit = raw["unit"].strip()
                if kind == "steps" and (value < 0 or not value.is_integer()):
                    raise CsvFormatError(f"Steps must be a nonnegative integer on line {line_number}")
                if kind in {"workout", "weight"} and value <= 0:
                    raise CsvFormatError(f"{kind} must be positive on line {line_number}")
                if kind in {"energy", "mood"} and (value < 1 or value > 5 or not value.is_integer()):
                    raise CsvFormatError(f"Rate {kind} from 1 to 5 using a whole number on line {line_number}")
            row = {
                "record_id": "", "day": day.isoformat(), "kind": kind,
                "value": value, "unit": unit, "start_at": start_at,
                "end_at": end_at, "text": text,
            }
            identity = dict(row)
            identity.pop("record_id")
            row["record_id"] = _record_id(identity)
            rows.append(row)
    if not rows:
        raise CsvFormatError("CSV contains no observations")
    return rows


def daily_values(rows, kind: str) -> dict:
    """Sum daily durations and steps. Average daily ratings and weights."""
    grouped = defaultdict(list)
    for row in rows:
        if row.kind == kind:
            grouped[row.day].append(float(row.value))
    result = {}
    for day, values in grouped.items():
        if kind in {"sleep", "steps", "workout"}:
            result[day] = sum(values)
        else:
            result[day] = sum(values) / len(values)
    return result


def average_window(values: dict, end: date, days: int) -> dict:
    start = end - timedelta(days=days - 1)
    selected = [value for day, value in values.items() if start <= date.fromisoformat(day) <= end]
    return {
        "start": start.isoformat(), "end": end.isoformat(),
        "value": sum(selected) / len(selected) if selected else None,
        "days_with_values": len(selected), "period_days": days,
        "basis": "recorded_days_daily_aggregates",
    }


def compare_with_history(values: dict, end: date) -> dict:
    """Compare seven days with the previous thirty without inferring causation."""
    current = average_window(values, end, 7)
    baseline_end = end - timedelta(days=7)
    baseline = average_window(values, baseline_end, 30)
    result = {"current": current, "baseline": baseline, "comparison_available": False}
    if current["days_with_values"] < 3 or baseline["days_with_values"] < 7:
        return result
    baseline_values = [
        value for day, value in values.items()
        if date.fromisoformat(baseline["start"]) <= date.fromisoformat(day) <= baseline_end
    ]
    median = statistics.median(baseline_values)
    mad = statistics.median(abs(value - median) for value in baseline_values)
    robust_half_width = 2 * 1.4826 * mad
    low = median - robust_half_width
    high = median + robust_half_width
    delta = current["value"] - baseline["value"]
    result.update({
        "comparison_available": True, "baseline_median": median,
        "baseline_mad": mad, "usual_low": low, "usual_high": high,
        "delta": delta,
        "change_percent": delta / baseline["value"] * 100.0 if baseline["value"] else None,
    })
    return result


def significance_threshold(kind: str, comparison: dict) -> float:
    threshold = KINDS[kind]["threshold"]
    if kind == "steps":
        threshold = max(threshold, abs(comparison["baseline_median"]) * 0.20)
    return threshold


def is_significant(kind: str, comparison: dict) -> bool:
    if not comparison.get("comparison_available"):
        return False
    current = comparison["current"]["value"]
    outside = current < comparison["usual_low"] or current > comparison["usual_high"]
    threshold = significance_threshold(kind, comparison)
    return outside and abs(comparison["delta"]) >= threshold


def summaries(rows, end: date) -> dict:
    result = {}
    for kind in KINDS:
        values = daily_values(rows, kind)
        comparison = compare_with_history(values, end)
        result[kind] = {
            "average_7d": average_window(values, end, 7),
            "average_30d": average_window(values, end, 30),
            "comparison": comparison,
            "significant": is_significant(kind, comparison),
        }
    return result
