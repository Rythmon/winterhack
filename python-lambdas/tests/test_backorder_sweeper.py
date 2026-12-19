"""Unit tests for the 24h Pre-Expiry Alert & Hold Expiry Sweeper Lambda."""

from __future__ import annotations

import unittest

import lambdas.backorder_sweeper_lambda.handler as sweeper_handler
from lambdas.backorder_sweeper_lambda.sweeper import run_pre_expiry_and_sweep
from lambdas.backorder_sweeper_lambda.write_repo import BackorderWriteRepository
from shared.config import SweeperConfig, TableNames


class FakeSweeperRepo:
    def __init__(self, claims):
        self.claims = claims
        self.notified_ids = []
        self.released_ids = []
        self.sns_published = 0

    def query_active_expiring_claims(self, max_expires_at: int, limit: int = 100):
        return [c for c in self.claims if int(c["expiresAt"]) <= max_expires_at][:limit]

    def mark_partial_notify_sent(self, claim_id: str, now_iso=None) -> bool:
        if claim_id in self.notified_ids:
            return False
        self.notified_ids.append(claim_id)
        return True

    def release_expired_hold_transaction(self, claim, now_epoch: int, now_iso=None) -> str:
        if claim.get("simulateRace"):
            return "SKIPPED_CONCURRENT_STATE"
        self.released_ids.append(claim["claimId"])
        return "RELEASED"

    def publish_pre_expiry_alerts(self, topic_arn: str, alerts) -> int:
        self.sns_published += len(alerts)
        return len(alerts)


class FakeDdbClient:
    def __init__(self):
        self.calls = []

    def transact_write_items(self, TransactItems):
        self.calls.append(TransactItems)
        return {"ResponseMetadata": {"HTTPStatusCode": 200}}


class FakeDdbResource:
    def __init__(self, client):
        self.meta = type("Meta", (), {"client": client})()


class BackorderSweeperTests(unittest.TestCase):
    def test_sends_pre_expiry_alerts_and_sweeps_expired_holds(self) -> None:
        now = 1_800_000_000
        cfg = SweeperConfig(
            hold_ttl_seconds=86400,
            pre_expiry_alert_window_sec=7200,
            max_sweep_batch_size=50,
            alert_sns_topic_arn="arn:aws:sns:ap-south-1:123:alerts",
        )
        claims = [
            {
                "claimId": "clm-expired",
                "status": "HOLD",
                "cpId": "cp-1",
                "shelterId": "sh-1",
                "itemType": "BLANKET",
                "qty": 10,
                "expiresAt": now - 600,
            },
            {
                "claimId": "clm-expiring-soon",
                "status": "CLAIMED",
                "volunteerId": "vol-1",
                "cpId": "cp-1",
                "shelterId": "sh-2",
                "itemType": "JACKET_ADULT",
                "qty": 8,
                "expiresAt": now + 1800,
                "partialNotifySent": False,
            },
            {
                "claimId": "clm-already-notified",
                "status": "CLAIMED",
                "expiresAt": now + 1800,
                "partialNotifySent": True,
            },
            {
                "claimId": "clm-race",
                "status": "CLAIMED",
                "expiresAt": now - 10,
                "simulateRace": True,
            },
        ]

        repo = FakeSweeperRepo(claims)
        res = run_pre_expiry_and_sweep(repo, now_epoch=now, config=cfg)

        self.assertEqual(res["releasedCount"], 1)
        self.assertEqual(res["releasedClaimIds"], ["clm-expired"])
        self.assertEqual(res["skippedConcurrentCount"], 1)
        self.assertEqual(res["preExpiryAlertsCount"], 1)
        self.assertEqual(res["preExpiryAlerts"][0]["claimId"], "clm-expiring-soon")
        self.assertEqual(res["snsPublishedCount"], 1)

    def test_sweeper_transaction_never_mutates_shelter_requests_and_clears_stale_fields(self) -> None:
        fake_client = FakeDdbClient()
        repo = BackorderWriteRepository(
            tables=TableNames(),
            dynamodb_resource=FakeDdbResource(fake_client),
            dynamodb_client=fake_client,
        )
        outcome = repo.release_expired_hold_transaction(
            claim={
                "claimId": "clm-123",
                "cpId": "cp-fc-road",
                "shelterId": "sh-swargate",
                "itemType": "BLANKET",
                "qty": 12,
            },
            now_epoch=1_800_000_000,
            now_iso="2026-12-18T12:00:00Z",
        )
        self.assertEqual(outcome, "RELEASED")
        self.assertEqual(len(fake_client.calls), 1)
        tx = fake_client.calls[0]
        target_tables = {
            item["Update"]["TableName"] if "Update" in item else item["Put"]["TableName"]
            for item in tx
        }
        self.assertEqual(
            target_tables,
            {"BlanketRun_Claims", "BlanketRun_Stock", "BlanketRun_StockLedger"},
        )
        self.assertNotIn("BlanketRun_ShelterRequests", target_tables)

        claims_update_expr = tx[0]["Update"]["UpdateExpression"]
        self.assertIn("activeExpiryPk", claims_update_expr)
        self.assertIn("cooldownEligibleAt", claims_update_expr)

    def test_handler_rejects_deprecated_live_autocapture_action(self) -> None:
        res = sweeper_handler.lambda_handler({"action": "PLAN_DONATION_CAPTURE"})
        self.assertEqual(res["error"], "UNSUPPORTED_ACTION")


if __name__ == "__main__":
    unittest.main()
