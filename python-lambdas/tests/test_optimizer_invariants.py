"""Randomized zero-oversell property test for the Blanket Run optimizer."""

from __future__ import annotations

from collections import defaultdict
import random
import unittest

from lambdas.optimizer_lambda.optimizer import optimize_distributions
from shared.config import OptimizerConfig, TruckSpec
from shared.models import CollectionPoint, Shelter, ShelterDemand
from shared.policy import max_hold_demand_qty, max_hub_draw_qty, normalize_urgency

ITEMS = ("BLANKET", "JACKET_ADULT", "SWEATER_KID")
CFG = OptimizerConfig(
    small_truck=TruckSpec("SMALL", capacity_units=50, flat_fee=250.0, per_km_cost=15.0),
    big_truck=TruckSpec("BIG", capacity_units=150, flat_fee=500.0, per_km_cost=25.0),
    min_stop_dispatch_qty=5, min_batch_dispatch_qty=8, urgent_bypass_level=3,
    hub_buffer_ratio=0.20, hub_buffer_min_units=5, depletion_penalty_per_unit=8.0,
    road_tortuosity_factor=1.15, max_stops_per_batch=6, apply_urgency_policy_caps=True,
)


def _canonical(plan: dict) -> dict:
    return {
        **plan,
        "generatedAt": None,
        "proposedBatches": [{k: v for k, v in b.items() if k != "batchId"} for b in plan["proposedBatches"]],
    }


class OptimizerZeroOversellTest(unittest.TestCase):
    def test_randomized_zero_oversell_invariants(self) -> None:
        rng = random.Random(20261220)
        for trial in range(2000):
            cps = [
                CollectionPoint(
                    f"cp-{i}", f"Hub {i}", rng.uniform(25.3, 25.6), rng.uniform(81.7, 82.0),
                    available_stock={it: rng.choice([0, 1, 2, 3, rng.randint(4, 250)]) for it in ITEMS},
                    active=rng.random() > 0.1,
                )
                for i in range(rng.randint(1, 5))
            ]
            shelters = [
                Shelter(
                    f"sh-{i}", f"Shelter {i}", rng.uniform(25.3, 25.6), rng.uniform(81.7, 82.0),
                    urgency=rng.randint(1, 5),
                    cluster_id=rng.choice([None, "cls-a", "cls-b", "cls-c"]),
                )
                for i in range(rng.randint(1, 8))
            ]
            demands = [
                ShelterDemand(
                    rng.choice(shelters).shelter_id, rng.choice(ITEMS),
                    needed=rng.randint(0, 180), reserved=rng.randint(0, 20), delivered=rng.randint(0, 20),
                )
                for _ in range(rng.randint(1, 18))
            ]

            init_stock = {cp.cp_id: dict(cp.available_stock) for cp in cps if cp.active}
            tiers = {s.shelter_id: normalize_urgency(s.urgency) for s in shelters}
            demand_by_key: dict[tuple[str, str], int] = defaultdict(int)
            for d in demands:
                if d.open_qty > 0:
                    demand_by_key[(d.shelter_id, d.item_type)] += d.open_qty

            plan = optimize_distributions(cps, shelters, demands, config=CFG)
            drawn: dict[tuple[str, str], int] = defaultdict(int)
            max_tier: dict[tuple[str, str], int] = defaultdict(int)
            got: dict[tuple[str, str], int] = defaultdict(int)
            for b in plan["proposedBatches"]:
                self.assertIn(b["cpId"], init_stock)
                for it, qty in b["items"].items():
                    self.assertGreater(qty, 0)
                    drawn[(b["cpId"], it)] += qty
                for stop in b["stops"]:
                    for it, qty in stop["items"].items():
                        self.assertGreater(qty, 0)
                        got[(stop["shelterId"], it)] += qty
                        max_tier[(b["cpId"], it)] = max(max_tier[(b["cpId"], it)], tiers[stop["shelterId"]])

            unmet = {(u["shelterId"], u["itemType"]): u["remainingDemand"] for u in plan["unmetShelters"]}

            for (cp_id, it), used in drawn.items():
                avail = init_stock[cp_id][it]
                self.assertLessEqual(used, avail, f"trial {trial}: hub {cp_id}/{it} oversold")
                self.assertLessEqual(used, max_hub_draw_qty(avail, max_tier[(cp_id, it)]), f"trial {trial}: Rule 1")
            for key, need in demand_by_key.items():
                self.assertLessEqual(got[key], need, f"trial {trial}: shelter {key} over-delivered")
                self.assertLessEqual(got[key], max_hold_demand_qty(need, tiers[key[0]]), f"trial {trial}: Rule 2")
                self.assertEqual(got[key] + unmet.get(key, 0), need, f"trial {trial}: mass balance {key}")
            self.assertEqual(
                plan["summary"]["totalUnitsPlanned"] + plan["summary"]["unmetUnits"], sum(demand_by_key.values())
            )
            self.assertEqual(_canonical(plan), _canonical(optimize_distributions(cps, shelters, demands, config=CFG)))


if __name__ == "__main__":
    unittest.main()
