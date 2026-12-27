"""Create an offline export in core format 1.0."""

from __future__ import annotations

import hashlib
import json
import math
import tempfile
from contextlib import contextmanager
from datetime import datetime
from pathlib import Path
from typing import Any

from .analytics import build_report
from .export_paths import check_output
from .storage import OPEN_TASK_STATUSES, GoalsStore, isoformat

SOURCE = "goals"
DOMAIN = "projects"
SCHEMA_VERSION = "1.0"


def _base(kind: str, external_id: str, record_type: str, title: str, occurred_at: str) -> dict[str, Any]:
    return {
        "schema_version": SCHEMA_VERSION,
        "kind": kind,
        "source": SOURCE,
        "external_id": external_id,
        "domain": DOMAIN,
        "type": record_type,
        "title": title,
        "occurred_at": occurred_at,
    }


def _next_step(task: dict[str, Any]) -> str:
    return task["next_action"] or "Define one concrete next action"


def build_records(
    store: GoalsStore,
    now: datetime,
    *,
    stale_days: int = 7,
    wip_limit: int = 5,
    weeks: int = 4,
) -> list[dict[str, Any]]:
    # A single read view ties the list of alerts to the same tasks as the WIP count.
    if store.conn.in_transaction:
        return _collect(store, now, stale_days, wip_limit, weeks)
    with store.conn:
        store.conn.execute("BEGIN")
        return _collect(store, now, stale_days, wip_limit, weeks)


def _collect(store, now, stale_days, wip_limit, weeks):
    now_text = isoformat(now)
    report = build_report(store, now, stale_days=stale_days, wip_limit=wip_limit, weeks=weeks)
    records: list[dict[str, Any]] = []

    # Reopening a task changes the journal even when no new public event is emitted.
    events = store.task_events()
    for event in events:
        if event["event_type"] not in {"completed", "due_moved"}:
            continue
        item = _base(
            "event",
            f"task-event:{event['id']}",
            event["event_type"],
            event["task_title"],
            event["occurred_at"],
        )
        item["entity_ids"] = [event["task_id"], event["goal_id"]]
        item["payload"] = json.loads(event["payload_json"])
        if event["event_type"] == "completed":
            item["status"] = "done"
            item["summary"] = "Task completed"
        else:
            payload = json.loads(event["payload_json"])
            item["status"] = "moved"
            item["summary"] = f"Deadline changed from {payload.get('from') or 'unset'} to {payload.get('to') or 'unset'}"
            item["due_at"] = payload.get("to")
            if item["due_at"] is None:
                del item["due_at"]
        records.append(item)

    for event in store.calendar_events():
        item = _base(
            "event",
            f"calendar:{event['source']}:{event['external_id']}",
            "calendar_event",
            event["title"],
            event["start_at"],
        )
        item["summary"] = "Event imported from local CSV without calendar synchronization"
        item["payload"] = {"end_at": event["end_at"], "source_format": "csv"}
        records.append(item)

    day = now.date().isoformat()
    wip = _base("metric", f"wip-open:{day}", "open_tasks", "Concurrent open tasks", now_text)
    wip.update(
        {
            "value": report["wip"]["open"],
            "unit": "tasks",
            "recorded_at": now_text,
            "payload": {"in_progress": report["wip"]["in_progress"], "limit": wip_limit},
        }
    )
    if report["wip"]["over_limit"]:
        first = report["overdue"][0] if report["overdue"] else (report["stuck"][0] if report["stuck"] else None)
        action = (
            f"Close or delegate excess work. Review {first['title']} first. {_next_step(first)}"
            if first
            else "Choose a top priority and finish current work before starting new tasks"
        )
        wip["attention"] = {
            "level": "high",
            "reason": f"{report['wip']['open']} open tasks with a limit of {wip_limit}",
            "change": f"+{report['wip']['open'] - wip_limit} above the limit",
            "action": action,
        }
    records.append(wip)

    in_progress = _base("metric", f"wip-in-progress:{day}", "in_progress_tasks", "Work in progress", now_text)
    in_progress.update({"value": report["wip"]["in_progress"], "unit": "tasks", "recorded_at": now_text})
    records.append(in_progress)

    plan = report["plan_vs_actual"]
    for suffix, record_type, title, value in (
        ("planned", "planned_time", "Planned time", plan["planned_minutes"]),
        ("actual", "actual_time", "Actual time", plan["actual_minutes"]),
    ):
        metric = _base("metric", f"time-{suffix}:{day}", record_type, title, now_text)
        metric.update(
            {
                "value": value,
                "unit": "minutes",
                "recorded_at": now_text,
                "payload": {"variance_minutes": plan["variance_minutes"], "scope": "all_non_cancelled_tasks"},
            }
        )
        records.append(metric)

    for week in report["weekly"]:
        week_id = week["week_start"][:10]
        for suffix, title in (("completed", "Completed this week"), ("moved", "Deadlines moved this week"), ("bottleneck", "Bottlenecks this week")):
            metric = _base("metric", f"weekly-{suffix}:{week_id}", f"weekly_{suffix}", title, week["week_start"])
            metric.update(
                {
                    "value": week[suffix],
                    "unit": "tasks",
                    "recorded_at": now_text,
                    "payload": {"week_end_exclusive": week["week_end_exclusive"]},
                }
            )
            if suffix == "bottleneck" and week[suffix] and week_id == report["weekly"][-1]["week_start"][:10]:
                metric["attention"] = {
                    "level": "medium",
                    "reason": f"Detected {week[suffix]} bottlenecks this week",
                    "change": str(week[suffix]),
                    "action": "Review blocked and idle tasks and assign each an owner and a next action",
                }
            records.append(metric)

    for task in report["overdue"]:
        item = _base("observation", f"overdue:{task['id']}", "task_overdue", f"Overdue · {task['title']}", now_text)
        item.update(
            {
                "recorded_at": now_text,
                "summary": f"Days overdue · {task['overdue_days']}. Next action · {_next_step(task)}",
                "entity_ids": [task["id"], task["goal_id"]],
                "status": task["status"],
                "due_at": task["due_at"],
                "tags": ["overdue"],
                "payload": {"overdue_days": task["overdue_days"], "next_action": _next_step(task)},
                "attention": {
                    "level": "high",
                    "reason": f"Task is {task['overdue_days']} days overdue",
                    "change": f"+{task['overdue_days']} days past due",
                    "action": f"{_next_step(task)}. Then finish the task or choose a new deadline",
                },
            }
        )
        records.append(item)

    for task in report["stuck"]:
        blocked = task["status"] == "blocked"
        item = _base("observation", f"stuck:{task['id']}", "task_stuck", f"Stalled · {task['title']}", now_text)
        reason = "Task explicitly blocked" if blocked else f"Inactive for {task['stale_days']} days"
        item.update(
            {
                "recorded_at": now_text,
                "summary": f"{reason}. Next action · {_next_step(task)}",
                "entity_ids": [task["id"], task["goal_id"]],
                "status": task["status"],
                "tags": ["stuck", "blocked" if blocked else "stale"],
                "payload": {"stale_days": task["stale_days"], "blocked": blocked, "last_activity_at": task["last_activity_at"]},
                "attention": {
                    "level": "high" if blocked else "medium",
                    "reason": reason,
                    "change": f"{task['stale_days']} days without activity",
                    "action": f"{_next_step(task)}. Unblock the task or revise the plan",
                },
            }
        )
        if task["due_at"]:
            item["due_at"] = task["due_at"]
        records.append(item)

    # Each current explicit alert already carries the task deadline. An open task
    # without such an alert still needs a current deadline, even if never moved.
    signalled = {t["id"] for group in ("overdue", "stuck") for t in report[group]}
    for task in store.list("tasks"):
        if task["id"] in signalled or not task["due_at"] or task["status"] not in OPEN_TASK_STATUSES:
            continue
        item = _base("observation", f"deadline:{task['id']}", "task_deadline", task["title"], now_text)
        item.update(recorded_at=now_text, entity_ids=[task["id"], task["goal_id"]],
                    status=task["status"], due_at=task["due_at"])
        records.append(item)

    # A timestamp alone cannot distinguish clearing an alert twice in one second.
    # No titles or task list are copied into the daily metric.
    live = [r for r in records if r["kind"] == "observation" or
            (r["type"] == "weekly_bottleneck" and "attention" in r)]
    keys = sorted(r["external_id"] for r in live)
    snapshot = hashlib.sha256(json.dumps([now_text, keys]).encode()).hexdigest()
    for item in [wip, *live]:
        item.setdefault("payload", {}).update(reminder_set=snapshot, task_event_count=len(events))

    if store.synthetic:
        for record in records:
            record.setdefault("payload", {})["synthetic"] = True
            record.setdefault("tags", []).append("synthetic")
    return records


def validate_record(record: dict[str, Any]) -> None:
    required = {"schema_version", "kind", "source", "external_id", "domain", "type", "title", "occurred_at"}
    missing = required - record.keys()
    if missing:
        raise ValueError(f"Missing record fields {sorted(missing)}")
    if record["schema_version"] != "1.0" or record["source"] != SOURCE or record["domain"] != DOMAIN:
        raise ValueError("Invalid version, source or domain")
    if record["kind"] not in {"document", "event", "entity", "metric", "observation"}:
        raise ValueError("Unknown kind")
    if record["kind"] == "metric":
        if "value" not in record or "unit" not in record:
            raise ValueError("A metric requires value and unit")
        if not isinstance(record["value"], (int, float)) or not math.isfinite(record["value"]):
            raise ValueError("Metric value must be a finite number")
    attention = record.get("attention")
    if attention is not None:
        if attention.get("level") not in {"high", "medium", "low", "none"}:
            raise ValueError("Invalid attention.level")
        if not attention.get("reason") or not attention.get("action"):
            raise ValueError("Attention requires a specific reason and action")


@contextmanager
def atomic_text(path: Path):
    path.parent.mkdir(parents=True, exist_ok=True)
    handle = tempfile.NamedTemporaryFile("w", dir=path.parent, encoding="utf-8", newline="\n", delete=False)
    temporary = Path(handle.name)
    try:
        with handle:
            yield handle
        temporary.replace(path)
    finally:
        temporary.unlink(missing_ok=True)


def write_export(store: GoalsStore, output: str | Path, now: datetime, **options: Any) -> list[dict[str, Any]]:
    check_output(output, store.path if str(store.path) != ":memory:" else None)
    records = build_records(store, now, **options)
    for record in records:
        validate_record(record)
    with atomic_text(Path(output)) as handle:
        for record in records:
            handle.write(json.dumps(record, ensure_ascii=False, sort_keys=True, allow_nan=False) + "\n")
    return records
