"""Standard workout columns and two separately timed exercises."""

from dataclasses import dataclass
from typing import Dict, Iterable, Tuple


@dataclass(frozen=True)
class Column:
    code: str
    name: str
    unit: str
    aliases: Tuple[str, ...] = ()
    arcade: bool = False


DEFAULT_COLUMNS = (
    Column("squat", "Squats", "rep", ("squat",)),
    Column("push_up", "Push-ups", "rep", ("push-up", "push up", "push ups", "pushup", "pushups")),
    Column("pull_up", "Pull-ups", "rep", ("pull-up", "pull up", "pull ups", "pullup", "pullups")),
    Column("burpee", "Burpees", "rep", ("burpee",)),
    Column("kb_lift", "Kettlebell lifts", "rep", (
        "kettlebell lift", "kettlebell", "kettlebell swing", "kettlebell swings",
        "kettlebell press", "kettlebell presses",
    )),
    Column("walking", "Walking", "km", ("walk", "walked", "stroll", "strolled")),
    Column("running", "Running", "km", ("run", "ran", "jog", "jogged", "jogging")),
    Column("lunge", "Lunges", "rep", ("lunge",)),
)

ARCADE_COLUMNS = (
    Column("timed_push_up", "Timed push-up", "sec", arcade=True),
    Column("timed_squat", "Timed wall sit", "sec", arcade=True),
)

UNIT_NAMES = {"rep": "reps", "km": "km", "sec": "s", "min": "min"}


def normalize_words(value: str) -> str:
    return " ".join(value.casefold().split())


def column_map(custom: Iterable[Column] = ()) -> Dict[str, Column]:
    columns = {column.code: column for column in DEFAULT_COLUMNS + ARCADE_COLUMNS}
    for column in custom:
        if column.code in columns:
            raise ValueError(f"Column {column.code} already exists")
        columns[column.code] = column
    return columns


def alias_map(columns: Dict[str, Column]) -> Dict[str, str]:
    result = {}
    defaults = ("burpee", "burpees")
    for column in columns.values():
        if column.arcade:
            continue
        for alias in column.aliases + (column.name,):
            key = normalize_words(alias)
            # Older journals can contain personal names that predate these defaults.
            if column.code == "burpee" and key in defaults:
                continue
            previous = result.get(key)
            if previous is not None and previous != column.code:
                raise ValueError(f"Ambiguous exercise alias {alias!r}")
            result[key] = column.code
    if "burpee" in columns and not columns["burpee"].arcade:
        for key in defaults:
            result.setdefault(key, "burpee")
    return result
