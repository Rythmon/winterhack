"""Unit tests for GraphHopper route cache lookup, fallback, and centroid-snap edge cases."""

from __future__ import annotations

import io
import json
import unittest

from shared.config import GraphHopperConfig
from shared.distance_cache import (
    DistanceResolver,
    SOURCE_GRAPHHOPPER_CACHED,
    SOURCE_HAVERSINE_FALLBACK,
    build_route_cache_entry,
)
from shared.geo import haversine_km
from shared.models import CachedHubClusterDistance, CollectionPoint


class _FakeHttpResponse:
    def __init__(self, payload: dict):
        self._buf = io.BytesIO(json.dumps(payload).encode("utf-8"))

    def read(self) -> bytes:
        return self._buf.read()

    def __enter__(self):
        return self

    def __exit__(self, exc_type, exc, tb):
        return False


class DistanceCacheTests(unittest.TestCase):
    def test_uses_graphhopper_cached_distance_on_cache_hit(self) -> None:
        cp = CollectionPoint("cp-1", "Hub 1", 18.5204, 73.8415)
        cached = CachedHubClusterDistance(
            cp_id="cp-1",
            cluster_id="cls-001",
            road_distance_km=4.85,
            duration_sec=720,
            source=SOURCE_GRAPHHOPPER_CACHED,
            centroid_lat=18.5150,
            centroid_lng=73.8600,
            profile="car",
            updated_at="2026-12-18T12:00:00Z",
        )
        resolver = DistanceResolver(
            cache_entries={("cp-1", "cls-001"): cached},
            road_tortuosity_factor=1.15,
            gh_config=GraphHopperConfig(),
        )
        res = resolver.resolve_hub_to_cluster(cp, "cls-001", 18.5152, 73.8602)
        self.assertEqual(res.source, SOURCE_GRAPHHOPPER_CACHED)
        self.assertEqual(res.road_distance_km, 4.85)
        self.assertEqual(res.duration_sec, 720)

    def test_falls_back_to_haversine_times_tortuosity_on_cache_miss(self) -> None:
        cp = CollectionPoint("cp-1", "Hub 1", 18.5204, 73.8415)
        resolver = DistanceResolver(
            cache_entries={},
            road_tortuosity_factor=1.20,
            gh_config=GraphHopperConfig(),
        )
        res = resolver.resolve_hub_to_cluster(cp, "cls-999", 18.5018, 73.8636)
        expected = round(haversine_km(18.5204, 73.8415, 18.5018, 73.8636) * 1.20, 3)
        self.assertEqual(res.source, SOURCE_HAVERSINE_FALLBACK)
        self.assertEqual(res.road_distance_km, expected)
        self.assertIsNone(res.duration_sec)

    def test_centroid_snap_coincident_coordinates_returns_zero_km(self) -> None:
        cp = CollectionPoint("cp-1", "Hub 1", 18.5204, 73.8415)
        resolver = DistanceResolver(
            cache_entries={},
            road_tortuosity_factor=1.20,
            gh_config=GraphHopperConfig(centroid_snap_tolerance_km=0.05),
        )
        # Centroid within 15 meters of hub
        res = resolver.resolve_hub_to_cluster(cp, "cls-001", 18.52045, 73.84155)
        self.assertEqual(res.road_distance_km, 0.0)
        self.assertEqual(res.duration_sec, 0)

    def test_stale_centroid_shift_invalidates_cache_and_falls_back(self) -> None:
        cp = CollectionPoint("cp-1", "Hub 1", 18.5204, 73.8415)
        stale = CachedHubClusterDistance(
            cp_id="cp-1",
            cluster_id="cls-001",
            road_distance_km=2.5,
            duration_sec=300,
            source=SOURCE_GRAPHHOPPER_CACHED,
            centroid_lat=18.5200,
            centroid_lng=73.8500,
            profile="car",
            updated_at="2026-12-18T10:00:00Z",
        )
        resolver = DistanceResolver(
            cache_entries={("cp-1", "cls-001"): stale},
            road_tortuosity_factor=1.15,
            gh_config=GraphHopperConfig(centroid_shift_invalidate_km=0.5),
        )
        # Centroid shifted > 3 km away from cached centroid
        res = resolver.resolve_hub_to_cluster(cp, "cls-001", 18.5500, 73.8800)
        self.assertEqual(res.source, SOURCE_HAVERSINE_FALLBACK)
        self.assertGreater(res.road_distance_km, 4.0)

    def test_build_route_cache_entry_parses_graphhopper_and_handles_errors(self) -> None:
        cp = CollectionPoint("cp-1", "Hub 1", 18.5204, 73.8415)
        cfg = GraphHopperConfig(base_url="https://graphhopper.example/api/1", api_key="test-key")

        def ok_opener(url: str, timeout: float):
            self.assertIn("key=test-key", url)
            return _FakeHttpResponse({"paths": [{"distance": 6420.0, "time": 840000}]})

        ok_entry = build_route_cache_entry(
            cp=cp,
            cluster_id="cls-001",
            centroid_lat=18.5018,
            centroid_lng=73.8636,
            gh_config=cfg,
            opener=ok_opener,
        )
        self.assertEqual(ok_entry.source, SOURCE_GRAPHHOPPER_CACHED)
        self.assertEqual(ok_entry.road_distance_km, 6.42)
        self.assertEqual(ok_entry.duration_sec, 840)

        def fail_opener(url: str, timeout: float):
            raise TimeoutError("simulated timeout")

        fallback_entry = build_route_cache_entry(
            cp=cp,
            cluster_id="cls-001",
            centroid_lat=18.5018,
            centroid_lng=73.8636,
            gh_config=cfg,
            road_tortuosity_factor=1.15,
            opener=fail_opener,
        )
        self.assertEqual(fallback_entry.source, SOURCE_HAVERSINE_FALLBACK)
        self.assertIsNone(fallback_entry.duration_sec)


if __name__ == "__main__":
    unittest.main()
