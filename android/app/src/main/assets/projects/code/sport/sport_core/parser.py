"""Parse complete English workout phrases and reject unrecognised items."""

import math
import re
from dataclasses import dataclass
from typing import Dict, List, Optional, Tuple

from .columns import Column, alias_map, normalize_words


class ParseError(ValueError):
    pass


@dataclass(frozen=True)
class ParsedItem:
    code: str
    value: float
    unit: str


@dataclass(frozen=True)
class ParsedPhrase:
    items: List[ParsedItem]
    day_offset: int = 0
    time_text: Optional[str] = None
    has_day: bool = False


_SMALL = (
    "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
    "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen",
    "seventeen", "eighteen", "nineteen",
)
_TENS = ("twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
_NUMBERS = {name: n for n, name in enumerate(_SMALL)}
for _n, _name in enumerate(_TENS, 2):
    _NUMBERS[_name] = _n * 10
    for _digit in range(1, 10):
        _NUMBERS[f"{_name} {_SMALL[_digit]}"] = _n * 10 + _digit
for _digit in range(1, 10):
    _NUMBERS[f"{_SMALL[_digit]} hundred"] = _digit * 100
_NUMBERS["one thousand"] = 1000

_WORD_NUMBER = "|".join(re.escape(s) for s in sorted(_NUMBERS, key=len, reverse=True))
_NUMBER = rf"(?:[0-9]+(?:\.[0-9]+)?|{_WORD_NUMBER})"
_TIME_UNITS = r"hours?|hrs?|h|minutes?|mins?|seconds?|secs?|s"
_DISTANCE_UNITS = r"km|kilomet(?:er|re)s?|m|met(?:er|re)s?"
_COUNT_UNITS = r"repetitions?|reps?"
_UNIT = rf"(?:{_DISTANCE_UNITS}|{_TIME_UNITS}|{_COUNT_UNITS})"
_QUANTITY = rf"(?P<number>{_NUMBER})(?:\s*(?P<unit>{_UNIT}))?"
_FIRST = re.compile(rf"{_QUANTITY}\s+(?:of\s+)?(?P<exercise>.+)")
_LAST = re.compile(rf"(?P<exercise>.+?)\s+(?:for\s+)?{_QUANTITY}")
_SETS = re.compile(rf"({_NUMBER})\s+sets?\s+of\s+(.+)")
_TIMED = re.compile(r"(?:timed|arcade)\s+(push[ -]?ups?|squats?|wall[ -]?sits?)\b")
_DURATION = re.compile(rf"({_NUMBER})\s*({_TIME_UNITS})\b")


def _number(text: str) -> float:
    if text in _NUMBERS:
        return float(_NUMBERS[text])
    try:
        return float(text)
    except ValueError as exc:
        raise ParseError(f"Unrecognised number {text!r}") from exc


def _positive(value: float, description: str) -> float:
    if not math.isfinite(value) or value <= 0:
        raise ParseError(f"{description} must be positive")
    return value


def _duration_seconds(text: str) -> float:
    """Consume the entire duration, including combinations such as 1 min 20 s."""
    total = 0.0
    remaining = text.strip()
    while remaining:
        match = _DURATION.match(remaining)
        if not match:
            raise ParseError("Include a duration such as 4 minutes or 90 seconds")
        unit = match.group(2)
        multiplier = 3600 if unit.startswith("h") else 60 if unit.startswith("m") else 1
        total += _number(match.group(1)) * multiplier
        remaining = remaining[match.end():].lstrip()
    return _positive(total, "Duration")


def _ordinary(segment: str, columns: Dict[str, Column]) -> ParsedItem:
    sets = _SETS.fullmatch(segment)
    multiplier = 1.0
    if sets:
        multiplier = _positive(_number(sets.group(1)), "Set count")
        segment = sets.group(2)
    match = _FIRST.fullmatch(segment) or _LAST.fullmatch(segment)
    if not match:
        raise ParseError(f"Specify a quantity and an exercise in {segment!r}")

    exercise = match.group("exercise")
    code = alias_map(columns).get(exercise)
    if code is None:
        raise ParseError(f"Unknown exercise {exercise!r}. Add it with column-add first")
    column = columns[code]
    value = _positive(_number(match.group("number")) * multiplier, "Quantity")
    unit = match.group("unit")
    if column.unit == "km":
        if not unit or not re.fullmatch(_DISTANCE_UNITS, unit):
            raise ParseError(f"Specify a distance for {column.name}, such as 2 km")
        if unit.startswith("m"):
            value /= 1000
    elif unit:
        if column.unit in {"sec", "min"} and re.fullmatch(_TIME_UNITS, unit):
            value = multiplier * _duration_seconds(f"{match.group('number')} {unit}")
            if column.unit == "min":
                value /= 60
        elif column.unit != "rep" or not re.fullmatch(_COUNT_UNITS, unit):
            raise ParseError(f"Expected {column.unit} for {column.name}")
    return ParsedItem(code, _positive(value, "Quantity"), column.unit)


def _segment(segment: str, columns: Dict[str, Column]) -> ParsedItem:
    segment = re.sub(r"^(?:i\s+)?(?:did|completed|log|record|add)\s+|^i\s+", "", segment)
    timed = _TIMED.match(segment)
    if timed:
        code = "timed_push_up" if timed.group(1).startswith("push") else "timed_squat"
        duration = re.sub(r"^for\s+", "", segment[timed.end():].strip())
        return ParsedItem(code, _duration_seconds(duration), "sec")
    return _ordinary(segment, columns)


def phrase_prefix(text: str) -> Tuple[str, int, Optional[str], bool]:
    """Read an optional day and local clock without inferring a time zone."""
    normalized = normalize_words(text)
    if not normalized:
        raise ParseError("Empty workout phrase")
    normalized = re.sub(r"^(?:also|then)\s+", "", normalized)
    day_offset = 0
    day = re.match(r"^(today|yesterday|(?:the )?day before yesterday)\b[,\s]*", normalized)
    if day:
        day_offset = {"today": 0, "yesterday": -1}.get(day.group(1), -2)
        normalized = normalized[day.end():]
    time_text = None
    clock = re.match(r"^(?:at )?([01]?[0-9]|2[0-3]):([0-5][0-9])\b[,\s]*", normalized)
    if clock:
        time_text = f"{int(clock.group(1)):02d}:{clock.group(2)}"
        normalized = normalized[clock.end():]
    return normalized, day_offset, time_text, day is not None


def parse_phrase(text: str, columns: Dict[str, Column]) -> ParsedPhrase:
    """Parse all items before updating the journal. Try 10 burpees and 2 km walking."""
    normalized, day_offset, time_text, has_day = phrase_prefix(text)
    if not normalized:
        raise ParseError("Add an exercise after the date and time")
    normalized = normalized.removesuffix(".").rstrip()
    # Do not silently interpret an English thousands separator as a decimal point.
    normalized = re.sub(
        r"(?<![0-9.,])[1-9][0-9]{0,2}(?:,[0-9]{3})+(?![0-9]|,[0-9])",
        lambda m: m.group().replace(",", ""),
        normalized,
    )
    if re.search(r"[0-9],[0-9]", normalized):
        raise ParseError("Use a decimal point or group thousands as in 1,000 m")
    normalized = re.sub(r"\b(" + "|".join(_TENS) + r")-(?=[a-z])", r"\1 ", normalized)
    normalized = re.sub(r"\bhalf an hour\b", "30 minutes", normalized)
    normalized = re.sub(
        rf"\b({_NUMBER}) and a half\b",
        lambda m: str(_number(m.group(1)) + 0.5),
        normalized,
    )
    normalized = re.sub(
        rf"(?<![.0-9])\b([0-9]+|{_WORD_NUMBER}) point ({'|'.join(_SMALL[:10])})\b",
        lambda m: f"{int(_number(m.group(1)))}.{_NUMBERS[m.group(2)]}",
        normalized,
    )
    # A pause before a timed duration or between its components is part of the same item.
    normalized = re.sub(r"(" + _TIMED.pattern + r")\s*,\s*", r"\1 ", normalized)
    normalized = re.sub(
        rf"(?P<unit>hours?|hrs?|h|minutes?|mins?)\b(?:\s*,\s*|\s+and\s+)"
        rf"(?={_NUMBER}\s*(?:minutes?|mins?|seconds?|secs?|s)\b)",
        r"\g<unit> ", normalized,
    )
    pieces = re.split(r"\s*[,;]\s*(?:(?:and|then)\s+)?|\s+(?:and then|and|then|also)\s+", normalized)
    if not all(pieces):
        raise ParseError("Missing exercise between separators")
    return ParsedPhrase([_segment(piece, columns) for piece in pieces], day_offset, time_text, has_day)
