"""GraphHopper distance lookup & DynamoDB route-cache helpers.

Architectural rules:
- `optimizer_lambda` uses `DistanceResolver` strictly against preloaded cache entries
  (`BlanketRun_RouteCache`) and NEVER makes live HTTP calls to GraphHopper.
- On cache miss or stale centroid shift, `DistanceResolver` falls back to
  `haversine_km * roadTortuosityFactor` (`HAVERSINE_FALLBACK`).
- Cache population (`fetch_graphhopper_route` / `build_route_cache_entry`) runs ONLY
  outside the hot optimizer path (e.g., on cluster creation, centroid shift, or manual
  re-cluster inside `cluster_assigner_lambda`).
"""

from __future__ import annotations

import json
import logging
from typing import Any, Callable, Dict, Optional, Tuple
import urllib.error
import urllib.parse
import urllib.request

from shared.config import GraphHopperConfig
from shared.geo import haversine_km
from shared.models import CachedHubClusterDistance, CollectionPoint, utc_now_iso

logger = logging.getLogger(__name__)

SOURCE_GRAPHHOPPER_CACHED = "GRAPHHOPPER_CACHED"
SOURCE_HAVERSINE_FALLBACK = "HAVERSINE_FALLBACK"


class DistanceResolver:
    """Read-only resolver for `(cpId, clusterId)` hub-to-cluster-centroid distances."""

    def __init__(
        self,
        cache_entries: Optional[Dict[Tuple[str, str], CachedHubClusterDistance]] = None,
        road_tortuosity_factor: float = 1.15,
        gh_config: Optional[GraphHopperConfig] = None,
    ) -> None:
        self._cache: Dict[Tuple[str, str], CachedHubClusterDistance] = dict(cache_entries or {})
        self._road_factor = road_tortuosity_factor
        self._gh_config = gh_config or GraphHopperConfig.from_env()

    def resolve_hub_to_cluster(
        self,
        cp: CollectionPoint,
        cluster_id: str,
        centroid_lat: float,
        centroid_lng: float,
    ) -> CachedHubClusterDistance:
        """Resolve hub-to-cluster-centroid road distance from cache or Haversine fallback."""
        now_iso = utc_now_iso()
        straight_km = haversine_km(cp.lat, cp.lng, centroid_lat, centroid_lng)
        entry = self._cache.get((cp.cp_id, cluster_id))

        # Edge case 1: Hub coincides with cluster centroid within snap tolerance
        if straight_km <= self._gh_config.centroid_snap_tolerance_km:
            if (
                entry is not None
                and entry.source == SOURCE_GRAPHHOPPER_CACHED
                and entry.road_distance_km <= 0.25
            ):
                return entry
            return CachedHubClusterDistance(
                cp_id=cp.cp_id,
                cluster_id=cluster_id,
                road_distance_km=0.0,
                duration_sec=0,
                source=SOURCE_HAVERSINE_FALLBACK,
                centroid_lat=centroid_lat,
                centroid_lng=centroid_lng,
                profile=self._gh_config.profile,
                updated_at=now_iso,
            )

        # Edge case 2: Valid GraphHopper cache hit (unless centroid shifted beyond threshold)
        if entry is not None and entry.source == SOURCE_GRAPHHOPPER_CACHED:
            centroid_valid = True
            if entry.centroid_lat is not None and entry.centroid_lng is not None:
                shift_km = haversine_km(
                    entry.centroid_lat,
                    entry.centroid_lng,
                    centroid_lat,
                    centroid_lng,
                )
                if shift_km > self._gh_config.centroid_shift_invalidate_km:
                    centroid_valid = False

            if centroid_valid:
                return entry

        # Cache miss or stale centroid -> deterministic Haversine * roadTortuosityFactor fallback
        fallback_km = round(straight_km * self._road_factor, 3)
        return CachedHubClusterDistance(
            cp_id=cp.cp_id,
            cluster_id=cluster_id,
            road_distance_km=fallback_km,
            duration_sec=None,
            source=SOURCE_HAVERSINE_FALLBACK,
            centroid_lat=centroid_lat,
            centroid_lng=centroid_lng,
            profile=self._gh_config.profile,
            updated_at=now_iso,
        )


def fetch_graphhopper_route(
    origin_lat: float,
    origin_lng: float,
    dest_lat: float,
    dest_lng: float,
    config: Optional[GraphHopperConfig] = None,
    opener: Optional[Callable[..., Any]] = None,
) -> Optional[Tuple[float, int]]:
    """Call GraphHopper Routing API outside the optimizer hot path.

    Returns `(road_distance_km, duration_sec)` or `None` if disabled/unreachable.
    """
    cfg = config or GraphHopperConfig.from_env()
    if haversine_km(origin_lat, origin_lng, dest_lat, dest_lng) <= cfg.centroid_snap_tolerance_km:
        return (0.0, 0)

    if not cfg.base_url:
        return None

    base = cfg.base_url.rstrip("/")
    params: list[tuple[str, str]] = [
        ("point", f"{origin_lat},{origin_lng}"),
        ("point", f"{dest_lat},{dest_lng}"),
        ("profile", cfg.profile),
        ("calc_points", "false"),
        ("instructions", "false"),
    ]
    if cfg.api_key:
        params.append(("key", cfg.api_key))

    url = f"{base}/route?{urllib.parse.urlencode(params)}"
    open_fn = opener or urllib.request.urlopen

    try:
        with open_fn(url, timeout=cfg.timeout_sec) as resp:
            payload = json.loads(resp.read().decode("utf-8"))
        paths = payload.get("paths") or []
        if not paths:
            return None
        distance_m = float(paths[0]["distance"])
        time_ms = float(paths[0].get("time", 0.0))
        return (round(max(0.0, distance_m / 1000.0), 3), max(0, int(round(time_ms / 1000.0))))
    except (urllib.error.URLError, TimeoutError, ValueError, KeyError, TypeError) as exc:
        logger.warning("GraphHopper route lookup failed; using fallback (%s)", exc)
        return None


def build_route_cache_entry(
    cp: CollectionPoint,
    cluster_id: str,
    centroid_lat: float,
    centroid_lng: float,
    gh_config: Optional[GraphHopperConfig] = None,
    road_tortuosity_factor: float = 1.15,
    opener: Optional[Callable[..., Any]] = None,
) -> CachedHubClusterDistance:
    """Compute a `(cpId, clusterId)` cache record via GraphHopper with Haversine fallback."""
    cfg = gh_config or GraphHopperConfig.from_env()
    now_iso = utc_now_iso()
    gh_res = fetch_graphhopper_route(
        origin_lat=cp.lat,
        origin_lng=cp.lng,
        dest_lat=centroid_lat,
        dest_lng=centroid_lng,
        config=cfg,
        opener=opener,
    )
    if gh_res is not None:
        dist_km, dur_sec = gh_res
        return CachedHubClusterDistance(
            cp_id=cp.cp_id,
            cluster_id=cluster_id,
            road_distance_km=dist_km,
            duration_sec=dur_sec,
            source=SOURCE_GRAPHHOPPER_CACHED,
            centroid_lat=centroid_lat,
            centroid_lng=centroid_lng,
            profile=cfg.profile,
            updated_at=now_iso,
        )

    straight_km = haversine_km(cp.lat, cp.lng, centroid_lat, centroid_lng)
    fallback_km = 0.0 if straight_km <= cfg.centroid_snap_tolerance_km else round(
        straight_km * road_tortuosity_factor, 3
    )
    return CachedHubClusterDistance(
        cp_id=cp.cp_id,
        cluster_id=cluster_id,
        road_distance_km=fallback_km,
        duration_sec=None,
        source=SOURCE_HAVERSINE_FALLBACK,
        centroid_lat=centroid_lat,
        centroid_lng=centroid_lng,
        profile=cfg.profile,
        updated_at=now_iso,
    )
