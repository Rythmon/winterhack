"""Idempotency and chaos-race tests for the 24h EventBridge backorder sweeper."""

from __future__ import annotations

import random
import unittest
from typing import Any, Dict, List, Optional, Tuple

from lambdas.backorder_sweeper_lambda.sweeper import run_pre_expiry_and_sweep
from shared.config import SweeperConfig

CFG = SweeperConfig(
    hold_ttl_seconds=86400,
    pre_expiry_alert_window_sec=7200,
    max_sweep_batch_size=100,
    alert_sns_topic_arn="arn:aws:sns:ap-southeast-2:902785551026:blanket-run-alerts",
)


class StatefulSweeperRepo:
    """In-memory model of Claims + Stock + StockLedger with optional chaos races."""

    def __init__(
        self,
        claims: List[Dict[str, Any]],
        stock: Dict[Tuple[str, str], Dict[str, int]],
        rng: Optional[random.Random] = None,
        skip_prob: float = 0.0,
        competitor_release_prob: float = 0.0,
    ) -> None:
        self.claims = {c["claimId"]: dict(c) for c in claims}
        self.stock = {k: dict(v) for k, v in stock.items()}
        self.ledger: List[Dict[str, Any]] = []
        self.sns_sent: List[str] = []
        self.rng = rng
        self.skip_prob = skip_prob
        self.competitor_release_prob = competitor_release_prob

    def query_active_expiring_claims(self, max_expires_at: int, limit: int = 100) -> List[Dict[str, Any]]:
        return [
            dict(c) for c in self.claims.values()
            if c.get("activeExpiryPk") == "ACTIVE" and int(c["expiresAt"]) <= max_expires_at
        ][:limit]

    def mark_partial_notify_sent(self, claim_id: str, now_iso: Optional[str] = None) -> bool:
        claim = self.claims.get(claim_id)
        if not claim or claim.get("partialNotifySent"):
            return False
        claim["partialNotifySent"] = True
        return True

    def _release_once(self, claim: Dict[str, Any], actor: str) -> bool:
        stored = self.claims[claim["claimId"]]
        if stored.get("status") not in ("HOLD", "CLAIMED"):
            return False
        bucket = self.stock[(stored["cpId"], stored["itemType"])]
        qty = int(stored["qty"])
        if bucket["reserved"] < qty:
            return False
        stored["status"] = "EXPIRED"
        stored.pop("activeExpiryPk", None)
        bucket["reserved"] -= qty
        bucket["available"] += qty
        self.ledger.append({"claimId": stored["claimId"], "qty": qty, "actor": actor})
        return True

    def release_expired_hold_transaction(
        self, claim: Dict[str, Any], now_epoch: int, now_iso: Optional[str] = None
    ) -> str:
        stored = self.claims[claim["claimId"]]
        if int(stored["expiresAt"]) >= now_epoch or stored.get("status") not in ("HOLD", "CLAIMED"):
            return "SKIPPED_CONCURRENT_STATE"
        if self.rng is not None and self.rng.random() < self.skip_prob:
            # Simulate a lost transaction race (optionally completed by another worker).
            if self.rng.random() < self.competitor_release_prob:
                self._release_once(stored, actor="competing-worker")
            return "SKIPPED_CONCURRENT_STATE"
        return "RELEASED" if self._release_once(stored, actor="sweeper") else "SKIPPED_CONCURRENT_STATE"

    def publish_pre_expiry_alerts(self, topic_arn: str, alerts: List[Dict[str, Any]]) -> int:
        self.sns_sent.extend(a["claimId"] for a in alerts)
        return len(alerts)


class SweeperIdempotencyAndChaosTests(unittest.TestCase):
    def test_sweeper_is_idempotent_on_repeated_runs(self) -> None:
        now = 1_800_000_000
        stock = {
            ("cp-1", "BLANKET"): {"available": 20, "reserved": 25},
            ("cp-1", "JACKET_ADULT"): {"available": 10, "reserved": 12},
        }
        claims = [
            {"claimId": "c-exp-hold", "status": "HOLD", "activeExpiryPk": "ACTIVE", "cpId": "cp-1", "shelterId": "sh-1", "itemType": "BLANKET", "qty": 10, "expiresAt": now - 60},
            {"claimId": "c-exp-claimed", "status": "CLAIMED", "activeExpiryPk": "ACTIVE", "cpId": "cp-1", "shelterId": "sh-2", "itemType": "BLANKET", "qty": 15, "expiresAt": now - 5},
            {"claimId": "c-soon", "status": "CLAIMED", "activeExpiryPk": "ACTIVE", "cpId": "cp-1", "shelterId": "sh-1", "itemType": "JACKET_ADULT", "qty": 8, "expiresAt": now + 900, "partialNotifySent": False},
            {"claimId": "c-notified", "status": "CLAIMED", "activeExpiryPk": "ACTIVE", "cpId": "cp-1", "shelterId": "sh-1", "itemType": "JACKET_ADULT", "qty": 4, "expiresAt": now + 900, "partialNotifySent": True},
        ]
        repo = StatefulSweeperRepo(claims, stock)

        first = run_pre_expiry_and_sweep(repo, now_epoch=now, config=CFG)
        self.assertEqual(first["releasedCount"], 2)
        self.assertEqual(set(first["releasedClaimIds"]), {"c-exp-hold", "c-exp-claimed"})
        self.assertEqual(first["preExpiryAlertsCount"], 1)
        self.assertEqual(first["snsPublishedCount"], 1)
        self.assertEqual(repo.stock[("cp-1", "BLANKET")], {"available": 45, "reserved": 0})
        self.assertEqual(repo.stock[("cp-1", "JACKET_ADULT")], {"available": 10, "reserved": 12})

        second = run_pre_expiry_and_sweep(repo, now_epoch=now, config=CFG)
        self.assertEqual(second["releasedCount"], 0)
        self.assertEqual(second["releasedClaimIds"], [])
        self.assertEqual(second["preExpiryAlertsCount"], 0)
        self.assertEqual(second["snsPublishedCount"], 0)
        self.assertEqual(len(repo.ledger), 2)
        self.assertEqual(len(repo.sns_sent), 1)
        self.assertEqual(repo.stock[("cp-1", "BLANKET")], {"available": 45, "reserved": 0})

    def test_chaos_lost_races_never_double_release_stock(self) -> None:
        now = 1_800_000_000
        rng = random.Random(20261220)
        for trial in range(500):
            n_claims = rng.randint(1, 15)
            stock: Dict[Tuple[str, str], Dict[str, int]] = {}
            claims: List[Dict[str, Any]] = []
            for i in range(n_claims):
                key = (rng.choice(["cp-1", "cp-2"]), rng.choice(["BLANKET", "JACKET_ADULT"]))
                qty = rng.randint(1, 20)
                status = rng.choice(["HOLD", "CLAIMED"])
                bucket = stock.setdefault(key, {"available": rng.randint(0, 50), "reserved": 0})
                bucket["reserved"] += qty
                claims.append({
                    "claimId": f"t{trial}-c{i}",
                    "status": status,
                    "activeExpiryPk": "ACTIVE",
                    "cpId": key[0],
                    "shelterId": f"sh-{i}",
                    "itemType": key[1],
                    "qty": qty,
                    "expiresAt": now + rng.choice([-3600, -1, 0, 1200, 9000]),
                    "partialNotifySent": rng.random() < 0.25,
                })

            expected_totals = {k: v["available"] + v["reserved"] for k, v in stock.items()}
            repo = StatefulSweeperRepo(
                claims, stock, rng=rng, skip_prob=0.5, competitor_release_prob=0.4
            )

            # Simulate multiple overlapping EventBridge runs under race contention.
            for _ in range(4):
                run_pre_expiry_and_sweep(repo, now_epoch=now, config=CFG)
                for k, total in expected_totals.items():
                    self.assertGreaterEqual(repo.stock[k]["reserved"], 0)
                    self.assertEqual(repo.stock[k]["available"] + repo.stock[k]["reserved"], total)
                ledger_ids = [e["claimId"] for e in repo.ledger]
                self.assertEqual(len(ledger_ids), len(set(ledger_ids)), "double-released claim detected")

            # Disable chaos: final self-healing sweep clears every remaining expired hold.
            repo.skip_prob = 0.0
            run_pre_expiry_and_sweep(repo, now_epoch=now, config=CFG)
            for c in repo.claims.values():
                if int(c["expiresAt"]) < now:
                    self.assertEqual(c["status"], "EXPIRED")

            # Follow-up sweep must release nothing and never duplicate alerts.
            clean = run_pre_expiry_and_sweep(repo, now_epoch=now, config=CFG)
            self.assertEqual(clean["releasedCount"], 0)
            self.assertEqual(clean["preExpiryAlertsCount"], 0)
            self.assertEqual(len(repo.sns_sent), len(set(repo.sns_sent)))


if __name__ == "__main__":
    unittest.main()
