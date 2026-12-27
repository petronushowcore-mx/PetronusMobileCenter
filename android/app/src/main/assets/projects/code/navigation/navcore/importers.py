"""Import local CSV and GeoJSON files offline using the standard library."""

from __future__ import annotations

import csv
import json
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Iterable, Optional

from .model import Point


def parse_timestamp(value: Any) -> datetime:
    if isinstance(value, (int, float)) and not isinstance(value, bool):
        number = float(value)
        if abs(number) > 10_000_000_000:
            number /= 1000.0
        result = datetime.fromtimestamp(number, tz=timezone.utc)
    else:
        text = str(value).strip()
        if not text:
            raise ValueError("missing timestamp")
        if text.isdigit():
            return parse_timestamp(int(text))
        if text.endswith(("Z", "z")):
            text = text[:-1] + "+00:00"
        result = datetime.fromisoformat(text)
    if result.tzinfo is None or result.utcoffset() is None:
        raise ValueError("timestamp must include a time zone")
    return result


def _optional_float(value: Any, field: str) -> Optional[float]:
    if value is None or (isinstance(value, str) and not value.strip()):
        return None
    try:
        result = float(value)
    except (TypeError, ValueError) as exc:
        raise ValueError(f"{field} must be a number") from exc
    if result < 0 or result != result or result in (float("inf"), float("-inf")):
        raise ValueError(f"{field} must be a finite nonnegative number")
    return result


def _bool(value: Any) -> bool:
    if isinstance(value, bool):
        return value
    return str(value).strip().lower() in {"1", "true", "yes", "y"}


def _point(
    *,
    timestamp: Any,
    lat: Any,
    lon: Any,
    trip_id: Any = None,
    speed_mps: Any = None,
    accuracy_m: Any = 5.0,
    maxspeed_kmh: Any = None,
    segment_id: Any = None,
    not_driver: Any = False,
    mock: Any = False,
    source: str = "import",
    line_group: tuple[str, int] = ("", 0),
) -> Point:
    latitude = float(lat)
    longitude = float(lon)
    if not (-90 <= latitude <= 90 and -180 <= longitude <= 180):
        raise ValueError("coordinates outside the WGS84 range")
    accuracy = _optional_float(accuracy_m, "accuracy_m")
    speed = _optional_float(speed_mps, "speed_mps")
    limit = _optional_float(maxspeed_kmh, "maxspeed_kmh")
    if limit == 0:
        raise ValueError("maxspeed_kmh must be positive")
    return Point(
        timestamp=parse_timestamp(timestamp),
        lat=latitude,
        lon=longitude,
        trip_id=str(trip_id).strip() or None if trip_id is not None else None,
        speed_mps=speed,
        accuracy_m=accuracy if accuracy is not None else 5.0,
        maxspeed_kmh=limit,
        segment_id=str(segment_id).strip() or None if segment_id is not None else None,
        not_driver=_bool(not_driver),
        mock=_bool(mock),
        source=source,
        line_group=line_group,
    )


def load_csv(path: Path) -> list[Point]:
    points: list[Point] = []
    with path.open("r", encoding="utf-8-sig", newline="") as handle:
        reader = csv.DictReader(handle)
        if not reader.fieldnames:
            raise ValueError(f"empty CSV file {path}")
        fields = {name.strip(): name for name in reader.fieldnames}
        time_key = next((fields[key] for key in ("timestamp", "time", "ts") if key in fields), None)
        if not time_key or "lat" not in fields or "lon" not in fields:
            raise ValueError(f"{path} requires timestamp, lat and lon columns")
        for row_number, row in enumerate(reader, start=2):
            try:
                points.append(
                    _point(
                        timestamp=row[time_key],
                        lat=row[fields["lat"]],
                        lon=row[fields["lon"]],
                        trip_id=row.get(fields.get("trip_id", "")),
                        speed_mps=row.get(fields.get("speed_mps", "")),
                        accuracy_m=row.get(fields.get("accuracy_m", ""), 5.0) or 5.0,
                        maxspeed_kmh=row.get(fields.get("maxspeed_kmh", "")),
                        segment_id=row.get(fields.get("segment_id", "")),
                        not_driver=row.get(fields.get("not_driver", "")),
                        mock=row.get(fields.get("mock", "")),
                        source=f"{path.name}:row:{row_number}",
                    )
                )
            except (TypeError, ValueError) as exc:
                raise ValueError(f"{path}:{row_number}: {exc}") from exc
    return points


def _at(values: Any, index: int, default: Any = None) -> Any:
    if isinstance(values, list):
        return values[index] if index < len(values) else default
    return default if values is None else values


def _linestring_points(feature: dict, feature_index: int, path: Path) -> list[Point]:
    geometry = feature.get("geometry") or {}
    coordinates = geometry.get("coordinates") or []
    properties = feature.get("properties") or {}
    timestamps = properties.get("timestamps")
    if not isinstance(timestamps, list) or len(timestamps) != len(coordinates):
        raise ValueError("LineString requires one timestamp per coordinate")
    trip_id = properties.get("trip_id")
    line_group = (str(path.resolve()), feature_index)
    result = []
    for index, coordinate in enumerate(coordinates):
        if not isinstance(coordinate, list) or len(coordinate) < 2:
            raise ValueError("LineString coordinates must use [lon, lat]")
        result.append(
            _point(
                timestamp=timestamps[index],
                lon=coordinate[0],
                lat=coordinate[1],
                trip_id=trip_id,
                speed_mps=_at(properties.get("speeds_mps"), index),
                accuracy_m=_at(properties.get("accuracy_m"), index, 5.0),
                maxspeed_kmh=_at(properties.get("maxspeed_kmh"), index),
                segment_id=_at(properties.get("segment_id"), index),
                not_driver=properties.get("not_driver", False),
                mock=_at(properties.get("mock"), index, False),
                source=f"{path.name}:feature:{feature_index}:point:{index}",
                line_group=line_group,
            )
        )
    return result


def load_geojson(path: Path) -> list[Point]:
    with path.open("r", encoding="utf-8") as handle:
        document = json.load(handle)
    if not isinstance(document, dict):
        raise ValueError(f"expected a GeoJSON object in {path}")
    if document.get("type") == "FeatureCollection":
        features = document.get("features")
        if not isinstance(features, list):
            raise ValueError(f"features in {path} must be an array")
    elif document.get("type") == "Feature":
        features = [document]
    else:
        raise ValueError(f"expected a GeoJSON Feature or FeatureCollection in {path}")
    points: list[Point] = []
    for feature_index, feature in enumerate(features, start=1):
        try:
            if not isinstance(feature, dict):
                raise ValueError("expected a Feature object")
            geometry = feature.get("geometry")
            properties = feature.get("properties")
            if properties is None:
                properties = {}
            if not isinstance(geometry, dict) or not isinstance(properties, dict):
                raise ValueError("geometry and properties must be objects")
            if not isinstance(geometry.get("coordinates"), list):
                raise ValueError("coordinates must be an array")
            if geometry.get("type") == "LineString":
                points.extend(_linestring_points(feature, feature_index, path))
            elif geometry.get("type") == "Point":
                coordinate = geometry.get("coordinates") or []
                if len(coordinate) < 2:
                    raise ValueError("Point coordinates must use [lon, lat]")
                points.append(
                    _point(
                        timestamp=properties.get("timestamp"),
                        lon=coordinate[0],
                        lat=coordinate[1],
                        trip_id=properties.get("trip_id"),
                        speed_mps=properties.get("speed_mps"),
                        accuracy_m=properties.get("accuracy_m", 5.0),
                        maxspeed_kmh=properties.get("maxspeed_kmh"),
                        segment_id=properties.get("segment_id"),
                        not_driver=properties.get("not_driver", False),
                        mock=properties.get("mock", False),
                        source=f"{path.name}:feature:{feature_index}",
                    )
                )
            else:
                raise ValueError(f"unsupported geometry {geometry.get('type')!r}")
        except (TypeError, ValueError, OverflowError) as exc:
            raise ValueError(f"{path}:feature:{feature_index}: {exc}") from exc
    return points


def load_points(path: str | Path) -> list[Point]:
    source = Path(path)
    suffix = source.suffix.lower()
    if suffix == ".csv":
        return load_csv(source)
    if suffix in {".geojson", ".json"}:
        return load_geojson(source)
    raise ValueError(f"{source} must be a .csv, .geojson or .json file")


def load_many(paths: Iterable[str | Path]) -> list[Point]:
    result: list[Point] = []
    for path in paths:
        result.extend(load_points(path))
    if not result:
        raise ValueError("input files contain no points")
    return result
