"""Export deterministic aggregates using the shared core.jsonl format."""

import json
import math
from collections import defaultdict
from datetime import date, timedelta
from pathlib import Path
from tempfile import NamedTemporaryFile

from .export_paths import check_output
from .parser import phrase_prefix
from .storage import EventStore, parse_instant, unknown_offset
from .wellbeing import KINDS, significance_threshold, summaries

EXPORT_UNITS = {"rep": "rep", "km": "km", "sec": "sec", "min": "min"}


def _base(kind, external_id, record_type, title, occurred_at, payload=None, tags=None):
    return {
        "schema_version": "1.0", "kind": kind, "source": "sport",
        "external_id": external_id, "domain": "health", "type": record_type,
        "title": title, "occurred_at": occurred_at,
        "payload": payload or {}, "tags": tags or ["journal"],
    }


def _metric(external_id, record_type, title, occurred_at, value, unit, payload=None, tags=None):
    if not math.isfinite(value):
        raise ValueError("Export requires finite numbers")
    record = _base("metric", external_id, record_type, title, occurred_at, payload, tags)
    record.update({"value": value, "unit": unit})
    return record


def _known_time(timestamp, day):
    if not timestamp or unknown_offset(timestamp):
        return None
    try:
        moment = parse_instant(timestamp)
    except ValueError:
        # Legacy entries can carry offsets outside the supported range.
        return None
    return moment if moment.date().isoformat() == day else None


def _day_time(day: str, timestamps) -> tuple:
    """Midnight marks the start of the journal day. Derive the offset from its records only."""
    offsets = set()
    for timestamp in timestamps:
        instant = _known_time(timestamp, day)
        if instant is None:
            offsets.clear()
            break
        offsets.add(instant.utcoffset())
    # Travel or a clock change may produce multiple offsets for the same day.
    offset = next(iter(offsets)) if len(offsets) == 1 else None
    known = offset is not None
    minutes = offset // timedelta(minutes=1) if known else 0
    hours, remainder = divmod(abs(minutes), 60)
    suffix = f"{'-' if minutes < 0 else '+'}{hours:02}:{remainder:02}"
    return f"{day}T00:00:00{suffix}", {
        "day": day, "time_precision": "day", "day_offset_known": known,
    }


def _append_wellbeing_records(records: list, store: EventStore, synthetic: bool) -> None:
    rows = list(store.state.wellbeing_rows.values())
    if not rows:
        return
    end = date.fromisoformat(max(row.day for row in rows))
    all_summaries = summaries(rows, end)
    tags = ["wellbeing", "synthetic"] if synthetic else ["wellbeing"]
    provenance = {
        "basis": "local_csv_daily_aggregates", "synthetic": synthetic,
        "missing_days": "not_zero", "correlation": "not_computed_core_correlate_only",
    }
    for kind, definition in KINDS.items():
        result = all_summaries[kind]
        unit = definition["unit"]
        # Sleep has a wake-up instant. Other CSV metrics have only a date.
        occurred_at, day_info = _day_time(end.isoformat(), (
            row.end_at for row in rows if row.day == end.isoformat() and row.kind == kind
        ))
        for days in (7, 30):
            average = result[f"average_{days}d"]
            if average["value"] is None:
                continue
            records.append(_metric(
                f"wellbeing/{kind}/average/{days}d/{end}",
                f"wellbeing.average_{days}d",
                f"{definition['label']} · {days}-day average ending {end}",
                occurred_at, average["value"], unit,
                {**provenance, **day_info, "metric": kind, "average": average}, tags,
            ))
        comparison = result["comparison"]
        if not comparison["comparison_available"]:
            continue
        significant = result["significant"]
        observation = _base(
            "observation", f"observation/wellbeing/7d-vs-previous-30d/{kind}/{end}",
            "wellbeing.7d_vs_own_history", f"{definition['label']} compared with personal history",
            occurred_at,
            {
                **provenance, **day_info, "metric": kind,
                "current": comparison["current"], "baseline": comparison["baseline"],
                "baseline_median": comparison["baseline_median"],
                "baseline_mad": comparison["baseline_mad"],
                "usual_range": [comparison["usual_low"], comparison["usual_high"]],
                "delta": comparison["delta"], "change_percent": comparison["change_percent"],
                "significant_by_rule": significant,
                "significance_threshold": significance_threshold(kind, comparison),
                "rule": "outside median±2*1.4826*MAD and abs(delta)>=threshold",
            }, tags,
        )
        observation["summary"] = (
            f"The 7-day average was {comparison['current']['value']:g} {unit}, "
            f"compared with {comparison['baseline']['value']:g} {unit} over the previous 30 days. "
            f"Change {comparison['delta']:+g} {unit}. Estimated historical range "
            f"{comparison['usual_low']:g} to {comparison['usual_high']:g} {unit}. "
            "These records cannot establish a diagnosis or cause."
        )
        if significant:
            direction = "below" if comparison["delta"] < 0 else "above"
            observation["attention"] = {
                "level": "low",
                "reason": f"The 7-day average is {direction} the estimated historical range by at least the selected threshold.",
                "change": f"{comparison['delta']:+g} {unit}",
                "action": "Check the original entries. These data cannot establish the cause.",
            }
        records.append(observation)


def build_records(store: EventStore, synthetic: bool = False) -> list:
    items = store.active_items()
    common_tags = ["journal", "synthetic"] if synthetic else ["journal"]
    provenance = {"basis": "active_append_only_items", "synthetic": synthetic}
    records = []
    by_day_code = defaultdict(list)
    by_day = defaultdict(list)
    for item in items:
        by_day_code[(item.day, item.code)].append(item)
        by_day[item.day].append(item)
    def item_time(item):
        phrase = store.state.phrases[item.phrase_id]
        if phrase.explicit_time:
            return item.occurred_at
        # Older CLI versions copied the entry offset onto a spoken clock.
        if phrase.input_day != item.day or item.local_time or not phrase.text_raw.strip():
            return None
        _, _, spoken_time, _ = phrase_prefix(phrase.text_raw)
        return None if spoken_time else item.occurred_at

    day_times = {
        day: _day_time(day, (item_time(item) for item in day_items))
        for day, day_items in by_day.items()
    }

    for (day, code), day_items in sorted(by_day_code.items()):
        column = store.state.columns[code]
        occurred_at, day_info = day_times[day]
        total = sum(item.value for item in day_items)
        records.append(_metric(
            f"day/{day}/column/{code}", "journal.day.column_total",
            f"{column.name} total on {day}", occurred_at, total,
            EXPORT_UNITS[column.unit], {**provenance, **day_info, "exercise_code": code}, common_tags,
        ))
        if column.arcade:
            best = max(day_items, key=lambda item: item.value)
            records.append(_metric(
                f"day/{day}/arcade-best/{code}", "journal.day.arcade_longest",
                f"Longest {column.name} attempt on {day}", occurred_at,
                best.value, "sec", {**provenance, **day_info, "exercise_code": code}, common_tags,
            ))

    for day, day_items in sorted(by_day.items()):
        occurred_at, day_info = day_times[day]
        phrase_count = len({item.phrase_id for item in day_items})
        records.append(_metric(
            f"day/{day}/entries", "journal.day.entries", f"Journal entries on {day}",
            occurred_at, len(day_items), "entry", {**provenance, **day_info}, common_tags,
        ))
        records.append(_metric(
            f"day/{day}/phrases", "journal.day.phrases", f"Phrases with active entries on {day}",
            occurred_at, phrase_count, "phrase", {**provenance, **day_info}, common_tags,
        ))
        aggregates = {
            "repetitions": (sum(item.value for item in day_items if item.unit == "rep"), "rep", "Recorded repetitions"),
            "walking-km": (sum(item.value for item in day_items if item.code == "walking" and item.unit == "km"), "km", "Recorded walking distance"),
            "running-km": (sum(item.value for item in day_items if item.code == "running" and item.unit == "km"), "km", "Recorded running distance"),
            "arcade-sec": (sum(item.value for item in day_items if store.state.columns[item.code].arcade), "sec", "Total timed exercise duration"),
        }
        for key, (value, unit, title) in aggregates.items():
            if value:
                records.append(_metric(
                    f"day/{day}/{key}", f"journal.day.{key}", f"{title} on {day}",
                    occurred_at, value, unit, {**provenance, **day_info}, common_tags,
                ))

    if by_day:
        end = date.fromisoformat(max(by_day))
        occurred_at, day_info = day_times[end.isoformat()]
        start = end - timedelta(days=6)
        previous_start = start - timedelta(days=7)
        previous_end = start - timedelta(days=1)
        definitions = {
            "repetitions": (lambda item: item.unit == "rep", "rep", "repetitions"),
            "walking-km": (lambda item: item.code == "walking" and item.unit == "km", "km", "km walked"),
            "running-km": (lambda item: item.code == "running" and item.unit == "km", "km", "km run"),
            "arcade-sec": (lambda item: store.state.columns[item.code].arcade, "sec", "seconds of timed exercise"),
        }
        for key, (predicate, unit, label) in definitions.items():
            current = sum(item.value for item in items if start <= date.fromisoformat(item.day) <= end and predicate(item))
            previous = sum(item.value for item in items if previous_start <= date.fromisoformat(item.day) <= previous_end and predicate(item))
            if previous <= 0:
                continue
            change = (current - previous) / previous * 100.0
            if abs(change) < 25.0:
                continue
            observation = _base(
                "observation", f"observation/7d/{end}/{key}", "journal.7d.comparison",
                f"Seven-day comparison of {label}", occurred_at,
                {
                    **provenance, **day_info, "metric": key,
                    "current_period": {"start": start.isoformat(), "end": end.isoformat(), "value": current, "unit": unit},
                    "previous_period": {"start": previous_start.isoformat(), "end": previous_end.isoformat(), "value": previous, "unit": unit},
                    "change_percent": change,
                }, common_tags,
            )
            observation["summary"] = (
                f"From {start} to {end} the journal recorded {current:g} {label}, "
                f"compared with {previous:g} in the previous seven days. Change {change:+.1f}%. "
                "The comparison covers recorded entries only."
            )
            records.append(observation)

        repetition_days = {
            day: sum(item.value for item in day_items if item.unit == "rep")
            for day, day_items in by_day.items()
        }
        repetition_days = {day: value for day, value in repetition_days.items() if value > 0}
        if len(repetition_days) >= 2:
            max_day = max(repetition_days, key=lambda day: (repetition_days[day], day))
            max_at, max_info = day_times[max_day]
            observation = _base(
                "observation", f"observation/max-repetition-day/{end}", "journal.max_repetition_day",
                "Day with the most repetitions", max_at,
                {**provenance, **max_info, "value": repetition_days[max_day], "unit": "rep"}, common_tags,
            )
            observation["summary"] = (
                f"The highest daily count was {repetition_days[max_day]:g} repetitions "
                f"on {max_day}. Only active entries with unit rep count."
            )
            records.append(observation)

    for code in ("timed_push_up", "timed_squat"):
        attempts = [item for item in items if item.code == code]
        if attempts:
            best = max(attempts, key=lambda item: item.value)
            best_at = item_time(best)
            if _known_time(best_at, best.day) is None:
                best_at, best_info = _day_time(best.day, ())
            else:
                best_info = {"day": best.day, "day_offset_known": True}
            observation = _base(
                "observation", f"observation/arcade-longest/{code}/{best.item_id}",
                "journal.arcade_longest", f"Longest {store.state.columns[code].name} attempt",
                best_at, {**provenance, "item_id": best.item_id, **best_info}, common_tags,
            )
            observation["summary"] = (
                f"The longest active attempt lasted {best.value:g} s on {best.day}. "
                "Each attempt represents one movement."
            )
            records.append(observation)

    _append_wellbeing_records(records, store, synthetic)

    # No event means no observation date.
    if not records and store.events:
        last = store.events[-1]["recorded_at"]
        empty = _base(
            "observation", "journal/empty", "journal.empty", "The journal is empty",
            last, {**provenance, "day_offset_known": not unknown_offset(last)}, common_tags,
        )
        empty["summary"] = "No active journal entries are available for calculating metrics."
        records.append(empty)
    return records


def write_export(store: EventStore, output, synthetic: bool = False) -> int:
    check_output(output, store.path)
    records = build_records(store, synthetic=synthetic)
    destination = Path(output)
    destination.parent.mkdir(parents=True, exist_ok=True)
    handle = NamedTemporaryFile("w", dir=destination.parent, encoding="utf-8", newline="\n", delete=False)
    temporary = Path(handle.name)
    try:
        with handle:
            for record in records:
                handle.write(json.dumps(record, ensure_ascii=False, sort_keys=True, allow_nan=False) + "\n")
        temporary.replace(destination)
    finally:
        temporary.unlink(missing_ok=True)
    return len(records)
