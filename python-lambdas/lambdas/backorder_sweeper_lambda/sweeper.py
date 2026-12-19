"""Pure business logic for 24h pre-expiry alerts and expired hold/claim stock release.

Boundary rules:
- Releases expired `HOLD` / `CLAIMED` records back to `BlanketRun_Stock.available` and logs
  to `BlanketRun_StockLedger`.
- Does NOT mutate `BlanketRun_ShelterRequests` (`inTransit` / `remainingNeed` recalculation and
  donation `autoCaptureHolds` are owned by the Java Spring Boot backend).
"""

from __future__ import annotations

from typing import Any, Dict, List, Optional, Protocol

from shared.config import SweeperConfig
from shared.models import utc_now_iso
from shared.policy import RESERVATION_HOLD_STATUSES


class SweeperRepoProtocol(Protocol):
    """Minimal repository protocol enabling pure-Python unit tests."""

    def query_active_expiring_claims(self, max_expires_at: int, limit: int = 100) -> List[Dict[str, Any]]: ...
    def mark_partial_notify_sent(self, claim_id: str, now_iso: Optional[str] = None) -> bool: ...
    def release_expired_hold_transaction(
        self, claim: Dict[str, Any], now_epoch: int, now_iso: Optional[str] = None
    ) -> str: ...
    def publish_pre_expiry_alerts(self, topic_arn: str, alerts: List[Dict[str, Any]]) -> int: ...


def run_pre_expiry_and_sweep(
    repo: SweeperRepoProtocol,
    now_epoch: int,
    config: Optional[SweeperConfig] = None,
    dry_run: bool = False,
) -> Dict[str, Any]:
    """Execute pre-expiry alert checks and 24h expired hold/claim releases.

    1. Pre-expiry alerts: active reservations (`HOLD` / `CLAIMED`) with
       `now_epoch <= expiresAt <= now_epoch + pre_expiry_alert_window_sec`
       and `partialNotifySent != True`.
    2. Expiry sweep: expired reservations (`expiresAt < now_epoch`), atomically
       marked `EXPIRED` in `Claims` with `reserved` returned to `Stock.available`.
       (`ShelterRequests` reconciliation stays in the Spring Boot transaction/stream path.)
    """
    cfg = config or SweeperConfig.from_env()
    now_iso = utc_now_iso()
    alert_cutoff = now_epoch + cfg.pre_expiry_alert_window_sec

    candidates = repo.query_active_expiring_claims(
        max_expires_at=alert_cutoff,
        limit=cfg.max_sweep_batch_size,
    )

    pre_expiry_alerts: List[Dict[str, Any]] = []
    released_claims: List[str] = []
    skipped_claims: List[str] = []

    for claim in candidates:
        status = str(claim.get("status", "")).upper()
        if status not in RESERVATION_HOLD_STATUSES:
            continue

        claim_id = str(claim["claimId"])
        expires_at = int(claim["expiresAt"])

        if expires_at < now_epoch:
            if dry_run:
                released_claims.append(claim_id)
            else:
                outcome = repo.release_expired_hold_transaction(
                    claim=claim,
                    now_epoch=now_epoch,
                    now_iso=now_iso,
                )
                if outcome == "RELEASED":
                    released_claims.append(claim_id)
                else:
                    skipped_claims.append(claim_id)
        elif now_epoch <= expires_at <= alert_cutoff:
            already_sent = bool(claim.get("partialNotifySent", False))
            if already_sent:
                continue
            marked = True if dry_run else repo.mark_partial_notify_sent(claim_id, now_iso=now_iso)
            if marked:
                minutes_left = max(0, (expires_at - now_epoch) // 60)
                pre_expiry_alerts.append(
                    {
                        "claimId": claim_id,
                        "volunteerId": claim.get("volunteerId"),
                        "cpId": claim.get("cpId"),
                        "shelterId": claim.get("shelterId"),
                        "itemType": claim.get("itemType"),
                        "qty": int(claim.get("qty") if claim.get("qty") is not None else claim.get("quantity", 0)),
                        "expiresAt": expires_at,
                        "minutesRemaining": minutes_left,
                        "actionPrompt": "CONFIRM_OR_DELIVER_PARTIAL_BEFORE_24H_EXPIRY",
                    }
                )

    sns_sent = 0
    if not dry_run and pre_expiry_alerts and cfg.alert_sns_topic_arn:
        sns_sent = repo.publish_pre_expiry_alerts(cfg.alert_sns_topic_arn, pre_expiry_alerts)

    return {
        "dryRun": dry_run,
        "executedAt": now_iso,
        "nowEpoch": now_epoch,
        "scannedCount": len(candidates),
        "preExpiryAlertsCount": len(pre_expiry_alerts),
        "snsPublishedCount": sns_sent,
        "preExpiryAlerts": pre_expiry_alerts,
        "releasedCount": len(released_claims),
        "releasedClaimIds": released_claims,
        "skippedConcurrentCount": len(skipped_claims),
        "skippedClaimIds": skipped_claims,
    }
