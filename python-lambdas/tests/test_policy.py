"""Unit tests for shared/policy.py (Single Source of Truth urgency, quota, & autoCapture rules)."""

from __future__ import annotations

import unittest

from shared.policy import (
    VolunteerRuleConfig,
    compute_capped_allocation,
    evaluate_volunteer_eligibility,
    max_hold_demand_qty,
    max_hub_draw_qty,
    normalize_urgency,
    simulate_donation_capture_plan,
)


class PolicyTests(unittest.TestCase):
    def test_urgency_table_percentages_for_large_counts(self) -> None:
        self.assertEqual(max_hub_draw_qty(100, 1), 70)
        self.assertEqual(max_hold_demand_qty(100, 1), 60)

        self.assertEqual(max_hub_draw_qty(100, 2), 80)
        self.assertEqual(max_hold_demand_qty(100, 2), 70)

        self.assertEqual(max_hub_draw_qty(100, 3), 90)
        self.assertEqual(max_hold_demand_qty(100, 3), 80)

    def test_small_stock_and_demand_floor_never_stalls_at_zero(self) -> None:
        # 1..3 units never collapse to 0
        for qty in (1, 2, 3):
            for tier in (1, 2, 3):
                self.assertGreaterEqual(max_hub_draw_qty(qty, tier), 1)
                self.assertGreaterEqual(max_hold_demand_qty(qty, tier), 1)
                self.assertGreaterEqual(compute_capped_allocation(qty, qty, tier), 1)

        # Specific exact values for <= 3 vs >= 4
        self.assertEqual(compute_capped_allocation(available=2, demand=2, urgency=1), 1)
        self.assertEqual(compute_capped_allocation(available=3, demand=3, urgency=1), 1)  # min(2, 1)
        self.assertEqual(compute_capped_allocation(available=4, demand=4, urgency=1), 2)  # min(2, 2)

    def test_rule2_demand_cap_cannot_be_bypassed_by_large_available_stock(self) -> None:
        capped = compute_capped_allocation(available=1000, demand=50, urgency=1)
        self.assertEqual(capped, 30)

    def test_rule1_cumulative_draw_caps_across_multiple_stops(self) -> None:
        capped = compute_capped_allocation(
            available=45,
            demand=100,
            urgency=1,
            already_drawn_from_hub=55,
            hub_initial_available=100,
        )
        self.assertEqual(capped, 15)

    def test_legacy_urgency_4_and_5_normalize_to_level_3(self) -> None:
        self.assertEqual(normalize_urgency(4), 3)
        self.assertEqual(normalize_urgency(5), 3)
        self.assertEqual(normalize_urgency(0), 1)

    def test_rule3_separates_holds_from_delivered_and_excludes_expired_cancelled(self) -> None:
        cfg = VolunteerRuleConfig(max_active_orders_m=3, cooldown_hours=48)
        now = 1_800_000_000
        # HOLD and CLAIMED count toward M, but do NOT trigger cooldown even if timestamps exist
        claims = [
            {"status": "HOLD"},
            {"status": "CLAIMED"},
            # EXPIRED & CANCELLED with stale deliveredAtEpoch must NOT count toward M or cooldown
            {"status": "EXPIRED", "deliveredAtEpoch": now - 120},
            {"status": "CANCELLED", "deliveredAtEpoch": now - 60},
        ]

        res_l1 = evaluate_volunteer_eligibility(1, claims, now_epoch=now, config=cfg)
        self.assertTrue(res_l1.eligible)
        self.assertEqual(res_l1.active_orders_count, 2)
        self.assertFalse(res_l1.in_cooldown)

        # Add PICKED_UP -> active count hits cap M=3 -> blocks Level 1 & 2, Level 3 bypasses
        claims.append({"status": "PICKED_UP"})
        res_l2 = evaluate_volunteer_eligibility(2, claims, now_epoch=now, config=cfg)
        self.assertFalse(res_l2.eligible)
        self.assertEqual(res_l2.reason, "VOLUNTEER_CAP_REACHED")

        res_l3 = evaluate_volunteer_eligibility(3, claims, now_epoch=now, config=cfg)
        self.assertTrue(res_l3.eligible)
        self.assertTrue(res_l3.bypassed)
        self.assertEqual(res_l3.reason, "LEVEL_3_BYPASS")

    def test_only_delivered_triggers_cooldown_and_level3_bypasses(self) -> None:
        cfg = VolunteerRuleConfig(max_active_orders_m=3, cooldown_hours=48)
        now = 1_800_000_000
        claims = [
            {"status": "DELIVERED", "deliveredAtEpoch": now - 3600},  # 1h ago (< 48h)
            {"status": "CANCELLED"},
        ]

        res_l2 = evaluate_volunteer_eligibility(2, claims, now_epoch=now, config=cfg)
        self.assertFalse(res_l2.eligible)
        self.assertTrue(res_l2.in_cooldown)
        self.assertEqual(res_l2.reason, "VOLUNTEER_IN_COOLDOWN")

        res_l3 = evaluate_volunteer_eligibility(3, claims, now_epoch=now, config=cfg)
        self.assertTrue(res_l3.eligible)
        self.assertTrue(res_l3.bypassed)

    def test_autocapture_holds_false_routes_all_to_available(self) -> None:
        now = 1_800_000_000
        reqs = [
            {"shelterId": "sh-l3", "itemType": "BLANKET", "urgency": 3, "needed": 30, "inTransit": 0, "fulfilled": 0, "createdAt": "2026-12-18T02:00:00Z"},
        ]
        res = simulate_donation_capture_plan(
            donated_qty=40,
            item_type="BLANKET",
            backorder_requests=reqs,
            now_epoch=now,
            auto_capture_holds=False,
        )
        self.assertFalse(res["autoCaptureHolds"])
        self.assertEqual(res["capturedTotal"], 0)
        self.assertEqual(res["routedToAvailable"], 40)
        self.assertEqual(res["captures"], [])

    def test_autocapture_holds_true_enforces_min_rule1_rule2_and_overflow(self) -> None:
        now = 1_800_000_000
        reqs = [
            # Level 1 needing 50 -> Rule 2 cap = 30 (10 held -> room = 20)
            {"shelterId": "sh-l1", "itemType": "BLANKET", "urgency": 1, "needed": 50, "inTransit": 10, "fulfilled": 0, "createdAt": "2026-12-18T01:00:00Z"},
            # Level 3 needing 30 -> Rule 2 cap = 24
            {"shelterId": "sh-l3", "itemType": "BLANKET", "urgency": 3, "needed": 30, "inTransit": 0, "fulfilled": 0, "createdAt": "2026-12-18T02:00:00Z"},
        ]
        # Donated 50: Level 3 Rule 1 cap on 50 = 45; sh-l3 takes 24, sh-l1 takes min(20, 35-24=11)
        # Wait: for Level 1, Rule 1 cap on hub_pool(50) = 35, 24 already drawn -> 11 left!
        res = simulate_donation_capture_plan(
            donated_qty=50,
            item_type="BLANKET",
            backorder_requests=reqs,
            now_epoch=now,
            auto_capture_holds=True,
            existing_hub_available=0,
        )
        self.assertTrue(res["autoCaptureHolds"])
        self.assertEqual(res["captures"][0]["shelterId"], "sh-l3")
        self.assertEqual(res["captures"][0]["captureQty"], 24)
        self.assertEqual(res["captures"][1]["shelterId"], "sh-l1")
        self.assertEqual(res["captures"][1]["captureQty"], 11)
        self.assertEqual(res["capturedTotal"], 35)
        self.assertEqual(res["routedToAvailable"], 15)


if __name__ == "__main__":
    unittest.main()
