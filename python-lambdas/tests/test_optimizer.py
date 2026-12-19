"""Unit tests for the Clustered-Shelter Batch & Truck Optimizer (fixed INR rates & route cache)."""

from __future__ import annotations

import unittest

import lambdas.optimizer_lambda.handler as optimizer_handler
from lambdas.optimizer_lambda.optimizer import optimize_distributions
from shared.config import OptimizerConfig, TruckSpec
from shared.distance_cache import SOURCE_GRAPHHOPPER_CACHED, SOURCE_HAVERSINE_FALLBACK
from shared.models import CachedHubClusterDistance, CollectionPoint, Shelter, ShelterDemand


def _make_config(apply_caps: bool = True) -> OptimizerConfig:
    return OptimizerConfig(
        small_truck=TruckSpec("SMALL", capacity_units=50, flat_fee=250.0, per_km_cost=15.0),
        big_truck=TruckSpec("BIG", capacity_units=150, flat_fee=500.0, per_km_cost=25.0),
        min_stop_dispatch_qty=5,
        min_batch_dispatch_qty=8,
        urgent_bypass_level=3,
        hub_buffer_ratio=0.20,
        hub_buffer_min_units=5,
        depletion_penalty_per_unit=8.0,
        road_tortuosity_factor=1.0,
        max_stops_per_batch=6,
        apply_urgency_policy_caps=apply_caps,
    )


class OptimizerTests(unittest.TestCase):
    def test_fixed_rates_small_15_and_big_25_inr_per_km_advisory_cost(self) -> None:
        # Single stop at cluster centroid with cached GraphHopper distance of 10.0 km
        cps = [
            CollectionPoint("cp-1", "Hub 1", 18.5204, 73.8415, available_stock={"BLANKET": 200}),
        ]
        shelters = [
            Shelter("sh-small", "Small Demand Shelter", 18.5018, 73.8636, urgency=3, cluster_id="cls-small"),
            Shelter("sh-big", "Big Demand Shelter", 18.5400, 73.8800, urgency=3, cluster_id="cls-big"),
        ]
        # Level 3 Rule 2 = 80%:
        # sh-small: 25 * 0.8 = 20 units -> SMALL truck (250 + 15 * 10 = 400 INR)
        # sh-big: 125 * 0.8 = 100 units -> BIG truck (500 + 25 * 10 = 750 INR vs 2 SMALLs = 2*(250+150)=800 INR)
        demands = [
            ShelterDemand("sh-small", "BLANKET", needed=25, reserved=0, delivered=0),
            ShelterDemand("sh-big", "BLANKET", needed=125, reserved=0, delivered=0),
        ]
        cache = {
            ("cp-1", "cls-small"): CachedHubClusterDistance(
                "cp-1", "cls-small", road_distance_km=10.0, duration_sec=900,
                source=SOURCE_GRAPHHOPPER_CACHED, centroid_lat=18.5018, centroid_lng=73.8636,
                updated_at="2026-12-18T12:00:00Z",
            ),
            ("cp-1", "cls-big"): CachedHubClusterDistance(
                "cp-1", "cls-big", road_distance_km=10.0, duration_sec=900,
                source=SOURCE_GRAPHHOPPER_CACHED, centroid_lat=18.5400, centroid_lng=73.8800,
                updated_at="2026-12-18T12:00:00Z",
            ),
        }

        res = optimize_distributions(cps, shelters, demands, config=_make_config(), route_cache=cache)
        self.assertEqual(res["currency"], "INR")
        self.assertEqual(res["ratesLocked"], {"SMALL": 15.0, "BIG": 25.0})

        by_cluster = {b["clusterId"]: b for b in res["proposedBatches"]}
        self.assertEqual(by_cluster["cls-small"]["truckType"], "SMALL")
        self.assertEqual(by_cluster["cls-small"]["estimatedCost"], 400.0)
        self.assertEqual(by_cluster["cls-small"]["distanceSource"], SOURCE_GRAPHHOPPER_CACHED)
        self.assertEqual(by_cluster["cls-small"]["costNote"], "ADVISORY_COMPARISON_ONLY_NOT_BILLING")

        self.assertEqual(by_cluster["cls-big"]["truckType"], "BIG")
        self.assertEqual(by_cluster["cls-big"]["estimatedCost"], 750.0)

    def test_rejects_coordinator_rate_override_in_lambda_handler(self) -> None:
        resp = optimizer_handler.lambda_handler({
            "truckConfig": {"SMALL": {"perKmCost": 1.0}},
        })
        self.assertEqual(resp["error"], "FORBIDDEN_RATE_OVERRIDE")
        self.assertIn("truckConfig", resp["rejectedFields"])

        resp_flat = optimizer_handler.lambda_handler({
            "smallRatePerKm": 2.0,
            "bigRatePerKm": 5.0,
        })
        self.assertEqual(resp_flat["error"], "FORBIDDEN_RATE_OVERRIDE")

    def test_prefers_one_big_truck_over_multiple_small_trucks(self) -> None:
        cps = [
            CollectionPoint(
                cp_id="cp-central",
                name="Central Hub",
                lat=18.5204,
                lng=73.8567,
                available_stock={"BLANKET": 200, "JACKET_ADULT": 100},
            )
        ]
        shelters = [
            Shelter("sh-1", "Shelter 1", 18.5300, 73.8600, urgency=3, cluster_id="cls-001"),
            Shelter("sh-2", "Shelter 2", 18.5350, 73.8650, urgency=3, cluster_id="cls-001"),
        ]
        demands = [
            ShelterDemand("sh-1", "BLANKET", needed=100, reserved=0, delivered=0),
            ShelterDemand("sh-1", "JACKET_ADULT", needed=25, reserved=0, delivered=0),
            ShelterDemand("sh-2", "BLANKET", needed=50, reserved=0, delivered=0),
        ]

        res = optimize_distributions(cps, shelters, demands, config=_make_config(apply_caps=True))
        batches = res["proposedBatches"]
        self.assertEqual(len(batches), 1)
        self.assertEqual(batches[0]["truckType"], "BIG")
        self.assertEqual(batches[0]["totalUnits"], 140)
        self.assertEqual(batches[0]["distanceSource"], SOURCE_HAVERSINE_FALLBACK)
        self.assertEqual(res["summary"]["unmetUnits"], 35)
        self.assertTrue(all(u["holdEligible"] for u in res["unmetShelters"]))

    def test_enforces_rule1_and_rule2_and_marks_unmet_hold_eligible(self) -> None:
        cps = [
            CollectionPoint(
                cp_id="cp-hub",
                name="Hub",
                lat=18.5204,
                lng=73.8567,
                available_stock={"BLANKET": 100},
            )
        ]
        shelters = [
            Shelter("sh-l1", "Level 1 Shelter", 18.5300, 73.8600, urgency=1, cluster_id="cls-001"),
        ]
        demands = [
            ShelterDemand("sh-l1", "BLANKET", needed=100, reserved=0, delivered=0),
        ]

        res = optimize_distributions(cps, shelters, demands, config=_make_config(apply_caps=True))
        self.assertEqual(res["summary"]["totalUnitsPlanned"], 60)
        self.assertEqual(len(res["unmetShelters"]), 1)
        unmet = res["unmetShelters"][0]
        self.assertEqual(unmet["urgency"], 1)
        self.assertEqual(unmet["remainingDemand"], 40)
        self.assertTrue(unmet["holdEligible"])
        self.assertEqual(unmet["holdTtlHours"], 24)
        self.assertEqual(unmet["maxHoldQuotaQty"], 60)
        self.assertEqual(unmet["reason"], "POLICY_CAP_HELD_FOR_BACKORDER")

    def test_prunes_tiny_non_urgent_orphan_leg_and_allows_level3_bypass(self) -> None:
        cps = [
            CollectionPoint(
                cp_id="cp-1",
                name="Hub 1",
                lat=18.5204,
                lng=73.8567,
                available_stock={"JACKET_ADULT": 50},
            )
        ]
        shelters = [
            Shelter("sh-low", "Low Urgency", 18.5250, 73.8600, urgency=1, cluster_id="cls-001"),
            Shelter("sh-high", "Critical Level 3", 18.5260, 73.8610, urgency=3, cluster_id="cls-002"),
        ]
        demands = [
            ShelterDemand("sh-low", "JACKET_ADULT", needed=2, reserved=0, delivered=0),
            ShelterDemand("sh-high", "JACKET_ADULT", needed=3, reserved=0, delivered=0),
        ]

        res = optimize_distributions(cps, shelters, demands, config=_make_config(apply_caps=True))
        self.assertEqual(len(res["proposedBatches"]), 1)
        self.assertEqual(res["proposedBatches"][0]["stops"][0]["shelterId"], "sh-high")
        self.assertEqual(res["proposedBatches"][0]["totalUnits"], 2)
        low_unmet = [u for u in res["unmetShelters"] if u["shelterId"] == "sh-low"]
        self.assertEqual(len(low_unmet), 1)
        self.assertEqual(low_unmet[0]["reason"], "BELOW_MIN_DISPATCH_THRESHOLD")

    def test_soft_hub_buffer_avoids_draining_small_hub_when_rich_hub_available(self) -> None:
        cps = [
            CollectionPoint("cp-small", "Small Hub", 18.5200, 73.8560, available_stock={"BLANKET": 22}),
            CollectionPoint("cp-rich", "Rich Hub", 18.5210, 73.8560, available_stock={"BLANKET": 200}),
        ]
        shelters = [
            Shelter("sh-1", "Swargate", 18.5018, 73.8636, urgency=3, cluster_id="cls-001"),
        ]
        demands = [
            ShelterDemand("sh-1", "BLANKET", needed=25, reserved=0, delivered=0),
        ]

        res = optimize_distributions(cps, shelters, demands, config=_make_config(apply_caps=True))
        self.assertEqual(len(res["proposedBatches"]), 1)
        self.assertEqual(res["proposedBatches"][0]["cpId"], "cp-rich")
        self.assertEqual(res["proposedBatches"][0]["totalUnits"], 20)
        self.assertEqual(res["proposedBatches"][0]["depletionPenalty"], 0.0)

    def test_splits_cluster_demand_across_multiple_inventories_when_one_hub_is_insufficient(self) -> None:
        # Cluster cls-001 needs 100 blankets (Level 3 Rule 2 cap = 80 blankets).
        # cp-1 has 50 (Rule 1 90% = 45), cp-2 has 50 (Rule 1 90% = 45) -> neither can serve 80 alone!
        # Optimizer must split logically: 45 from one hub + 35 from the second hub = 80 total.
        cps = [
            CollectionPoint("cp-1", "Hub 1", 18.5200, 73.8500, available_stock={"BLANKET": 50}),
            CollectionPoint("cp-2", "Hub 2", 18.5250, 73.8550, available_stock={"BLANKET": 50}),
        ]
        shelters = [
            Shelter("sh-1", "Shelter 1", 18.5300, 73.8600, urgency=3, cluster_id="cls-001"),
            Shelter("sh-2", "Shelter 2", 18.5320, 73.8620, urgency=3, cluster_id="cls-001"),
        ]
        demands = [
            ShelterDemand("sh-1", "BLANKET", needed=50, reserved=0, delivered=0),
            ShelterDemand("sh-2", "BLANKET", needed=50, reserved=0, delivered=0),
        ]

        res = optimize_distributions(cps, shelters, demands, config=_make_config(apply_caps=True))
        batches = res["proposedBatches"]
        self.assertEqual(len(batches), 2)
        self.assertEqual({b["cpId"] for b in batches}, {"cp-1", "cp-2"})
        self.assertEqual(res["summary"]["totalUnitsPlanned"], 80)
        # Remaining 20% (10 + 10) surface as holdEligible unmet demand
        self.assertEqual(res["summary"]["unmetUnits"], 20)

    def test_splits_cluster_demand_across_inventories_for_complementary_items(self) -> None:
        # cp-1 only has BLANKET, cp-2 only has JACKET_ADULT -> cluster must receive batches from both hubs.
        cps = [
            CollectionPoint("cp-1", "Blanket Hub", 18.5200, 73.8500, available_stock={"BLANKET": 100}),
            CollectionPoint("cp-2", "Jacket Hub", 18.5250, 73.8550, available_stock={"JACKET_ADULT": 100}),
        ]
        shelters = [
            Shelter("sh-1", "Shelter 1", 18.5300, 73.8600, urgency=2, cluster_id="cls-001"),
        ]
        # Level 2 Rule 2 (70%): 30*0.7=21 blankets, 20*0.7=14 jackets
        demands = [
            ShelterDemand("sh-1", "BLANKET", needed=30, reserved=0, delivered=0),
            ShelterDemand("sh-1", "JACKET_ADULT", needed=20, reserved=0, delivered=0),
        ]

        res = optimize_distributions(cps, shelters, demands, config=_make_config(apply_caps=True))
        batches = res["proposedBatches"]
        self.assertEqual(len(batches), 2)
        by_cp = {b["cpId"]: b for b in batches}
        self.assertEqual(by_cp["cp-1"]["items"], {"BLANKET": 21})
        self.assertEqual(by_cp["cp-2"]["items"], {"JACKET_ADULT": 14})


if __name__ == "__main__":
    unittest.main()
