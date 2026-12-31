"""Local workout journal command line."""

import argparse
import json
import sys
from datetime import date, datetime, timedelta
from pathlib import Path

from .columns import UNIT_NAMES
from .export import write_export
from .parser import ParseError, parse_phrase
from .reports import summarize
from .storage import EventStore, StoreError, parse_instant, unknown_offset
from .wellbeing import KINDS, read_csv, summaries

ARCADE_CODES = {
    "push-up": "timed_push_up",
    "squat": "timed_squat",
}


def instant(value: str = None, *, local: bool = True) -> datetime:
    if value is None:
        return datetime.now().astimezone()
    if unknown_offset(value):
        raise StoreError("Unknown input time offset. Enter local time or a confirmed time zone.")
    return parse_instant(value, local=local)


def number(value, digits=3):
    if value is None:
        return "-"
    return f"{value:.{digits}f}".rstrip("0").rstrip(".")


def print_summary(store: EventStore, period: str, anchor: date) -> None:
    result = summarize(store.active_items(), store.state.columns, period, anchor)
    print(f"{period} from {result['start']} to {result['end']} · {result['entries']} entries on {result['days_with_entries']} days")
    for code, column in store.state.columns.items():
        values = result["columns"][code]
        if values["total"] is None:
            continue
        line = f"{column.name}: {number(values['total'], 6 if column.arcade else 3)} {UNIT_NAMES[column.unit]}"
        if column.arcade:
            line += f" · longest attempt {number(values['best'], 6)} s"
        print(line)
    if result["entries"] == 0:
        print("No value")


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(prog="sport", description="Local workout journal for Python 3")
    parser.add_argument("--store", default="var/events.jsonl", help="append-only JSONL path")
    commands = parser.add_subparsers(dest="command", required=True)

    add = commands.add_parser("add", help="log one phrase with one or more exercises")
    add.add_argument("text", help="e.g. 10 burpees and 2 km walking")
    add.add_argument("--at", help="ISO 8601 entry time, local by default")
    add.add_argument("--day", help="explicit journal date in YYYY-MM-DD format")
    add.add_argument("--occurred-at", help="workout time with offset, e.g. 2026-03-29T01:30:00+01:00")

    for period in ("day", "week", "month"):
        summary = commands.add_parser(period, help=f"show {period} totals")
        summary.add_argument("--date", help="date within the period in YYYY-MM-DD format")

    commands.add_parser("columns", help="list standard and timed exercises")
    column = commands.add_parser("column-add", help="add a custom column (up to 20 standard columns)")
    column.add_argument("code")
    column.add_argument("name")
    column.add_argument("unit", choices=("rep", "km", "sec", "min"))
    column.add_argument("--aliases", default="", help="aliases separated by vertical bars")
    column.add_argument("--at")

    remove = commands.add_parser("remove-last", help="remove today's latest active phrase")
    remove.add_argument("--at")
    restore = commands.add_parser("restore-last", help="undo the most recent removal that has not been restored")
    restore.add_argument("--at")
    history = commands.add_parser("history", help="show events without deleting them")
    history.add_argument("--limit", type=int, default=20)

    arcade = commands.add_parser("arcade", help="time one of two exercises")
    arcade_commands = arcade.add_subparsers(dest="arcade_command", required=True)
    for action in ("start", "stop"):
        timer = arcade_commands.add_parser(action)
        timer.add_argument("variant", choices=tuple(ARCADE_CODES))
        timer.add_argument("--at")

    imported = commands.add_parser("import-csv", help="import a local CSV of sleep, activity and wellbeing")
    imported.add_argument("path", help="UTF-8 CSV path")
    imported.add_argument("--at", help="ISO 8601 import time")
    wellbeing = commands.add_parser("wellbeing-summary", help="compare 7-day and 30-day averages with your history")
    wellbeing.add_argument("--date", help="last date of the window in YYYY-MM-DD format, defaults to the latest observation")

    export = commands.add_parser("export", help="create exports/core.jsonl offline")
    export.add_argument("--output", default="exports/core.jsonl")
    return parser


def run(args: argparse.Namespace) -> int:
    store = EventStore(args.store)
    if args.command == "add":
        at = instant(args.at)
        parsed = parse_phrase(args.text, store.state.columns)
        explicit = args.occurred_at is not None
        moment = instant(args.occurred_at, local=False) if explicit else None
        stated_day = at.date() + timedelta(days=parsed.day_offset)
        if args.day is not None:
            day = date.fromisoformat(args.day)
        elif explicit and not parsed.has_day:
            day = moment.date()
        else:
            day = stated_day
        if explicit and parsed.has_day and day != stated_day:
            raise StoreError("Workout date differs from the date in the phrase")
        # A wall clock in the phrase does not establish an offset, even today.
        if not explicit and not parsed.time_text and day == at.date():
            moment = at
        phrase = store.add_phrase(args.text, parsed.items, at.date(), day, moment, at,
                                  local_time=parsed.time_text, explicit_time=explicit)
        print(f"Added phrase {phrase.phrase_id} · {len(phrase.item_ids)} entries on {day}")
        for item_id in phrase.item_ids:
            item = store.state.items[item_id]
            print(f"  {store.state.columns[item.code].name}: {number(item.value)} {UNIT_NAMES[item.unit]}")
    elif args.command in {"day", "week", "month"}:
        anchor = date.fromisoformat(args.date) if args.date else date.today()
        print_summary(store, args.command, anchor)
    elif args.command == "columns":
        ordinary = sum(not column.arcade for column in store.state.columns.values())
        print(f"Standard columns {ordinary}/20 · 2 separate timed exercises")
        for column in store.state.columns.values():
            label = "timed" if column.arcade else "standard"
            print(f"{column.code}\t{column.name}\t{column.unit}\t{label}")
    elif args.command == "column-add":
        aliases = [part.strip() for part in args.aliases.split("|") if part.strip()]
        store.add_column(args.code, args.name, args.unit, aliases, instant(args.at))
        print(f"Added column {args.code}")
    elif args.command == "remove-last":
        event = store.remove_last(instant(args.at))
        if event is None:
            print("No active phrase entered today")
        else:
            print(f"Removed {len(event['payload']['item_ids'])} entries in event {event['event_id']}")
    elif args.command == "restore-last":
        event = store.restore_last(instant(args.at))
        if event is None:
            print("No removal to undo")
        else:
            print(f"Undid removal {event['payload']['removal_event_id']}")
    elif args.command == "history":
        events = store.events[-args.limit:] if args.limit > 0 else store.events
        for event in events:
            payload = event["payload"]
            detail = payload.get("text_raw") or payload.get("phrase_id") or payload.get("code") or ""
            print(f"{event['recorded_at']}\t{event['type']}\t{detail}")
    elif args.command == "arcade":
        code = ARCADE_CODES[args.variant]
        at = instant(args.at)
        if args.arcade_command == "start":
            timer_id = store.start_timer(code, at)
            print(f"Started timer {timer_id} at {at.isoformat()}")
        else:
            phrase = store.stop_timer(code, at)
            item = store.state.items[phrase.item_ids[0]]
            print(f"Saved one attempt lasting {number(item.value, 6)} s")
    elif args.command == "import-csv":
        rows = read_csv(args.path)
        added, skipped = store.add_wellbeing_rows(rows, instant(args.at))
        print(f"Imported {added} · skipped {skipped} duplicates")
    elif args.command == "wellbeing-summary":
        rows = list(store.state.wellbeing_rows.values())
        if not rows:
            print("No observations imported")
            return 0
        anchor = date.fromisoformat(args.date) if args.date else date.fromisoformat(max(row.day for row in rows))
        all_summaries = summaries(rows, anchor)
        for kind, definition in KINDS.items():
            result = all_summaries[kind]
            average_7 = result["average_7d"]
            average_30 = result["average_30d"]
            if average_7["value"] is None and average_30["value"] is None:
                continue
            unit = definition["unit"]
            print(f"{definition['label']} · 7-day average {number(average_7['value'])} {unit} "
                  f"({average_7['days_with_values']} recorded days) · "
                  f"30-day average {number(average_30['value'])} {unit} "
                  f"({average_30['days_with_values']} recorded days)")
            comparison = result["comparison"]
            if comparison["comparison_available"]:
                print(f"  Historical average {number(comparison['baseline']['value'])} {unit} · "
                      f"change {number(comparison['delta'])} {unit} · "
                      f"estimated range {number(comparison['usual_low'])} to {number(comparison['usual_high'])} · "
                      f"significant deviation {'yes' if result['significant'] else 'no'}")
    elif args.command == "export":
        count = write_export(store, args.output)
        print(f"Wrote {count} JSONL records to {Path(args.output)}")
    return 0


def main(argv=None) -> int:
    args = build_parser().parse_args(argv)
    try:
        return run(args)
    except (ParseError, StoreError, ValueError, OSError, OverflowError) as exc:
        print(f"Error - {exc}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
