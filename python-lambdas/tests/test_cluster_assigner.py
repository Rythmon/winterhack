"""Unit tests for Shelter Cluster Assignment & manual re-clustering."""

from __future__ import annotations

import unittest

from lambdas.cluster_assigner_lambda.cluster_assigner import (
    assign_cluster_for_shelter,
    recluster_all_shelters,
)
from lambdas.cluster_assigner_lambda.handler import _should_process_stream_record
from shared.config import ClusterConfig
from shared.models import Shelter


class ClusterAssignerTests(unittest.TestCase):
    def test_assigns_to_nearest_existing_cluster_within_radius(self) -> None:
        cfg = ClusterConfig(cluster_radius_km=5.0, max_shelters_per_cluster=8)
        existing = [
            Shelter("sh-1", "FC Road Shelter", 18.5204, 73.8415, cluster_id="cls-001"),
            Shelter("sh-2", "Deccan Shelter", 18.5158, 73.8418, cluster_id="cls-001"),
            Shelter("sh-far", "Hadapsar Shelter", 18.5089, 73.9260, cluster_id="cls-002"),
        ]
        # Shivajinagar is ~1.5 km from cls-001 centroid, ~8.5 km from cls-002
        new_shelter = Shelter("sh-3", "Shivajinagar", 18.5308, 73.8475, cluster_id=None)

        res = assign_cluster_for_shelter(new_shelter, existing, config=cfg)
        self.assertFalse(res.is_new_cluster)
        self.assertEqual(res.cluster_id, "cls-001")
        self.assertEqual(res.cluster_member_count, 3)
        self.assertTrue(res.changed)

    def test_creates_new_cluster_when_outside_radius(self) -> None:
        cfg = ClusterConfig(cluster_radius_km=3.0, max_shelters_per_cluster=8)
        existing = [
            Shelter("sh-1", "Central", 18.5204, 73.8567, cluster_id="cls-001"),
        ]
        far_shelter = Shelter("sh-wakad", "Wakad", 18.5987, 73.7610, cluster_id=None)

        res = assign_cluster_for_shelter(far_shelter, existing, config=cfg)
        self.assertTrue(res.is_new_cluster)
        self.assertEqual(res.cluster_id, "cls-002")
        self.assertEqual(res.cluster_member_count, 1)

    def test_respects_max_shelters_per_cluster_soft_limit(self) -> None:
        cfg = ClusterConfig(cluster_radius_km=10.0, max_shelters_per_cluster=2)
        existing = [
            Shelter("sh-1", "S1", 18.5200, 73.8560, cluster_id="cls-001"),
            Shelter("sh-2", "S2", 18.5210, 73.8570, cluster_id="cls-001"),
        ]
        nearby_third = Shelter("sh-3", "S3", 18.5205, 73.8565, cluster_id=None)

        res = assign_cluster_for_shelter(nearby_third, existing, config=cfg)
        self.assertTrue(res.is_new_cluster)
        self.assertEqual(res.cluster_id, "cls-002")

    def test_recluster_all_shelters_groups_nearby_shelters(self) -> None:
        cfg = ClusterConfig(cluster_radius_km=4.0, max_shelters_per_cluster=5)
        shelters = [
            Shelter("sh-a1", "A1", 18.5200, 73.8560, cluster_id=None),
            Shelter("sh-a2", "A2", 18.5240, 73.8590, cluster_id=None),
            Shelter("sh-b1", "B1", 18.6000, 73.7600, cluster_id=None),
        ]
        plan = recluster_all_shelters(shelters, config=cfg)
        self.assertEqual(plan["clusterCount"], 2)
        self.assertEqual(plan["changedCount"], 3)

    def test_stream_guard_skips_cluster_only_modify_to_prevent_loops(self) -> None:
        cluster_only_modify = {
            "eventName": "MODIFY",
            "dynamodb": {
                "OldImage": {"shelterId": {"S": "sh-1"}, "lat": {"N": "18.52"}, "lng": {"N": "73.85"}},
                "NewImage": {
                    "shelterId": {"S": "sh-1"},
                    "lat": {"N": "18.52"},
                    "lng": {"N": "73.85"},
                    "clusterId": {"S": "cls-001"},
                },
            },
        }
        coord_change_modify = {
            "eventName": "MODIFY",
            "dynamodb": {
                "OldImage": {
                    "shelterId": {"S": "sh-1"},
                    "lat": {"N": "18.52"},
                    "lng": {"N": "73.85"},
                    "clusterId": {"S": "cls-001"},
                },
                "NewImage": {
                    "shelterId": {"S": "sh-1"},
                    "lat": {"N": "18.60"},
                    "lng": {"N": "73.76"},
                    "clusterId": {"S": "cls-001"},
                },
            },
        }
        self.assertFalse(_should_process_stream_record(cluster_only_modify))
        self.assertTrue(_should_process_stream_record(coord_change_modify))


if __name__ == "__main__":
    unittest.main()
