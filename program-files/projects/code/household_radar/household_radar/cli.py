"""Command line for the local household tracker."""

from __future__ import annotations

import argparse
import json
import os
import sqlite3
import sys
from datetime import date
from pathlib import Path
from typing import Any

from .exporter import export_records, write_jsonl
from .service import ASSET_CATEGORIES, DOCUMENT_CATEGORIES, HouseholdRadar
from .storage import Store, check_destination
from .validation import ValidationError, parse_metadata_json


ROOT = Path(__file__).resolve().parent.parent
DEFAULT_DB = Path(
    os.environ.get("HOUSEHOLD_RADAR_DB", str(ROOT / "data" / "radar.db"))
)


def _print(value: Any) -> None:
    print(json.dumps(value, ensure_ascii=False, indent=2, allow_nan=False))


def _metadata(args: argparse.Namespace) -> dict[str, Any]:
    return parse_metadata_json(args.metadata)


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="household-radar",
        description="Metadata for documents, maintenance, repairs and meters.",
    )
    parser.add_argument("--db", type=Path, default=DEFAULT_DB, help="SQLite path")
    commands = parser.add_subparsers(dest="command", required=True)

    commands.add_parser("init", help="create or validate the database schema")

    backup = commands.add_parser("backup", help="make a consistent backup")
    backup.add_argument("--output", type=Path, required=True)

    asset = commands.add_parser("add-asset", help="add property, a vehicle or equipment")
    asset.add_argument("--category", choices=ASSET_CATEGORIES, required=True)
    asset.add_argument("--title", required=True)
    asset.add_argument("--secure-ref")
    asset.add_argument("--purchased-on")
    asset.add_argument("--metadata", default="{}")
    asset.add_argument("--id", dest="record_id")

    link = commands.add_parser("link-deadline", help="link existing records or remove a link")
    link.add_argument("--kind", choices=("document", "maintenance"), required=True)
    link.add_argument("--previous", required=True)
    link.add_argument("--successor", required=True)
    link.add_argument("--undo", action="store_true", help="remove only this link")

    document = commands.add_parser(
        "add-document", help="add metadata for a document or renewal"
    )
    document.add_argument("--category", choices=DOCUMENT_CATEGORIES, required=True)
    document.add_argument("--title", required=True)
    document.add_argument("--secure-ref", required=True)
    document.add_argument("--issued-on")
    document.add_argument("--expires-on")
    document.add_argument("--asset-id")
    document.add_argument("--lead-days", type=int, default=30)
    document.add_argument("--metadata", default="{}")
    document.add_argument("--id", dest="record_id")
    document.add_argument("--replaces", help="ID of the prior record whose deadline was replaced")

    maintenance = commands.add_parser(
        "add-maintenance", help="record maintenance and the next due date"
    )
    maintenance.add_argument("--asset-id", required=True)
    maintenance.add_argument("--title", required=True)
    maintenance.add_argument("--performed-on", required=True)
    maintenance.add_argument("--next-due-on")
    maintenance.add_argument("--cost")
    maintenance.add_argument("--currency", default="PLN")
    maintenance.add_argument("--lead-days", type=int, default=30)
    maintenance.add_argument("--metadata", default="{}")
    maintenance.add_argument("--id", dest="record_id")
    maintenance.add_argument("--replaces", help="ID of the prior record whose deadline was replaced")

    repair = commands.add_parser(
        "add-repair", help="record a repair or replacement"
    )
    repair.add_argument("--asset-id", required=True)
    repair.add_argument("--title", required=True)
    repair.add_argument("--action", choices=("repair", "replacement"), required=True)
    repair.add_argument("--performed-on", required=True)
    repair.add_argument("--cost")
    repair.add_argument("--currency", default="PLN")
    repair.add_argument("--part")
    repair.add_argument("--secure-ref")
    repair.add_argument("--metadata", default="{}")
    repair.add_argument("--id", dest="record_id")

    meter = commands.add_parser("add-meter", help="add a meter")
    meter.add_argument("--asset-id", required=True)
    meter.add_argument("--name", required=True)
    meter.add_argument("--unit", required=True)
    meter.add_argument("--metadata", default="{}")
    meter.add_argument("--id", dest="record_id")

    reading = commands.add_parser(
        "add-reading", help="add a meter reading and service cost"
    )
    reading.add_argument("--meter-id", required=True)
    reading.add_argument("--read-on", required=True)
    reading.add_argument("--value", required=True)
    reading.add_argument("--cost")
    reading.add_argument("--currency", default="PLN")
    reading.add_argument("--metadata", default="{}")
    reading.add_argument("--id", dest="record_id")

    radar = commands.add_parser("radar", help="show upcoming deadlines and alerts")
    radar.add_argument("--as-of", default=date.today().isoformat())
    radar.add_argument(
        "--within-days",
        type=int,
        help="override individual lead_days while always showing overdue items",
    )

    listing = commands.add_parser("list", help="list records by type")
    listing.add_argument(
        "kind",
        choices=("assets", "documents", "maintenance", "repairs", "meters", "readings"),
    )

    status = commands.add_parser("status", help="count records and deadlines")
    status.add_argument("--as-of", default=date.today().isoformat())

    export = commands.add_parser("export", help="create core JSONL")
    export.add_argument(
        "--output", type=Path, default=ROOT / "exports" / "core.jsonl"
    )
    export.add_argument("--as-of", default=date.today().isoformat())
    export.add_argument("--within-days", type=int)
    return parser


def run(args: argparse.Namespace) -> Any:
    command = args.command
    read_only = command in {"export", "backup"}
    if read_only:
        check_destination(args.output, args.db, backup=command == "backup")
    with Store(args.db, read_only=read_only) as store:
        radar = HouseholdRadar(store)
        if command == "init":
            return {"database": str(args.db), "schema_version": 1, "counts": radar.counts()}
        if command == "backup":
            destination = store.backup(args.output)
            return {"backup": str(destination), "database": str(args.db)}
        if command == "add-asset":
            return radar.add_asset(
                category=args.category,
                title=args.title,
                secure_ref=args.secure_ref,
                purchased_on=args.purchased_on,
                metadata=_metadata(args),
                record_id=args.record_id,
            )
        if command == "link-deadline":
            return radar.link_deadline(args.kind, args.previous, args.successor, undo=args.undo)
        if command == "add-document":
            return radar.add_document(
                category=args.category,
                title=args.title,
                secure_ref=args.secure_ref,
                issued_on=args.issued_on,
                expires_on=args.expires_on,
                asset_id=args.asset_id,
                lead_days=args.lead_days,
                metadata=_metadata(args),
                record_id=args.record_id,
                replaces=args.replaces,
            )
        if command == "add-maintenance":
            return radar.add_maintenance(
                asset_id=args.asset_id,
                title=args.title,
                performed_on=args.performed_on,
                next_due_on=args.next_due_on,
                cost=args.cost,
                currency=args.currency,
                lead_days=args.lead_days,
                metadata=_metadata(args),
                record_id=args.record_id,
                replaces=args.replaces,
            )
        if command == "add-repair":
            return radar.add_repair(
                asset_id=args.asset_id,
                title=args.title,
                action=args.action,
                performed_on=args.performed_on,
                cost=args.cost,
                currency=args.currency,
                part=args.part,
                secure_ref=args.secure_ref,
                metadata=_metadata(args),
                record_id=args.record_id,
            )
        if command == "add-meter":
            return radar.add_meter(
                asset_id=args.asset_id,
                name=args.name,
                unit=args.unit,
                metadata=_metadata(args),
                record_id=args.record_id,
            )
        if command == "add-reading":
            return radar.add_reading(
                meter_id=args.meter_id,
                read_on=args.read_on,
                value=args.value,
                cost=args.cost,
                currency=args.currency,
                metadata=_metadata(args),
                record_id=args.record_id,
            )
        if command == "radar":
            deadlines = radar.radar(as_of=args.as_of, within_days=args.within_days)
            return {"as_of": args.as_of, "count": len(deadlines), "deadlines": deadlines}
        if command == "list":
            return radar.list(args.kind)
        if command == "status":
            deadlines = radar.radar(as_of=args.as_of)
            return {
                "as_of": args.as_of,
                "counts": radar.counts(),
                "attention_count": len(deadlines),
            }
        if command == "export":
            records = export_records(
                radar, as_of=args.as_of, within_days=args.within_days
            )
            destination = write_jsonl(records, args.output, database=args.db)
            return {
                "output": str(destination),
                "records": len(records),
                "as_of": args.as_of,
            }
        raise ValidationError(f"unknown command {command}")


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    try:
        result = run(args)
    except (ValidationError, ValueError, sqlite3.Error, OSError, RuntimeError) as exc:
        print(f"Error - {exc}", file=sys.stderr)
        return 2
    _print(result)
    return 0
