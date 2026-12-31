#!/usr/bin/env python3
"""Recreate the offline core export from a synthetic fixture."""

import argparse
from pathlib import Path

from digital_household import export_records, load_state, print_json, write_jsonl

BASE_DIR = Path(__file__).resolve().parent


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--state", default=str(BASE_DIR / "fixtures" / "synthetic_state.json"))
    parser.add_argument("--output", default=str(BASE_DIR / "exports" / "core.jsonl"))
    parser.add_argument("--now", help="Override the ISO 8601 evaluation time")
    args = parser.parse_args()
    try:
        state = load_state(args.state)
        records = export_records(state, args.now)
        if Path(args.state).resolve() == BASE_DIR / "fixtures" / "synthetic_state.json":
            for record in records:
                record["payload"]["synthetic"] = True
                record["tags"].append("synthetic")
        count = write_jsonl(records, args.output, source=args.state)
    except (ValueError, OSError) as exc:
        print_json({"error": str(exc)})
        return 2
    print_json({"output": str(args.output), "records": count})
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
