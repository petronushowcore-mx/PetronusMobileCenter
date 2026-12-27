"""Run python -m learning followed by a command."""

from __future__ import annotations

import argparse
import json
import sqlite3
from pathlib import Path
from typing import Any

from .core import LearningStore, iso, parse_datetime, utc_now, write_jsonl

ROOT = Path(__file__).resolve().parent.parent
DEFAULT_DB = ROOT / "data" / "learning.json"
DEFAULT_EXPORT = ROOT / "exports" / "core.jsonl"


def print_json(value: Any) -> None:
    print(json.dumps(value, ensure_ascii=False, indent=2, sort_keys=True))


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(prog="python -m learning", description="Track learning, practice and skills locally")
    parser.add_argument("--db", type=Path, default=DEFAULT_DB, help="JSON store (default data/learning.json)")
    commands = parser.add_subparsers(dest="command", required=True)

    commands.add_parser("init", help="Create an empty store")

    material = commands.add_parser("add-material", help="Add a course, book or article")
    material.add_argument("--id", required=True)
    material.add_argument("--title", required=True)
    material.add_argument("--type", required=True, choices=["course", "book", "article"])
    material.add_argument("--skills", help="Comma-separated skills")
    material.add_argument("--total-pages", type=int)
    material.add_argument("--url")
    material.add_argument("--at", help="ISO 8601 timestamp with time zone")

    session = commands.add_parser("log-session", help="Log a study session and its duration")
    session.add_argument("--material", required=True)
    session.add_argument("--minutes", required=True, type=int)
    session.add_argument("--pages", type=int, default=0)
    session.add_argument("--notes", default="")
    session.add_argument("--at", required=True, help="ISO 8601 timestamp with time zone")
    session.add_argument("--id", dest="session_id", help="Optional stable session ID")

    task = commands.add_parser("add-task", help="Add a practice task")
    task.add_argument("--id", required=True)
    task.add_argument("--title", required=True)
    task.add_argument("--material", required=True)
    task.add_argument("--skills", help="Comma-separated skills, taken from the material by default")
    task.add_argument("--at", help="ISO 8601 timestamp with time zone")

    complete = commands.add_parser("complete-task", help="Complete a task and record the result")
    complete.add_argument("--task", required=True)
    complete.add_argument("--artifact-id", required=True)
    complete.add_argument("--artifact-title", required=True)
    complete.add_argument("--uri", help="Path or link to the resulting artifact")
    complete.add_argument("--description", default="")
    complete.add_argument("--at", required=True)

    confirm = commands.add_parser("confirm-skill", help="Document evidence of a skill level")
    confirm.add_argument("--skill", required=True)
    confirm.add_argument("--level", required=True, type=int, help="Level from 0 to 5")
    confirm.add_argument("--evidence", required=True, help="Specific evidence")
    confirm.add_argument("--source-id", help="Related task or artifact")
    confirm.add_argument("--at", required=True)

    card = commands.add_parser("add-card", help="Add a spaced repetition card")
    card.add_argument("--id", required=True)
    card.add_argument("--prompt", required=True)
    card.add_argument("--answer", required=True)
    card.add_argument("--skill", required=True)
    card.add_argument("--at", required=True)

    review = commands.add_parser("review-card", help="Review a card and rate the answer from 0 to 5")
    review.add_argument("--card", required=True)
    review.add_argument("--quality", required=True, type=int)
    review.add_argument("--at", required=True)

    apply_command = commands.add_parser("apply-skill", help="Link a skill and artifact to a real project")
    apply_command.add_argument("--skill", required=True)
    apply_command.add_argument("--project", required=True)
    apply_command.add_argument("--artifact", required=True)
    apply_command.add_argument("--note", default="")
    apply_command.add_argument("--at", required=True)
    apply_command.add_argument("--id", dest="application_id")

    status = commands.add_parser("status", help="Show progress and study consistency")
    status.add_argument("--at", required=True)

    commands.add_parser("skills", help="Show skill levels and evidence history")

    cards = commands.add_parser("cards", help="List cards and review dates")
    cards.add_argument("--at", required=True)
    cards.add_argument("--show-answer", action="store_true")

    export = commands.add_parser("export", help="Rebuild exports/core.jsonl")
    export.add_argument("--at", help="ISO 8601 snapshot time, defaults to current UTC")
    export.add_argument("--output", type=Path, default=DEFAULT_EXPORT)
    return parser


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    try:
        store = LearningStore(args.db)
        if args.command == "init":
            store.save()
            result: Any = {"database": str(store.path), "status": "ready"}
        elif args.command == "add-material":
            result = store.add_material(args.id, args.title, args.type, args.skills, args.total_pages, args.url, args.at)
        elif args.command == "log-session":
            result = store.log_session(args.material, args.minutes, args.at, args.pages, args.notes, args.session_id)
        elif args.command == "add-task":
            result = store.add_task(args.id, args.title, args.material, args.skills, args.at)
        elif args.command == "complete-task":
            result = store.complete_task(args.task, args.artifact_id, args.artifact_title, args.at, args.uri, args.description)
        elif args.command == "confirm_skill" or args.command == "confirm-skill":
            result = store.confirm_skill(args.skill, args.level, args.evidence, args.at, args.source_id)
        elif args.command == "add-card":
            result = store.add_card(args.id, args.prompt, args.answer, args.skill, args.at)
        elif args.command == "review-card":
            result = store.review_card(args.card, args.quality, args.at)
        elif args.command == "apply-skill":
            result = store.apply_skill(args.skill, args.project, args.artifact, args.at, args.note, args.application_id)
        elif args.command == "status":
            result = store.summary(args.at)
        elif args.command == "skills":
            result = store.data["skills"]
        elif args.command == "cards":
            cards = []
            now = parse_datetime(args.at)
            for card in store.cards_at(now):
                visible = {key: value for key, value in card.items() if args.show_answer or key != "answer"}
                visible["is_due"] = parse_datetime(card["due_at"]) <= now
                cards.append(visible)
            result = sorted(cards, key=lambda item: parse_datetime(item["due_at"]))
        elif args.command == "export":
            at = args.at or iso(utc_now())
            records = store.export_records(at)
            count = write_jsonl(records, args.output, source=store.path)
            result = {"output": str(args.output), "records": count, "at": at}
        else:
            parser.error("unknown command")
            return 2
    except (ValueError, KeyError, OSError, sqlite3.Error) as exc:
        parser.error(str(exc))
    print_json(result)
    return 0
