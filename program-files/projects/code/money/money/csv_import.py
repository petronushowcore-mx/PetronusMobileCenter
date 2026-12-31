from __future__ import annotations

import codecs
import csv
import json
import re
import sqlite3
from pathlib import Path
from typing import Any

from .db import ensure_category
from .util import amount_separators, normalize_text, parse_amount, parse_datetime, parse_timezone, stable_hash, to_minor

CATEGORY_KEYWORDS = (
    ("Income", ("payroll", "salary", "wages", "refund")),
    ("Housing", ("utilities", "mortgage", "rent")),
    ("Communications", ("broadband", "mobile", "telecom", "internet")),
    ("Subscriptions", ("subscription", "spotify", "netflix", "music", "streaming", "cinema")),
    ("Health", ("healthcare", "clinic", "pharmacy")),
    ("Transport", ("transport", "metro", "taxi", "fuel", "gas station")),
    ("Dining", ("dining", "restaurant", "coffee", "cafe")),
    ("Groceries", ("groceries", "supermarket", "grocery", "market")),
)


def categorize(description: str, amount_minor: int) -> str:
    normalized = normalize_text(description)
    if amount_minor > 0:
        return "Income"
    for category, keywords in CATEGORY_KEYWORDS:
        if any(re.search(rf"\b{re.escape(keyword)}\b", normalized) for keyword in keywords):
            return category
    return "Other"


def load_config(path: str | Path) -> dict[str, Any]:
    with Path(path).open("r", encoding="utf-8") as handle:
        config = json.load(handle)
    if not isinstance(config, dict):
        raise ValueError("JSON configuration must be an object")
    for key in ("source_id", "encoding", "columns", "date_format", "timezone", "currency"):
        if key not in config:
            raise ValueError(f"Configuration field {key} is missing")
        if key != "columns" and (not isinstance(config[key], str) or not config[key].strip()):
            raise ValueError(f"Field {key} must be a nonempty string")
    for key in ("delimiter", "decimal_separator", "thousands_separator"):
        if key in config and not isinstance(config[key], str):
            raise ValueError(f"Field {key} must be a string")
    try:
        codecs.lookup(config["encoding"])
        b"".decode(config["encoding"])
    except LookupError as exc:
        raise ValueError("Unknown CSV text encoding") from exc
    if not re.fullmatch(r"[A-Za-z0-9_-]+", config["source_id"]):
        raise ValueError("source_id must be an ASCII identifier")
    if not isinstance(config["columns"], dict) or "date" not in config["columns"]:
        raise ValueError("columns must include an explicit mapping for date")
    columns = config["columns"]
    if any(not isinstance(value, str) or not value.strip() for value in columns.values()):
        raise ValueError("Column names must be nonempty strings")
    if (columns.keys() & {"amount", "debit", "credit"}) not in ({"amount"}, {"debit", "credit"}):
        raise ValueError("Provide either columns.amount or both columns.debit and columns.credit")
    if len(set(columns.values())) != len(columns):
        raise ValueError("Each column must map to a distinct header")
    delimiter = config.get("delimiter", ",")
    if len(delimiter) != 1 or delimiter in '"\r\n\x00':
        raise ValueError("Invalid CSV delimiter")
    amount_separators(config.get("decimal_separator", "."), config.get("thousands_separator"))
    if not re.fullmatch(r"[A-Z]{3}", config["currency"]):
        raise ValueError("Use a three-letter currency code such as PLN")
    parse_timezone(config["timezone"])
    return config


def _amount_from_row(row: dict[str, str], config: dict[str, Any]) -> int:
    columns = config["columns"]
    decimal = config.get("decimal_separator", ".")
    thousands = config.get("thousands_separator")
    if "amount" in columns:
        return to_minor(parse_amount(row[columns["amount"]], decimal, thousands))
    debit_text = row[columns["debit"]].strip()
    credit_text = row[columns["credit"]].strip()
    if bool(debit_text) == bool(credit_text):
        raise ValueError("Fill exactly one of debit and credit")
    amount = to_minor(parse_amount(debit_text or credit_text, decimal, thousands))
    if amount < 0:
        column = "debit" if debit_text else "credit"
        raise ValueError(f"The {column} amount must be positive")
    return -amount if debit_text else amount


def _record_precision(connection: sqlite3.Connection, transaction_id: int, precision: str) -> None:
    # A repeat can supply missing evidence. A date alone cannot undo an explicit time.
    connection.execute(
        """INSERT INTO transaction_time_precision(transaction_id, time_precision) VALUES (?, ?)
           ON CONFLICT(transaction_id) DO UPDATE SET time_precision = excluded.time_precision
           WHERE transaction_time_precision.time_precision = 'day' AND excluded.time_precision = 'instant'""",
        (transaction_id, precision),
    )


def _rows(handle, config):
    reader = csv.reader(handle, delimiter=config.get("delimiter", ","), strict=True)
    try:
        header = next(reader, None)
    except csv.Error as exc:
        raise ValueError("Cannot read CSV header on line 1") from exc
    if not header:
        raise ValueError("Missing CSV header")
    if len(set(header)) != len(header):
        raise ValueError("Duplicate CSV headers on line 1")
    if not set(config["columns"].values()).issubset(header):
        raise ValueError("Required CSV columns are missing")
    while True:
        # A quoted description can span several physical lines.
        start = reader.line_num + 1
        try:
            values = next(reader, None)
        except csv.Error as exc:
            raise ValueError(f"Cannot read CSV fields starting on line {start}") from exc
        if values is None:
            return
        if not values:
            continue
        if len(values) != len(header):
            raise ValueError(f"CSV field count differs from the header on line {start}")
        yield start, dict(zip(header, values))


def import_csv(
    connection: sqlite3.Connection,
    csv_path: str | Path,
    config_path: str | Path,
) -> dict[str, Any]:
    config = load_config(config_path)
    tz = parse_timezone(config["timezone"])
    columns: dict[str, str] = config["columns"]
    # strptime fills missing hours with zero. Read the actual format, ignoring escaped %%.
    precision = "instant" if re.search(r"%[HIcX]", config["date_format"].replace("%%", "")) else "day"
    imported = 0
    duplicates = 0
    review_count = 0
    review_lines = []
    with connection:
        connection.execute("INSERT OR IGNORE INTO meta(key, value) VALUES ('currency', ?)", (config["currency"],))
        currency = connection.execute("SELECT value FROM meta WHERE key = 'currency'").fetchone()[0]
        if currency != config["currency"]:
            raise ValueError("File currency differs from database currency")
        connection.execute(
            """CREATE TABLE IF NOT EXISTS transaction_time_precision (
                transaction_id INTEGER PRIMARY KEY REFERENCES transactions(id) ON DELETE CASCADE,
                time_precision TEXT NOT NULL CHECK(time_precision IN ('day', 'instant'))
            )"""
        )
        with Path(csv_path).open("r", encoding=config["encoding"], newline="") as handle:
            for line_number, row in _rows(handle, config):
                try:
                    try:
                        booked = parse_datetime(row[columns["date"]], config["date_format"], tz)
                    except (ValueError, OverflowError) as exc:
                        raise ValueError("Invalid transaction date") from exc
                    amount_minor = _amount_from_row(row, config)
                    if amount_minor == 0:
                        raise ValueError("Cannot import zero-value transactions")
                    description = row.get(columns.get("description", ""), "") or ""
                    category = row.get(columns.get("category", ""), "") or ""
                    category = category.strip() or categorize(description, amount_minor)
                    normalized = normalize_text(description) or f"category:{normalize_text(category)}"
                    bank_id = (row.get(columns.get("id", ""), "") or "").strip()
                    if bank_id:
                        fingerprint = stable_hash(config["source_id"], "bank-id", bank_id)
                    else:
                        fingerprint = stable_hash(
                            config["source_id"],
                            booked.isoformat(),
                            str(amount_minor),
                            config["currency"],
                            normalized,
                        )
                    existing = connection.execute(
                        "SELECT id, booked_at, amount_minor, currency, description FROM transactions WHERE fingerprint = ?",
                        (fingerprint,),
                    ).fetchone()
                    if existing is not None:
                        if bank_id and (
                            existing["booked_at"] != booked.isoformat()
                            or existing["amount_minor"] != amount_minor
                            or existing["currency"] != config["currency"]
                            or ("description" in columns and existing["description"] != description.strip())
                        ):
                            raise ValueError("This bank ID already belongs to another transaction")
                        _record_precision(connection, existing["id"], precision)
                        duplicates += 1
                        if not bank_id:
                            review_count += 1
                            if len(review_lines) < 10:
                                review_lines.append(line_number)
                        continue
                    category = ensure_category(connection, category)
                    inserted = connection.execute(
                        """
                        INSERT INTO transactions(
                            fingerprint, source_id, booked_at, amount_minor, currency,
                            description, normalized_description, category
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                        """,
                        (
                            fingerprint,
                            config["source_id"],
                            booked.isoformat(),
                            amount_minor,
                            config["currency"],
                            description.strip(),
                            normalized,
                            category,
                        ),
                    )
                    _record_precision(connection, inserted.lastrowid, precision)
                    imported += 1
                except (ValueError, KeyError) as exc:
                    raise ValueError(f"CSV line {line_number} - {exc}") from exc
    return {
        "imported": imported,
        "duplicates": duplicates,
        "total": imported + duplicates,
        **({"review_count": review_count, "review_lines": review_lines} if review_count else {}),
        "source_id": config["source_id"],
    }
