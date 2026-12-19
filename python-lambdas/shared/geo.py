"""Pure-Python geospatial calculations (ARM64 compatible, zero native deps)."""

from __future__ import annotations

import math
from typing import Iterable, List, Sequence, Tuple

EARTH_RADIUS_KM = 6371.0088


def haversine_km(lat1: float, lng1: float, lat2: float, lng2: float) -> float:
    """Return great-circle distance in kilometers between two WGS84 coordinates."""
    phi1 = math.radians(lat1)
    phi2 = math.radians(lat2)
    d_phi = math.radians(lat2 - lat1)
    d_lambda = math.radians(lng2 - lng1)

    a = (
        math.sin(d_phi / 2.0) ** 2
        + math.cos(phi1) * math.cos(phi2) * math.sin(d_lambda / 2.0) ** 2
    )
    c = 2.0 * math.atan2(math.sqrt(a), math.sqrt(max(0.0, 1.0 - a)))
    return round(EARTH_RADIUS_KM * c, 4)


def compute_centroid(points: Iterable[Tuple[float, float]]) -> Tuple[float, float]:
    """Compute arithmetic mean (lat, lng) centroid for a non-empty set of coordinates."""
    pts = list(points)
    if not pts:
        raise ValueError("Cannot compute centroid of an empty point set.")
    avg_lat = sum(p[0] for p in pts) / len(pts)
    avg_lng = sum(p[1] for p in pts) / len(pts)
    return (round(avg_lat, 6), round(avg_lng, 6))


def estimate_route_km(
    origin: Tuple[float, float],
    stops: Sequence[Tuple[str, float, float]],
    road_factor: float = 1.0,
) -> Tuple[List[str], float]:
    """Order stops via greedy nearest-neighbor from origin and return (ordered_ids, total_km).

    This estimates an open delivery route: origin -> stop_1 -> stop_2 -> ... -> stop_k.
    """
    if not stops:
        return ([], 0.0)

    remaining = list(stops)
    ordered_ids: List[str] = []
    cur_lat, cur_lng = origin
    total_km = 0.0

    while remaining:
        nearest_idx = 0
        nearest_dist = float("inf")
        for idx, (_, s_lat, s_lng) in enumerate(remaining):
            d = haversine_km(cur_lat, cur_lng, s_lat, s_lng)
            if d < nearest_dist:
                nearest_dist = d
                nearest_idx = idx
        stop_id, s_lat, s_lng = remaining.pop(nearest_idx)
        ordered_ids.append(stop_id)
        total_km += nearest_dist * road_factor
        cur_lat, cur_lng = s_lat, s_lng

    return (ordered_ids, round(total_km, 2))
