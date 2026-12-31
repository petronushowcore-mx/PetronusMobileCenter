"""Versioned SQLite storage for projects, goals, tasks and time."""

from __future__ import annotations

import csv
import hashlib
import json
import re
import sqlite3
import uuid
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Callable

SCHEMA_VERSION = 1
DEMO_APPLICATION_ID = int.from_bytes(b"DEMO", "big")
PROJECT_STATUSES = {"active", "on_hold", "completed", "archived"}
GOAL_STATUSES = {"active", "paused", "achieved", "cancelled"}
TASK_STATUSES = {"todo", "in_progress", "blocked", "done", "cancelled"}
OPEN_TASK_STATUSES = {"todo", "in_progress", "blocked"}


class GoalsError(ValueError):
    """User-facing input or storage error."""


def utc_now() -> datetime:
    return datetime.now(timezone.utc)


def isoformat(value: datetime) -> str:
    if value.tzinfo is None or value.utcoffset() is None:
        raise GoalsError("Timestamp requires a time zone")
    return value.isoformat(timespec="seconds")


def parse_datetime(value: str | datetime) -> datetime:
    if isinstance(value, datetime):
        parsed = value
    elif isinstance(value, str):
        text = value.strip()
        if text.endswith("Z"):
            text = text[:-1] + "+00:00"
        try:
            parsed = datetime.fromisoformat(text)
        except ValueError as exc:
            raise GoalsError(f"Invalid ISO 8601 timestamp {value}") from exc
    else:
        raise GoalsError("ISO 8601 date must be a string")
    if parsed.tzinfo is None or parsed.utcoffset() is None:
        raise GoalsError("Specify a time zone such as +01:00 or Z")
    return parsed


def _calendar_time(value: str) -> str:
    """Keep SQL precision and avoid treating an unknown local zone as UTC."""
    parsed = parse_datetime(value)
    text = value.strip()
    fraction = re.search(r"[.,]([0-9]+)(?=[Z+-])", text)
    if fraction and fraction[1][6:].strip("0"):
        raise GoalsError("timestamps support up to microsecond precision")
    seconds = parsed.utcoffset().total_seconds()
    if (seconds % 60 or not -720 * 60 <= seconds <= 840 * 60
            or re.search(r"[+-]\d{2}:?[6-9]\d(?:$|:)", text)
            or not re.search(r"(?:Z|[+-]\d{2}(?::?\d{2}(?::?00)?)?)$", text)):
        raise GoalsError("invalid time zone offset")
    try:
        parsed.astimezone(timezone.utc)
    except OverflowError as exc:
        raise GoalsError("time outside the UTC range") from exc
    stamp = parsed.isoformat()
    if re.search(r"-00(?::?00){0,2}$", text):
        return stamp[:-6] + "-00:00"
    return stamp


def _calendar_key(title: str, start: str, end: str | None) -> str:
    return hashlib.sha256(f"{title}\0{start}\0{end or ''}".encode("utf-8")).hexdigest()


def _calendar_rows(reader: csv.DictReader):
    try:
        fields = reader.fieldnames or []
        if not {"title", "start_at"}.issubset(fields):
            raise GoalsError("CSV requires title and start_at. Optional fields are end_at and id")
        if len(set(fields)) != len(fields):
            raise GoalsError("Duplicate CSV column on line 1")
        for row in reader:
            if None in row:
                raise GoalsError(f"Extra CSV field on line {reader.line_num}")
            if None in row.values():
                raise GoalsError(f"Missing CSV field on line {reader.line_num}")
            yield reader.line_num, row
    except csv.Error as exc:
        raise GoalsError(f"CSV line {reader.reader.line_num} - {exc}") from exc


def _new_id() -> str:
    return uuid.uuid4().hex


def _row(row: sqlite3.Row | None) -> dict[str, Any] | None:
    return dict(row) if row is not None else None


class GoalsStore:
    """SQLite access with transactional local writes."""

    def __init__(self, path: str | Path, *, id_factory: Callable[[], str] = _new_id):
        self._new_id = id_factory
        self.path = Path(path)
        self.path.parent.mkdir(parents=True, exist_ok=True)
        self.conn = sqlite3.connect(self.path)
        self.conn.row_factory = sqlite3.Row
        self.conn.execute("PRAGMA foreign_keys = ON")
        try:
            self.init_schema()
        except Exception:
            self.conn.close()
            raise

    @property
    def synthetic(self) -> bool:
        return self.conn.execute("PRAGMA application_id").fetchone()[0] == DEMO_APPLICATION_ID

    def close(self) -> None:
        self.conn.close()

    def __enter__(self) -> "GoalsStore":
        return self

    def __exit__(self, *_: object) -> None:
        self.close()

    def init_schema(self) -> None:
        version = self.conn.execute("PRAGMA user_version").fetchone()[0]
        if version > SCHEMA_VERSION:
            raise GoalsError(
                f"Database version {version} exceeds the supported version {SCHEMA_VERSION}"
            )
        if version == 0:
            with self.conn:
                self.conn.executescript(
                    """
                    BEGIN IMMEDIATE;
                    CREATE TABLE IF NOT EXISTS projects (
                        id TEXT PRIMARY KEY,
                        name TEXT NOT NULL,
                        status TEXT NOT NULL CHECK(status IN ('active','on_hold','completed','archived')),
                        created_at TEXT NOT NULL,
                        updated_at TEXT NOT NULL
                    );
                    CREATE TABLE IF NOT EXISTS goals (
                        id TEXT PRIMARY KEY,
                        project_id TEXT REFERENCES projects(id),
                        title TEXT NOT NULL,
                        status TEXT NOT NULL CHECK(status IN ('active','paused','achieved','cancelled')),
                        target_date TEXT,
                        created_at TEXT NOT NULL,
                        updated_at TEXT NOT NULL
                    );
                    CREATE TABLE IF NOT EXISTS tasks (
                        id TEXT PRIMARY KEY,
                        goal_id TEXT NOT NULL REFERENCES goals(id),
                        title TEXT NOT NULL,
                        status TEXT NOT NULL CHECK(status IN ('todo','in_progress','blocked','done','cancelled')),
                        next_action TEXT NOT NULL DEFAULT '',
                        due_at TEXT,
                        planned_minutes INTEGER NOT NULL DEFAULT 0 CHECK(planned_minutes >= 0),
                        actual_minutes INTEGER NOT NULL DEFAULT 0 CHECK(actual_minutes >= 0),
                        created_at TEXT NOT NULL,
                        updated_at TEXT NOT NULL,
                        last_activity_at TEXT NOT NULL,
                        completed_at TEXT
                    );
                    CREATE TABLE IF NOT EXISTS time_entries (
                        id TEXT PRIMARY KEY,
                        task_id TEXT NOT NULL REFERENCES tasks(id),
                        minutes INTEGER NOT NULL CHECK(minutes > 0),
                        occurred_at TEXT NOT NULL,
                        note TEXT NOT NULL DEFAULT '',
                        created_at TEXT NOT NULL
                    );
                    CREATE TABLE IF NOT EXISTS task_events (
                        id TEXT PRIMARY KEY,
                        task_id TEXT NOT NULL REFERENCES tasks(id),
                        event_type TEXT NOT NULL,
                        occurred_at TEXT NOT NULL,
                        payload_json TEXT NOT NULL DEFAULT '{}'
                    );
                    CREATE TABLE IF NOT EXISTS calendar_events (
                        id TEXT PRIMARY KEY,
                        source TEXT NOT NULL,
                        external_id TEXT NOT NULL,
                        title TEXT NOT NULL,
                        start_at TEXT NOT NULL,
                        end_at TEXT,
                        imported_at TEXT NOT NULL,
                        UNIQUE(source, external_id)
                    );
                    CREATE INDEX IF NOT EXISTS idx_tasks_goal ON tasks(goal_id);
                    CREATE INDEX IF NOT EXISTS idx_tasks_status ON tasks(status);
                    CREATE INDEX IF NOT EXISTS idx_tasks_due ON tasks(due_at);
                    CREATE INDEX IF NOT EXISTS idx_events_task_time ON task_events(task_id, occurred_at);
                    CREATE INDEX IF NOT EXISTS idx_events_type_time ON task_events(event_type, occurred_at);
                    CREATE INDEX IF NOT EXISTS idx_time_task ON time_entries(task_id);
                    """
                )
                # Commit schema objects and version in one transaction, even when
                # recovering an interrupted initial database setup.
                self.conn.execute(f"PRAGMA user_version = {SCHEMA_VERSION}")
        elif version < SCHEMA_VERSION:
            raise GoalsError(f"Migration from version {version} is unavailable")

    def _event(
        self,
        task_id: str,
        event_type: str,
        occurred_at: str,
        payload: dict[str, Any] | None = None,
    ) -> None:
        self.conn.execute(
            "INSERT INTO task_events(id, task_id, event_type, occurred_at, payload_json) VALUES (?,?,?,?,?)",
            (self._new_id(), task_id, event_type, occurred_at, json.dumps(payload or {}, ensure_ascii=False)),
        )

    def add_project(self, name: str, status: str = "active", *, at: datetime | None = None) -> dict[str, Any]:
        name = name.strip()
        if not name:
            raise GoalsError("Project name cannot be empty")
        self._validate(status, PROJECT_STATUSES, "project")
        now = isoformat(at or utc_now())
        item = {"id": self._new_id(), "name": name, "status": status, "created_at": now, "updated_at": now}
        with self.conn:
            self.conn.execute(
                "INSERT INTO projects(id,name,status,created_at,updated_at) VALUES (:id,:name,:status,:created_at,:updated_at)",
                item,
            )
        return item

    def update_project(self, project_id: str, *, name: str | None = None, status: str | None = None) -> dict[str, Any]:
        item = self.get("projects", project_id)
        new_name = item["name"] if name is None else name.strip()
        if not new_name:
            raise GoalsError("Project name cannot be empty")
        new_status = item["status"] if status is None else status
        self._validate(new_status, PROJECT_STATUSES, "project")
        with self.conn:
            self.conn.execute(
                "UPDATE projects SET name=?, status=?, updated_at=? WHERE id=?",
                (new_name, new_status, isoformat(utc_now()), project_id),
            )
        return self.get("projects", project_id)

    def add_goal(
        self,
        title: str,
        project_id: str | None = None,
        status: str = "active",
        target_date: str | None = None,
        *,
        at: datetime | None = None,
    ) -> dict[str, Any]:
        title = title.strip()
        if not title:
            raise GoalsError("Goal name cannot be empty")
        self._validate(status, GOAL_STATUSES, "goal")
        project_id = (project_id or "").strip() or None
        target_date = (target_date or "").strip() or None
        if project_id:
            self.get("projects", project_id)
        if target_date:
            try:
                datetime.strptime(target_date, "%Y-%m-%d")
            except ValueError as exc:
                raise GoalsError("Use YYYY-MM-DD for target_date") from exc
        now = isoformat(at or utc_now())
        item = {
            "id": self._new_id(),
            "project_id": project_id,
            "title": title,
            "status": status,
            "target_date": target_date,
            "created_at": now,
            "updated_at": now,
        }
        with self.conn:
            self.conn.execute(
                "INSERT INTO goals(id,project_id,title,status,target_date,created_at,updated_at) VALUES (:id,:project_id,:title,:status,:target_date,:created_at,:updated_at)",
                item,
            )
        return item

    def update_goal(
        self,
        goal_id: str,
        *,
        title: str | None = None,
        status: str | None = None,
        target_date: str | None = None,
    ) -> dict[str, Any]:
        item = self.get("goals", goal_id)
        new_title = item["title"] if title is None else title.strip()
        if not new_title:
            raise GoalsError("Goal name cannot be empty")
        new_status = item["status"] if status is None else status
        self._validate(new_status, GOAL_STATUSES, "goal")
        new_target = item["target_date"] if target_date is None else (target_date or None)
        if new_target:
            try:
                datetime.strptime(new_target, "%Y-%m-%d")
            except ValueError as exc:
                raise GoalsError("Use YYYY-MM-DD for target_date") from exc
        with self.conn:
            self.conn.execute(
                "UPDATE goals SET title=?, status=?, target_date=?, updated_at=? WHERE id=?",
                (new_title, new_status, new_target, isoformat(utc_now()), goal_id),
            )
        return self.get("goals", goal_id)

    def add_task(
        self,
        goal_id: str,
        title: str,
        *,
        status: str = "todo",
        next_action: str = "",
        due_at: str | datetime | None = None,
        planned_minutes: int = 0,
        at: datetime | None = None,
    ) -> dict[str, Any]:
        self.get("goals", goal_id)
        title = title.strip()
        if not title:
            raise GoalsError("Task name cannot be empty")
        self._validate(status, TASK_STATUSES, "task")
        planned = self._minutes(planned_minutes, allow_zero=True)
        due = isoformat(parse_datetime(due_at)) if due_at else None
        now = isoformat(at or utc_now())
        item = {
            "id": self._new_id(),
            "goal_id": goal_id,
            "title": title,
            "status": status,
            "next_action": next_action.strip(),
            "due_at": due,
            "planned_minutes": planned,
            "actual_minutes": 0,
            "created_at": now,
            "updated_at": now,
            "last_activity_at": now,
            "completed_at": now if status == "done" else None,
        }
        with self.conn:
            self.conn.execute(
                """INSERT INTO tasks(id,goal_id,title,status,next_action,due_at,planned_minutes,
                   actual_minutes,created_at,updated_at,last_activity_at,completed_at)
                   VALUES (:id,:goal_id,:title,:status,:next_action,:due_at,:planned_minutes,
                   :actual_minutes,:created_at,:updated_at,:last_activity_at,:completed_at)""",
                item,
            )
            self._event(item["id"], "created", now, {"status": status})
            if status == "done":
                self._event(item["id"], "completed", now)
        return item

    def update_task(
        self,
        task_id: str,
        *,
        title: str | None = None,
        status: str | None = None,
        next_action: str | None = None,
        due_at: str | datetime | None = None,
        clear_due: bool = False,
        planned_minutes: int | None = None,
        at: datetime | None = None,
    ) -> dict[str, Any]:
        item = self.get("tasks", task_id)
        new_title = item["title"] if title is None else title.strip()
        if not new_title:
            raise GoalsError("Task name cannot be empty")
        new_status = item["status"] if status is None else status
        self._validate(new_status, TASK_STATUSES, "task")
        new_action = item["next_action"] if next_action is None else next_action.strip()
        if clear_due:
            new_due = None
        elif due_at is None:
            new_due = item["due_at"]
        else:
            new_due = isoformat(parse_datetime(due_at))
        new_planned = item["planned_minutes"] if planned_minutes is None else self._minutes(planned_minutes, allow_zero=True)
        if (new_title, new_status, new_action, new_due, new_planned) == (
            item["title"], item["status"], item["next_action"], item["due_at"], item["planned_minutes"]
        ):
            return item
        now = isoformat(at or utc_now())
        completed_at = item["completed_at"]
        if new_status == "done" and item["status"] != "done":
            completed_at = now
        elif new_status != "done":
            completed_at = None
        with self.conn:
            self.conn.execute(
                """UPDATE tasks SET title=?,status=?,next_action=?,due_at=?,planned_minutes=?,
                   updated_at=CASE WHEN julianday(updated_at)<julianday(?) THEN ? ELSE updated_at END,
                   last_activity_at=CASE WHEN julianday(last_activity_at)<julianday(?) THEN ? ELSE last_activity_at END,
                   completed_at=? WHERE id=?""",
                (new_title, new_status, new_action, new_due, new_planned, now, now, now, now, completed_at, task_id),
            )
            if new_status != item["status"]:
                self._event(task_id, "status_changed", now, {"from": item["status"], "to": new_status})
                if new_status == "done":
                    self._event(task_id, "completed", now)
            if new_due != item["due_at"]:
                self._event(task_id, "due_moved", now, {"from": item["due_at"], "to": new_due})
            if new_action != item["next_action"]:
                self._event(task_id, "next_action_changed", now, {"next_action": new_action})
        return self.get("tasks", task_id)

    def log_time(
        self,
        task_id: str,
        minutes: int,
        *,
        occurred_at: str | datetime | None = None,
        note: str = "",
    ) -> dict[str, Any]:
        self.get("tasks", task_id)
        amount = self._minutes(minutes)
        moment = parse_datetime(occurred_at) if occurred_at else utc_now()
        now = isoformat(moment)
        entry_id = self._new_id()
        with self.conn:
            self.conn.execute(
                "INSERT INTO time_entries(id,task_id,minutes,occurred_at,note,created_at) VALUES (?,?,?,?,?,?)",
                (entry_id, task_id, amount, now, note.strip(), isoformat(utc_now())),
            )
            self.conn.execute(
                """UPDATE tasks SET actual_minutes=actual_minutes+?,
                       updated_at=CASE WHEN julianday(updated_at)<julianday(?) THEN ? ELSE updated_at END,
                       last_activity_at=CASE WHEN julianday(last_activity_at)<julianday(?) THEN ? ELSE last_activity_at END
                   WHERE id=?""",
                (amount, now, now, now, now, task_id),
            )
            self._event(task_id, "time_logged", now, {"minutes": amount, "time_entry_id": entry_id})
        return self.get("tasks", task_id)

    def get(self, table: str, item_id: str) -> dict[str, Any]:
        if table not in {"projects", "goals", "tasks"}:
            raise GoalsError("Unknown table")
        row = self.conn.execute(f"SELECT * FROM {table} WHERE id=?", (item_id,)).fetchone()
        if row is None:
            raise GoalsError(f"Missing object {table}/{item_id}")
        return dict(row)

    def list(self, table: str, *, status: str | None = None, goal_id: str | None = None) -> list[dict[str, Any]]:
        if table not in {"projects", "goals", "tasks"}:
            raise GoalsError("Unknown table")
        clauses: list[str] = []
        params: list[str] = []
        if status is not None:
            choices = {"projects": PROJECT_STATUSES, "goals": GOAL_STATUSES, "tasks": TASK_STATUSES}
            self._validate(status, choices[table], table)
            clauses.append("status=?")
            params.append(status)
        if goal_id:
            if table != "tasks":
                raise GoalsError("goal_id only filters tasks")
            clauses.append("goal_id=?")
            params.append(goal_id)
        where = " WHERE " + " AND ".join(clauses) if clauses else ""
        order = "julianday(created_at), rowid"
        if table == "tasks":
            order = "due_at IS NULL, julianday(due_at), " + order
        rows = self.conn.execute(f"SELECT * FROM {table}{where} ORDER BY {order}", params).fetchall()
        return [dict(row) for row in rows]

    def task_events(self) -> list[dict[str, Any]]:
        rows = self.conn.execute(
            """SELECT e.*, t.title AS task_title, t.goal_id FROM task_events e
               JOIN tasks t ON t.id=e.task_id ORDER BY julianday(e.occurred_at), e.rowid"""
        ).fetchall()
        return [dict(row) for row in rows]

    def calendar_events(self) -> list[dict[str, Any]]:
        rows = self.conn.execute("SELECT * FROM calendar_events")
        return sorted((dict(row) for row in rows), key=lambda row: (parse_datetime(row["start_at"]), row["id"]))

    def import_calendar_csv(self, path: str | Path, *, at: datetime | None = None) -> dict[str, int]:
        imported_at = isoformat(at or utc_now())
        inserted = updated = 0
        seen: dict[str, tuple[str, str, str | None]] = {}
        possible_legacy: dict[str, int] = {}
        with Path(path).open("r", encoding="utf-8-sig", newline="") as handle, self.conn:
            reader = csv.DictReader(handle, strict=True)
            for line_number, row in _calendar_rows(reader):
                title = (row["title"] or "").strip()
                if not title:
                    raise GoalsError(f"Empty title on CSV line {line_number}")
                try:
                    start = _calendar_time(row["start_at"])
                    end_text = (row.get("end_at") or "").strip()
                    end = _calendar_time(end_text) if end_text else None
                except GoalsError as exc:
                    raise GoalsError(f"CSV line {line_number} - {exc}") from exc
                if end and parse_datetime(end) < parse_datetime(start):
                    raise GoalsError(f"end_at precedes start_at on CSV line {line_number}")
                explicit = (row.get("id") or "").strip()
                external = explicit or _calendar_key(title, start, end)
                event = (title, start, end)
                if seen.setdefault(external, event) != event:
                    raise GoalsError(f"Conflicting events share an ID on CSV line {line_number}")
                existing = self.conn.execute(
                    "SELECT id,title,start_at,end_at FROM calendar_events WHERE source='csv' AND external_id=?",
                    (external,),
                ).fetchone()
                if existing:
                    if not explicit and tuple(existing)[1:] != event:
                        raise GoalsError(f"Check the event with id={external} on CSV line {line_number}")
                    self.conn.execute(
                        "UPDATE calendar_events SET title=?,start_at=?,end_at=?,imported_at=? WHERE id=?",
                        (*event, imported_at, existing["id"]),
                    )
                    updated += 1
                    continue
                if not explicit:
                    # An earlier import hashed whole seconds only. A matching
                    # old row could also be a distinct event at the exact second.
                    old_start = isoformat(parse_datetime(start))
                    old_end = isoformat(parse_datetime(end)) if end else None
                    legacy = _calendar_key(title, old_start, old_end)
                    if legacy != external and self.conn.execute(
                        "SELECT 1 FROM calendar_events WHERE source='csv' AND external_id=?", (legacy,)
                    ).fetchone():
                        possible_legacy[legacy] = line_number
                self.conn.execute(
                    "INSERT INTO calendar_events(id,source,external_id,title,start_at,end_at,imported_at) "
                    "VALUES (?,?,?,?,?,?,?)", (self._new_id(), "csv", external, *event, imported_at),
                )
                inserted += 1
            for legacy, line in possible_legacy.items():
                if legacy not in seen:
                    raise GoalsError(
                        f"CSV line {line} matches an existing event at second precision. "
                        f"Supply id={legacy} to refine it or use a new ID for a separate event."
                    )
        return {"inserted": inserted, "updated": updated}

    @staticmethod
    def _validate(value: str, allowed: set[str], label: str) -> None:
        if value not in allowed:
            raise GoalsError(f"Invalid {label} status {value}. Choose from {', '.join(sorted(allowed))}")

    @staticmethod
    def _minutes(value: int, allow_zero: bool = False) -> int:
        try:
            minutes = int(value)
        except (TypeError, ValueError) as exc:
            raise GoalsError("Minutes must be an integer") from exc
        minimum = 0 if allow_zero else 1
        if minutes < minimum:
            raise GoalsError(f"Minutes must be at least {minimum}")
        return minutes
