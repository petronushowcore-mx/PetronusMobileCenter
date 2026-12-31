"""Internal models. Keep coordinates in the local process only."""

from __future__ import annotations

from dataclasses import dataclass, field
from datetime import datetime
from typing import Optional


@dataclass(frozen=True)
class Point:
    timestamp: datetime
    lat: float
    lon: float
    trip_id: Optional[str] = None
    speed_mps: Optional[float] = None
    accuracy_m: float = 5.0
    maxspeed_kmh: Optional[float] = None
    segment_id: Optional[str] = None
    not_driver: bool = False
    mock: bool = False
    source: str = "import"
    line_group: tuple[str, int] = field(default=("", 0), repr=False)


@dataclass
class Trip:
    trip_id: str
    points: list[Point]
    speeds: list[float]
    cumulative_m: list[float]
    distance_m: float
    duration_s: float
    moving_time_s: float
    stopped_time_s: float
    gap_total_s: float
    gap_arcs: list[tuple[float, float]]
    quality: float
    stop_count: int
    not_driver: bool
    style: dict = field(default_factory=dict)

    @property
    def started_at(self) -> datetime:
        return self.points[0].timestamp

    @property
    def ended_at(self) -> datetime:
        return self.points[-1].timestamp

    def summary(self) -> dict:
        return {
            "trip_id": self.trip_id,
            "started_at": self.started_at.isoformat(),
            "ended_at": self.ended_at.isoformat(),
            "distance_m": round(self.distance_m, 3),
            "duration_s": round(self.duration_s, 3),
            "moving_time_s": round(self.moving_time_s, 3),
            "stopped_time_s": round(self.stopped_time_s, 3),
            "gap_total_s": round(self.gap_total_s, 3),
            "point_count": len(self.points),
            "quality": round(self.quality, 4),
            "stop_count": self.stop_count,
            "not_driver": self.not_driver,
            "mean_speed_mps": round(self.distance_m / self.moving_time_s, 4)
            if self.moving_time_s > 0
            else None,
            "max_speed_mps": round(max(self.speeds), 4) if self.speeds else None,
            "style": self.style,
        }


@dataclass
class SegmentPass:
    route_index: int
    segment_index: int
    trip_id: str
    started_at: datetime
    bucket: int
    travel_time_s: float
    length_m: float
    mean_speed_mps: float

    def summary(self) -> dict:
        return {
            "route_index": self.route_index,
            "segment_index": self.segment_index,
            "trip_id": self.trip_id,
            "started_at": self.started_at.isoformat(),
            "bucket": self.bucket,
            "travel_time_s": round(self.travel_time_s, 4),
            "length_m": round(self.length_m, 4),
            "mean_speed_mps": round(self.mean_speed_mps, 4),
        }
