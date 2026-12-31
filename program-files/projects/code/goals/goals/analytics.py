"""Compute progress, overdue work, inactivity, work in progress and weekly trends."""

from __future__ import annotations

import json
from datetime import datetime, timedelta
from typing import Any

from .storage import GoalsStore, OPEN_TASK_STATUSES, isoformat, parse_datetime


def _week_start(value: datetime) -> datetime:
    return (value - timedelta(days=value.weekday())).replace(hour=0, minute=0, second=0, microsecond=0)


def _task_view(task: dict[str, Any], now: datetime, stale_days: int) -> dict[str, Any]:
    view = dict(task)
    view["open"] = task["status"] in OPEN_TASK_STATUSES
    due = parse_datetime(task["due_at"]) if task["due_at"] else None
    activity = parse_datetime(task["last_activity_at"])
    view["overdue"] = bool(view["open"] and due and due < now)
    # Deadlines are instants. Count days using the report calendar.
    view["overdue_days"] = (now.date() - due.astimezone(now.tzinfo).date()).days if view["overdue"] else 0
    view["stale_days"] = max(0, (now - activity).days)
    view["stuck"] = bool(view["open"] and (task["status"] == "blocked" or activity <= now - timedelta(days=stale_days)))
    return view


def progress(store: GoalsStore) -> dict[str, list[dict[str, Any]]]:
    goals: list[dict[str, Any]] = []
    for goal in store.list("goals"):
        tasks = [task for task in store.list("tasks", goal_id=goal["id"]) if task["status"] != "cancelled"]
        done = sum(task["status"] == "done" for task in tasks)
        item = dict(goal)
        item.update(
            {
                "tasks_total": len(tasks),
                "tasks_done": done,
                "progress_percent": round(done * 100 / len(tasks), 1) if tasks else 0.0,
                "planned_minutes": sum(task["planned_minutes"] for task in tasks),
                "actual_minutes": sum(task["actual_minutes"] for task in tasks),
            }
        )
        goals.append(item)
    projects: list[dict[str, Any]] = []
    for project in store.list("projects"):
        related = [goal for goal in goals if goal["project_id"] == project["id"]]
        total = sum(goal["tasks_total"] for goal in related)
        done = sum(goal["tasks_done"] for goal in related)
        item = dict(project)
        item.update(
            {
                "goals_total": len(related),
                "tasks_total": total,
                "tasks_done": done,
                "progress_percent": round(done * 100 / total, 1) if total else 0.0,
                "planned_minutes": sum(goal["planned_minutes"] for goal in related),
                "actual_minutes": sum(goal["actual_minutes"] for goal in related),
            }
        )
        projects.append(item)
    return {"goals": goals, "projects": projects}


def weekly_dynamics(store: GoalsStore, now: datetime, *, weeks: int = 4, stale_days: int = 7) -> list[dict[str, Any]]:
    if weeks < 1:
        raise ValueError("weeks must be positive")
    tasks = [_task_view(task, now, stale_days) for task in store.list("tasks")]
    events = store.task_events()
    current_start = _week_start(now)
    result: list[dict[str, Any]] = []
    for offset in range(weeks - 1, -1, -1):
        start = current_start - timedelta(weeks=offset)
        end = start + timedelta(weeks=1)
        effective_end = min(end, now)
        completed = [event for event in events if event["event_type"] == "completed" and start <= parse_datetime(event["occurred_at"]) < end]
        moved = [event for event in events if event["event_type"] == "due_moved" and start <= parse_datetime(event["occurred_at"]) < end]
        blocked_ids = {
            event["task_id"]
            for event in events
            if event["event_type"] in ("created", "status_changed")
            and start <= parse_datetime(event["occurred_at"]) < end
            and json.loads(event["payload_json"]).get(
                "status" if event["event_type"] == "created" else "to"
            ) == "blocked"
        }
        stale_ids = {
            task["id"]
            for task in tasks
            if task["open"]
            and parse_datetime(task["created_at"]) < end
            and parse_datetime(task["last_activity_at"]) <= effective_end - timedelta(days=stale_days)
        }
        bottleneck_ids = sorted(blocked_ids | stale_ids)
        result.append(
            {
                "week_start": isoformat(start),
                "week_end_exclusive": isoformat(end),
                "completed": len(completed),
                "moved": len(moved),
                "bottleneck": len(bottleneck_ids),
                "bottleneck_task_ids": bottleneck_ids,
            }
        )
    return result


def build_report(store: GoalsStore, now: datetime, *, stale_days: int = 7, wip_limit: int = 5, weeks: int = 4) -> dict[str, Any]:
    if stale_days < 1:
        raise ValueError("stale_days must be positive")
    if wip_limit < 1:
        raise ValueError("wip_limit must be positive")
    tasks = [_task_view(task, now, stale_days) for task in store.list("tasks")]
    open_tasks = [task for task in tasks if task["open"]]
    relevant = [task for task in tasks if task["status"] != "cancelled"]
    # GoalsStore lists deadlines by actual instant, including across UTC offsets.
    overdue = [task for task in tasks if task["overdue"]]
    stuck = sorted((task for task in tasks if task["stuck"]), key=lambda task: parse_datetime(task["last_activity_at"]))
    planned = sum(task["planned_minutes"] for task in relevant)
    actual = sum(task["actual_minutes"] for task in relevant)
    upcoming_end = now + timedelta(days=7)
    upcoming = [
        event
        for event in store.calendar_events()
        if now <= parse_datetime(event["start_at"]) < upcoming_end
    ]
    return {
        "as_of": isoformat(now),
        "parameters": {"stale_days": stale_days, "wip_limit": wip_limit},
        "wip": {
            "open": len(open_tasks),
            "in_progress": sum(task["status"] == "in_progress" for task in open_tasks),
            "blocked": sum(task["status"] == "blocked" for task in open_tasks),
            "limit": wip_limit,
            "over_limit": len(open_tasks) > wip_limit,
        },
        "overdue": overdue,
        "stuck": stuck,
        "plan_vs_actual": {
            "planned_minutes": planned,
            "actual_minutes": actual,
            "variance_minutes": actual - planned,
            "overrun_task_ids": [
                task["id"]
                for task in relevant
                if task["planned_minutes"] > 0 and task["actual_minutes"] > task["planned_minutes"]
            ],
        },
        "progress": progress(store),
        "weekly": weekly_dynamics(store, now, weeks=weeks, stale_days=stale_days),
        "upcoming_calendar_events": upcoming,
    }
