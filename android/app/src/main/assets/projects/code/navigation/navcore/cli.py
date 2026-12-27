"""Command line for local analysis and MapPack checks."""

from __future__ import annotations

import argparse
import json
from pathlib import Path

from .analysis import analyze_files
from .core_export import atomic_text_output, write_core_export
from .export_paths import check_output
from .mappack import verify_mappack


def _write_json(document: dict, path: str | Path) -> None:
    with atomic_text_output(path) as handle:
        handle.write(json.dumps(document, ensure_ascii=False, indent=2, sort_keys=True, allow_nan=False) + "\n")


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(prog="python -m navcore", description="Analyze travel history offline")
    subparsers = parser.add_subparsers(dest="command", required=True)
    analyze = subparsers.add_parser("analyze", help="Import CSV or GeoJSON and calculate trip history")
    analyze.add_argument("inputs", nargs="+", help="One or more CSV or GeoJSON files")
    analyze.add_argument("--output", default="out/analysis.json", help="Detailed local JSON report")
    analyze.add_argument("--core-export", help="Path for filtered exports/core.jsonl")
    analyze.add_argument("--limits", action="store_true", help="Compare speed only where maxspeed_kmh is supplied")
    mappack = subparsers.add_parser("verify-mappack", help="Check MapPackV1 structure, file sizes and SHA-256 digests")
    mappack.add_argument("manifest", help="Path to manifest.json")
    mappack.add_argument("--output", help="Optional JSON validation report")
    return parser


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    try:
        if args.command == "verify-mappack":
            report = verify_mappack(args.manifest)
            if args.output:
                base = Path(args.manifest).parent
                parts = []
                for part in report["parts"]:
                    if isinstance(part.get("path"), str) and part["path"].strip():
                        relative = Path(part["path"])
                        if not relative.anchor and ".." not in relative.parts:
                            parts.append(base / relative)
                check_output(args.output, args.manifest, *parts)
                _write_json(report, args.output)
            print(json.dumps(report, ensure_ascii=False, indent=2, sort_keys=True))
            return 0 if report["ok"] else 1
        # Check both destinations before writing either output.
        check_output(args.output, *args.inputs)
        if args.core_export:
            check_output(args.core_export, args.output, *args.inputs)
        report = analyze_files(args.inputs, limits=args.limits)
        _write_json(report, args.output)
        records = write_core_export(report, args.core_export) if args.core_export else []
        print(json.dumps({
            "status": "OK",
            "analysis": str(args.output),
            "core_export": str(args.core_export) if args.core_export else None,
            "trip_count": report["trip_count"],
            "route_count": len(report["routes"]),
            "dynamics_record_count": len(report["dynamics"]),
            "core_record_count": len(records),
            "limits_status": report["limits"]["status"],
        }, ensure_ascii=False, indent=2, sort_keys=True))
        return 0
    except (OSError, ValueError, json.JSONDecodeError) as exc:
        parser.exit(2, f"Error - {exc}\n")
    return 2
