"""Daily, weekly and monthly totals derived from journal entries."""

from datetime import date, timedelta
from typing import Dict, Iterable, Optional, Tuple

from .columns import Column
from .storage import Item


def period_bounds(period: str, anchor: date) -> Tuple[date, date]:
    if period == "day":
        return anchor, anchor
    if period == "week":
        start = anchor - timedelta(days=anchor.weekday())
        return start, start + timedelta(days=6)
    if period == "month":
        start = anchor.replace(day=1)
        if start.month == 12:
            end = date(start.year + 1, 1, 1) - timedelta(days=1)
        else:
            end = date(start.year, start.month + 1, 1) - timedelta(days=1)
        return start, end
    raise ValueError("Choose day, week or month")


def summarize(items: Iterable[Item], columns: Dict[str, Column], period: str, anchor: date) -> dict:
    start, end = period_bounds(period, anchor)
    selected = [item for item in items if item.active and start <= date.fromisoformat(item.day) <= end]
    by_code = {}
    for code, column in columns.items():
        matching = [item for item in selected if item.code == code and item.unit == column.unit]
        by_code[code] = {
            "total": sum((item.value for item in matching), 0.0) if matching else None,
            "best": max((item.value for item in matching), default=None) if column.arcade else None,
            "count": len(matching), "unit": column.unit,
        }
    return {
        "period": period, "start": start.isoformat(), "end": end.isoformat(),
        "columns": by_code, "entries": len(selected),
        "days_with_entries": len({item.day for item in selected}),
    }
