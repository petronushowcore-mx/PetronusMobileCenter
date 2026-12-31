from __future__ import annotations

import calendar
import hashlib
import json
import math
import re
from contextlib import contextmanager
from datetime import date, datetime, time, timedelta, timezone
from decimal import Decimal, InvalidOperation
from pathlib import Path
from tempfile import NamedTemporaryFile
from typing import Any
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from .export_paths import check_output

AmountError = ValueError


def normalize_text(value: str) -> str:
    return " ".join(value.strip().casefold().split())


def parse_timezone(value: str):
    value = value.strip()
    if value in {"Z", "z"}:
        return timezone.utc
    match = re.fullmatch(r"([+-])(\d{2}):(\d{2})", value)
    if match:
        hours, minutes = int(match.group(2)), int(match.group(3))
        if hours > 23 or minutes > 59:
            raise ValueError(f"Invalid time zone offset {value}")
        delta = timedelta(hours=hours, minutes=minutes)
        if match.group(1) == "-":
            delta = -delta
        return timezone(delta, name=value)
    try:
        return ZoneInfo(value)
    except ZoneInfoNotFoundError as exc:
        raise ValueError(
            f"Time zone {value!r} is unavailable. Use a fixed offset such as +01:00"
        ) from exc


def parse_datetime(value: str, date_format: str, tz) -> datetime:
    parsed = datetime.strptime(value.strip(), date_format)
    if parsed.tzinfo is None:
        parsed = parsed.replace(tzinfo=tz)
    return parsed


def midnight(value: date, tz) -> str:
    return datetime.combine(value, time.min, tzinfo=tz).isoformat()


def local_date(iso_value: str, tz) -> date:
    parsed = datetime.fromisoformat(iso_value)
    if parsed.tzinfo is None:
        raise ValueError("Database contains a date without a time zone")
    return parsed.astimezone(tz).date()


def amount_separators(decimal: str, thousands: str | None) -> tuple[str, str]:
    group = " " if thousands is None else thousands.replace("\u00a0", " ")
    if len(decimal) != 1 or decimal.isspace() or len(group) > 1 or decimal == group:
        raise AmountError("Invalid decimal or thousands separator")
    if any(c.isdigit() or c in '+-"\r\n\x00' for c in decimal + group):
        raise AmountError("Invalid decimal or thousands separator")
    return decimal, group


def parse_amount(value: Any, decimal_separator: str = ".", thousands_separator: str | None = None) -> Decimal:
    text = str(value).strip().replace("\u00a0", " ")
    decimal, group = amount_separators(decimal_separator, thousands_separator)
    integer = r"\d+"
    if group:
        integer = rf"(?:\d+|\d{{1,3}}(?:{re.escape(group)}\d{{3}})+)"
    point = re.escape(decimal)
    if not re.fullmatch(rf"[+-]?(?:{integer}(?:{point}\d*)?|{point}\d+)", text):
        raise AmountError("Invalid amount or digit grouping")
    if group:
        text = text.replace(group, "")
    text = text.replace(decimal, ".")
    try:
        result = Decimal(text)
    except InvalidOperation as exc:
        raise AmountError("Invalid amount") from exc
    if not result.is_finite():
        raise AmountError("Amount must be finite")
    return result


def to_minor(value: Decimal | str | int | float) -> int:
    amount = value if isinstance(value, Decimal) else parse_amount(value)
    if not amount.is_finite() or amount.copy_abs() > Decimal("92233720368547758.07"):
        raise AmountError("Amount exceeds the SQLite integer range in minor currency units")
    # Multiplication in the current Decimal context can round away a fractional cent.
    numerator, denominator = amount.as_integer_ratio()
    minor, remainder = divmod(numerator * 100, denominator)
    if remainder:
        raise AmountError("Amounts support at most two decimal places")
    return minor


def minor_number(value: int) -> int | float:
    if value % 100 == 0:
        return value // 100
    return float(Decimal(value) / Decimal(100))


def minor_text(value: int) -> str:
    return f"{Decimal(value) / Decimal(100):.2f}"


def median(values: list[int]) -> float:
    if not values:
        raise ValueError("Cannot find the median of an empty list")
    ordered = sorted(values)
    middle = len(ordered) // 2
    if len(ordered) % 2:
        return float(ordered[middle])
    return (ordered[middle - 1] + ordered[middle]) / 2


def month_bounds(month: str) -> tuple[date, date]:
    if not isinstance(month, str) or not re.fullmatch(r"[0-9]{4}-[0-9]{2}", month):
        raise ValueError("Use YYYY-MM for the month")
    try:
        year, number = (int(part) for part in month.split("-"))
        first = date(year, number, 1)
    except (ValueError, TypeError) as exc:
        raise ValueError("Use YYYY-MM for the month") from exc
    last = date(year, number, calendar.monthrange(year, number)[1])
    return first, last


def safe_due_date(month: str, due_day: int) -> date:
    first, last = month_bounds(month)
    if not 1 <= due_day <= 31:
        raise ValueError("Due day must be between 1 and 31")
    return date(first.year, first.month, min(due_day, last.day))


def stable_hash(*parts: str) -> str:
    digest = hashlib.sha256()
    for part in parts:
        digest.update(part.encode("utf-8"))
        digest.update(b"\0")
    return digest.hexdigest()


def canonical_json(value: Any) -> str:
    return json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":"), allow_nan=False)


@contextmanager
def atomic_text_output(path: str | Path):
    """Publish output only after successfully writing and closing the file."""
    check_output(path)
    target = Path(path)
    target.parent.mkdir(parents=True, exist_ok=True)
    stream = NamedTemporaryFile("w", dir=target.parent, encoding="utf-8", newline="\n", delete=False)
    temporary = Path(stream.name)
    try:
        with stream:
            yield stream
        temporary.replace(target)
    finally:
        temporary.unlink(missing_ok=True)


def write_json(path: str | Path, value: Any) -> None:
    with atomic_text_output(path) as handle:
        handle.write(json.dumps(value, ensure_ascii=False, indent=2, allow_nan=False) + "\n")


def finite_number(value: float) -> float:
    if not math.isfinite(value):
        raise ValueError("Metric value must be finite")
    return value
