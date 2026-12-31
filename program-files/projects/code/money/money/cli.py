from __future__ import annotations

import argparse
import json
import re
import sqlite3
import sys
from datetime import datetime
from pathlib import Path

from .analysis import analyze, transactions_for_report
from .csv_import import import_csv
from .db import connect, ensure_category, get_timezone_name, open_existing
from .export_paths import check_output
from .exporter import export_core
from .util import normalize_text, parse_timezone, to_minor, write_json

DEFAULT_DB = "data/finance.db"


def _json_print(value) -> None:
    print(json.dumps(value, ensure_ascii=False, indent=2, allow_nan=False))


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="finance",
        description="Offline transaction, obligation, recurring payment and subscription tracker",
    )
    subparsers = parser.add_subparsers(dest="command", required=True)

    def add_db(subparser):
        subparser.add_argument("--db", default=DEFAULT_DB, help=f"SQLite database (default {DEFAULT_DB})")

    init = subparsers.add_parser("init", help="Create or update a local database")
    add_db(init)
    init.add_argument("--timezone", default="+01:00", help="UTC offset (+01:00) or IANA time zone name")

    importer = subparsers.add_parser("import", help="Import CSV using a JSON configuration")
    add_db(importer)
    importer.add_argument("--csv", required=True)
    importer.add_argument("--config", required=True)

    analysis = subparsers.add_parser("analyze", help="Analyze transactions")
    add_db(analysis)
    analysis.add_argument("--month", required=True, help="Month in YYYY-MM format")
    analysis.add_argument("--as-of", help="Report date in YYYY-MM-DD format")
    analysis.add_argument("--output", help="Save an additional JSON report")

    export = subparsers.add_parser("export", help="Create exports/core.jsonl")
    add_db(export)
    export.add_argument("--month", help="Month in YYYY-MM format, defaults to the report month")
    export.add_argument("--as-of", help="Report date in YYYY-MM-DD format")
    export.add_argument("--synthetic", action="store_true", help="Mark the dataset as synthetic")
    export.add_argument("--output", default="exports/core.jsonl")

    recurring = subparsers.add_parser("recurring-add", help="Add a mandatory or recurring payment")
    add_db(recurring)
    recurring.add_argument("--name", required=True)
    recurring.add_argument("--match", required=True, help="Text to match against transaction descriptions")
    recurring.add_argument("--amount", required=True, help="Planned amount, greater than zero")
    recurring.add_argument("--due-day", required=True, type=int)
    recurring.add_argument("--kind", required=True, choices=("mandatory", "regular", "subscription"))
    recurring.add_argument("--category", required=True)

    recurring_list = subparsers.add_parser("recurring-list", help="List planned payments")
    add_db(recurring_list)

    category_add = subparsers.add_parser("category-add", help="Add a category")
    add_db(category_add)
    category_add.add_argument("name")

    category_set = subparsers.add_parser("category-set", help="Change a transaction's category")
    add_db(category_set)
    category_set.add_argument("transaction_id", type=int)
    category_set.add_argument("category")

    categories = subparsers.add_parser("categories", help="List categories")
    add_db(categories)

    transactions = subparsers.add_parser("transactions", help="List local transactions")
    add_db(transactions)
    transactions.add_argument("--limit", type=int, default=50)
    return parser


def _dispatch(args) -> dict | list:
    if args.command == "init":
        parse_timezone(args.timezone)
        connection = connect(args.db, args.timezone)
        with connection:
            connection.execute(
                "INSERT INTO meta(key, value) VALUES ('timezone', ?) "
                "ON CONFLICT(key) DO UPDATE SET value = excluded.value",
                (args.timezone,),
            )
        connection.close()
        return {"database": args.db, "status": "ready"}
    if args.command in {"analyze", "export"} and args.output:
        check_output(args.output, args.db)
    readonly = args.command in {"analyze", "export", "transactions", "recurring-list", "categories"}
    connection = open_existing(args.db, readonly=readonly)
    try:
        if args.command in {"analyze", "export"}:
            tz = parse_timezone(get_timezone_name(connection))
            as_of = args.as_of or datetime.now(tz).date().isoformat()
        if args.command == "import":
            return import_csv(connection, args.csv, args.config)
        if args.command == "analyze":
            report = analyze(connection, args.month, as_of)
            if args.output:
                write_json(args.output, report)
            return report
        if args.command == "export":
            demo_path = Path(__file__).resolve().parents[1] / "data" / "demo.db"
            synthetic = args.synthetic or Path(args.db).resolve() == demo_path
            month = as_of[:7] if args.month is None else args.month
            return export_core(connection, args.output, month, as_of, synthetic=synthetic)
        if args.command == "recurring-add":
            expected = to_minor(args.amount)
            if expected <= 0:
                raise ValueError("Recurring payment amount must be positive")
            if not 1 <= args.due_day <= 31:
                raise ValueError("Due day must be between 1 and 31")
            match_text = normalize_text(args.match)
            if not match_text:
                raise ValueError("Match text cannot be empty")
            with connection:
                # Lock before lookup to keep concurrent CLI retries idempotent.
                connection.execute("BEGIN IMMEDIATE")
                category = ensure_category(connection, args.category)
                existing = connection.execute(
                    """SELECT id FROM recurring WHERE active = 1 AND name = ?
                       AND normalized_match = ? AND category = ? AND expected_minor = ?
                       AND due_day = ? AND kind = ? ORDER BY id LIMIT 1""",
                    (args.name.strip(), match_text, category, expected, args.due_day, args.kind),
                ).fetchone()
                if existing:
                    return {"id": existing["id"], "status": "unchanged"}
                cursor = connection.execute(
                    """
                    INSERT INTO recurring(
                        name, match_text, normalized_match, category,
                        expected_minor, due_day, kind
                    ) VALUES (?, ?, ?, ?, ?, ?, ?)
                    """,
                    (args.name.strip(), args.match.strip(), match_text, category, expected, args.due_day, args.kind),
                )
            return {"id": cursor.lastrowid, "status": "added"}
        if args.command == "recurring-list":
            return [dict(row) for row in connection.execute("SELECT * FROM recurring ORDER BY id")]
        if args.command == "category-add":
            with connection:
                name = ensure_category(connection, args.name)
            return {"category": name, "status": "ready"}
        if args.command == "category-set":
            with connection:
                category = ensure_category(connection, args.category)
                cursor = connection.execute(
                    "UPDATE transactions SET category = ? WHERE id = ?",
                    (category, args.transaction_id),
                )
                if cursor.rowcount != 1:
                    raise ValueError(f"Transaction {args.transaction_id} not found")
            return {"transaction_id": args.transaction_id, "category": category}
        if args.command == "categories":
            return [row["name"] for row in connection.execute("SELECT name FROM categories ORDER BY name")]
        if args.command == "transactions":
            if args.limit < 1:
                raise ValueError("limit must be positive")
            rows = transactions_for_report(connection, parse_timezone(get_timezone_name(connection)))
            columns = ("id", "booked_at", "amount_minor", "currency", "description", "category", "fingerprint")
            return [{key: row[key] for key in columns} for row in reversed(rows[-args.limit:])]
        raise ValueError("Unknown command")
    finally:
        connection.close()


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    # The catalog passes a UTC offset as a separate argument. argparse treats
    # a negative offset with a colon as a new option unless attached to its flag.
    tokens = list(sys.argv[1:] if argv is None else argv)
    if tokens[:1] == ["init"] and "--timezone" in tokens:
        i = tokens.index("--timezone")
        if i + 1 < len(tokens) and re.fullmatch(r"-[0-9]{2}:[0-9]{2}", tokens[i + 1]):
            tokens[i:i + 2] = ["--timezone=" + tokens[i + 1]]
    args = parser.parse_args(tokens)
    try:
        result = _dispatch(args)
        _json_print(result)
        return 0
    except (ValueError, OSError, sqlite3.Error) as exc:
        print(f"Error - {exc}", file=sys.stderr)
        return 2
