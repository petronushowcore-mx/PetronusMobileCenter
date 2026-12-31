"""Append-only JSONL storage and derived journal state."""

import json
import os
import re
import uuid
from collections import OrderedDict
from dataclasses import dataclass, field
from datetime import date, datetime, timedelta, timezone
from pathlib import Path
from typing import Dict, Iterable, List, Optional

from .columns import ARCADE_COLUMNS, DEFAULT_COLUMNS, Column, alias_map, column_map


class StoreError(ValueError):
    pass


def new_id() -> str:
    return uuid.uuid4().hex


def unknown_offset(value: str) -> bool:
    """ISO negative zero names an instant without confirming local time."""
    return re.search(r"-00(?::?00){0,2}(?:[.,]0+)?$", value.strip()) is not None


def check_instant(value: datetime) -> datetime:
    offset = value.utcoffset()
    if offset is None:
        raise StoreError("Time zone required")
    if not timedelta(hours=-12) <= offset <= timedelta(hours=14) or offset % timedelta(minutes=1):
        raise StoreError("Use a whole-minute offset from -12:00 to +14:00")
    try:
        value.astimezone(timezone.utc)
    except OverflowError as exc:
        raise StoreError("Timestamp outside the UTC calendar range") from exc
    return value


def parse_instant(value: str, *, local: bool = False) -> datetime:
    # fromisoformat carries +05:60 into +06:00 and can round a fractional offset to zero.
    text = value.strip()
    parsed = datetime.fromisoformat(text.replace("Z", "+00:00"))
    if parsed.tzinfo is None and local:
        parsed = parsed.astimezone()
    elif parsed.tzinfo is not None and not re.search(
            r"(?:Z|[+-]\d{2}(?::?[0-5]\d(?::?00)?)?)$", text):
        raise StoreError("Invalid time offset")
    return check_instant(parsed)


def iso(value: datetime) -> str:
    return check_instant(value).isoformat()


@dataclass
class Item:
    item_id: str
    phrase_id: str
    code: str
    value: float
    unit: str
    day: str
    occurred_at: Optional[str]
    active: bool = True
    local_time: Optional[str] = None


@dataclass
class Phrase:
    phrase_id: str
    text_raw: str
    input_day: str
    recorded_at: str
    item_ids: List[str] = field(default_factory=list)
    explicit_time: bool = False


@dataclass(frozen=True)
class WellbeingRow:
    record_id: str
    day: str
    kind: str
    value: float
    unit: str
    start_at: str = ""
    end_at: str = ""
    text: str = ""


@dataclass
class State:
    columns: Dict[str, Column] = field(default_factory=dict)
    items: "OrderedDict[str, Item]" = field(default_factory=OrderedDict)
    phrases: "OrderedDict[str, Phrase]" = field(default_factory=OrderedDict)
    removals: "OrderedDict[str, dict]" = field(default_factory=OrderedDict)
    timers: Dict[str, dict] = field(default_factory=dict)
    wellbeing_rows: "OrderedDict[str, WellbeingRow]" = field(default_factory=OrderedDict)


class EventStore:
    """One process appends events. Replaying the journal rebuilds its state."""

    def __init__(self, path):
        self.path = Path(path)
        self.events: List[dict] = []
        self.state = State(columns=column_map())
        if self.path.exists():
            with self.path.open("r", encoding="utf-8") as handle:
                for line_number, line in enumerate(handle, 1):
                    if not line.strip():
                        continue
                    try:
                        event = json.loads(line)
                        self._apply(event)
                    except (json.JSONDecodeError, KeyError, TypeError, ValueError) as exc:
                        raise StoreError(f"Corrupt event on line {line_number} - {exc}") from exc
                    self.events.append(event)

    def _append(self, event_type: str, recorded_at: datetime, payload: dict) -> dict:
        event = {
            "event_id": new_id(),
            "type": event_type,
            "recorded_at": iso(recorded_at),
            "payload": payload,
        }
        line = (json.dumps(event, ensure_ascii=False, sort_keys=True, allow_nan=False) + "\n").encode("utf-8")
        self.path.parent.mkdir(parents=True, exist_ok=True)
        try:
            self._apply(event)
            # The journal has a single writer. Roll back only its unfinished line.
            with self.path.open("ab", buffering=0) as handle:
                start = handle.tell()
                try:
                    if handle.write(line) != len(line):
                        raise OSError("Incomplete event write")
                    os.fsync(handle.fileno())
                except OSError:
                    handle.truncate(start)
                    raise
        except Exception:
            # _apply may have changed some entries before failing.
            self.state = State(columns=column_map())
            for committed in self.events:
                self._apply(committed)
            raise
        self.events.append(event)
        return event

    def _add_phrase(self, payload: dict, recorded_at: str) -> None:
        phrase_id = payload["phrase_id"]
        if phrase_id in self.state.phrases:
            raise StoreError(f"Duplicate phrase_id {phrase_id}")
        phrase = Phrase(phrase_id, payload["text_raw"], payload["input_day"], recorded_at)
        phrase.explicit_time = payload.get("explicit_time") is True
        self.state.phrases[phrase_id] = phrase
        for raw in payload["items"]:
            item_id = raw["item_id"]
            if item_id in self.state.items:
                raise StoreError(f"Duplicate item_id {item_id}")
            if raw["code"] not in self.state.columns:
                raise StoreError(f"Unknown event column {raw['code']}")
            value = float(raw["value"])
            if value <= 0:
                raise StoreError("Entry value must be positive")
            item = Item(item_id, phrase_id, raw["code"], value, raw["unit"], raw["day"],
                        raw["occurred_at"], local_time=raw.get("local_time"))
            self.state.items[item_id] = item
            phrase.item_ids.append(item_id)

    def _apply(self, event: dict) -> None:
        event_type = event["type"]
        payload = event["payload"]
        if event_type == "column_added":
            code = payload["code"]
            if code in self.state.columns:
                raise StoreError(f"Column {code} already exists")
            ordinary_count = sum(not column.arcade for column in self.state.columns.values())
            if ordinary_count >= 20:
                raise StoreError("At most 20 standard columns are allowed")
            self.state.columns[code] = Column(
                code, payload["name"], payload["unit"], tuple(payload.get("aliases", ()))
            )
        elif event_type == "phrase_added":
            self._add_phrase(payload, event["recorded_at"])
        elif event_type == "phrase_removed":
            phrase_id = payload["phrase_id"]
            if phrase_id not in self.state.phrases:
                raise StoreError("Phrase to remove does not exist")
            active_ids = []
            for item_id in payload["item_ids"]:
                item = self.state.items[item_id]
                if item.phrase_id != phrase_id:
                    raise StoreError("Entry does not belong to the phrase being removed")
                if item.active:
                    item.active = False
                    active_ids.append(item_id)
            self.state.removals[event["event_id"]] = {
                "phrase_id": phrase_id,
                "item_ids": active_ids,
                "restored": False,
                "recorded_at": event["recorded_at"],
            }
        elif event_type == "phrase_restored":
            removal = self.state.removals[payload["removal_event_id"]]
            if removal["restored"]:
                raise StoreError("Removal already undone")
            for item_id in removal["item_ids"]:
                self.state.items[item_id].active = True
            removal["restored"] = True
        elif event_type == "timer_started":
            timer_id = payload["timer_id"]
            if timer_id in self.state.timers:
                raise StoreError("Timer already running")
            if payload["code"] not in {column.code for column in ARCADE_COLUMNS}:
                raise StoreError("The timer supports the two timed exercises only")
            self.state.timers[timer_id] = payload
        elif event_type == "timer_stopped":
            timer_id = payload["timer_id"]
            if timer_id not in self.state.timers:
                raise StoreError("Timer was never started")
            self._add_phrase(payload["phrase"], event["recorded_at"])
            del self.state.timers[timer_id]
        elif event_type == "wellbeing_imported":
            for raw in payload["rows"]:
                row = WellbeingRow(**raw)
                previous = self.state.wellbeing_rows.get(row.record_id)
                if previous is not None:
                    if previous != row:
                        raise StoreError(f"Conflicting imported record {row.record_id}")
                    continue
                self.state.wellbeing_rows[row.record_id] = row
        else:
            raise StoreError(f"Unknown event type {event_type}")

    def add_column(self, code: str, name: str, unit: str, aliases: Iterable[str], at: datetime) -> None:
        if not code or not code.replace("_", "").isalnum() or not code.isascii():
            raise StoreError("Use Latin letters, digits and underscores for column codes")
        if unit not in {"rep", "km", "sec", "min"}:
            raise StoreError("Use rep, km, sec or min")
        aliases = tuple(aliases)
        if any(not isinstance(value, str) or not value.strip() for value in (name, *aliases)):
            raise StoreError("Column name and aliases cannot be empty")
        try:
            alias_map({**self.state.columns, code: Column(code, name, unit, aliases)})
        except ValueError as exc:
            raise StoreError(str(exc)) from exc
        self._append("column_added", at, {
            "code": code, "name": name, "unit": unit, "aliases": list(aliases)
        })

    def add_phrase(self, text_raw: str, parsed_items: list, input_day: date, day: date,
                   occurred_at: Optional[datetime], at: datetime, *, local_time: Optional[str] = None,
                   explicit_time: bool = False) -> Phrase:
        if explicit_time and (occurred_at is None or occurred_at.date() != day
                              or (local_time and occurred_at.strftime("%H:%M") != local_time)):
            raise StoreError("Timestamp conflicts with the workout date or time")
        phrase_id = new_id()
        timing = {"occurred_at": iso(occurred_at) if occurred_at is not None else None}
        if local_time is not None:
            timing["local_time"] = local_time
        items = [{
            "item_id": new_id(), "code": parsed.code, "value": parsed.value,
            "unit": parsed.unit, "day": day.isoformat(), **timing,
        } for parsed in parsed_items]
        self._append("phrase_added", at, {
            "phrase_id": phrase_id, "text_raw": text_raw,
            "input_day": input_day.isoformat(), "items": items,
            **({"explicit_time": True} if explicit_time else {}),
        })
        return self.state.phrases[phrase_id]

    def remove_last(self, now: datetime) -> Optional[dict]:
        today = now.date().isoformat()
        target = None
        for phrase in reversed(self.state.phrases.values()):
            if phrase.input_day != today:
                continue
            item_ids = [item_id for item_id in phrase.item_ids if self.state.items[item_id].active]
            if item_ids:
                target = (phrase, item_ids)
                break
        if target is None:
            return None
        phrase, item_ids = target
        return self._append("phrase_removed", now, {
            "phrase_id": phrase.phrase_id, "item_ids": item_ids,
        })

    def restore_last(self, now: datetime) -> Optional[dict]:
        removal_event_id = None
        for event_id, removal in reversed(self.state.removals.items()):
            if not removal["restored"] and removal["item_ids"]:
                removal_event_id = event_id
                break
        if removal_event_id is None:
            return None
        return self._append("phrase_restored", now, {"removal_event_id": removal_event_id})

    def start_timer(self, code: str, started_at: datetime) -> str:
        if code not in {column.code for column in ARCADE_COLUMNS}:
            raise StoreError("Unknown timed exercise")
        if any(timer["code"] == code for timer in self.state.timers.values()):
            raise StoreError("This exercise timer is already running")
        timer_id = new_id()
        self._append("timer_started", started_at, {
            "timer_id": timer_id, "code": code, "started_at": iso(started_at),
        })
        return timer_id

    def stop_timer(self, code: str, stopped_at: datetime) -> Phrase:
        matching = [timer for timer in self.state.timers.values() if timer["code"] == code]
        if not matching:
            raise StoreError("Start the timer for this exercise first")
        timer = matching[-1]
        started_at = parse_instant(timer["started_at"])
        if stopped_at.utcoffset() is None:
            raise StoreError("Stopping a timer requires a time zone")
        seconds = (stopped_at - started_at).total_seconds()
        if seconds <= 0:
            raise StoreError("Attempt must end after it starts")
        phrase_id = new_id()
        item = {
            "item_id": new_id(), "code": code, "value": seconds, "unit": "sec",
            "day": stopped_at.date().isoformat(), "occurred_at": iso(stopped_at),
        }
        self._append("timer_stopped", stopped_at, {
            "timer_id": timer["timer_id"],
            "phrase": {
                "phrase_id": phrase_id,
                "text_raw": f"timer {code} · {seconds:g} s",
                "input_day": stopped_at.date().isoformat(),
                "items": [item],
            },
        })
        return self.state.phrases[phrase_id]

    def add_wellbeing_rows(self, rows: List[dict], at: datetime):
        """Append a batch, skipping previously imported identical CSV rows."""
        seen = set(self.state.wellbeing_rows)
        new_rows = []
        skipped = 0
        for row in rows:
            if row["record_id"] in seen:
                skipped += 1
                continue
            seen.add(row["record_id"])
            new_rows.append(row)
        if new_rows:
            self._append("wellbeing_imported", at, {"rows": new_rows})
        return len(new_rows), skipped

    def active_items(self) -> List[Item]:
        return [item for item in self.state.items.values() if item.active]
