"""Analyze imported points locally without road matching or an Android runtime.

Estimate repeated segments from normalized arc length within clusters of similar
tracks. Calibrate all provisional thresholds against actual user data.
"""

from __future__ import annotations

import bisect
import math
from collections import defaultdict
from dataclasses import replace
from datetime import timedelta
from statistics import median
from typing import Iterable, Optional

from .importers import load_many
from .model import Point, SegmentPass, Trip
from .stats import mad_sigma, percentile, percentile_rank, rounded

ALGO_VERSION = 3
MAX_SPEED_MPS = 70.0
MAX_INTERVAL_S = 60.0
TRIP_BREAK_S = 300.0
MOVING_MPS = 1.0
ARC_TOLERANCE_M = 1e-6
EARTH_RADIUS_M = 6_371_008.8
MIN_TRIP_DURATION_S = 90.0
MIN_TRIP_DISTANCE_M = 300.0
ROUTE_SAMPLE_COUNT = 32
ROUTE_EPS_M = 55.0
ROUTE_CORRIDOR_M = 40.0
SEGMENT_TARGET_M = 500.0
REFERENCE_WINDOW = 10
CLASS_WINDOW = 8


def haversine_m(a: Point, b: Point) -> float:
    lat1, lat2 = math.radians(a.lat), math.radians(b.lat)
    dlat = lat2 - lat1
    dlon = math.radians(b.lon - a.lon)
    hav = math.sin(dlat / 2) ** 2 + math.cos(lat1) * math.cos(lat2) * math.sin(dlon / 2) ** 2
    return 2 * EARTH_RADIUS_M * math.asin(min(1.0, math.sqrt(hav)))


def _clean_group(points: list[Point]) -> list[Point]:
    # Sort stably and keep the most precise duplicate.
    best_by_time: dict = {}
    for point in points:
        if point.mock or point.accuracy_m > 50 or (point.lat == 0 and point.lon == 0):
            continue
        if point.speed_mps is not None and not 0 <= point.speed_mps <= MAX_SPEED_MPS:
            # Keep the fix. Treat unusable speed as missing for both the jump
            # filter and the coordinate fallback within this observed section.
            point = replace(point, speed_mps=None)
        key = point.timestamp
        previous = best_by_time.get(key)
        if previous is None or (point.accuracy_m, point.source) < (previous.accuracy_m, previous.source):
            best_by_time[key] = point
    ordered = [best_by_time[key] for key in sorted(best_by_time)]
    accepted: list[Point] = []
    rejected_run: list[Point] = []
    for index, point in enumerate(ordered):
        if not accepted:
            accepted.append(point)
            continue
        previous = accepted[-1]
        dt = (point.timestamp - previous.timestamp).total_seconds()
        if dt > MAX_INTERVAL_S:
            # After a break the old location and speed cannot bound the new fix.
            accepted.append(point)
            rejected_run.clear()
            continue
        distance = haversine_m(previous, point)
        implied_speed = distance / dt if dt > 0 else float("inf")
        allowed = math.inf
        if previous.speed_mps is not None:
            allowed = 3 * (previous.accuracy_m + point.accuracy_m) + previous.speed_mps * dt * 1.5 + 30
            # A stationary fix can precede departure. Require independent evidence
            # instead of letting an isolated speed spike validate its own jump.
            if distance > allowed and previous.speed_mps < MOVING_MPS and index + 1 < len(ordered):
                following = ordered[index + 1]
                next_dt = (following.timestamp - point.timestamp).total_seconds()
                if (not _missing_interval(point, following, next_dt)
                        and haversine_m(previous, following) > allowed):
                    allowed = math.inf
        if dt <= 0 or implied_speed > MAX_SPEED_MPS or distance > allowed:
            rejected_run.append(point)
            # Advance the reference after a consistent run of new points.
            if len(rejected_run) >= 5:
                recent = rejected_run[-5:]
                consistent = all(
                    0 < (recent[i].timestamp - recent[i - 1].timestamp).total_seconds() <= MAX_INTERVAL_S
                    and haversine_m(recent[i - 1], recent[i])
                    / (recent[i].timestamp - recent[i - 1].timestamp).total_seconds()
                    <= MAX_SPEED_MPS
                    for i in range(1, len(recent))
                )
                if consistent:
                    accepted.extend(recent)
                    rejected_run.clear()
            continue
        accepted.append(point)
        rejected_run.clear()
    return accepted


def _groups(points: Iterable[Point]) -> Iterable[list[Point]]:
    # LineString boundaries separate anonymous streams, without assigning a trip ID.
    groups: dict[tuple[str, tuple[str, int]], list[Point]] = defaultdict(list)
    for point in points:
        key = (point.trip_id, ("", 0)) if point.trip_id else ("", point.line_group)
        groups[key].append(point)
    for key in sorted(groups):
        yield groups[key]


def clean_points(points: Iterable[Point]) -> list[Point]:
    result = [p for group in _groups(points) for p in _clean_group(group)]
    return sorted(result, key=lambda item: (item.timestamp, item.trip_id or "", item.source))


def _breaks(points: list[Point]) -> Iterable[tuple[int, int]]:
    """Indices of arrival and departure. A missing interval is not evidence of rest."""
    rest: Optional[int] = None
    for i, (first, second) in enumerate(zip(points, points[1:])):
        dt = (second.timestamp - first.timestamp).total_seconds()
        if 0 < dt <= MAX_INTERVAL_S and haversine_m(first, second) < MOVING_MPS * dt:
            if rest is None:
                rest = i
            continue
        if rest is not None:
            if (first.timestamp - points[rest].timestamp).total_seconds() >= TRIP_BREAK_S:
                yield rest, i
            rest = None
        if dt >= TRIP_BREAK_S:
            yield i, i + 1
    if rest is not None and (points[-1].timestamp - points[rest].timestamp).total_seconds() >= TRIP_BREAK_S:
        yield rest, len(points) - 1


def _split_auto(points: list[Point]) -> list[list[Point]]:
    chunks: list[list[Point]] = []
    for group in _groups(points):
        ordered = sorted(group, key=lambda item: item.timestamp)
        if ordered[0].trip_id:
            chunks.append(ordered)
            continue
        start = 0
        for arrival, departure in _breaks(ordered):
            if arrival > start:
                chunks.append(ordered[start : arrival + 1])
            start = departure
        if start < len(ordered) - 1:
            chunks.append(ordered[start:])
    return sorted(chunks, key=lambda chunk: chunk[0].timestamp)


def _missing_interval(first: Point, second: Point, dt: float) -> bool:
    # A sequence of good fixes can resume far from the last accepted point.
    return dt <= 0 or dt > MAX_INTERVAL_S or haversine_m(first, second) > MAX_SPEED_MPS * dt


def _observed_sections(points: list[Point]) -> Iterable[slice]:
    """Never interpolate a missing interval, even within an explicit trip."""
    start = 0
    for i, (first, second) in enumerate(zip(points, points[1:]), start=1):
        dt = (second.timestamp - first.timestamp).total_seconds()
        if _missing_interval(first, second, dt):
            yield slice(start, i)
            start = i
    if start < len(points):
        yield slice(start, len(points))


def _speed_series(points: list[Point]) -> tuple[list[float], list[float], list[float], list[float]]:
    cumulative = [0.0]
    interval_speeds: list[float] = []
    for first, second in zip(points, points[1:]):
        dt = (second.timestamp - first.timestamp).total_seconds()
        distance = haversine_m(first, second) if 0 < dt <= MAX_INTERVAL_S else 0.0
        cumulative.append(cumulative[-1] + distance)
        interval_speeds.append(distance / dt if 0 < dt <= MAX_INTERVAL_S else 0.0)
    raw: list[float] = []
    for index, point in enumerate(points):
        if point.speed_mps is not None:
            raw.append(point.speed_mps)
        else:
            candidates = []
            if index > 0:
                candidates.append(interval_speeds[index - 1])
            if index < len(interval_speeds):
                candidates.append(interval_speeds[index])
            raw.append(sum(candidates) / len(candidates) if candidates else 0.0)
    smoothed: list[float] = []
    for index in range(len(raw)):
        window = raw[max(0, index - 1) : min(len(raw), index + 2)]
        smoothed.append(sum(window) / len(window))
    # Avoid inferring motion before the first or after the last point so that
    # starts from rest and trip boundaries reflect measured data.
    if raw:
        smoothed[0] = raw[0]
        smoothed[-1] = raw[-1]
    return smoothed, cumulative, interval_speeds, raw


def _stop_count(points: list[Point], speeds: list[float]) -> int:
    count = 0
    start: Optional[int] = None
    for index, speed in enumerate(speeds + [float("inf")]):
        if index < len(speeds) and speed < MOVING_MPS:
            if start is None:
                start = index
            continue
        if start is not None and index - 1 < len(points):
            duration = (points[index - 1].timestamp - points[start].timestamp).total_seconds()
            if start > 0 and index < len(points) and 5 <= duration < TRIP_BREAK_S:
                count += 1
        start = None
    return count


def _make_trip(chunk: list[Point], trip_id: str) -> Optional[Trip]:
    if len(chunk) < 2:
        return None
    speeds = []
    cumulative = []
    interval_speeds: list[Optional[float]] = []
    stops = 0
    for section in _observed_sections(chunk):
        points = chunk[section]
        values, lengths, rates, _ = _speed_series(points)
        stops += _stop_count(points, values)
        # Keep the same arc length on both sides of each gap.
        offset = cumulative[-1] if cumulative else 0.0
        if cumulative:
            interval_speeds.append(None)
        speeds.extend(values)
        cumulative.extend(offset + length for length in lengths)
        interval_speeds.extend(rates)
    duration = (chunk[-1].timestamp - chunk[0].timestamp).total_seconds()
    distance = cumulative[-1]
    if duration < MIN_TRIP_DURATION_S or distance < MIN_TRIP_DISTANCE_M:
        return None
    moving = 0.0
    stopped = 0.0
    gaps = 0.0
    gap_arcs: list[tuple[float, float]] = []
    for index, (first, second) in enumerate(zip(chunk, chunk[1:])):
        dt = (second.timestamp - first.timestamp).total_seconds()
        if interval_speeds[index] is None:
            gaps += dt
            gap_arcs.append((cumulative[index], cumulative[index]))
        elif dt > 0:
            if interval_speeds[index] >= MOVING_MPS:
                moving += dt
            else:
                stopped += dt
    good = sum(point.accuracy_m <= 25 for point in chunk) / len(chunk)
    quality = max(0.0, good - min(0.5, gaps / max(duration, 1.0)))
    return Trip(
        trip_id=trip_id,
        points=chunk,
        speeds=speeds,
        cumulative_m=cumulative,
        distance_m=distance,
        duration_s=duration,
        moving_time_s=moving,
        stopped_time_s=stopped,
        gap_total_s=gaps,
        gap_arcs=gap_arcs,
        quality=quality,
        stop_count=stops,
        not_driver=any(point.not_driver for point in chunk),
    )


def build_trips(points: list[Point]) -> list[Trip]:
    trips: list[Trip] = []
    explicit_ids = {point.trip_id for point in points if point.trip_id}
    auto_counter = 0
    for chunk in _split_auto(points):
        trip_id = chunk[0].trip_id
        if not trip_id:
            auto_counter += 1
            while f"auto-{auto_counter:06d}" in explicit_ids:
                auto_counter += 1
            trip_id = f"auto-{auto_counter:06d}"
        trip = _make_trip(chunk, trip_id)
        if trip is not None:
            trips.append(trip)
    return sorted(trips, key=lambda trip: (trip.started_at, trip.trip_id))


def _resample_signature(trip: Trip, count: int = ROUTE_SAMPLE_COUNT) -> list[tuple[float, float]]:
    if trip.distance_m <= 0:
        return [(trip.points[0].lat, trip.points[0].lon)] * count
    result = []
    for index in range(count):
        target = trip.distance_m * index / (count - 1)
        right = bisect.bisect_left(trip.cumulative_m, target)
        if right <= 0:
            result.append((trip.points[0].lat, trip.points[0].lon))
            continue
        if right >= len(trip.points):
            result.append((trip.points[-1].lat, trip.points[-1].lon))
            continue
        left = right - 1
        span = trip.cumulative_m[right] - trip.cumulative_m[left]
        ratio = (target - trip.cumulative_m[left]) / span if span > 0 else 0.0
        a, b = trip.points[left], trip.points[right]
        result.append((a.lat + (b.lat - a.lat) * ratio, a.lon + (b.lon - a.lon) * ratio))
    return result


def _project(signature: list[tuple[float, float]], lat0: float) -> list[tuple[float, float]]:
    cos_lat = math.cos(math.radians(lat0))
    return [
        (
            math.radians(lon) * EARTH_RADIUS_M * cos_lat,
            math.radians(lat) * EARTH_RADIUS_M,
        )
        for lat, lon in signature
    ]


def _distance(a: tuple[float, float], b: tuple[float, float]) -> float:
    return math.hypot(a[0] - b[0], a[1] - b[1])


def _frechet(a: list[tuple[float, float]], b: list[tuple[float, float]]) -> float:
    previous = [0.0] * len(b)
    for i, point_a in enumerate(a):
        current = [0.0] * len(b)
        for j, point_b in enumerate(b):
            distance = _distance(point_a, point_b)
            if i == 0 and j == 0:
                current[j] = distance
            elif i == 0:
                current[j] = max(current[j - 1], distance)
            elif j == 0:
                current[j] = max(previous[j], distance)
            else:
                current[j] = max(min(previous[j], previous[j - 1], current[j - 1]), distance)
        previous = current
    return previous[-1]


def _similarity(first: Trip, second: Trip) -> float:
    if first.distance_m <= 0 or second.distance_m <= 0:
        return float("inf")
    if abs(math.log(first.distance_m / second.distance_m)) > 0.35:
        return float("inf")
    signature_a = _resample_signature(first)
    signature_b = _resample_signature(second)
    lat0 = (signature_a[0][0] + signature_b[0][0]) / 2
    return _frechet(_project(signature_a, lat0), _project(signature_b, lat0))


def _corridor_ok(trip: Trip, reference: Trip) -> bool:
    signature_a = _resample_signature(trip)
    signature_b = _resample_signature(reference)
    lat0 = signature_b[0][0]
    a = _project(signature_a, lat0)
    b = _project(signature_b, lat0)
    inside = sum(min(_distance(point, other) for other in b) <= ROUTE_CORRIDOR_M for point in a)
    return inside / len(a) >= 0.9


def cluster_routes(trips: list[Trip]) -> list[dict]:
    eligible = [index for index, trip in enumerate(trips) if trip.quality >= 0.5]
    clusters: list[list[int]] = []
    representatives: list[int] = []
    for index in eligible:
        best: Optional[int] = None
        best_distance = float("inf")
        for cluster_index, representative in enumerate(representatives):
            distance = _similarity(trips[index], trips[representative])
            if distance <= ROUTE_EPS_M and distance < best_distance and _corridor_ok(trips[index], trips[representative]):
                best = cluster_index
                best_distance = distance
        if best is None:
            clusters.append([index])
            representatives.append(index)
        else:
            clusters[best].append(index)
    clusters = [cluster for cluster in clusters if len(cluster) >= 2]
    clusters.sort(key=lambda cluster: min(trips[index].started_at for index in cluster))
    routes = []
    for route_index, cluster in enumerate(clusters, start=1):
        medoid = min(
            cluster,
            key=lambda candidate: (
                sum(_similarity(trips[candidate], trips[other]) for other in cluster),
                trips[candidate].trip_id,
            ),
        )
        durations = [trips[index].duration_s for index in cluster]
        distances = [trips[index].distance_m for index in cluster]
        routes.append(
            {
                "route_index": route_index,
                "route_label": f"route {route_index}",
                "status": "ACTIVE" if len(cluster) >= 3 else "CANDIDATE",
                "trip_indices": cluster,
                "trip_ids": [trips[index].trip_id for index in cluster],
                "medoid_trip_id": trips[medoid].trip_id,
                "n_trips": len(cluster),
                "median_duration_s": median(durations),
                "p90_duration_s": percentile(durations, 90),
                "median_distance_m": median(distances),
                "fit_m_to_medoid": {
                    trips[index].trip_id: round(_similarity(trips[index], trips[medoid]), 3)
                    for index in cluster
                },
            }
        )
    return routes


def _time_at_arc(trip: Trip, target: float, *, departing: bool = False) -> Optional[object]:
    # At a gap exactly on a segment boundary use the fix on the segment's side.
    for arc, _ in trip.gap_arcs:
        if math.isclose(target, arc, rel_tol=0.0, abs_tol=ARC_TOLERANCE_M):
            pos = (bisect.bisect_right(trip.cumulative_m, arc) - 1 if departing
                   else bisect.bisect_left(trip.cumulative_m, arc))
            return trip.points[pos].timestamp
    if target <= 0:
        return trip.points[0].timestamp
    if target >= trip.distance_m:
        return trip.points[-1].timestamp
    right = bisect.bisect_left(trip.cumulative_m, target)
    if right <= 0 or right >= len(trip.points):
        return None
    left = right - 1
    span = trip.cumulative_m[right] - trip.cumulative_m[left]
    if span <= 0:
        return trip.points[right].timestamp
    dt = (trip.points[right].timestamp - trip.points[left].timestamp).total_seconds()
    if dt <= 0 or dt > MAX_INTERVAL_S:
        return None
    ratio = (target - trip.cumulative_m[left]) / span
    return trip.points[left].timestamp + timedelta(seconds=dt * ratio)


def _bucket(timestamp) -> int:
    if timestamp.weekday() >= 5:
        return 2
    return 0 if 6 <= timestamp.hour < 10 or 16 <= timestamp.hour < 19 else 1


def build_segment_passes(trips: list[Trip], routes: list[dict]) -> list[SegmentPass]:
    result: list[SegmentPass] = []
    for route in routes:
        segment_count = max(1, min(40, int(round(route["median_distance_m"] / SEGMENT_TARGET_M))))
        route["segment_count"] = segment_count
        for trip_index in route["trip_indices"]:
            trip = trips[trip_index]
            for segment_index in range(segment_count):
                start_arc = trip.distance_m * segment_index / segment_count
                end_arc = trip.distance_m * (segment_index + 1) / segment_count
                if any(start_arc + ARC_TOLERANCE_M < gap[0] < end_arc - ARC_TOLERANCE_M
                       for gap in trip.gap_arcs):
                    continue
                started = _time_at_arc(trip, start_arc, departing=True)
                ended = _time_at_arc(trip, end_arc)
                if started is None or ended is None:
                    continue
                travel_time = (ended - started).total_seconds()
                length = end_arc - start_arc
                if travel_time <= 0 or length <= 0:
                    continue
                result.append(
                    SegmentPass(
                        route_index=route["route_index"],
                        segment_index=segment_index + 1,
                        trip_id=trip.trip_id,
                        started_at=started,
                        bucket=_bucket(started),
                        travel_time_s=travel_time,
                        length_m=length,
                        mean_speed_mps=length / travel_time,
                    )
                )
    return sorted(result, key=lambda item: (item.started_at, item.route_index, item.segment_index))


def _classify(events: list[dict]) -> dict:
    window = events[-CLASS_WINDOW:]
    deviations = [event for event in window if event["is_deviation"]]
    k = len(deviations)
    last_five = window[-5:]
    persistent = False
    if len(window) >= 5 and len(last_five) >= 5:
        for direction in (-1, 1):
            persistent = persistent or sum(
                event["is_deviation"] and event["direction"] == direction for event in last_five
            ) >= 4
    same_direction_max = max(
        (sum(event["direction"] == direction for event in deviations) for direction in (-1, 1)),
        default=0,
    )
    if persistent:
        deviation_class = "PERSISTENT"
    elif same_direction_max >= 3:
        deviation_class = "RECURRING"
    elif k:
        deviation_class = "ONE_OFF"
    else:
        deviation_class = "NONE"
    latest = window[-1]
    latest_deviation = deviations[-1] if deviations else None
    cutoff = latest["started_at"] - timedelta(days=28)
    count_28d = sum(event["is_deviation"] and event["started_at"] >= cutoff for event in events)
    return {
        "deviation_class": deviation_class,
        "k": k,
        "n_window": len(window),
        "freq_share": k / len(window) if window else 0.0,
        "count_28d": count_28d,
        "direction": latest_deviation["direction"] if latest_deviation else 0,
        "delta_pct": latest_deviation["delta_pct"] if latest_deviation else 0.0,
        "low_data": len(window) < 5 or latest["n_ref"] < 6,
        "last_deviation_at": latest_deviation["started_at"].isoformat() if latest_deviation else None,
        "latest_n_ref": latest["n_ref"],
        "latest_z": latest["z"],
        "faster_than_usual": latest["faster_than_usual"],
        "faster_level": latest["faster_level"],
    }


def _deviation_series(passes: list[SegmentPass], metric: str) -> list[dict]:
    events: list[dict] = []
    for passage in passes:
        reference_passages = events[-REFERENCE_WINDOW:]
        references = [event["passage"] for event in reference_passages]
        n_ref = len(references)
        is_deviation = False
        direction = 0
        delta_pct = 0.0
        z = None
        faster = False
        faster_level = None
        if metric == "TRAVEL_TIME":
            value = math.log(passage.travel_time_s)
            ref_values = [math.log(item.travel_time_s) for item in references]
        else:
            value = passage.mean_speed_mps
            ref_values = [item.mean_speed_mps for item in references]
        ref_median = median(ref_values) if ref_values else None
        ref_sigma = None
        if n_ref >= 3:
            if metric == "TRAVEL_TIME":
                ref_sigma = max(mad_sigma(ref_values, ref_median), 0.05)
                z = (value - ref_median) / ref_sigma
                delta_pct = math.expm1(value - ref_median) * 100
                is_deviation = abs(z) >= 3 and abs(delta_pct) >= 10
                direction = 1 if delta_pct > 0 else -1 if delta_pct < 0 else 0
            else:
                ref_sigma = max(mad_sigma(ref_values, ref_median), 0.05 * ref_median)
                z = (value - ref_median) / ref_sigma if ref_sigma > 0 else 0.0
                delta_pct = (value / ref_median - 1) * 100 if ref_median > 0 else 0.0
                is_deviation = abs(z) >= 3 and abs(delta_pct) >= 10
                direction = 1 if delta_pct > 0 else -1 if delta_pct < 0 else 0
                threshold = max(percentile(ref_values, 90), 1.15 * ref_median)
                faster = is_deviation and direction == 1 and delta_pct >= 15 and value >= threshold
                if faster:
                    faster_level = "STRONG" if delta_pct >= 30 else "MILD"
        events.append(
            {
                "passage": passage,
                "started_at": passage.started_at,
                "value": value,
                "ref_median": ref_median,
                "ref_sigma": ref_sigma,
                "z": z,
                "delta_pct": delta_pct,
                "n_ref": n_ref,
                "is_deviation": is_deviation,
                "direction": direction,
                "faster_than_usual": faster,
                "faster_level": faster_level,
            }
        )
    return events


def compute_dynamics(passes: list[SegmentPass]) -> list[dict]:
    groups: dict[tuple[int, int, int], list[SegmentPass]] = defaultdict(list)
    for passage in passes:
        groups[(passage.route_index, passage.segment_index, passage.bucket)].append(passage)
    result: list[dict] = []
    for key in sorted(groups):
        ordered = sorted(groups[key], key=lambda item: (item.started_at, item.trip_id))
        for metric in ("TRAVEL_TIME", "SPEED_MEAN"):
            events = _deviation_series(ordered, metric)
            classification = _classify(events)
            latest = events[-1]
            record = {
                "route_index": key[0],
                "route_label": f"route {key[0]}",
                "segment_index": key[1],
                "bucket": key[2],
                "metric": metric,
                "trip_id": latest["passage"].trip_id,
                **classification,
            }
            result.append(record)
    return result


def _style_metrics(trip: Trip) -> dict:
    accelerations: list[float] = []
    sharp_count = 0
    launches: list[float] = []
    for section in _observed_sections(trip.points):
        points = trip.points[section]
        speeds = trip.speeds[section]
        sharp_run = 0
        for index, (first, second) in enumerate(zip(points, points[1:])):
            dt = (second.timestamp - first.timestamp).total_seconds()
            if not 0.5 <= dt <= 3.0:
                sharp_run = 0
                continue
            acceleration = (speeds[index + 1] - speeds[index]) / dt
            accelerations.append(acceleration)
            sharp_run = sharp_run + 1 if abs(acceleration) >= 2.5 else 0
            if sharp_run == 2:
                sharp_count += 1
        index = 0
        while index < len(speeds):
            if speeds[index] <= 0.5 and (index == 0 or speeds[index - 1] > 0.5):
                end = index + 1
                while end < len(speeds) and 0.0 < speeds[end] < 13.9:
                    end += 1
                if end < len(speeds) and speeds[end] >= 13.9:
                    launches.append((points[end].timestamp - points[index].timestamp).total_seconds())
                index = end
            else:
                index += 1
    positive = [value for value in accelerations if value > 0.3]
    negative = [-value for value in accelerations if value < -0.3]
    return {
        "t0_50_s": median(launches) if launches else None,
        "a_pos_p50": percentile(positive, 50),
        "a_pos_p90": percentile(positive, 90),
        "a_neg_p50": -percentile(negative, 50) if negative else None,
        "a_neg_p90": -percentile(negative, 90) if negative else None,
        "sharp_per_10km": sharp_count / (trip.distance_m / 10_000) if trip.distance_m > 0 else None,
        "stopgo_per_km": trip.stop_count / (trip.distance_m / 1000) if trip.distance_m > 0 else None,
        "sharp_events": sharp_count,
        "history_trip_count": 0,
        "metric_percentiles": {},
        "style_label": "INSUFFICIENT DATA",
        "style_label_code": 0,
        "confidence": 0.0,
    }


def _harshness_values(style: dict) -> dict[str, Optional[float]]:
    return {
        "t0_50_s": style["t0_50_s"],
        "a_pos_p90": style["a_pos_p90"],
        "a_neg_p90": -style["a_neg_p90"] if style["a_neg_p90"] is not None else None,
        "sharp_per_10km": style["sharp_per_10km"],
    }


def assign_style_history(trips: list[Trip]) -> None:
    history: list[Trip] = []
    for trip in trips:
        trip.style = _style_metrics(trip)
        if trip.not_driver:
            trip.style["style_label"] = "EXCLUDED AS NON-DRIVER"
            continue
        previous = history[-30:]
        trip.style["history_trip_count"] = len(previous)
        percentiles: dict[str, float] = {}
        if len(previous) >= 10:
            current_values = _harshness_values(trip.style)
            for metric, current in current_values.items():
                if current is None:
                    continue
                historical_values = [_harshness_values(other.style)[metric] for other in previous]
                historical_values = [value for value in historical_values if value is not None]
                rank = percentile_rank(historical_values, current)
                if rank is not None:
                    # A longer 0-50 acceleration time indicates smoother acceleration.
                    percentiles[metric] = 100.0 - rank if metric == "t0_50_s" else rank
            smoother = sum(value <= 25 for value in percentiles.values())
            harsher = sum(value >= 75 for value in percentiles.values())
            if len(percentiles) >= 3 and harsher >= 3:
                trip.style["style_label"] = "SHARPER THAN USUAL"
                trip.style["style_label_code"] = 3
            elif len(percentiles) >= 3 and smoother >= 3:
                trip.style["style_label"] = "SMOOTHER THAN USUAL"
                trip.style["style_label_code"] = 1
            elif percentiles:
                trip.style["style_label"] = "AS USUAL"
                trip.style["style_label_code"] = 2
            trip.style["confidence"] = min(1.0, len(previous) / 30)
        trip.style["metric_percentiles"] = percentiles
        history.append(trip)


def summarize_style(trips: list[Trip]) -> dict:
    eligible = [trip for trip in trips if not trip.not_driver]
    result = {
        "n_trips": len(eligible),
        "excluded_not_driver": len(trips) - len(eligible),
        "latest_label": eligible[-1].style["style_label"] if eligible else "INSUFFICIENT DATA",
        "latest_history_trip_count": eligible[-1].style["history_trip_count"] if eligible else 0,
        "medians": {},
        "single_score": None,
    }
    for metric in ("t0_50_s", "a_pos_p90", "a_neg_p90", "sharp_per_10km", "stopgo_per_km"):
        values = [trip.style[metric] for trip in eligible if trip.style[metric] is not None]
        result["medians"][metric] = median(values) if values else None
    return result


def analyze_limits(trips: list[Trip], enabled: bool) -> dict:
    if not enabled:
        return {"status": "DISABLED", "note": "No speed limit comparison requested."}
    known_time = known_distance = above_time = above_distance = 0.0
    events = 0
    max_excess = 0.0
    for trip in trips:
        previous_above = False
        for index, (first, second) in enumerate(zip(trip.points, trip.points[1:])):
            dt = (second.timestamp - first.timestamp).total_seconds()
            if first.maxspeed_kmh is None or dt > 10 or _missing_interval(first, second, dt):
                previous_above = False
                continue
            distance = trip.cumulative_m[index + 1] - trip.cumulative_m[index]
            speed = (trip.speeds[index] + trip.speeds[index + 1]) / 2
            limit_mps = first.maxspeed_kmh / 3.6
            known_time += dt
            known_distance += distance
            above = speed > limit_mps
            if above:
                above_time += dt
                above_distance += distance
                max_excess = max(max_excess, (speed - limit_mps) * 3.6)
                if not previous_above:
                    events += 1
            previous_above = above
    total_distance = sum(trip.distance_m for trip in trips)
    return {
        "status": "OK" if known_time > 0 else "NO_DATA",
        "known_limit_time_s": known_time,
        "known_limit_distance_m": known_distance,
        "known_limit_distance_share": known_distance / total_distance if total_distance else 0.0,
        "above_data_limit_time_s": above_time,
        "above_data_limit_distance_m": above_distance,
        "above_data_limit_events": events,
        "max_above_data_limit_kmh": max_excess,
        "note": "Compare only numeric maxspeed values in the input. Omit legal judgments and inferred limits.",
    }


def _json_value(value):
    if isinstance(value, float):
        return round(value, 5)
    if isinstance(value, dict):
        return {key: _json_value(item) for key, item in value.items()}
    if isinstance(value, list):
        return [_json_value(item) for item in value]
    return value


def analyze_points(points: list[Point], *, limits: bool = False) -> dict:
    cleaned = clean_points(points)
    trips = build_trips(cleaned)
    if not trips:
        raise ValueError("no trips of at least 90 seconds and 300 metres remain after cleaning")
    assign_style_history(trips)
    routes = cluster_routes(trips)
    passes = build_segment_passes(trips, routes)
    dynamics = compute_dynamics(passes)
    local_routes = []
    for route in routes:
        local_routes.append({key: value for key, value in route.items() if key != "trip_indices"})
    report = {
        "format": "navigation-local-analysis-v1",
        "algo_version": ALGO_VERSION,
        "period": {
            "started_at": min(trip.started_at for trip in trips).isoformat(),
            "ended_at": max(trip.ended_at for trip in trips).isoformat(),
        },
        "input_point_count": len(points),
        "accepted_point_count": len(cleaned),
        "trip_count": len(trips),
        "total_duration_s": sum(trip.duration_s for trip in trips),
        "total_distance_m": sum(trip.distance_m for trip in trips),
        "trips": [trip.summary() for trip in trips],
        "routes": local_routes,
        "segment_passes": [passage.summary() for passage in passes],
        "dynamics": dynamics,
        "style_summary": summarize_style(trips),
        "limits": analyze_limits(trips, limits),
        "method": {
            "max_sensor_speed_mps": MAX_SPEED_MPS,
            "route_matching": "directed discrete Frechet, 32 arc samples, 55 m; 90% within 40 m corridor",
            "segments": "equal arc fractions within a route cluster, target 500 m",
            "deviations": "previous 10 passages per route/segment/bucket; robust z >= 3 and |delta| >= 10%",
            "style": "separate GPS metrics against previous 30 trips; no single score",
        },
        "limitations": [
            "Road matching, road graphs, traffic signs and offline maps are unavailable.",
            "Kalman/RTS filtering, inertial measurements, traffic light detection and mode classification are unavailable.",
            "Stops of 300 seconds or more split automatically detected trips only. An explicit trip_id defines the boundaries.",
            "Trips shorter than 90 seconds or 300 metres are excluded.",
            "Thresholds are estimates requiring calibration against the user's actual data.",
        ],
    }
    return _json_value(report)


def analyze_files(paths: Iterable[str], *, limits: bool = False) -> dict:
    return analyze_points(load_many(paths), limits=limits)
