"""Local command line using only the standard library."""

from __future__ import annotations

import argparse
import json
import sqlite3
import sys
from pathlib import Path
from typing import Any, Sequence

from .analytics import build_report
from .core_export import write_export
from .export_paths import check_output
from .storage import GOAL_STATUSES, TASK_STATUSES, GoalsError, GoalsStore, parse_datetime, utc_now


def _print(value: Any) -> None:
    print(json.dumps(value, ensure_ascii=False, indent=2))


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(prog="python -m goals", description="Goals, projects and personal time")
    parser.add_argument("--db", default="data/goals.db", help="Path to the SQLite database (default data/goals.db)")
    sub = parser.add_subparsers(dest="command", required=True)

    sub.add_parser("init", help="Create or check the database")

    command = sub.add_parser("add-project", help="Add a project")
    command.add_argument("name")
    command.add_argument("--status", default="active", choices=["active", "on_hold", "completed", "archived"])

    command = sub.add_parser("update-project", help="Edit a project")
    command.add_argument("id")
    command.add_argument("--name")
    command.add_argument("--status", choices=["active", "on_hold", "completed", "archived"])

    sub.add_parser("list-projects", help="List projects")

    command = sub.add_parser("add-goal", help="Add a goal")
    command.add_argument("title")
    command.add_argument("--project")
    command.add_argument("--status", default="active", choices=["active", "paused", "achieved", "cancelled"])
    command.add_argument("--target-date")

    command = sub.add_parser("update-goal", help="Edit a goal")
    command.add_argument("id")
    command.add_argument("--title")
    command.add_argument("--status", choices=["active", "paused", "achieved", "cancelled"])
    command.add_argument("--target-date")

    command = sub.add_parser("list-goals", help="List goals")
    command.add_argument("--status", choices=sorted(GOAL_STATUSES))

    command = sub.add_parser("add-task", help="Add a task")
    command.add_argument("title")
    command.add_argument("--goal", required=True)
    command.add_argument("--status", default="todo", choices=["todo", "in_progress", "blocked", "done", "cancelled"])
    command.add_argument("--next-action", default="")
    command.add_argument("--due", help="ISO 8601 deadline with time zone")
    command.add_argument("--planned", type=int, default=0, help="Planned duration in minutes")

    command = sub.add_parser("update-task", help="Edit a task, deadline or next action")
    command.add_argument("id")
    command.add_argument("--title")
    command.add_argument("--status", choices=["todo", "in_progress", "blocked", "done", "cancelled"])
    command.add_argument("--next-action")
    command.add_argument("--due", help="New ISO 8601 deadline with time zone")
    command.add_argument("--clear-due", action="store_true")
    command.add_argument("--planned", type=int)

    command = sub.add_parser("list-tasks", help="List tasks")
    command.add_argument("--status", choices=sorted(TASK_STATUSES))
    command.add_argument("--goal")

    command = sub.add_parser("log-time", help="Log actual time")
    command.add_argument("task_id")
    command.add_argument("minutes", type=int)
    command.add_argument("--at", help="ISO 8601 entry time, defaults to now")
    command.add_argument("--note", default="")

    command = sub.add_parser("import-csv", help="Import events from a local CSV")
    command.add_argument("path")

    command = sub.add_parser("report", help="Report progress, work in progress, deadlines, time and weekly trends")
    command.add_argument("--now", help="ISO 8601 reference time for reproducible results")
    command.add_argument("--stale-days", type=int, default=7)
    command.add_argument("--wip-limit", type=int, default=5)
    command.add_argument("--weeks", type=int, default=4)

    command = sub.add_parser("export", help="Create JSONL for the core data format")
    command.add_argument("--output", default="exports/core.jsonl")
    command.add_argument("--now", help="ISO 8601 reference time for reproducible results")
    command.add_argument("--stale-days", type=int, default=7)
    command.add_argument("--wip-limit", type=int, default=5)
    command.add_argument("--weeks", type=int, default=4)
    return parser


def run(args: argparse.Namespace) -> Any:
    if args.command == "export":
        check_output(args.output, args.db)
    with GoalsStore(args.db) as store:
        if args.command == "init":
            return {"database": str(Path(args.db)), "schema_version": 1, "status": "ready"}
        if args.command == "add-project":
            return store.add_project(args.name, args.status)
        if args.command == "update-project":
            return store.update_project(args.id, name=args.name, status=args.status)
        if args.command == "list-projects":
            return store.list("projects")
        if args.command == "add-goal":
            return store.add_goal(args.title, args.project, args.status, args.target_date)
        if args.command == "update-goal":
            return store.update_goal(args.id, title=args.title, status=args.status, target_date=args.target_date)
        if args.command == "list-goals":
            return store.list("goals", status=args.status)
        if args.command == "add-task":
            return store.add_task(
                args.goal,
                args.title,
                status=args.status,
                next_action=args.next_action,
                due_at=args.due,
                planned_minutes=args.planned,
            )
        if args.command == "update-task":
            if args.clear_due and args.due:
                raise GoalsError("Choose either --due or --clear-due")
            return store.update_task(
                args.id,
                title=args.title,
                status=args.status,
                next_action=args.next_action,
                due_at=args.due,
                clear_due=args.clear_due,
                planned_minutes=args.planned,
            )
        if args.command == "list-tasks":
            return store.list("tasks", status=args.status, goal_id=args.goal)
        if args.command == "log-time":
            return store.log_time(args.task_id, args.minutes, occurred_at=args.at, note=args.note)
        if args.command == "import-csv":
            return store.import_calendar_csv(args.path)
        if args.command == "report":
            now = parse_datetime(args.now) if args.now else utc_now()
            return build_report(store, now, stale_days=args.stale_days, wip_limit=args.wip_limit, weeks=args.weeks)
        if args.command == "export":
            now = parse_datetime(args.now) if args.now else utc_now()
            records = write_export(
                store,
                args.output,
                now,
                stale_days=args.stale_days,
                wip_limit=args.wip_limit,
                weeks=args.weeks,
            )
            return {"output": str(Path(args.output)), "records": len(records)}
        raise GoalsError(f"Unknown command {args.command}")


def main(argv: Sequence[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    try:
        _print(run(args))
        return 0
    except (GoalsError, ValueError, OSError, sqlite3.Error) as exc:
        print(f"Error - {exc}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
