"""Small deterministic statistical helpers."""

from __future__ import annotations

import math
from statistics import median
from typing import Iterable, Optional


def percentile(values: Iterable[float], percent: float) -> Optional[float]:
    ordered = sorted(value for value in values if value is not None and math.isfinite(value))
    if not ordered:
        return None
    if len(ordered) == 1:
        return ordered[0]
    position = (len(ordered) - 1) * percent / 100.0
    lower = math.floor(position)
    upper = math.ceil(position)
    if lower == upper:
        return ordered[lower]
    fraction = position - lower
    return ordered[lower] * (1.0 - fraction) + ordered[upper] * fraction


def mad_sigma(values: list[float], center: float) -> float:
    return 1.4826 * median(abs(value - center) for value in values)


def percentile_rank(history: list[float], current: float) -> Optional[float]:
    values = [value for value in history if value is not None and math.isfinite(value)]
    if not values:
        return None
    below = sum(value < current for value in values)
    equal = sum(value == current for value in values)
    return 100.0 * (below + 0.5 * equal) / len(values)


def rounded(value: Optional[float], digits: int = 4) -> Optional[float]:
    return round(value, digits) if value is not None else None
