"""Local end-to-end test script invoking all 3 Lambdas + GraphHopper cache & policy simulation.

Run from project root:
    python tests/run_local_demo.py
"""

from __future__ import annotations

import json
from pathlib import Path
import sys

PROJECT_ROOT = Path(__file__).resolve().parent.parent
if str(PROJECT_ROOT) not in sys.path:
    sys.path.insert(0, str(PROJECT_ROOT))

import lambdas.backorder_sweeper_lambda.handler as sweeper_handler
import lambdas.cluster_assigner_lambda.handler as cluster_handler
import lambdas.optimizer_lambda.handler as optimizer_handler
from shared.distance_cache import SOURCE_GRAPHHOPPER_CACHED
from shared.models import CachedHubClusterDistance, CollectionPoint, Shelter, ShelterDemand
from shared.policy import simulate_donation_capture_plan


class InMemoryMockRepo:
    """Drop-in mock replacement for BlanketRunRepository for local handler testing."""

    def __init__(self) -> None:
        self.cps = [
            CollectionPoint(
                cp_id="cp-fc-road",
                name="FC Road Collection Hub",
                lat=18.5204,
                lng=73.8415,
                available_stock={"BLANKET": 150, "JACKET_ADULT": 80, "SWEATER_KID": 50},
            ),
            CollectionPoint(
                cp_id="cp-kothrud",
                name="Kothrud Depot",
                lat=18.5074,
                lng=73.8077,
                available_stock={"BLANKET": 20, "JACKET_ADULT": 15},
            ),
        ]
        self.shelters = {
            "sh-deccan": Shelter("sh-deccan", "Deccan Shelter", 18.5158, 73.8418, urgency=3, cluster_id="cls-001"),
            "sh-swargate": Shelter("sh-swargate", "Swargate Shelter", 18.5018, 73.8636, urgency=2, cluster_id="cls-001"),
            "sh-hadapsar": Shelter("sh-hadapsar", "Hadapsar Camp", 18.5089, 73.9260, urgency=1, cluster_id="cls-002"),
        }
        self.demands = [
            ShelterDemand("sh-deccan", "BLANKET", needed=60, reserved=10, delivered=0),
            ShelterDemand("sh-deccan", "JACKET_ADULT", needed=35, reserved=0, delivered=5),
            ShelterDemand("sh-swargate", "BLANKET", needed=50, reserved=0, delivered=0),
            ShelterDemand("sh-swargate", "SWEATER_KID", needed=30, reserved=0, delivered=0),
            ShelterDemand("sh-hadapsar", "JACKET_ADULT", needed=2, reserved=0, delivered=0),
        ]
        self.route_cache = {
            ("cp-fc-road", "cls-001"): CachedHubClusterDistance(
                cp_id="cp-fc-road",
                cluster_id="cls-001",
                road_distance_km=2.85,
                duration_sec=420,
                source=SOURCE_GRAPHHOPPER_CACHED,
                centroid_lat=18.516133,
                centroid_lng=73.850967,
                profile="car",
                updated_at="2026-12-18T13:00:00Z",
            )
        }

    def load_collection_points_with_stock(self, only_active=True, cp_filter=None):
        return [
            cp for cp in self.cps
            if (not only_active or cp.active) and (cp_filter is None or cp.cp_id in cp_filter)
        ]

    def load_shelters(self):
        return list(self.shelters.values())

    def get_shelter(self, shelter_id: str):
        return self.shelters.get(shelter_id)

    def load_open_shelter_demands(self):
        return [d for d in self.demands if d.open_qty > 0]

    def update_shelter_cluster(self, shelter_id: str, cluster_id: str, assigned_at=None):
        if shelter_id in self.shelters:
            self.shelters[shelter_id].cluster_id = cluster_id

    def load_route_cache(self, cp_filter=None, cluster_filter=None):
        return dict(self.route_cache)

    def upsert_route_cache_entries(self, entries):
        for entry in entries:
            self.route_cache[(entry.cp_id, entry.cluster_id)] = entry
        return len(entries)


class MockSweeperWriteRepo:
    def query_active_expiring_claims(self, max_expires_at: int, limit: int = 100):
        return [
            {
                "claimId": "clm-expired-hold",
                "status": "HOLD",
                "cpId": "cp-fc-road",
                "shelterId": "sh-swargate",
                "itemType": "BLANKET",
                "qty": 12,
                "expiresAt": max_expires_at - 8000,
            },
            {
                "claimId": "clm-expiring-soon",
                "status": "CLAIMED",
                "volunteerId": "vol-1",
                "cpId": "cp-fc-road",
                "shelterId": "sh-deccan",
                "itemType": "JACKET_ADULT",
                "qty": 8,
                "expiresAt": max_expires_at - 1000,
                "partialNotifySent": False,
            },
        ]

    def mark_partial_notify_sent(self, claim_id: str, now_iso=None) -> bool:
        return True

    def release_expired_hold_transaction(self, claim, now_epoch: int, now_iso=None) -> str:
        return "RELEASED"

    def publish_pre_expiry_alerts(self, topic_arn: str, alerts) -> int:
        return 0


def main() -> None:
    mock_repo = InMemoryMockRepo()
    cluster_handler._REPO = mock_repo
    optimizer_handler._REPO = mock_repo
    sweeper_handler._WRITE_REPO = MockSweeperWriteRepo()

    print("=== 1. Cluster Assigner Lambda (New Shelter + Cache Refresh) ===")
    cluster_res = cluster_handler.lambda_handler({
        "action": "ASSIGN_SHELTER",
        "shelterId": "sh-shivajinagar",
        "name": "Shivajinagar Transit Shelter",
        "lat": 18.5308,
        "lng": 73.8475,
        "urgency": 3,
    })
    print(json.dumps(cluster_res, indent=2))

    mock_repo.shelters["sh-shivajinagar"] = Shelter(
        "sh-shivajinagar",
        "Shivajinagar Transit Shelter",
        18.5308,
        73.8475,
        urgency=3,
        cluster_id=cluster_res["clusterId"],
    )
    mock_repo.demands.append(
        ShelterDemand("sh-shivajinagar", "BLANKET", needed=25, reserved=0, delivered=0)
    )

    print("\n=== 2. Optimizer Lambda (Locked INR Rates + Cached/Fallback Distances) ===")
    with open(PROJECT_ROOT / "events" / "optimizer_event_all.json", "r", encoding="utf-8") as fh:
        opt_event = json.load(fh)
    opt_res = optimizer_handler.lambda_handler(opt_event)
    print(json.dumps(opt_res, indent=2))

    print("\n=== 3. Backorder Sweeper Lambda (Pre-Expiry Alert + Expired Release Only) ===")
    sweep_res = sweeper_handler.lambda_handler({"action": "SWEEP_AND_ALERT", "nowEpoch": 1797600000, "dryRun": True})
    print(json.dumps(sweep_res, indent=2))

    print("\n=== 4. Offline Reference: Spring Boot autoCaptureHolds (false vs true) ===")
    sample_reqs = [
        {"shelterId": "sh-shivajinagar", "itemType": "BLANKET", "urgency": 3, "needed": 30, "inTransit": 0, "fulfilled": 0, "createdAt": "2026-12-18T06:00:00Z"},
        {"shelterId": "sh-swargate", "itemType": "BLANKET", "urgency": 1, "needed": 50, "inTransit": 10, "fulfilled": 0, "createdAt": "2026-12-18T05:00:00Z"},
    ]
    print("autoCaptureHolds=False:", json.dumps(simulate_donation_capture_plan(40, "BLANKET", sample_reqs, 1797600000, auto_capture_holds=False)))
    print("autoCaptureHolds=True :", json.dumps(simulate_donation_capture_plan(40, "BLANKET", sample_reqs, 1797600000, auto_capture_holds=True)))


if __name__ == "__main__":
    main()
