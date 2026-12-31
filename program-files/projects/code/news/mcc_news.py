"""Offline mobile entry point for the original news parser, store and reports."""
import argparse
import hashlib
from pathlib import Path
from urllib.parse import urlsplit

from export_core import main as export_main
from news_core import CoreError, Feed, MAX_FEED_BYTES, NewsStore, generate_digest, parse_feed

DB = Path("news_data/news.db")
REPORTS = Path("news_data")


def main():
    parser = argparse.ArgumentParser(description="Import feeds and build a local digest")
    commands = parser.add_subparsers(dest="action", required=True)
    ingest = commands.add_parser("import-feed")
    ingest.add_argument("file", type=Path)
    ingest.add_argument("name")
    ingest.add_argument("url")
    digest = commands.add_parser("digest")
    digest.add_argument("--hours", type=int, required=True)
    commands.add_parser("export")
    args = parser.parse_args()
    if args.action == "export":
        return export_main(["--db", str(DB), "--digest", str(REPORTS / "latest.json"),
                            "--output", "exports/core.jsonl"])
    if args.action == "import-feed":
        url = args.url.strip()
        source = urlsplit(url)
        if source.scheme not in {"https", "http"} or not source.hostname or source.username or source.password:
            parser.error("Enter an HTTP(S) feed URL without credentials")
        name = args.name.strip()
        if not name:
            parser.error("Enter the source name")
        feed = Feed.from_dict({"id": "local-" + hashlib.sha256(url.encode()).hexdigest()[:20],
                               "name": name, "url": url})
        with args.file.open("rb") as handle:
            raw = handle.read(MAX_FEED_BYTES + 1)
        if len(raw) > MAX_FEED_BYTES:
            parser.error("Feed file exceeds 6 MB")
        try:
            articles = parse_feed(raw, feed)
        except (ValueError, KeyError, TypeError, AttributeError, CoreError, SyntaxError) as error:
            parser.error(f"Invalid feed format ({error})")
        if not articles:
            parser.error("No entries with valid titles and links")
        with NewsStore(DB) as store:
            added = store.upsert_many(articles)
        print(f"Read {len(articles)} articles. Added {added}.")
        return 0
    if not 1 <= args.hours <= 744:
        parser.error("The period must be between 1 and 744 hours")
    with NewsStore(DB) as store:
        generate_digest({"feeds": []}, store, REPORTS, hours=args.hours, timezone_name="UTC")
    print((REPORTS / "latest.md").read_text(encoding="utf-8"))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
