from __future__ import annotations

import sqlite3
from pathlib import Path

DEFAULT_CATEGORIES = (
    "Income",
    "Housing",
    "Groceries",
    "Transport",
    "Communications",
    "Subscriptions",
    "Health",
    "Dining",
    "Education",
    "Other",
)

SCHEMA = """
PRAGMA foreign_keys = ON;
CREATE TABLE IF NOT EXISTS meta (
    key TEXT PRIMARY KEY,
    value TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS categories (
    name TEXT PRIMARY KEY
);
CREATE TABLE IF NOT EXISTS transactions (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    fingerprint TEXT NOT NULL UNIQUE,
    source_id TEXT NOT NULL,
    booked_at TEXT NOT NULL,
    amount_minor INTEGER NOT NULL CHECK(amount_minor != 0),
    currency TEXT NOT NULL,
    description TEXT NOT NULL,
    normalized_description TEXT NOT NULL,
    category TEXT NOT NULL REFERENCES categories(name)
);
CREATE INDEX IF NOT EXISTS idx_transactions_booked_at ON transactions(booked_at);
CREATE INDEX IF NOT EXISTS idx_transactions_group ON transactions(normalized_description, booked_at);
CREATE TABLE IF NOT EXISTS recurring (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    name TEXT NOT NULL,
    match_text TEXT NOT NULL,
    normalized_match TEXT NOT NULL,
    category TEXT NOT NULL REFERENCES categories(name),
    expected_minor INTEGER NOT NULL CHECK(expected_minor > 0),
    due_day INTEGER NOT NULL CHECK(due_day BETWEEN 1 AND 31),
    kind TEXT NOT NULL CHECK(kind IN ('mandatory', 'regular', 'subscription')),
    active INTEGER NOT NULL DEFAULT 1 CHECK(active IN (0, 1))
);
"""


def open_existing(path: str | Path, *, readonly: bool = True) -> sqlite3.Connection:
    """CLI commands require an existing database. Use init to create one."""
    target = Path(path).resolve()
    if not target.is_file():
        raise ValueError(f"Database {target} not found. Check --db or run init")
    mode = "ro" if readonly else "rw"
    connection = sqlite3.connect(f"{target.as_uri()}?mode={mode}", uri=True)
    connection.row_factory = sqlite3.Row
    try:
        connection.execute("PRAGMA foreign_keys = ON")
        get_timezone_name(connection)
    except Exception:
        connection.close()
        raise
    return connection


def connect(path: str | Path, timezone_name: str = "+01:00") -> sqlite3.Connection:
    target = Path(path)
    target.parent.mkdir(parents=True, exist_ok=True)
    connection = sqlite3.connect(target)
    connection.row_factory = sqlite3.Row
    connection.execute("PRAGMA foreign_keys = ON")
    connection.executescript(SCHEMA)
    connection.execute(
        "INSERT OR IGNORE INTO meta(key, value) VALUES ('timezone', ?)", (timezone_name,)
    )
    connection.executemany(
        "INSERT OR IGNORE INTO categories(name) VALUES (?)",
        ((name,) for name in DEFAULT_CATEGORIES),
    )
    connection.commit()
    return connection


def get_timezone_name(connection: sqlite3.Connection) -> str:
    row = connection.execute("SELECT value FROM meta WHERE key = 'timezone'").fetchone()
    if row is None:
        raise ValueError("Database has no time zone")
    return str(row["value"])


def ensure_category(connection: sqlite3.Connection, name: str) -> str:
    cleaned = " ".join(name.strip().split())
    if not cleaned:
        raise ValueError("Category name cannot be empty")
    connection.execute("INSERT OR IGNORE INTO categories(name) VALUES (?)", (cleaned,))
    return cleaned
