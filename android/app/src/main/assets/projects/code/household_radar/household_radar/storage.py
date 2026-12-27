"""Local SQLite storage with WAL, FULL synchronization and transactions."""

from __future__ import annotations

import os
import sqlite3
import tempfile
from contextlib import closing, contextmanager
from pathlib import Path
from typing import Iterator


SCHEMA_VERSION = 1

SCHEMA = """
CREATE TABLE IF NOT EXISTS assets (
    id TEXT PRIMARY KEY,
    category TEXT NOT NULL CHECK(category IN ('housing','vehicle','appliance','equipment','other')),
    title TEXT NOT NULL,
    secure_ref TEXT,
    purchased_on TEXT,
    metadata_json TEXT NOT NULL DEFAULT '{}',
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS documents (
    id TEXT PRIMARY KEY,
    category TEXT NOT NULL CHECK(category IN ('document','insurance','warranty','certificate','domain','renewal')),
    title TEXT NOT NULL,
    secure_ref TEXT NOT NULL,
    issued_on TEXT,
    expires_on TEXT,
    asset_id TEXT REFERENCES assets(id) ON DELETE SET NULL,
    lead_days INTEGER NOT NULL DEFAULT 30 CHECK(lead_days BETWEEN 0 AND 3650),
    metadata_json TEXT NOT NULL DEFAULT '{}',
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_documents_expiry ON documents(expires_on);

CREATE TABLE IF NOT EXISTS maintenance (
    id TEXT PRIMARY KEY,
    asset_id TEXT NOT NULL REFERENCES assets(id) ON DELETE CASCADE,
    title TEXT NOT NULL,
    performed_on TEXT NOT NULL,
    next_due_on TEXT,
    cost_minor INTEGER,
    currency TEXT NOT NULL,
    lead_days INTEGER NOT NULL DEFAULT 30 CHECK(lead_days BETWEEN 0 AND 3650),
    metadata_json TEXT NOT NULL DEFAULT '{}',
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_maintenance_due ON maintenance(next_due_on);

CREATE TABLE IF NOT EXISTS repairs (
    id TEXT PRIMARY KEY,
    asset_id TEXT NOT NULL REFERENCES assets(id) ON DELETE CASCADE,
    title TEXT NOT NULL,
    action TEXT NOT NULL CHECK(action IN ('repair','replacement')),
    performed_on TEXT NOT NULL,
    cost_minor INTEGER,
    currency TEXT NOT NULL,
    part TEXT,
    secure_ref TEXT,
    metadata_json TEXT NOT NULL DEFAULT '{}',
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_repairs_asset_date ON repairs(asset_id, performed_on);

CREATE TABLE IF NOT EXISTS meters (
    id TEXT PRIMARY KEY,
    asset_id TEXT NOT NULL REFERENCES assets(id) ON DELETE CASCADE,
    name TEXT NOT NULL,
    unit TEXT NOT NULL,
    metadata_json TEXT NOT NULL DEFAULT '{}',
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    UNIQUE(asset_id, name)
);

CREATE TABLE IF NOT EXISTS readings (
    id TEXT PRIMARY KEY,
    meter_id TEXT NOT NULL REFERENCES meters(id) ON DELETE CASCADE,
    read_on TEXT NOT NULL,
    value REAL NOT NULL,
    cost_minor INTEGER,
    currency TEXT NOT NULL,
    metadata_json TEXT NOT NULL DEFAULT '{}',
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    UNIQUE(meter_id, read_on)
);
CREATE INDEX IF NOT EXISTS idx_readings_meter_date ON readings(meter_id, read_on);
"""


_JOURNALS = ("-wal", "-shm", "-journal")
_TABLES = {"assets", "documents", "maintenance", "repairs", "meters", "readings"}


def check_destination(output: Path, database: Path | None = None, *, backup: bool = False) -> None:
    """Keep reports and new backups separate from SQLite files and journals."""
    resolved = output.resolve()
    for path in (output, resolved):
        for part in (path, *path.parents):
            if part != path and part.exists():
                break
            if part.name.rstrip(" .").lower().endswith(_JOURNALS):
                raise ValueError(f"path reserved for SQLite journal {part}")
        if any(os.path.lexists(str(path) + suffix) for suffix in _JOURNALS):
            raise ValueError(f"SQLite journals exist for {path}")
    if database is not None and resolved == database.resolve():
        raise ValueError("output path matches the source database")
    if backup:
        if os.path.lexists(output):
            raise ValueError("backup already exists. Choose a new path")
    elif resolved.is_file():
        with resolved.open("rb") as stream:
            if stream.read(16) == b"SQLite format 3\x00":
                raise ValueError("export cannot replace an SQLite database")


class Store:
    """Use one local connection and commit each write transactionally."""

    def __init__(self, path: str | Path, *, read_only: bool = False):
        self.path = Path(path)
        self.read_only = read_only
        if read_only:
            uri = self.path.resolve(strict=True).as_uri() + "?mode=ro"
            self.connection = sqlite3.connect(uri, uri=True, timeout=5.0, isolation_level=None)
        else:
            self.path.parent.mkdir(parents=True, exist_ok=True)
            self.connection = sqlite3.connect(self.path, timeout=5.0, isolation_level=None)
        self.connection.row_factory = sqlite3.Row
        self.connection.execute("PRAGMA foreign_keys = ON")
        self.connection.execute("PRAGMA busy_timeout = 5000")
        if not read_only:
            self.connection.execute("PRAGMA synchronous = FULL")
            self.connection.execute("PRAGMA journal_mode = WAL")
            self.connection.execute("PRAGMA wal_autocheckpoint = 100")
        self._transaction_depth = 0

    def initialize(self) -> None:
        current = int(self.connection.execute("PRAGMA user_version").fetchone()[0])
        if self.read_only:
            tables = {row[0] for row in self.connection.execute(
                "SELECT name FROM sqlite_master WHERE type='table'"
            )}
            if current != SCHEMA_VERSION or not _TABLES.issubset(tables):
                raise ValueError("an existing Documents database of a supported version is required")
            return
        if current > SCHEMA_VERSION:
            raise RuntimeError(
                f"database version {current} exceeds supported version {SCHEMA_VERSION}"
            )
        # executescript manages its own SQLite transaction. Every DDL command
        # is idempotent and can safely run again.
        self.connection.executescript(
            SCHEMA + f"\nPRAGMA user_version = {SCHEMA_VERSION};"
        )

    @contextmanager
    def transaction(self) -> Iterator[sqlite3.Connection]:
        """Allow nested calls without committing an outer transaction early."""
        if self._transaction_depth:
            # The caller may handle a rejected renewal inside a larger transaction.
            self.connection.execute("SAVEPOINT household_step")
            self._transaction_depth += 1
            try:
                yield self.connection
            except BaseException:
                self.connection.execute("ROLLBACK TO household_step")
                raise
            finally:
                self._transaction_depth -= 1
                self.connection.execute("RELEASE household_step")
            return

        self.connection.execute("BEGIN IMMEDIATE")
        self._transaction_depth = 1
        try:
            yield self.connection
        except Exception:
            self.connection.rollback()
            raise
        else:
            self.connection.commit()
        finally:
            self._transaction_depth = 0

    def backup(self, destination: str | Path) -> Path:
        """Publish a verified, standalone SQLite copy without replacing an existing name."""
        target = Path(destination)
        check_destination(target, self.path, backup=True)
        if self.connection.in_transaction:
            raise ValueError("finish the transaction before creating a backup")
        target.parent.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(dir=target.parent) as folder:
            staged = Path(folder) / "copy.db"
            with closing(sqlite3.connect(staged)) as copy:
                self.connection.backup(copy)
                if copy.execute("PRAGMA journal_mode=DELETE").fetchone()[0] != "delete":
                    raise RuntimeError("could not detach the backup from its journal")
            with Store(staged, read_only=True) as saved:
                if ([row[0] for row in saved.connection.execute("PRAGMA integrity_check")] != ["ok"]
                        or saved.connection.execute("PRAGMA foreign_key_check").fetchone() is not None):
                    raise RuntimeError("backup integrity check failed")
            check_destination(target, self.path, backup=True)
            os.link(staged, target)
        return target

    def close(self) -> None:
        self.connection.close()

    def __enter__(self) -> "Store":
        try:
            self.initialize()
        except Exception:
            self.close()
            raise
        return self

    def __exit__(self, exc_type, exc_value, traceback) -> None:
        self.close()
