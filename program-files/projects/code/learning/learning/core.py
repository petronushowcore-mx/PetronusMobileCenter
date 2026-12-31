"""Learning logic with human-readable JSON storage."""

from __future__ import annotations

import json
import math
import sqlite3
import tempfile
import uuid
from contextlib import closing, contextmanager
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any, Callable, Iterable

from .export_paths import check_output

SCHEMA_VERSION = "1.0"
SOURCE = "learning"
DOMAIN = "learning"
SKILL_SCALE = 5
STAGNATION_DAYS = 14


def parse_datetime(value: str) -> datetime:
    """Parse ISO 8601 with an explicit time zone."""
    parsed = datetime.fromisoformat(value.replace("Z", "+00:00"))
    if parsed.tzinfo is None or parsed.utcoffset() is None:
        raise ValueError("include a time zone such as +01:00 or Z")
    return parsed


def iso(value: datetime) -> str:
    if value.tzinfo is None or value.utcoffset() is None:
        raise ValueError("cannot save a timestamp without a time zone")
    return value.isoformat()


def utc_now() -> datetime:
    return datetime.now(timezone.utc)


def new_id(prefix: str) -> str:
    return f"{prefix}-{uuid.uuid4().hex}"


def _checked_id(value: str, prefix: str = "") -> str:
    if not isinstance(value, str) or not value or value != value.strip():
        raise ValueError(f"id must be a nonempty string without surrounding spaces, got {value!r}")
    if prefix and len(f"{prefix}:{value}") > 512:
        raise ValueError(f"id including the {prefix} prefix exceeds 512 characters")
    return value


def _skills(value: str | Iterable[str] | None) -> list[str]:
    if value is None:
        return []
    items = value.split(",") if isinstance(value, str) else value
    return sorted({item.strip() for item in items if item.strip()})


def initial_state() -> dict[str, Any]:
    return {
        "schema_version": SCHEMA_VERSION,
        "materials": {},
        "tasks": {},
        "artifacts": {},
        "sessions": [],
        "skills": {},
        "cards": {},
        "applications": [],
    }


@contextmanager
def _atomic_text(path: Path):
    """Independent exports use separate temporary files."""
    path.parent.mkdir(parents=True, exist_ok=True)
    handle = tempfile.NamedTemporaryFile("w", dir=path.parent, encoding="utf-8", newline="\n", delete=False)
    temporary = Path(handle.name)
    try:
        with handle:
            yield handle
        temporary.replace(path)
    finally:
        temporary.unlink(missing_ok=True)


class LearningStore:
    """All changes are atomic and offline."""

    def __init__(
        self, path: str | Path, *, history_id_factory: Callable[[str, str, str], str] | None = None
    ):
        self.path = Path(path)
        self._history_id_factory = history_id_factory
        self._snapshot = self.path.read_bytes() if self.path.exists() else None
        self.data = self._decode(self._snapshot)

    def _history_id(self, prefix: str, subject: str, at: str) -> str:
        if self._history_id_factory is None:
            return new_id(prefix)
        return _checked_id(self._history_id_factory(prefix, subject, at), prefix)

    @staticmethod
    def _decode(snapshot: bytes | None) -> dict[str, Any]:
        if snapshot is None:
            return initial_state()
        data = json.loads(snapshot)
        if not isinstance(data, dict) or data.get("schema_version") != SCHEMA_VERSION:
            raise ValueError("Unsupported learning journal format")
        for field, empty in initial_state().items():
            if not isinstance(data.get(field), type(empty)):
                raise ValueError(f"Invalid journal section {field}")
        return data

    def save(self) -> None:
        self.path.parent.mkdir(parents=True, exist_ok=True)
        # SQLite provides a cross-process lock and releases it after failure.
        # The data stays in JSON. Comparison also protects two already open instances.
        try:
            with closing(sqlite3.connect(str(self.path) + ".lock")) as lock:
                lock.execute("BEGIN IMMEDIATE")
                current = self.path.read_bytes() if self.path.exists() else None
                if current != self._snapshot:
                    self._snapshot = current
                    raise ValueError("Another process changed the journal. Retry the operation")
                text = json.dumps(self.data, ensure_ascii=False, indent=2, sort_keys=True, allow_nan=False) + "\n"
                with _atomic_text(self.path) as handle:
                    handle.write(text)
                self._snapshot = text.encode("utf-8")
        except Exception:
            self.data = self._decode(self._snapshot)
            raise

    def _material(self, material_id: str) -> dict[str, Any]:
        try:
            return self.data["materials"][material_id]
        except KeyError as exc:
            raise ValueError(f"material {material_id} not found") from exc

    def _skill(self, name: str) -> dict[str, Any]:
        return self.data["skills"].setdefault(name, {"level": 0, "history": []})

    def add_material(
        self,
        material_id: str,
        title: str,
        material_type: str,
        skills: str | Iterable[str] | None = None,
        total_pages: int | None = None,
        url: str | None = None,
        at: str | None = None,
    ) -> dict[str, Any]:
        if material_type not in {"course", "book", "article"}:
            raise ValueError("use course, book or article as material type")
        _checked_id(material_id, "material")
        if not title.strip():
            raise ValueError("material ID and title are required")
        if material_id in self.data["materials"]:
            raise ValueError(f"material {material_id} already exists")
        if total_pages is not None and (type(total_pages) is not int or total_pages < 0):
            raise ValueError("page count cannot be negative")
        created_at = iso(parse_datetime(at)) if at else iso(utc_now())
        item = {
            "id": material_id,
            "title": title.strip(),
            "type": material_type,
            "skills": _skills(skills),
            "total_pages": total_pages,
            "url": url,
            "created_at": created_at,
        }
        self.data["materials"][material_id] = item
        for skill in item["skills"]:
            self._skill(skill)
        self.save()
        return item

    def log_session(
        self,
        material_id: str,
        minutes: int,
        at: str,
        pages: int = 0,
        notes: str = "",
        session_id: str | None = None,
    ) -> dict[str, Any]:
        self._material(material_id)
        if type(minutes) is not int or type(pages) is not int or minutes <= 0 or pages < 0:
            raise ValueError("minutes must be positive and pages nonnegative")
        item = {
            "id": new_id("session") if session_id is None else _checked_id(session_id, "session"),
            "material_id": material_id,
            "minutes": minutes,
            "pages": pages,
            "notes": notes,
            "at": iso(parse_datetime(at)),
        }
        if any(old["id"] == item["id"] for old in self.data["sessions"]):
            raise ValueError(f"session {item['id']} already exists")
        self.data["sessions"].append(item)
        self.save()
        return item

    def add_task(
        self,
        task_id: str,
        title: str,
        material_id: str,
        skills: str | Iterable[str] | None = None,
        at: str | None = None,
    ) -> dict[str, Any]:
        material = self._material(material_id)
        _checked_id(task_id)
        if not title.strip():
            raise ValueError("task ID and title are required")
        if task_id in self.data["tasks"]:
            raise ValueError(f"practice task {task_id} already exists")
        item = {
            "id": task_id,
            "title": title,
            "material_id": material_id,
            "skills": _skills(skills) or material["skills"],
            "created_at": iso(parse_datetime(at)) if at else iso(utc_now()),
            "completed_at": None,
            "artifact_id": None,
        }
        self.data["tasks"][task_id] = item
        for skill in item["skills"]:
            self._skill(skill)
        self.save()
        return item

    def complete_task(
        self,
        task_id: str,
        artifact_id: str,
        artifact_title: str,
        at: str,
        uri: str | None = None,
        description: str = "",
    ) -> dict[str, Any]:
        try:
            task = self.data["tasks"][task_id]
        except KeyError as exc:
            raise ValueError(f"task {task_id} not found") from exc
        if task["completed_at"] is not None:
            raise ValueError(f"task {task_id} already completed")
        _checked_id(artifact_id, "artifact")
        if not artifact_title.strip():
            raise ValueError("artifact ID and title are required")
        if artifact_id in self.data["artifacts"]:
            raise ValueError(f"artifact {artifact_id} already exists")
        completed_at = iso(parse_datetime(at))
        artifact = {
            "id": artifact_id,
            "title": artifact_title,
            "uri": uri,
            "description": description,
            "created_at": completed_at,
            "task_id": task_id,
            "skills": task["skills"],
        }
        self.data["artifacts"][artifact_id] = artifact
        task["completed_at"] = completed_at
        task["artifact_id"] = artifact_id
        self.save()
        return artifact

    def _source_kinds(self, key: str) -> list[str]:
        return [kind for kind in ("task", "artifact") if key in self.data[kind + "s"]]

    def confirm_skill(self, skill: str, level: int, evidence: str, at: str, source_id: str | None = None) -> dict[str, Any]:
        if not skill.strip():
            raise ValueError("skill name is required")
        if type(level) is not int or not 0 <= level <= SKILL_SCALE:
            raise ValueError(f"skill level must be between 0 and {SKILL_SCALE}")
        if not evidence.strip():
            raise ValueError("skill confirmation requires an explanation of the evidence")
        item = {
            "id": self._history_id("confirmation", skill, at),
            "skill": skill,
            "level": level,
            "evidence": evidence.strip(),
            "source_id": source_id,
            "at": iso(parse_datetime(at)),
        }
        if source_id is not None:
            _checked_id(source_id)
            kinds = self._source_kinds(source_id)
            if not kinds:
                raise ValueError(f"no task or artifact found for {source_id}")
            if len(kinds) > 1:
                raise ValueError(f"a task and an artifact share ID {source_id}")
            item["source_kind"] = kinds[0]
        target = self._skill(skill)
        target["history"].append(item)
        target["level"] = self._latest_level(target["history"])
        self.save()
        return item

    def add_card(
        self,
        card_id: str,
        prompt: str,
        answer: str,
        skill: str,
        at: str,
    ) -> dict[str, Any]:
        _checked_id(card_id)
        if not skill.strip():
            raise ValueError("card ID and skill name are required")
        if card_id in self.data["cards"]:
            raise ValueError(f"card {card_id} already exists")
        if not prompt.strip() or not answer.strip():
            raise ValueError("card prompt and answer are required")
        created_at = parse_datetime(at)
        item = {
            "id": card_id,
            "prompt": prompt,
            "answer": answer,
            "skill": skill,
            "created_at": iso(created_at),
            "due_at": iso(created_at),
            "interval_days": 0,
            "repetitions": 0,
            "ease": 2.5,
            "reviews": [],
        }
        self.data["cards"][card_id] = item
        self._skill(skill)
        self.save()
        return item

    def review_card(self, card_id: str, quality: int, at: str) -> dict[str, Any]:
        """SM-2 ratings 0 to 2 repeat the next day. Ratings 3 to 5 use one day, six days, then interval times ease."""
        try:
            card = self.data["cards"][card_id]
        except KeyError as exc:
            raise ValueError(f"card {card_id} not found") from exc
        if type(quality) is not int or not 0 <= quality <= 5:
            raise ValueError("answer quality must be between 0 and 5")
        reviewed_at = parse_datetime(at)
        if reviewed_at < parse_datetime(card["created_at"]):
            raise ValueError("review cannot precede card creation")
        review = {
            "id": self._history_id("review", card_id, at),
            "card_id": card_id,
            "quality": quality,
            "at": iso(reviewed_at),
        }
        rebuilt = self._scheduled_card({**card, "reviews": [*card["reviews"], review]})
        card.update(rebuilt)
        saved = next(item for item in card["reviews"] if item["id"] == review["id"])
        self.save()
        return saved

    @staticmethod
    def _apply_review(card: dict[str, Any], review: dict[str, Any]) -> None:
        quality = review["quality"]
        reviewed_at = parse_datetime(review["at"])
        if quality < 3:
            card["repetitions"] = 0
            interval = 1
        else:
            card["repetitions"] += 1
            if card["repetitions"] == 1:
                interval = 1
            elif card["repetitions"] == 2:
                interval = 6
            else:
                interval = max(1, round(card["interval_days"] * card["ease"]))
            card["ease"] = max(
                1.3,
                card["ease"] + 0.1 - (5 - quality) * (0.08 + (5 - quality) * 0.02),
            )
        card["interval_days"] = interval
        card["due_at"] = iso(reviewed_at + timedelta(days=interval))
        review.update(interval_days=interval, ease=round(card["ease"], 4))
        card["reviews"].append(review)

    @classmethod
    def _scheduled_card(cls, original: dict[str, Any], now: datetime | None = None) -> dict[str, Any]:
        card = dict(original, reviews=[], repetitions=0, interval_days=0, ease=2.5,
                    due_at=original["created_at"])
        # Stable ordering keeps the order of answers at the same instant.
        for review in sorted(original["reviews"], key=lambda r: parse_datetime(r["at"])):
            if now is not None and parse_datetime(review["at"]) > now:
                break
            cls._apply_review(card, review.copy())
        return card

    def cards_at(self, now: datetime) -> list[dict[str, Any]]:
        return [self._scheduled_card(card, now) for card in self.data["cards"].values()
                if parse_datetime(card["created_at"]) <= now]

    def apply_skill(
        self,
        skill: str,
        project: str,
        artifact_id: str,
        at: str,
        note: str = "",
        application_id: str | None = None,
    ) -> dict[str, Any]:
        if skill not in self.data["skills"]:
            raise ValueError(f"skill {skill} not found")
        if artifact_id not in self.data["artifacts"]:
            raise ValueError(f"artifact {artifact_id} not found")
        if not project.strip():
            raise ValueError("project name is required")
        item = {
            "id": new_id("application") if application_id is None else _checked_id(application_id, "application"),
            "skill": skill,
            "project": project.strip(),
            "artifact_id": artifact_id,
            "note": note,
            "at": iso(parse_datetime(at)),
        }
        if any(old["id"] == item["id"] for old in self.data["applications"]):
            raise ValueError(f"application {item['id']} already exists")
        self.data["applications"].append(item)
        self.save()
        return item

    def _as_of(self, now: datetime) -> dict[str, Any]:
        """Project the journal at an inclusive instant without changing the saved state."""
        def visible(item, key="at"):
            return parse_datetime(item[key]) <= now

        materials = {k: item for k, item in self.data["materials"].items()
                     if visible(item, "created_at")}
        sessions = [s for s in self.data["sessions"] if visible(s) and s["material_id"] in materials]
        tasks = {}
        artifacts = {}
        for key, task in self.data["tasks"].items():
            if task["material_id"] not in materials or not visible(task, "created_at"):
                continue
            if task["completed_at"] and visible(task, "completed_at"):
                artifact_id = task["artifact_id"]
                artifacts[artifact_id] = self.data["artifacts"][artifact_id]
                tasks[key] = task
            else:
                tasks[key] = dict(task, completed_at=None, artifact_id=None)
        applications = [item for item in self.data["applications"]
                        if visible(item) and item["artifact_id"] in artifacts]
        cards = {card["id"]: card for card in self.cards_at(now)}
        known = {name for items in (materials, tasks) for item in items.values() for name in item["skills"]}
        known.update(card["skill"] for card in cards.values())
        known.update(item["skill"] for item in applications)
        skills = {}
        def confirmation_visible(item: dict[str, Any]) -> bool:
            if not visible(item):
                return False
            key = item.get("source_id")
            if key is None:
                return True
            if not isinstance(key, str):
                return False
            kind = item.get("source_kind")
            # If a legacy untyped link matches two sources, wait for both.
            kinds = [kind] if kind is not None else self._source_kinds(key)
            sources = {"task": tasks, "artifact": artifacts}
            return bool(kinds) and all(k in sources and key in sources[k] for k in kinds)

        for name, skill in self.data["skills"].items():
            history = [item for item in skill["history"] if confirmation_visible(item)]
            if history or name in known:
                skills[name] = {"history": history, "level": self._latest_level(history)}
        return dict(materials=materials, sessions=sessions, tasks=tasks, artifacts=artifacts,
                    applications=applications, cards=cards, skills=skills)

    @staticmethod
    def _latest_level(history: list[dict[str, Any]]) -> int:
        if not history:
            return 0
        # A tie is resolved by the order of confirmation, not the UUID.
        return max(reversed(history), key=lambda item: parse_datetime(item["at"]))["level"]

    def summary(self, at: str) -> dict[str, Any]:
        now = parse_datetime(at)
        return self._summary(self._as_of(now), now)

    @staticmethod
    def _summary(data: dict[str, Any], now: datetime) -> dict[str, Any]:
        sessions = data["sessions"]
        tasks = list(data["tasks"].values())
        completed = [task for task in tasks if task["completed_at"]]
        skills = data["skills"]
        confirmations = [item for skill in skills.values() for item in skill["history"]]
        reviews = [review for card in data["cards"].values() for review in card["reviews"]]
        successful_reviews = [review for review in reviews if review["quality"] >= 3]
        overdue = [card for card in data["cards"].values() if parse_datetime(card["due_at"]) <= now]
        activities = [parse_datetime(item["at"]) for item in sessions]
        activities.extend(parse_datetime(task["completed_at"]) for task in completed)
        activities.extend(parse_datetime(item["at"]) for item in data["applications"])
        activities.extend(parse_datetime(review["at"]) for review in reviews)
        # Use the same calendar for the window and streak across session time zones.
        dates = {value.astimezone(now.tzinfo).date() for value in activities}
        window_start = now.date() - timedelta(days=27)
        active_days_28 = sum(window_start <= date <= now.date() for date in dates)
        streak = 0
        cursor = now.date()
        if cursor not in dates and cursor - timedelta(days=1) in dates:
            cursor -= timedelta(days=1)
        while cursor in dates:
            streak += 1
            cursor -= timedelta(days=1)
        last_activity = max(activities) if activities else None
        inactive_days = (now - last_activity).total_seconds() / 86400 if last_activity else None

        practice = len(completed) / len(tasks) if tasks else 0.0
        mastery = sum(item["level"] for item in skills.values()) / (len(skills) * SKILL_SCALE) if skills else 0.0
        retention = len(successful_reviews) / len(reviews) if reviews else 0.0
        application = min(len(data["applications"]) / len(completed), 1.0) if completed else 0.0
        regularity = min(active_days_28 / 8, 1.0)
        progress = round(100 * (0.30 * practice + 0.25 * mastery + 0.20 * retention + 0.15 * application + 0.10 * regularity), 1)
        materials = []
        for material in data["materials"].values():
            material_sessions = [item for item in sessions if item["material_id"] == material["id"]]
            material_tasks = [task for task in tasks if task["material_id"] == material["id"]]
            materials.append({
                "id": material["id"],
                "title": material["title"],
                "type": material["type"],
                "minutes": sum(item["minutes"] for item in material_sessions),
                "pages": sum(item["pages"] for item in material_sessions),
                "tasks_completed": sum(task["completed_at"] is not None for task in material_tasks),
                "tasks_total": len(material_tasks),
            })
        return {
            "at": iso(now),
            "learning_minutes": sum(item["minutes"] for item in sessions),
            "pages_read": sum(item["pages"] for item in sessions),
            "active_days_28": active_days_28,
            "current_streak_days": streak,
            "last_activity_at": iso(last_activity) if last_activity else None,
            "inactive_days": round(inactive_days, 1) if inactive_days is not None else None,
            "materials": materials,
            "tasks_completed": len(completed),
            "tasks_total": len(tasks),
            "artifacts_created": len(data["artifacts"]),
            "skill_confirmations": len(confirmations),
            "average_skill_level": round(sum(item["level"] for item in skills.values()) / len(skills), 2) if skills else 0.0,
            "reviews_total": len(reviews),
            "review_retention_percent": round(100 * retention, 1),
            "reviews_due": len(overdue),
            "overdue_card_ids": sorted(card["id"] for card in overdue),
            "project_applications": len(data["applications"]),
            "composite_progress_percent": progress,
            "progress_components": {
                "practice": round(100 * practice, 1),
                "mastery": round(100 * mastery, 1),
                "retention": round(100 * retention, 1),
                "application": round(100 * application, 1),
                "regularity": round(100 * regularity, 1),
            },
        }

    def export_records(self, at: str) -> list[dict[str, Any]]:
        """Build core records while excluding flashcard answers."""
        now = parse_datetime(at)
        recorded_at = iso(now)
        data = self._as_of(now)
        summary = self._summary(data, now)
        records: list[dict[str, Any]] = []
        seen: set[tuple[str, str]] = set()

        def base(kind: str, external_id: str, record_type: str, title: str, occurred_at: str) -> dict[str, Any]:
            # Older journals may contain keys that differ only by a trailing space.
            prefix, _, value = external_id.partition(":")
            _checked_id(value, prefix)
            key = kind, external_id
            if key in seen:
                raise ValueError(f"Duplicate export key {external_id!r}")
            seen.add(key)
            return {
                "schema_version": SCHEMA_VERSION,
                "kind": kind,
                "source": SOURCE,
                "external_id": external_id,
                "domain": DOMAIN,
                "type": record_type,
                "title": title,
                "occurred_at": occurred_at,
                "recorded_at": recorded_at,
            }

        for item in data["materials"].values():
            record = base("entity", f"material:{item['id']}", f"learning_{item['type']}", item["title"], item["created_at"])
            record.update({"entity_ids": [f"material:{item['id']}"], "tags": item["skills"], "status": "active", "payload": {"material_type": item["type"], "skills": item["skills"], "total_pages": item["total_pages"]}})
            if item["url"]:
                record["url"] = item["url"]
            records.append(record)

        # A late entry keeps its original timestamp. Only the availability of its
        # supporting objects can delay when it appears in a historical view.
        tasks_at: dict[str, datetime] = {}
        results_at: dict[str, datetime] = {}
        for task in data["tasks"].values():
            material = data["materials"][task["material_id"]]
            start = max(parse_datetime(material["created_at"]), parse_datetime(task["created_at"]))
            tasks_at[task["id"]] = start
            if task["completed_at"]:
                result_id = task["artifact_id"]
                results_at[result_id] = max(start, parse_datetime(task["completed_at"]),
                                            parse_datetime(data["artifacts"][result_id]["created_at"]))

        def available(row: dict[str, Any], since: datetime, kind: str | None = None) -> None:
            occurred = parse_datetime(row["occurred_at"])
            if kind is not None:
                row["payload"]["source_kind"] = kind
            if kind is not None or since > occurred:
                row["payload"]["available_at"] = iso(max(occurred, since))

        for item in data["sessions"]:
            material = data["materials"][item["material_id"]]
            record = base("event", f"session:{item['id']}", "study_session", f"Study session · {material['title']}", item["at"])
            record.update({"entity_ids": [f"material:{item['material_id']}"], "tags": material["skills"], "payload": {"minutes": item["minutes"], "pages": item["pages"], "notes": item["notes"]}})
            available(record, parse_datetime(material["created_at"]))
            records.append(record)

        for task in data["tasks"].values():
            if not task["completed_at"]:
                continue
            artifact = data["artifacts"][task["artifact_id"]]
            record = base("event", f"artifact:{artifact['id']}", "practice_result", f"Artifact · {artifact['title']}", artifact["created_at"])
            record.update({"summary": artifact["description"], "entity_ids": [f"material:{task['material_id']}", f"artifact:{artifact['id']}"], "tags": artifact["skills"], "status": "completed", "payload": {"task_id": task["id"], "artifact_id": artifact["id"], "uri": artifact["uri"], "skills": artifact["skills"]}})
            available(record, results_at[artifact["id"]])
            records.append(record)

        for skill_name, skill in data["skills"].items():
            for confirmation in skill["history"]:
                record = base("event", f"confirmation:{confirmation['id']}", "skill_confirmation", f"{skill_name} at level {confirmation['level']}", confirmation["at"])
                record.update({"entity_ids": [f"skill:{skill_name}"], "tags": [skill_name], "status": "confirmed", "payload": {"skill": skill_name, "level": confirmation["level"], "scale": SKILL_SCALE, "evidence": confirmation["evidence"], "source_id": confirmation["source_id"]}})
                key = confirmation.get("source_id")
                if key is not None:
                    # Older journals can contain the same ID in both collections.
                    declared = confirmation.get("source_kind")
                    kinds = [declared] if declared else self._source_kinds(key)
                    start = max((tasks_at if k == "task" else results_at)[key] for k in kinds)
                    available(record, start, kinds[0] if len(kinds) == 1 else "ambiguous")
                    if not declared and len(kinds) == 1:
                        record["payload"]["source_inferred"] = True
                records.append(record)

        for card in data["cards"].values():
            for index, review in enumerate(card["reviews"], start=1):
                record = base("event", f"review:{review['id']}", "spaced_repetition_review", f"Review · {card['prompt']}", review["at"])
                due = parse_datetime(review["at"]) + timedelta(days=review["interval_days"])
                record.update({
                    "entity_ids": [f"card:{card['id']}", f"skill:{card['skill']}"],
                    "tags": [card["skill"]],
                    "due_at": iso(due),
                    "payload": {"review_index": index, "quality": review["quality"], "interval_days": review["interval_days"], "ease": review["ease"]},
                })
                records.append(record)

        for application in data["applications"]:
            record = base("event", f"application:{application['id']}", "real_project_application", f"Applying {application['skill']} in {application['project']}", application["at"])
            record.update({"summary": application["note"], "entity_ids": [f"skill:{application['skill']}", f"artifact:{application['artifact_id']}"], "tags": list(dict.fromkeys([application["skill"], "real-project"])), "status": "applied", "payload": {"skill": application["skill"], "project": application["project"], "artifact_id": application["artifact_id"]}})
            available(record, results_at[application["artifact_id"]])
            records.append(record)

        metric_units = {
            "learning_minutes": "minute",
            "active_days_28": "day",
            "current_streak_days": "day",
            "tasks_completed": "count",
            "artifacts_created": "count",
            "skill_confirmations": "count",
            "average_skill_level": "level",
            "review_retention_percent": "percent",
            "reviews_due": "count",
            "project_applications": "count",
            "composite_progress_percent": "percent",
        }
        snapshot_day = now.date().isoformat()
        for name, unit in metric_units.items():
            value = summary[name]
            if not isinstance(value, (int, float)) or not math.isfinite(value):
                raise ValueError(f"metric {name} must be finite")
            record = base("metric", f"metric:{name}:{snapshot_day}", name, name.replace("_", " "), recorded_at)
            record.update({"value": value, "unit": unit, "payload": {"snapshot_day": snapshot_day}})
            records.append(record)

        if summary["reviews_due"]:
            record = base("observation", f"attention:overdue-reviews:{snapshot_day}", "overdue_reviews", f"Reviews due · {summary['reviews_due']}", recorded_at)
            level = "high" if summary["reviews_due"] >= 5 else "medium"
            record.update({"status": "attention", "entity_ids": [f"card:{card_id}" for card_id in summary["overdue_card_ids"]], "attention": {"level": level, "reason": f"Cards due for review · {summary['reviews_due']}", "change": f"+{summary['reviews_due']} due for review", "action": "Review the card and rate the answer from 0 to 5"}, "payload": {"card_ids": summary["overdue_card_ids"], "count": summary["reviews_due"]}})
            records.append(record)

        last_activity = summary["last_activity_at"]
        elapsed = now - parse_datetime(last_activity) if last_activity else None
        if elapsed is None or elapsed >= timedelta(days=STAGNATION_DAYS):
            inactive_days = summary["inactive_days"]
            record = base("observation", f"attention:stagnation:{snapshot_day}", "learning_stagnation", "Learning has stalled", recorded_at)
            reason = "No learning activity recorded yet" if inactive_days is None else f"No learning activity for {elapsed.days} days"
            record.update({"status": "attention", "attention": {"level": "high" if elapsed is None or elapsed >= timedelta(days=30) else "medium", "reason": reason, "change": "no activity", "action": "Plan a short practice session and record the result"}, "payload": {"inactive_days": inactive_days, "threshold_days": STAGNATION_DAYS, "last_activity_at": summary["last_activity_at"]}})
            records.append(record)

        for record in records:
            # The synthetic tag records origin even on older entries lacking a flag.
            tags = record.get("tags", [])
            if "synthetic" in tags:
                if record["type"] == "study_session":
                    record["payload"]["skills"] = tags
                elif record["type"] == "spaced_repetition_review":
                    record["payload"]["skill"] = tags[0]
                record["tags"] = [tag for tag in tags if tag != "synthetic"]
            if self.data.get("synthetic") is True:
                record["payload"]["synthetic"] = True
                record["tags"] = [*record.get("tags", []), "synthetic"]
        records.sort(key=lambda item: (item["occurred_at"], item["kind"], item["external_id"]))
        return records


def write_jsonl(
    records: Iterable[dict[str, Any]], path: str | Path, *, source: str | Path | None = None,
) -> int:
    check_output(path, source)
    target = Path(path)
    count = 0
    with _atomic_text(target) as handle:
        for record in records:
            handle.write(json.dumps(record, ensure_ascii=False, sort_keys=True, allow_nan=False) + "\n")
            count += 1
    return count
