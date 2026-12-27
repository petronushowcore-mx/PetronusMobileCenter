"""Print a read-only summary of a Keys JSON or CSV export."""
import argparse
import csv
import json
from pathlib import Path


def session_count(path):
    with path.open(encoding="utf-8-sig", newline="") as src:
        if path.suffix.lower() == ".csv":
            rows = csv.reader(src, strict=True)
            header = next(rows, [])
            if header[:3] != ["id", "endedAt", "mode"] or "wpm" not in header:
                raise ValueError("Unrecognized session header")
            count = 0
            for row in rows:
                if len(row) != len(header):
                    raise ValueError("Incomplete session row")
                count += 1
            return count
        doc = json.load(src)
        if not isinstance(doc, dict) or doc.get("schema") != "klavish.export.v1":
            raise ValueError("Unrecognized export format")
        state = doc.get("state")
        if not isinstance(state, dict) or state.get("version") != 1:
            raise ValueError("Unsupported profile version")
        sessions = state.get("sessions")
        if not isinstance(sessions, list) or not all(isinstance(s, dict) for s in sessions):
            raise ValueError("Invalid session list")
        return len(sessions)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("export", type=Path)
    try:
        print("Sessions", session_count(parser.parse_args().export))
    except (OSError, ValueError, csv.Error) as error:
        parser.error(str(error))
