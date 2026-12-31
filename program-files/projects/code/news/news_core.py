#!/usr/bin/env python3
"""Local, dependency-free overnight world-news collector and digest generator."""
from __future__ import annotations

import argparse
import csv
import hashlib
import html
import json
import logging
import os
import re
import tempfile
import io
import sqlite3
import subprocess
import sys
import threading
import time
import unicodedata
import urllib.error
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET
from collections import Counter, defaultdict, deque
from contextlib import closing, contextmanager
from concurrent.futures import FIRST_COMPLETED, ThreadPoolExecutor, wait
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from email.utils import parsedate_to_datetime
from html.parser import HTMLParser
from pathlib import Path
from typing import Any, Callable, Iterable
from zoneinfo import ZoneInfo

VERSION = "1.1.0"
ROOT = Path(__file__).resolve().parent
DEFAULT_SOURCES = ROOT / "sources.json"
DEFAULT_DATA = ROOT / "news_data"
UTC = timezone.utc
LOG = logging.getLogger("news_core")
MAX_FEED_BYTES = 6_000_000
TRACKING_PARAMS = {
    "fbclid", "gclid", "dclid", "mc_cid", "mc_eid", "igshid", "ref",
    "ref_src", "spm", "ved", "yclid", "cmpid", "campaign_id",
}
CATEGORY_LABELS = {
    "world": "World", "politics": "Politics", "business": "Business",
    "technology": "Technology", "science": "Science", "health": "Health",
    "climate": "Climate", "general": "General",
}
STOPWORDS = set("""
a an and are as at be been but by can could did do does for from had has have how in into is it its
may might more most new news not of on or our over say says should than that the their then there these
they this to under up via was were what when where which while who why will with would after against
about amid across breaking latest live update updates world report reports
""".split())
IMPACT_RULES = [
    ("Security and geopolitics", ["war", "missile", "airstrike", "strike", "military", "ceasefire", "nuclear", "weapon", "invasion", "attack", "killed", "hostage", "terror"]),
    ("Politics and governance", ["election", "president", "parliament", "minister", "government", "vote", "sanction", "diplomat", "treaty", "impeach", "law", "court"]),
    ("Economy and markets", ["central bank", "interest rate", "inflation", "gdp", "recession", "market", "stocks", "bond", "currency", "tariff", "trade", "oil", "gas", "default", "bank"]),
    ("Climate and natural disasters", ["earthquake", "flood", "wildfire", "hurricane", "typhoon", "cyclone", "storm", "drought", "volcano", "tsunami", "climate", "heatwave"]),
    ("Society and migration", ["protest", "riot", "strike", "refugee", "migration", "famine", "humanitarian", "death toll"]),
    ("Technology and AI", ["artificial intelligence", " ai ", "cyberattack", "cyber", "semiconductor", "chip", "satellite", "spacecraft", "quantum", "data breach"]),
    ("Cybernetics and agent systems", [
        "cybernetic", "cybernetics", "multi agent", "multiagent", "agent system", "autonomous agent",
        "intelligent agent", "software agent", "agent based", "embodied agent", "cognitive architecture",
        "feedback control", "rational agent", "language agent", " agent",
    ]),
    ("Health", ["virus", "outbreak", "pandemic", "vaccine", "disease", "hospital", "who "]),
]


class CoreError(RuntimeError):
    pass


class _TextParser(HTMLParser):
    def __init__(self) -> None:
        super().__init__(convert_charrefs=True)
        self.parts: list[str] = []
        self.skip = 0

    def handle_starttag(self, tag: str, attrs: list[tuple[str, str | None]]) -> None:
        if tag.lower() in {"script", "style", "noscript"}:
            self.skip += 1
        elif tag.lower() in {"p", "br", "div", "li", "tr"}:
            self.parts.append(" ")

    def handle_endtag(self, tag: str) -> None:
        if tag.lower() in {"script", "style", "noscript"} and self.skip:
            self.skip -= 1
        elif tag.lower() in {"p", "div", "li", "tr"}:
            self.parts.append(" ")

    def handle_data(self, data: str) -> None:
        if not self.skip:
            self.parts.append(data)


def clean_text(value: Any, limit: int = 1200) -> str:
    if value is None:
        return ""
    parser = _TextParser()
    try:
        parser.feed(str(value))
        text = " ".join(parser.parts)
    except Exception:
        text = str(value)
    text = html.unescape(re.sub(r"\s+", " ", text)).strip()
    return truncate(text, limit)


def truncate(text: str, limit: int) -> str:
    text = text.strip()
    if len(text) <= limit:
        return text
    cut = text[: max(1, limit - 1)].rsplit(" ", 1)[0]
    return (cut or text[: limit - 1]) + "…"


def utcnow() -> datetime:
    return datetime.now(UTC)


def iso_z(value: datetime) -> str:
    return value.astimezone(UTC).isoformat(timespec="seconds").replace("+00:00", "Z")


def _publication_time(value: Any) -> tuple[datetime | None, bool]:
    """Return a UTC sorting time and whether its offset had to be assumed."""
    if not value:
        return None, True
    text = str(value).strip()
    try:
        try:
            parsed = parsedate_to_datetime(text)
        except (TypeError, ValueError, OverflowError):
            parsed = datetime.fromisoformat(text.replace("Z", "+00:00"))
        assumed = parsed.tzinfo is None or text.endswith(("-00:00", "-0000"))
        if parsed.tzinfo is None:
            parsed = parsed.replace(tzinfo=UTC)
        return parsed.astimezone(UTC), assumed
    except (ValueError, OverflowError):
        return None, True


def parsed_publication(value: Any) -> datetime | None:
    return _publication_time(value)[0]


def parse_date(value: Any, fallback: datetime | None = None) -> datetime:
    return parsed_publication(value) or fallback or utcnow()


def canonical_url(url: str) -> str:
    if not isinstance(url, str) or not url:
        return ""
    try:
        parts = urllib.parse.urlsplit(url.strip())
        if (parts.scheme not in {"http", "https"} or not parts.hostname
                or parts.username is not None or any(c.isspace() for c in parts.netloc)):
            return ""
        host = (parts.hostname or "").lower()
        port = parts.port
        netloc = f"[{host}]" if ":" in host else host
        if port and not ((parts.scheme == "http" and port == 80) or (parts.scheme == "https" and port == 443)):
            netloc += f":{port}"
        query = []
        for key, value in urllib.parse.parse_qsl(parts.query, keep_blank_values=True):
            low = key.lower()
            if low.startswith("utm_") or low in TRACKING_PARAMS:
                continue
            query.append((key, value))
        path = urllib.parse.quote(re.sub(r"/{2,}", "/", parts.path or "/"), safe="/%:@!$&'*+,;=-._~")
        if path != "/":
            path = path.rstrip("/")
        return urllib.parse.urlunsplit((parts.scheme.lower(), netloc, path, urllib.parse.urlencode(sorted(query)), ""))
    except (ValueError, UnicodeError):
        return ""


def local_name(tag: str) -> str:
    return tag.rsplit("}", 1)[-1].lower()


def child_text(element: ET.Element, names: Iterable[str]) -> str:
    for name in names:
        for child in element:
            if local_name(child.tag) == name.lower():
                value = "".join(child.itertext()).strip()
                if value:
                    return value
    return ""


def atom_link(element: ET.Element) -> str:
    """An enclosure, related resource or feed endpoint is not the article."""
    for child in element:
        if local_name(child.tag) != "link" or child.get("rel", "alternate").strip() != "alternate":
            continue
        href = (child.get("href") or child.text or "").strip()
        if href:
            return href
    return ""


def rss_guid(element: ET.Element) -> tuple[str, str]:
    for child in element:
        if local_name(child.tag) != "guid":
            continue
        value = "".join(child.itertext()).strip()
        if value:
            permalink = child.get("isPermaLink", "true").strip().lower() == "true"
            url = value if permalink and value.lower().startswith(("http://", "https://")) else ""
            return value, url
    return child_text(element, ["id"]), ""


@dataclass(frozen=True)
class Feed:
    id: str
    name: str
    url: str
    category: str = "world"
    language: str = "en"
    weight: float = 1.0
    enabled: bool = True

    @classmethod
    def from_dict(cls, raw: dict[str, Any]) -> "Feed":
        feed_id = str(raw.get("id", "")).strip()
        name = str(raw.get("name", "")).strip()
        url = str(raw.get("url", "")).strip()
        if not re.fullmatch(r"[a-z0-9_-]+", feed_id):
            raise CoreError(f"Invalid feed ID {feed_id!r}")
        if not name or urllib.parse.urlsplit(url).scheme not in {"http", "https"}:
            raise CoreError(f"Invalid feed {feed_id or name or url}")
        weight = float(raw.get("weight", 1.0))
        if not 0.1 <= weight <= 3.0:
            raise CoreError(f"Weight for feed {feed_id} must be between 0.1 and 3.0")
        return cls(feed_id, name, url, str(raw.get("category", "world")),
                   str(raw.get("language", "en")), weight, bool(raw.get("enabled", True)))


@dataclass
class Article:
    id: str
    source_id: str
    source_name: str
    title: str
    url: str
    summary: str
    published_at: str
    fetched_at: str
    category: str
    language: str
    published_estimated: bool = False
    entry_key: str = ""
    external_url: str = ""
    publication_basis: str = ""

    @property
    def reference_url(self) -> str:
        return self.url or self.external_url

    @classmethod
    def make(cls, feed: Feed, title: Any, url: str, summary: Any,
             published: Any, fetched_at: datetime, guid: str = "",
             external_url: str = "", *, updated: Any = None) -> "Article | None":
        clean_title = clean_text(title, 500)
        if not clean_title:
            return None
        clean_url = canonical_url(url)
        timestamp, assumed = _publication_time(published)
        basis = "unverified_zone" if assumed else "published"
        # Preserve the old fallback key for entries lacking both a URL and an ID.
        identity_time = timestamp if published else parsed_publication(updated)
        if timestamp is None:
            timestamp = parsed_publication(updated)
            basis = "updated" if timestamp else "fetched"
        published_dt = timestamp or fetched_at
        # Keep the existing URL and GUID hashes, including keys made by older releases.
        def key(value: str) -> str:
            return hashlib.sha256(f"{feed.id}|{value}".encode("utf-8")).hexdigest()[:32]

        entry_key = key("guid|" + guid) if guid else ""
        article_id = key(clean_url) if clean_url else entry_key or key(
            f"{clean_title}|{iso_z(identity_time) if identity_time else ''}")
        return cls(article_id, feed.id, feed.name, clean_title, clean_url,
                   clean_text(summary), iso_z(published_dt), iso_z(fetched_at),
                   feed.category, feed.language, basis != "published", entry_key, canonical_url(external_url), basis)

    @classmethod
    def from_row(cls, row: sqlite3.Row) -> "Article":
        return cls(**{key: row[key] for key in cls.__dataclass_fields__})


class NewsStore:
    def __init__(self, path: Path):
        path.parent.mkdir(parents=True, exist_ok=True)
        self.path = path
        self.db = sqlite3.connect(path)
        self.db.row_factory = sqlite3.Row
        self.db.execute("PRAGMA journal_mode=WAL")
        self.db.execute("PRAGMA busy_timeout=5000")
        self.db.executescript("""
            CREATE TABLE IF NOT EXISTS articles (
                id TEXT PRIMARY KEY, source_id TEXT NOT NULL, source_name TEXT NOT NULL,
                title TEXT NOT NULL, url TEXT NOT NULL, summary TEXT NOT NULL,
                published_at TEXT NOT NULL, fetched_at TEXT NOT NULL,
                category TEXT NOT NULL, language TEXT NOT NULL
            );
            CREATE INDEX IF NOT EXISTS idx_articles_published ON articles(published_at DESC);
            CREATE INDEX IF NOT EXISTS idx_articles_source ON articles(source_id);
            CREATE TABLE IF NOT EXISTS feed_state (
                source_id TEXT PRIMARY KEY, etag TEXT NOT NULL DEFAULT '',
                last_modified TEXT NOT NULL DEFAULT '', last_status TEXT NOT NULL DEFAULT '',
                last_error TEXT NOT NULL DEFAULT '', last_attempt_at TEXT NOT NULL DEFAULT '',
                last_success_at TEXT NOT NULL DEFAULT '', item_count INTEGER NOT NULL DEFAULT 0
            );
            CREATE TABLE IF NOT EXISTS meta (key TEXT PRIMARY KEY, value TEXT NOT NULL);
        """)
        columns = {row[1] for row in self.db.execute("PRAGMA table_info(articles)")}
        if "published_estimated" not in columns:
            self.db.execute("ALTER TABLE articles ADD COLUMN published_estimated INTEGER NOT NULL DEFAULT 0")
        if "publication_basis" not in columns:
            self.db.execute("ALTER TABLE articles ADD COLUMN publication_basis TEXT NOT NULL DEFAULT ''")
        if "entry_key" not in columns:
            self.db.execute("ALTER TABLE articles ADD COLUMN entry_key TEXT NOT NULL DEFAULT ''")
        if "external_url" not in columns:
            self.db.execute("ALTER TABLE articles ADD COLUMN external_url TEXT NOT NULL DEFAULT ''")
        self.db.execute("CREATE INDEX IF NOT EXISTS idx_articles_entry ON articles(source_id,entry_key)")
        self.db.execute("CREATE INDEX IF NOT EXISTS idx_articles_url ON articles(source_id,url)")
        self.db.commit()

    def close(self) -> None:
        self.db.close()

    def __enter__(self) -> "NewsStore":
        return self

    def __exit__(self, *_: Any) -> None:
        self.close()

    def _stored_id(self, article: Article) -> str:
        # A feed may add or omit a link on the next fetch. Keep the first stored
        # key because the daily digest refers to it. Never match by external_url.
        if article.entry_key:
            match = self.db.execute("""
                SELECT id FROM articles WHERE source_id=? AND (entry_key=? OR id=?)
                ORDER BY (entry_key=?) DESC, id LIMIT 1
            """, (article.source_id, article.entry_key, article.entry_key, article.entry_key)).fetchone()
            if match:
                return match["id"]
        if article.url:
            matches = self.db.execute("""
                SELECT id,entry_key FROM articles WHERE source_id=? AND url=? LIMIT 2
            """, (article.source_id, article.url)).fetchall()
            if len(matches) == 1 and (not matches[0]["entry_key"] or not article.entry_key):
                return matches[0]["id"]
            # A URL-derived primary key can outlive the original URL.
            # Do not let a new article take over the row of its former owner.
            occupied = self.db.execute("SELECT 1 FROM articles WHERE id=?", (article.id,)).fetchone()
            if matches or occupied:
                if article.entry_key:
                    return article.entry_key
                raise CoreError("This URL has multiple versions. Specify an article ID.")
        return article.id

    def upsert_many(self, articles: list[Article]) -> int:
        new_count = 0
        with self.db:
            if articles and not self.db.in_transaction:
                self.db.execute("BEGIN IMMEDIATE")
            for article in articles:
                article_id = self._stored_id(article)
                previous = self.db.execute(
                    "SELECT published_at,published_estimated,publication_basis FROM articles WHERE id=?",
                    (article_id,)).fetchone()
                new_count += int(previous is None)
                values = {**article.__dict__, "id": article_id}
                if previous is not None and article.published_estimated:
                    # A later fetch must not move a story forward. An update time can
                    # improve a fetch fallback, but never replace a publication time.
                    rank = {"fetched": 0, "updated": 1, "unverified_zone": 2}
                    if (not previous["published_estimated"] or
                            rank.get(previous["publication_basis"], 0) >= rank.get(article.publication_basis, 0)):
                        values.update(dict(previous))
                self.db.execute("""
                    INSERT INTO articles (id,source_id,source_name,title,url,summary,published_at,
                        fetched_at,category,language,published_estimated,entry_key,external_url,publication_basis)
                    VALUES (:id,:source_id,:source_name,:title,:url,:summary,
                        :published_at,:fetched_at,:category,:language,:published_estimated,:entry_key,:external_url,:publication_basis)
                    ON CONFLICT(id) DO UPDATE SET title=excluded.title, summary=excluded.summary,
                        entry_key=COALESCE(NULLIF(excluded.entry_key,''),articles.entry_key),
                        url=COALESCE(NULLIF(excluded.url,''),articles.url),
                        external_url=excluded.external_url,
                        fetched_at=excluded.fetched_at, category=excluded.category,
                        published_at=excluded.published_at, published_estimated=excluded.published_estimated,
                        publication_basis=excluded.publication_basis
                """, values)
        return new_count

    def load_articles(self, since: datetime, until: datetime | None = None) -> list[Article]:
        rows = self.db.execute("SELECT * FROM articles WHERE published_at BETWEEN ? AND ? "
                               "ORDER BY published_at DESC, id",
                               (iso_z(since), iso_z(until) if until else "9999-12-31T23:59:59Z")).fetchall()
        return [Article.from_row(row) for row in rows]

    def feed_state(self, source_id: str) -> sqlite3.Row:
        row = self.db.execute("SELECT * FROM feed_state WHERE source_id=?", (source_id,)).fetchone()
        return row or {"etag": "", "last_modified": ""}

    def record_feed(self, source_id: str, status: str, attempted_at: datetime,
                    count: int | None = None, error: str = "", etag: str | None = None,
                    last_modified: str | None = None, success: bool = False) -> None:
        old = self.feed_state(source_id)
        if count is None or status == "not_modified":
            count = old["item_count"] if "item_count" in old.keys() else 0
        old_success = old["last_success_at"] if "last_success_at" in old.keys() else ""
        with self.db:
            self.db.execute("""
                INSERT INTO feed_state(source_id,etag,last_modified,last_status,last_error,
                    last_attempt_at,last_success_at,item_count) VALUES(?,?,?,?,?,?,?,?)
                ON CONFLICT(source_id) DO UPDATE SET etag=excluded.etag,
                    last_modified=excluded.last_modified,last_status=excluded.last_status,
                    last_error=excluded.last_error,last_attempt_at=excluded.last_attempt_at,
                    last_success_at=excluded.last_success_at,item_count=excluded.item_count
            """, (source_id, etag if etag is not None else old["etag"],
                  last_modified if last_modified is not None else old["last_modified"], status,
                  error[:1500], iso_z(attempted_at), iso_z(attempted_at) if success else old_success, count))

    def set_meta(self, key: str, value: str) -> None:
        with self.db:
            self.db.execute("INSERT INTO meta(key,value) VALUES(?,?) ON CONFLICT(key) DO UPDATE SET value=excluded.value",
                            (key, value))

    def get_meta(self, key: str, default: str = "") -> str:
        row = self.db.execute("SELECT value FROM meta WHERE key=?", (key,)).fetchone()
        return row[0] if row else default

    def stats(self) -> dict[str, Any]:
        total = self.db.execute("SELECT COUNT(*) FROM articles").fetchone()[0]
        latest = self.db.execute("SELECT MAX(published_at) FROM articles").fetchone()[0]
        feeds = [dict(row) for row in self.db.execute("SELECT * FROM feed_state ORDER BY source_id")]
        return {"articles": total, "latest_published_at": latest or "", "feeds": feeds,
                "last_digest_at": self.get_meta("last_digest_at"),
                "last_digest_file": self.get_meta("last_digest_file"),
                "last_digest_slot": self.get_meta("last_digest_slot")}


def load_sources(path: Path) -> dict[str, Any]:
    if not path.exists():
        raise CoreError(f"Sources file missing at {path}")
    try:
        raw = json.loads(path.read_text(encoding="utf-8"))
        feeds = [Feed.from_dict(item) for item in raw["feeds"]]
    except (json.JSONDecodeError, KeyError, TypeError, ValueError) as exc:
        raise CoreError(f"Failed to read {path} ({exc})") from exc
    ids = [feed.id for feed in feeds]
    if len(ids) != len(set(ids)):
        raise CoreError("Duplicate feed IDs in sources.json")
    if not any(feed.enabled for feed in feeds):
        raise CoreError("No enabled feeds in sources.json")
    settings = raw.get("settings", {})
    return {"feeds": feeds, "settings": {
        "timeout": max(3, min(120, int(settings.get("request_timeout_seconds", 20)))),
        "max_items": max(5, min(300, int(settings.get("max_items_per_feed", 60)))),
        "user_agent": str(settings.get("user_agent", f"WorldNewsCore/{VERSION}")),
    }}


class FeedTree(ET.TreeBuilder):
    def doctype(self, name, pubid, system):
        raise CoreError("Feeds cannot contain a DTD")


def parse_feed(data: bytes, feed: Feed, fetched_at: datetime | None = None,
               max_items: int = 60) -> list[Article]:
    fetched_at = fetched_at or utcnow()
    stripped = data.removeprefix(b"\xef\xbb\xbf").lstrip()
    raw_items: list[dict[str, Any]] = []
    if stripped.startswith(b"{"):
        payload = json.loads(stripped.decode("utf-8"))
        for item in payload.get("items", [])[:max_items]:
            raw_items.append({
                "guid": str(item.get("id") or "").strip(), "title": item.get("title"),
                "url": item.get("url") or "", "external_url": item.get("external_url") or "",
                "summary": item.get("summary") or item.get("content_text") or item.get("content_html"),
                "published": item.get("date_published"), "updated": item.get("date_modified"),
            })
    else:
        root = ET.fromstring(data, parser=ET.XMLParser(target=FeedTree()))
        elements = [el for el in root.iter() if local_name(el.tag) in {"item", "entry"}]
        for element in elements[:max_items]:
            is_atom = local_name(element.tag) == "entry"
            if is_atom:
                guid = child_text(element, ["id", "guid"])
                url = atom_link(element)
            else:
                guid, permalink = rss_guid(element)
                url = child_text(element, ["link"]) or permalink
            raw_items.append({
                "title": child_text(element, ["title"]),
                "url": urllib.parse.urljoin(feed.url, url) if url else "",
                "guid": guid,
                "summary": child_text(element, ["description", "summary", "encoded", "content"]),
                "published": child_text(element, ["pubdate", "published"]),
                "updated": child_text(element, ["updated", "date"]),
            })
    articles = [Article.make(feed, item["title"], item["url"], item["summary"],
                             item["published"], fetched_at, item["guid"], item.get("external_url", ""),
                             updated=item.get("updated"))
                for item in raw_items]
    return [article for article in articles if article]


def _receive_feed(feed: Feed, settings: dict[str, Any], state: sqlite3.Row | dict[str, Any]) -> tuple[list[Article], str, str, bool]:
    headers = {
        "User-Agent": settings["user_agent"],
        "Accept": "application/rss+xml, application/atom+xml, application/feed+json, application/json, application/xml, text/xml;q=0.9, */*;q=0.5",
        "Accept-Encoding": "identity",
    }
    if state["etag"]:
        headers["If-None-Match"] = state["etag"]
    if state["last_modified"]:
        headers["If-Modified-Since"] = state["last_modified"]
    request = urllib.request.Request(feed.url, headers=headers)
    try:
        with urllib.request.urlopen(request, timeout=settings["timeout"]) as response:
            body = response.read(MAX_FEED_BYTES + 1)
            if len(body) > MAX_FEED_BYTES:
                raise CoreError(f"Feed {feed.id} exceeds {MAX_FEED_BYTES} bytes")
            articles = parse_feed(body, feed, max_items=settings["max_items"])
            return articles, response.headers.get("ETag", ""), response.headers.get("Last-Modified", ""), False
    except urllib.error.HTTPError as exc:
        if exc.code == 304:
            return [], state["etag"], state["last_modified"], True
        raise


def _feed_reader() -> int:
    """Receive one request over stdin. The child never opens the news database."""
    data = json.loads(sys.stdin.buffer.read())
    try:
        items, etag, modified, unchanged = _receive_feed(
            Feed.from_dict(data["feed"]), data["settings"], data["state"])
        result = {"articles": [a.__dict__ for a in items], "etag": etag,
                  "modified": modified, "unchanged": unchanged}
    except Exception as exc:
        result = {"error": str(exc)[:1500]}
    sys.stdout.buffer.write(json.dumps(result, ensure_ascii=False).encode("utf-8"))
    return 0


def fetch_feed(feed: Feed, settings: dict[str, Any], state: sqlite3.Row | dict[str, Any]) -> tuple[list[Article], str, str, bool]:
    # A socket timeout alone is reset by each successful read. A separate
    # process bounds DNS, headers, body and parsing together, even on Windows.
    timeout = settings["timeout"]
    request = {"feed": feed.__dict__, "settings": settings,
               "state": {key: state[key] for key in ("etag", "last_modified")}}
    try:
        completed = subprocess.run(
            [sys.executable, "-B", "-X", "utf8", str(Path(__file__).resolve()), "--read-one-feed"],
            input=json.dumps(request).encode("utf-8"), capture_output=True, timeout=timeout,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
    except subprocess.TimeoutExpired as exc:
        raise TimeoutError(f"Feed {feed.id} timed out after {timeout} seconds") from exc
    if completed.returncode:
        raise CoreError(f"Feed retrieval for {feed.id} stopped with code {completed.returncode}")
    result = json.loads(completed.stdout)
    if "error" in result:
        raise CoreError(result["error"])
    return ([Article(**a) for a in result["articles"]], result["etag"],
            result["modified"], result["unchanged"])


def _completed_feeds(futures, tick):
    """Run the schedule on the caller's thread, including intervals without replies."""
    pending = set(futures)
    next_tick = time.monotonic() + 1
    while pending:
        timeout = None if tick is None else max(0.0, next_tick - time.monotonic())
        done, pending = wait(pending, timeout=timeout, return_when=FIRST_COMPLETED)
        yield from done
        if pending and tick is not None and time.monotonic() >= next_tick:
            tick()
            next_tick = time.monotonic() + 1


def collect_news(config: dict[str, Any], store: NewsStore, workers: int = 4,
                 retries: int = 2, *, tick: Callable[[], None] | None = None) -> dict[str, Any]:
    started = utcnow()
    feeds = [feed for feed in config["feeds"] if feed.enabled]
    states = {feed.id: dict(store.feed_state(feed.id)) for feed in feeds}
    results: list[dict[str, Any]] = []

    def work(feed: Feed) -> dict[str, Any]:
        state = states[feed.id]
        last_error = ""
        for attempt in range(max(1, retries + 1)):
            try:
                articles, etag, modified, unchanged = fetch_feed(feed, config["settings"], state)
                return {"source": feed.id, "status": "not_modified" if unchanged else "ok",
                        "received": len(articles), "new": 0, "error": "",
                        "articles": articles, "etag": etag, "modified": modified,
                        "unchanged": unchanged}
            except (urllib.error.URLError, urllib.error.HTTPError, TimeoutError,
                    ET.ParseError, json.JSONDecodeError, UnicodeError, CoreError, OSError) as exc:
                last_error = str(exc)
                if attempt + 1 < retries + 1:
                    time.sleep(min(4.0, 0.6 * (2 ** attempt)))
        return {"source": feed.id, "status": "error", "received": 0,
                "new": 0, "error": last_error}

    with ThreadPoolExecutor(max_workers=max(1, min(12, workers))) as pool:
        futures = {pool.submit(work, feed): feed for feed in feeds}
        for future in _completed_feeds(futures, tick):
            feed = futures[future]
            try:
                result = future.result()
            except Exception as exc:  # Defensive: one feed must not stop the run.
                result = {"source": feed.id, "status": "error", "received": 0,
                          "new": 0, "error": str(exc)}
            # SQLite writes stay on the caller thread; worker threads only perform HTTP/parsing.
            if result["status"] == "error":
                store.record_feed(feed.id, "error", utcnow(), error=result["error"])
            else:
                articles = result.pop("articles")
                unchanged = result.pop("unchanged")
                etag, modified = result.pop("etag"), result.pop("modified")
                try:
                    result["new"] = 0 if unchanged else store.upsert_many(articles)
                except CoreError as exc:
                    result.update(status="error", error=str(exc))
                    store.record_feed(feed.id, "error", utcnow(), error=str(exc))
                else:
                    store.record_feed(feed.id, result["status"], utcnow(), len(articles),
                                      etag=etag, last_modified=modified, success=True)
            result.pop("articles", None)
            result.pop("etag", None)
            result.pop("modified", None)
            result.pop("unchanged", None)
            results.append(result)
            LOG.info("%-24s %-12s %s", result["source"], result["status"], result["error"] or f"+{result['new']}")
    results.sort(key=lambda item: item["source"])
    return {"started_at": iso_z(started), "finished_at": iso_z(utcnow()),
            "feeds_total": len(feeds), "feeds_ok": sum(r["status"] != "error" for r in results),
            "feeds_failed": sum(r["status"] == "error" for r in results),
            "articles_received": sum(r["received"] for r in results),
            "articles_new": sum(r["new"] for r in results), "results": results}


def normalized_title(title: str) -> str:
    text = unicodedata.normalize("NFKC", title).lower()
    return re.sub(r"\s+", " ", re.sub(r"[^\w\s]", " ", text, flags=re.UNICODE)).strip()


def title_tokens(title: str) -> set[str]:
    return {token for token in normalized_title(title).split()
            if len(token) > 2 and token not in STOPWORDS and not token.isdigit()}


def titles_match(first: str, second: str) -> bool:
    a, b = normalized_title(first), normalized_title(second)
    if a == b:
        return True
    ta, tb = title_tokens(first), title_tokens(second)
    if len(ta) < 4 or len(tb) < 4:
        return False
    common = ta & tb
    if len(common) < 4:
        return False
    jaccard = len(common) / len(ta | tb)
    containment = len(common) / min(len(ta), len(tb))
    return jaccard >= 0.60 or (containment >= 0.78 and jaccard >= 0.44)


def cluster_articles(articles: list[Article]) -> list[list[Article]]:
    parent = list(range(len(articles)))

    def root(index: int) -> int:
        while parent[index] != index:
            parent[index] = parent[parent[index]]
            index = parent[index]
        return index

    def union(a: int, b: int) -> None:
        ra, rb = root(a), root(b)
        if ra != rb:
            parent[rb] = ra

    exact_urls: dict[str, int] = {}
    postings: dict[str, list[int]] = defaultdict(list)
    tokens = [title_tokens(article.title) for article in articles]
    for index, article in enumerate(articles):
        if article.url:
            if article.url in exact_urls:
                union(index, exact_urls[article.url])
            else:
                exact_urls[article.url] = index
        candidates: set[int] = set()
        for token in tokens[index]:
            if len(token) >= 4:
                candidates.update(postings[token])
        for other in candidates:
            if titles_match(article.title, articles[other].title):
                union(index, other)
        for token in tokens[index]:
            if len(token) >= 4:
                postings[token].append(index)
    groups: dict[int, list[Article]] = defaultdict(list)
    for index, article in enumerate(articles):
        groups[root(index)].append(article)
    return list(groups.values())


def matches_term(text: str, keyword: str) -> bool:
    term = keyword.strip()
    stems = {"cyber",
             "admissib", "authori", "accountab", "impeach", "diplomat", "terror", "steer"}
    suffix = r"\w*" if term in stems else r"(?:s|es)?"
    return bool(re.search(r"(?<!\w)" + re.escape(term) + suffix + r"(?!\w)", text))


def impact_topics(text: str) -> list[str]:
    haystack = f" {normalized_title(text)} "
    found = []
    for topic, keywords in IMPACT_RULES:
        if any(matches_term(haystack, keyword) for keyword in keywords):
            found.append(topic)
    return found


def build_events(articles: list[Article], weights: dict[str, float],
                 now: datetime | None = None) -> list[dict[str, Any]]:
    now = now or utcnow()
    events = []
    for group in cluster_articles(articles):
        # Use the same article for the timestamp, its quality flag and recency.
        group.sort(key=lambda a: (not a.published_estimated, a.published_at), reverse=True)
        representative = max(group, key=lambda a: (weights.get(a.source_id, 1.0), len(a.summary), a.published_at))
        source_ids = sorted({a.source_id for a in group})
        topics = impact_topics(" ".join(f"{a.title} {a.summary}" for a in group))
        latest = parse_date(group[0].published_at)
        age_hours = max(0.0, (now - latest).total_seconds() / 3600)
        recency = max(0.0, 2.2 * (1.0 - age_hours / 36.0))
        corroboration = min(3, len(source_ids) - 1) * 1.35
        source_quality = max(weights.get(a.source_id, 1.0) for a in group)
        topic_signal = min(2.0, len(topics) * 0.45)
        score = round(recency + corroboration + source_quality + topic_signal, 2)
        category = Counter(a.category for a in group).most_common(1)[0][0]
        best_summary_article = max(group, key=lambda a: (len(a.summary), weights.get(a.source_id, 1.0)))
        summary = truncate(best_summary_article.summary, 700) if best_summary_article.summary else "The feed has no description."
        links = []
        seen_sources = set()
        for article in group:
            if article.source_id not in seen_sources:
                links.append({"source": article.source_name, "source_id": article.source_id,
                              "url": canonical_url(article.reference_url), "published_at": article.published_at,
                              "published_estimated": bool(article.published_estimated)})
                seen_sources.add(article.source_id)
        anchor = min(group, key=lambda a: (a.published_at, a.id))
        event_id = hashlib.sha256((anchor.id + "|" + anchor.published_at).encode()).hexdigest()[:12]
        events.append({
            "id": event_id, "published_estimated": bool(group[0].published_estimated),
            "title": representative.title, "summary": summary,
            "why_it_matters": " · ".join(topics) if topics else "Check the sources to assess significance",
            "category": category, "category_label": CATEGORY_LABELS.get(category, category),
            "region": "Unknown", "topics": topics, "score": score,
            "priority": "high" if score >= 6 else "medium" if score >= 3.8 else "background",
            "published_at": group[0].published_at, "sources": [a.source_name for a in group if a.source_id in source_ids],
            "source_count": len(source_ids), "links": links, "analysis": "extractive",
            "_article_ids": [a.id for a in group],
            "_evidence": [{"title": a.title, "summary": a.summary[:1000], "source": a.source_name,
                           "published_at": a.published_at, "published_estimated": a.published_estimated,
                           "url": a.reference_url} for a in group[:4]],
        })
        events[-1]["sources"] = sorted({a.source_name for a in group})
    events.sort(key=lambda event: (event["score"], event["published_at"]), reverse=True)
    return events


def extract_json_array(text: str) -> list[dict[str, Any]]:
    cleaned = re.sub(r"^```(?:json)?\s*|\s*```$", "", text.strip(), flags=re.IGNORECASE)
    try:
        value = json.loads(cleaned)
        if isinstance(value, dict):
            value = value.get("events", [])
        if isinstance(value, list):
            return [item for item in value if isinstance(item, dict)]
    except json.JSONDecodeError:
        pass
    decoder = json.JSONDecoder()
    for match in re.finditer(r"[\[{]", cleaned):
        try:
            value, _ = decoder.raw_decode(cleaned[match.start():])
            if isinstance(value, dict):
                value = value.get("events", [])
            if isinstance(value, list):
                return [item for item in value if isinstance(item, dict)]
        except json.JSONDecodeError:
            continue
    raise CoreError("Local model returned invalid JSON")


class OllamaAnalyzer:
    def __init__(self, model: str, host: str = "http://127.0.0.1:11434", timeout: int = 240):
        hostname = urllib.parse.urlsplit(host).hostname
        if hostname not in {"127.0.0.1", "localhost", "::1"}:
            raise CoreError("For privacy, Ollama must run locally on 127.0.0.1 or localhost")
        self.model = model
        self.host = host.rstrip("/")
        self.timeout = timeout

    def chat(self, events: list[dict[str, Any]]) -> list[dict[str, Any]]:
        evidence = [{"id": event["id"], "published_at": event["published_at"],
                     "published_estimated": event.get("published_estimated", True),
                     "items": event["_evidence"]} for event in events]
        prompt = """Edit a nightly world news digest in English using only the supplied RSS material.
For each event, preserve the id and return a concise title of up to 140 characters,
a summary of two or three sentences covering confirmed facts and relevant context,
one sentence for why_it_matters, and a country, region or "Global" for region.
Separate facts from claims and explain any lack of evidence. Never invent facts, numbers, causes, predictions or links.
When published_estimated=true, the exact publication time is unknown.
Return only a JSON array with the fields id,title,summary,why_it_matters,region.
Input events
""" + json.dumps(evidence, ensure_ascii=False)
        payload = {"model": self.model, "stream": False, "format": "json",
                   "messages": [{"role": "user", "content": prompt}],
                   "options": {"temperature": 0.1}}
        request = urllib.request.Request(self.host + "/api/chat", method="POST",
            data=json.dumps(payload, ensure_ascii=False).encode("utf-8"),
            headers={"Content-Type": "application/json", "User-Agent": f"WorldNewsCore/{VERSION}"})
        with urllib.request.urlopen(request, timeout=self.timeout) as response:
            result = json.loads(response.read().decode("utf-8"))
        message = result.get("message") if isinstance(result, dict) else None
        if not isinstance(message, dict) or not isinstance(message.get("content"), str):
            raise CoreError("Ollama returned no response text")
        return extract_json_array(message["content"])

    def enrich(self, events: list[dict[str, Any]]) -> int:
        enriched = 0
        for offset in range(0, len(events), 5):
            chunk = events[offset:offset + 5]
            try:
                answers = {item["id"]: item for item in self.chat(chunk) if isinstance(item.get("id"), str)}
                for event in chunk:
                    answer = answers.get(event["id"])
                    if not answer:
                        continue
                    for field, limit in (("title", 180), ("summary", 900),
                                         ("why_it_matters", 400), ("region", 120)):
                        value = clean_text(answer.get(field), limit)
                        if value:
                            event[field] = value
                    event["analysis"] = f"ollama:{self.model}"
                    enriched += 1
            except (urllib.error.URLError, urllib.error.HTTPError, TimeoutError,
                    ValueError, KeyError, CoreError, OSError) as exc:
                LOG.warning("Ollama skipped batch %s (%s)", offset // 5 + 1, exc)
        return enriched

    def doctor(self) -> dict[str, Any]:
        with urllib.request.urlopen(self.host + "/api/tags", timeout=5) as response:
            payload = json.loads(response.read().decode("utf-8"))
        models = [item.get("name", "") for item in payload.get("models", [])]
        return {"reachable": True, "model": self.model,
                "model_installed": self.model in models or any(name.startswith(self.model + ":") for name in models),
                "installed_models": models}


def markdown_escape(text: Any) -> str:
    return str(text).replace("|", "\\|").replace("\n", " ").strip()


def source_markdown(event: dict[str, Any], limit: int = 4) -> str:
    links = []
    for link in event["links"][:limit]:
        source = markdown_escape(link["source"])
        url = canonical_url(link["url"])
        links.append(f"[{source}]({url})" if url else source)
    if len(event["links"]) > limit:
        links.append(f"+{len(event['links']) - limit}")
    return " · ".join(links)


def public_event(event: dict[str, Any]) -> dict[str, Any]:
    return {key: value for key, value in event.items() if not key.startswith("_")}


def render_markdown(payload: dict[str, Any], zone: ZoneInfo) -> str:
    lines = [f"# Nightly world news digest — {payload['report_date']}", "",
             f"Window from {payload['window_start']} to {payload['window_end']}. **{len(payload['events'])}** events from **{payload['articles_in_window']}** articles in the database.", "",
             "> Automated summary of RSS titles and descriptions. More sources raise an event’s visibility without guaranteeing accuracy. Check important claims using the links.", "",
             "| # | Priority | Event | Summary | Why it matters | Topic / region | Sources | Updated |",
             "|---:|---|---|---|---|---|---|---|"]
    for index, event in enumerate(payload["events"], 1):
        local_time = parse_date(event["published_at"]).astimezone(zone).strftime("%d.%m %H:%M")
        if event.get("published_estimated"):
            local_time += " (estimated)"
        lines.append("| {n} | {priority} ({score}) | {title} | {summary} | {why} | {category}; {region} | {sources} ({count}) | {time} |".format(
            n=index, priority=markdown_escape(event["priority"]), score=event["score"],
            title=markdown_escape(event["title"]), summary=markdown_escape(event["summary"]),
            why=markdown_escape(event["why_it_matters"]), category=markdown_escape(event["category_label"]),
            region=markdown_escape(event["region"]), sources=source_markdown(event),
            count=event["source_count"], time=local_time))
    lines.extend(["", f"Analysis · `{payload['analysis']}`. Generated {payload['generated_at']}."])
    return "\n".join(lines) + "\n"


def render_html(payload: dict[str, Any], zone: ZoneInfo) -> str:
    rows = []
    for index, event in enumerate(payload["events"], 1):
        local_time = parse_date(event["published_at"]).astimezone(zone).strftime("%d.%m.%Y %H:%M")
        if event.get("published_estimated"):
            local_time += " (estimated)"
        links = " · ".join(f'<a href="{html.escape(url, quote=True)}" target="_blank" rel="noopener noreferrer">{html.escape(link["source"])}</a>'
                              if (url := canonical_url(link["url"])) else html.escape(link["source"])
                              for link in event["links"])
        search = html.escape(" ".join([event["title"], event["summary"], event["region"], event["category_label"]]).lower(), quote=True)
        rows.append(f'''<tr data-search="{search}" data-priority="{html.escape(event['priority'])}">
<td>{index}</td><td><span class="badge {event['priority']}">{html.escape(event['priority'])}</span><small>{event['score']}</small></td>
<td><strong>{html.escape(event['title'])}</strong></td><td>{html.escape(event['summary'])}</td>
<td>{html.escape(event['why_it_matters'])}</td><td>{html.escape(event['category_label'])}<br><small>{html.escape(event['region'])}</small></td>
<td class="links">{links}<small>Sources · {event['source_count']}</small></td><td>{local_time}</td></tr>''')
    return f'''<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Nightly world news digest — {payload['report_date']}</title><style>
:root{{color-scheme:dark;--bg:#0d1117;--panel:#151b24;--text:#e8edf4;--muted:#9aa7b7;--line:#2b3543;--accent:#73a7ff}}
*{{box-sizing:border-box}}body{{margin:0;background:var(--bg);color:var(--text);font:14px/1.5 system-ui,-apple-system,Segoe UI,sans-serif}}
main{{max-width:1600px;margin:auto;padding:32px}}h1{{font-size:28px;margin:0 0 8px}}.meta,.note,small{{color:var(--muted)}}.note{{padding:14px 16px;background:var(--panel);border-left:3px solid var(--accent);margin:20px 0}}
.controls{{display:flex;gap:12px;flex-wrap:wrap;margin:20px 0}}input,select{{background:var(--panel);color:var(--text);border:1px solid var(--line);border-radius:8px;padding:10px 12px}}input{{min-width:280px;flex:1}}
.table-wrap{{overflow:auto;border:1px solid var(--line);border-radius:12px}}table{{border-collapse:collapse;width:100%;min-width:1200px}}th,td{{padding:12px;border-bottom:1px solid var(--line);vertical-align:top;text-align:left}}th{{position:sticky;top:0;background:#1c2531;z-index:1}}td:first-child{{color:var(--muted)}}td small{{display:block;margin-top:6px}}a{{color:var(--accent);text-decoration:none}}a:hover{{text-decoration:underline}}.links{{min-width:150px}}.badge{{display:inline-block;padding:2px 8px;border-radius:99px;background:#283446}}.badge.high{{background:#663b31;color:#ffd5c7}}.badge.medium{{background:#564a27;color:#ffecad}}footer{{margin:20px 0;color:var(--muted)}}
@media(max-width:700px){{main{{padding:18px}}h1{{font-size:23px}}}}
</style></head><body><main><h1>Nightly world news digest</h1><div class="meta">{payload['report_date']} · {len(payload['events'])} events · {payload['articles_in_window']} articles in the window</div>
<div class="note">Automated summary of RSS titles and descriptions. More sources raise an event’s visibility without guaranteeing accuracy. Check important claims using the links.</div>
<div class="controls"><input id="q" type="search" placeholder="Search digest…"><select id="priority"><option value="">All priorities</option><option value="high">High</option><option value="medium">Medium</option><option value="background">Background</option></select><span id="count" class="meta"></span></div>
<div class="table-wrap"><table><thead><tr><th>#</th><th>Priority</th><th>Event</th><th>Summary</th><th>Why it matters</th><th>Topic / region</th><th>Sources</th><th>Updated</th></tr></thead><tbody>{''.join(rows)}</tbody></table></div>
<footer>Analysis · {html.escape(payload['analysis'])} · Generated {payload['generated_at']}</footer></main><script>
const q=document.getElementById('q'),p=document.getElementById('priority'),rows=[...document.querySelectorAll('tbody tr')];
function filter(){{let visible=0;const needle=q.value.trim().toLowerCase();for(const row of rows){{const show=(!needle||row.dataset.search.includes(needle))&&(!p.value||row.dataset.priority===p.value);row.hidden=!show;if(show)visible++;}}document.getElementById('count').textContent=visible+' events';}}
q.addEventListener('input',filter);p.addEventListener('change',filter);filter();
</script></body></html>'''


_FORMATS = ("csv", "md", "html", "json")
_PENDING = ".digest-pending.lock"
_GATE = ".digest.lock"


def _report_paths(folder: Path, day: str) -> list[Path]:
    if not re.fullmatch(r"[0-9]{4}-[0-9]{2}-[0-9]{2}", day):
        raise CoreError("Invalid edition date")
    return [folder / f"{stem}.{ext}" for stem in (f"digest_{day}", "latest") for ext in _FORMATS]


def _claim_report_folder(folder, own, other, pending):
    """The two standalone publishers must agree on who may replace latest.*."""
    def check_owner():
        if (os.path.lexists(folder / f".{other}.lock") or os.path.lexists(folder / pending)
                or (not own.exists() and any(folder.glob(f"{other}_????-??-??.*")))):
            raise CoreError("Use separate directories for the digest and radar")

    check_owner()
    if own.exists():
        return
    # Serialize only the first claim. Never unlink the gates or open an
    # existing gate with ordinary file I/O (process-wide POSIX locks).
    guard = folder / ".latest.lock"
    if (guard.is_symlink() or (guard.exists() and (not guard.is_file() or guard.stat().st_size
                                                 or guard.stat().st_nlink != 1))
            or any(os.path.lexists(str(guard) + ext) for ext in ("-wal", "-shm", "-journal"))):
        raise CoreError("Check the .latest.lock file")
    with closing(sqlite3.connect(guard.resolve().as_uri() + "?mode=rwc", uri=True, timeout=0)) as gate:
        try:
            if gate.execute("PRAGMA journal_mode=MEMORY").fetchone()[0] != "memory":
                raise CoreError("Could not prepare directory lock")
            gate.execute("BEGIN EXCLUSIVE")
        except sqlite3.OperationalError as exc:
            raise CoreError("Directory busy. Retry after the update") from exc
        check_owner()
        if not own.exists():
            with own.open("xb"):
                pass


@contextmanager
def report_guard(folder: Path, *, writing: bool = False):
    """Use SQLite's process locks on a separate, permanent file, even for two different news.db files."""
    path = folder / _GATE
    journal = folder / _PENDING
    if writing:
        folder.mkdir(parents=True, exist_ok=True)
    if path.is_symlink() or journal.is_symlink():
        raise CoreError("Check the edition metadata files")
    if writing:
        _claim_report_folder(folder, path, "radar", ".radar-pending.json")
    if not writing and not path.exists():
        # Legacy directories and empty inputs remain read-only. Detect a first writer racing the read.
        if journal.exists():
            raise CoreError("Interrupted edition. Regenerate the digest.")
        yield
        if path.exists() or journal.exists():
            raise CoreError("Digest update in progress. Retry the export.")
        return
    uri = path.resolve().as_uri() + ("?mode=rwc" if writing else "?mode=ro")
    with closing(sqlite3.connect(uri, uri=True, timeout=0)) as gate:
        try:
            gate.execute("BEGIN EXCLUSIVE" if writing else "BEGIN")
            gate.execute("SELECT COUNT(*) FROM sqlite_master").fetchone()
        except sqlite3.OperationalError as exc:
            raise CoreError("Could not open the edition. Retry after writing finishes.") from exc
        if not writing and journal.exists():
            raise CoreError("Interrupted edition. Regenerate the digest.")
        yield


def _publication_key(folder: Path) -> str:
    return "digest-commit:" + hashlib.sha256(os.fsencode(os.path.normcase(folder.resolve()))).hexdigest()


def _journal_digest(entry: dict[str, Any]) -> str:
    data = json.dumps(entry, sort_keys=True, separators=(",", ":"), ensure_ascii=True)
    return hashlib.sha256(data.encode("ascii")).hexdigest()


def _decode_journal(raw: bytes) -> dict[str, Any]:
    def unique(pairs):
        fields = dict(pairs)
        if len(fields) != len(pairs):
            raise ValueError
        return fields

    try:
        entry = json.loads(raw, object_pairs_hook=unique)
        if not isinstance(entry, dict):
            raise ValueError
        # Old publishers wrote the same five fields without a checksum.
        if "schema" in entry or "sha256" in entry:
            if entry.pop("schema") != "digest.undo.v1" or entry.pop("sha256") != _journal_digest(entry):
                raise ValueError
        if set(entry) != {"day", "token", "db", "before", "after"}:
            raise ValueError
        if not isinstance(entry["db"], str) or not re.fullmatch(r"[a-f0-9]{32}", entry["token"]):
            raise ValueError
        datetime.strptime(entry["day"], "%Y-%m-%d")
        for field in ("before", "after"):
            if not isinstance(entry[field], list) or len(entry[field]) != 2 * len(_FORMATS):
                raise ValueError
        for old, expected in zip(entry["before"], entry["after"]):
            if old is not None:
                if not isinstance(old, str):
                    raise ValueError
                old.encode("utf-8")
            if not re.fullmatch(r"[a-f0-9]{64}", expected):
                raise ValueError
        return entry
    except (ValueError, KeyError, TypeError, RecursionError) as exc:
        raise CoreError("Corrupt edition journal") from exc


def _report_bytes(path: Path) -> bytes | None:
    if path.is_symlink() or (path.exists() and not path.is_file()):
        raise CoreError(f"Cannot replace edition file {path}")
    try:
        return path.read_bytes()
    except FileNotFoundError:
        return None


def _restore_reports(folder: Path, store: NewsStore | None) -> None:
    """Check all eight reports before undoing even the first replacement."""
    journal = folder / _PENDING
    raw = _report_bytes(journal)
    if raw is None:
        return
    entry = _decode_journal(raw)
    if entry["db"] and (store is None or entry["db"] != os.path.normcase(store.path.resolve())):
        raise CoreError("Restore the edition with its original news database")
    committed = bool(entry["db"]) and store is not None and store.get_meta(_publication_key(folder)) == entry["token"]
    paths = _report_paths(folder, entry["day"])

    def needs_undo(path, old, expected):
        current = _report_bytes(path)
        # An interrupted undo may already have restored (or removed) this file.
        if not committed and current == (old.encode("utf-8") if old is not None else None):
            return False
        if current is None or hashlib.sha256(current).hexdigest() != expected:
            raise CoreError(f"File changed after the interrupted edition ({path})")
        return not committed

    work = [(path, old, expected) for path, old, expected in zip(paths, entry["before"], entry["after"])
            if needs_undo(path, old, expected)]
    for path, old, expected in work:
        if not needs_undo(path, old, expected):
            continue
        if old is None:
            path.unlink()
        else:
            atomic_write(path, old)
    if _report_bytes(journal) != raw:
        raise CoreError("Journal changed during edition recovery")
    journal.unlink()


def _install_reports(folder: Path, day: str, outputs: dict[str, str],
                     store: NewsStore | None, metadata: dict[str, str]) -> None:
    paths = _report_paths(folder, day)
    journal = folder / _PENDING
    for path in paths:
        if store and (path.resolve() == store.path.resolve() or
                      (path.exists() and path.samefile(store.path))):
            raise CoreError("Report name conflicts with the news database")
        if path.is_symlink() or (path.exists() and not path.is_file()):
            raise CoreError(f"Cannot replace edition file {path}")
    values = [outputs[path.suffix[1:]] for path in paths]
    token = os.urandom(16).hex()
    undo = {"day": day, "token": token,
            "db": os.path.normcase(store.path.resolve()) if store else "",
            "before": [p.read_bytes().decode("utf-8") if p.exists() else None for p in paths],
            "after": [hashlib.sha256(text.encode("utf-8")).hexdigest() for text in values]}
    encoded = json.dumps(dict(undo, schema="digest.undo.v1", sha256=_journal_digest(undo)), ensure_ascii=False)
    atomic_write(journal, encoded)
    try:
        for path, text, old in zip(paths, values, undo["before"]):
            if _report_bytes(path) != (old.encode("utf-8") if old is not None else None):
                raise CoreError(f"File changed during publication ({path})")
            atomic_write(path, text)
        if _report_bytes(journal) != encoded.encode("utf-8"):
            raise CoreError("Journal changed during publication")
        if store:
            with store.db:
                store.db.executemany("INSERT INTO meta(key,value) VALUES(?,?) "
                                     "ON CONFLICT(key) DO UPDATE SET value=excluded.value",
                                     [*metadata.items(), (_publication_key(folder), token)])
    except BaseException:
        if _report_bytes(journal) == encoded.encode("utf-8"):
            _restore_reports(folder, store)
        raise
    if _report_bytes(journal) != encoded.encode("utf-8"):
        raise CoreError("Journal changed during publication")
    journal.unlink()


def write_reports(payload: dict[str, Any], events_internal: list[dict[str, Any]],
                  output_dir: Path, zone: ZoneInfo) -> dict[str, str]:
    with report_guard(output_dir, writing=True):
        _restore_reports(output_dir, None)
        return _write_reports(payload, output_dir, zone, None, {})


def _write_reports(payload: dict[str, Any], output_dir: Path, zone: ZoneInfo,
                   store: NewsStore | None, metadata: dict[str, str]) -> dict[str, str]:
    stem = f"digest_{payload['report_date']}"
    paths = {extension: output_dir / f"{stem}.{extension}" for extension in ("json", "md", "html", "csv")}
    stream = io.StringIO(newline="")
    writer = csv.DictWriter(stream, fieldnames=["rank", "priority", "score", "title", "summary",
        "why_it_matters", "category", "region", "published_at", "source_count", "sources", "links", "published_estimated"])
    writer.writeheader()
    for index, event in enumerate(payload["events"], 1):
        row = {"rank": index, "priority": event["priority"], "score": event["score"],
               "title": event["title"], "summary": event["summary"], "why_it_matters": event["why_it_matters"],
               "category": event["category_label"], "region": event["region"], "published_at": event["published_at"],
               "source_count": event["source_count"], "sources": "; ".join(event["sources"]),
               "links": " ".join(canonical_url(link["url"]) for link in event["links"]),
               "published_estimated": "true" if event.get("published_estimated") else "false"}
        for key, value in row.items():
            if isinstance(value, str) and value.lstrip().startswith(("=", "+", "-", "@")):
                row[key] = "'" + value
        writer.writerow(row)
    outputs = {"csv": "\ufeff" + stream.getvalue(), "md": render_markdown(payload, zone),
               "html": render_html(payload, zone), "json": json.dumps(payload, ensure_ascii=False, indent=2)}
    if store:
        metadata["last_digest_file"] = str(paths["html"])
    _install_reports(output_dir, payload["report_date"], outputs, store, metadata)
    return {extension: str(path) for extension, path in paths.items()}


def atomic_write(path: Path, text: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    handle = tempfile.NamedTemporaryFile(dir=path.parent, delete=False)
    temp = Path(handle.name)
    try:
        with handle:
            handle.write(text.encode("utf-8"))
            handle.flush()
            os.fsync(handle.fileno())
        temp.replace(path)
    finally:
        temp.unlink(missing_ok=True)


def _assign_event_ids(groups: list[dict[str, Any]], previous: dict[str, str], limit: int) -> None:
    """Match groups to published IDs independently of rank, before truncating the issue."""
    members = [tuple(sorted(event["_article_ids"])) for event in groups]
    votes = [Counter(previous[a] for a in articles if a in previous) for articles in members]
    options = [
        sorted(counts, key=lambda key: (-counts[key], key))
        for counts in votes
    ]
    # A split with one old ID favours the branch with the most shared articles.
    # A tie favours the original anchor, then stable article IDs, never the latest headline.
    def priority(i: int):
        key = options[i][0]
        return -votes[i][key], key != groups[i]["id"], members[i]

    owners: dict[str, int] = {}
    assigned: dict[int, str] = {}
    for start in sorted((i for i in range(len(groups)) if options[i]), key=priority):
        # Find a free ID, reassigning earlier matches only along a path to a
        # spare ID. This also handles two clusters exchanging some articles.
        queue = deque([start])
        parent = {start: None}
        while queue:
            i = queue.popleft()
            for key in options[i]:
                if key not in owners:
                    while True:
                        old = assigned.get(i)
                        owners[key] = i
                        assigned[i] = key
                        if i == start:
                            break
                        i, key = parent[i], old
                    queue.clear()
                    break
                owner = owners[key]
                if owner not in parent:
                    parent[owner] = i
                    queue.append(owner)

    reserved = set(previous.values())
    for i, event in enumerate(groups[:limit]):
        if i in assigned:
            event["id"] = assigned[i]
        else:
            seed = "|".join(members[i])
            attempt = 0
            while event["id"] in reserved:
                material = seed if not attempt else f"{seed}|{attempt}"
                event["id"] = hashlib.sha256(material.encode()).hexdigest()[:12]
                attempt += 1
            reserved.add(event["id"])
        for article in members[i]:
            # On a temporary merge retain the losing group's independent key.
            # Only a true split (its key already used elsewhere) needs rebinding.
            if article not in previous or previous[article] in owners:
                previous[article] = event["id"]


def generate_digest(config: dict[str, Any], store: NewsStore, output_dir: Path,
                    hours: int = 24, limit: int = 20, timezone_name: str = "Europe/Warsaw",
                    ollama_model: str = "", ollama_host: str = "http://127.0.0.1:11434",
                    now: datetime | None = None, slot_date: str = "") -> dict[str, Any]:
    now = (now or utcnow()).astimezone(UTC)
    zone = ZoneInfo(timezone_name)
    report_date = slot_date or now.astimezone(zone).date().isoformat()
    articles = store.load_articles(now - timedelta(hours=hours), now)
    weights = {feed.id: feed.weight for feed in config["feeds"]}
    groups = build_events(articles, weights, now)
    events = groups[:limit]
    analysis = "extractive"
    enriched = 0
    if ollama_model and events:
        enriched = OllamaAnalyzer(ollama_model, ollama_host).enrich(events)
        analysis = f"ollama:{ollama_model} ({enriched}/{len(events)}) + extractive fallback"
    with report_guard(output_dir, writing=True):
        _restore_reports(output_dir, store)
        # Reuse the identity of a cluster with overlapping articles across same-day rebuilds.
        index_key = "digest-events:" + report_date
        previous = json.loads(store.get_meta(index_key, "{}"))
        _assign_event_ids(groups, previous, limit)
        payload = {"version": VERSION, "report_date": report_date, "generated_at": iso_z(now),
                   "timezone": timezone_name, "window_start": iso_z(now - timedelta(hours=hours)),
                   "window_end": iso_z(now), "hours": hours, "articles_in_window": len(articles),
                   "events": [public_event(event) for event in events], "analysis": analysis}
        metadata = {index_key: json.dumps(previous), "last_digest_at": iso_z(now)}
        if slot_date:
            metadata["last_digest_slot"] = slot_date
        paths = _write_reports(payload, output_dir, zone, store, metadata)
    return {"report_date": report_date, "events": len(events), "articles_in_window": len(articles),
            "ollama_enriched": enriched, "files": paths}


def parse_hhmm(value: str) -> tuple[int, int]:
    try:
        hour, minute = (int(part) for part in value.split(":"))
        if not (0 <= hour <= 23 and 0 <= minute <= 59):
            raise ValueError
        return hour, minute
    except ValueError as exc:
        raise CoreError("Enter the time as HH:MM, for example 06:17") from exc


def latest_due_slot(now: datetime, at: str) -> str:
    hour, minute = parse_hhmm(at)
    target = now.replace(hour=hour, minute=minute, second=0, microsecond=0)
    date = now.date() if now >= target else now.date() - timedelta(days=1)
    return date.isoformat()


def run_daemon(config: dict[str, Any], store: NewsStore, args: argparse.Namespace,
               *, clock: Callable[[], datetime] | None = None) -> int:
    """Use one UTC instant per scheduling decision. Retry delays use monotonic time."""
    read_clock = utcnow if clock is None else clock
    zone = ZoneInfo(args.timezone)
    parse_hhmm(args.at)
    next_collection = 0.0
    retry_at = 0.0
    all_failed = False

    def publish_due(*, collecting: bool = False) -> None:
        nonlocal retry_at
        if time.monotonic() < retry_at:
            return
        try:
            now = read_clock().astimezone(UTC)
            due_slot = latest_due_slot(now.astimezone(zone), args.at)
            if (args.output_dir / _PENDING).exists():
                with report_guard(args.output_dir, writing=True):
                    _restore_reports(args.output_dir, store)
            if not args.once and store.get_meta("last_digest_slot") == due_slot:
                return
            # A cold start must not consume the slot before the first useful reply.
            if not args.once and (collecting or all_failed) and not store.db.execute(
                    "SELECT 1 FROM articles WHERE published_at BETWEEN ? AND ? LIMIT 1",
                    (iso_z(now - timedelta(hours=args.hours)), iso_z(now))).fetchone():
                return
            digest = generate_digest(config, store, args.output_dir, args.hours, args.limit,
                args.timezone, args.ollama_model, args.ollama_host, now=now,
                slot_date="" if args.once else due_slot)
            if args.once:
                print(json.dumps(digest, ensure_ascii=False, indent=2))
            else:
                LOG.info("Edition ready · %s", digest["files"]["html"])
        except (CoreError, OSError, sqlite3.Error, ValueError):
            if args.once:
                raise
            if collecting:
                retry_at = time.monotonic() + 30
            LOG.exception("Edition deferred until the next attempt")

    LOG.info("Nightly service started. Publication at %s (%s), collection every %s minutes.", args.at, args.timezone, args.collect_every_minutes)
    while True:
        if time.monotonic() >= next_collection:
            try:
                tick = None if args.once else lambda: publish_due(collecting=True)
                result = collect_news(config, store, args.workers, args.retries, tick=tick)
                all_failed = result["feeds_failed"] > 0 and result["feeds_ok"] == 0
                LOG.info("Collected %s new articles. Failed feeds · %s", result["articles_new"], result["feeds_failed"])
            except (CoreError, OSError, sqlite3.Error, ValueError):
                if args.once:
                    raise
                all_failed = True
                LOG.exception("Could not refresh feeds. Preparing the edition from available articles")
            next_collection = time.monotonic() + args.collect_every_minutes * 60
        publish_due()
        if args.once:
            return 0
        time.sleep(min(30, max(1, next_collection - time.monotonic())))


def print_result(payload: Any, as_json: bool) -> None:
    if as_json:
        print(json.dumps(payload, ensure_ascii=False, indent=2))


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(prog="news_core", description="Collect world news overnight and produce a local morning digest.")
    parser.add_argument("--version", action="version", version=f"%(prog)s {VERSION}")
    parser.add_argument("--sources", type=Path, default=DEFAULT_SOURCES, help="JSON configuration for RSS, Atom and JSON Feed sources")
    parser.add_argument("--db", type=Path, default=DEFAULT_DATA / "news.db", help="Local SQLite database file")
    parser.add_argument("--output-dir", type=Path, default=DEFAULT_DATA, help="Directory for tables and logs")
    parser.add_argument("--json", action="store_true", dest="json_output", help="Machine-readable output")
    parser.add_argument("--verbose", action="store_true", help="Verbose logging")
    commands = parser.add_subparsers(dest="command", required=True)

    collect = commands.add_parser("collect", help="Fetch each enabled feed once")
    collect.add_argument("--workers", type=int, default=4)
    collect.add_argument("--retries", type=int, default=2)

    digest = commands.add_parser("digest", help="Create Markdown, HTML, CSV and JSON from the local database")
    add_digest_arguments(digest)

    run = commands.add_parser("run", help="Collect continuously and publish a morning edition automatically")
    add_digest_arguments(run)
    run.add_argument("--at", default="06:17", help="Morning publication time, default 06:17")
    run.add_argument("--collect-every-minutes", type=int, default=60)
    run.add_argument("--workers", type=int, default=4)
    run.add_argument("--retries", type=int, default=2)
    run.add_argument("--once", action="store_true", help="Collect and publish one digest, then exit")

    commands.add_parser("status", help="Database, feed and latest edition status")
    commands.add_parser("sources", help="List configured feeds")
    doctor = commands.add_parser("doctor", help="Check local readiness without fetching news")
    doctor.add_argument("--ollama-model", default="", help="Also check the local model")
    doctor.add_argument("--ollama-host", default="http://127.0.0.1:11434")
    return parser


def add_digest_arguments(parser: argparse.ArgumentParser) -> None:
    parser.add_argument("--hours", type=int, default=24, help="Digest window in hours, default 24")
    parser.add_argument("--limit", type=int, default=20, help="Maximum events, default 20")
    parser.add_argument("--timezone", default="Europe/Warsaw")
    parser.add_argument("--ollama-model", default="", help="Optional English editing using a local Ollama model")
    parser.add_argument("--ollama-host", default="http://127.0.0.1:11434")


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    logging.basicConfig(level=logging.DEBUG if args.verbose else logging.INFO,
                        format="%(asctime)s %(levelname)s %(message)s", datefmt="%H:%M:%S")
    try:
        if args.command in {"run", "digest"} and not (1 <= args.hours <= 24 * 31 and 1 <= args.limit <= 200):
            raise CoreError("Use --hours 1 to 744 and --limit 1 to 200")
        if args.command == "run" and not 10 <= args.collect_every_minutes <= 24 * 60:
            raise CoreError("--collect-every-minutes must be between 10 and 1440")
        config = load_sources(args.sources)
        if args.command == "sources":
            payload = [{"id": f.id, "name": f.name, "url": f.url, "category": f.category,
                        "language": f.language, "weight": f.weight, "enabled": f.enabled} for f in config["feeds"]]
            print_result(payload, args.json_output)
            if not args.json_output:
                for feed in payload:
                    print(f"{'✓' if feed['enabled'] else '○'} {feed['id']:<22} {feed['name']:<28} {feed['category']} · weight {feed['weight']}")
                print(f"\nTotal {len(payload)}, enabled {sum(f['enabled'] for f in payload)}")
            return 0
        if args.command == "doctor":
            checks = {"python": sys.version.split()[0], "sources": len(config["feeds"]),
                      "enabled_sources": sum(f.enabled for f in config["feeds"]),
                      "database": str(args.db), "output_dir": str(args.output_dir)}
            args.output_dir.mkdir(parents=True, exist_ok=True)
            with tempfile.NamedTemporaryFile(dir=args.output_dir, prefix=".write_probe-") as probe:
                probe.write(b"ok")
                probe.flush()
            with NewsStore(args.db):
                checks["sqlite"] = "ok"
            checks["write_access"] = "ok"
            checks["ollama"] = "disabled"
            if args.ollama_model:
                checks["ollama"] = OllamaAnalyzer(args.ollama_model, args.ollama_host).doctor()
            print_result(checks, args.json_output)
            if not args.json_output:
                print(json.dumps(checks, ensure_ascii=False, indent=2))
            return 0
        with NewsStore(args.db) as store:
            if args.command == "collect":
                result = collect_news(config, store, args.workers, args.retries)
                print_result(result, args.json_output)
                if not args.json_output:
                    print(f"New articles {result['articles_new']}, received {result['articles_received']}, failed feeds {result['feeds_failed']}/{result['feeds_total']}")
                    for item in result["results"]:
                        if item["status"] == "error":
                            print(f"  ✗ {item['source']}: {item['error']}")
                return 0 if result["feeds_ok"] else 2
            if args.command == "digest":
                result = generate_digest(config, store, args.output_dir, args.hours, args.limit,
                                         args.timezone, args.ollama_model, args.ollama_host)
                print_result(result, args.json_output)
                if not args.json_output:
                    print(f"Digest ready with {result['events']} events. HTML · {result['files']['html']}")
                return 0
            if args.command == "status":
                result = store.stats()
                result.update({"database": str(args.db), "output_dir": str(args.output_dir)})
                print_result(result, args.json_output)
                if not args.json_output:
                    print(f"Articles in database · {result['articles']}\nLast publication · {result['latest_published_at'] or '—'}")
                    print(f"Latest edition · {result['last_digest_at'] or '—'}\n{result['last_digest_file']}")
                return 0
            if args.command == "run":
                return run_daemon(config, store, args)
        raise CoreError("Unknown command")
    except KeyboardInterrupt:
        LOG.info("Stopped by user")
        return 130
    except Exception as exc:
        if args.json_output:
            print(json.dumps({"error": str(exc)}, ensure_ascii=False))
        else:
            LOG.error("%s", exc)
        if args.verbose:
            raise
        return 2


if __name__ == "__main__":
    if sys.argv[1:] == ["--read-one-feed"]:
        raise SystemExit(_feed_reader())
    raise SystemExit(main())
