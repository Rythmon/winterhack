"""AWS Lambda entrypoint for the 24h Pre-Expiry Alert & Hold Expiry Sweeper.

Triggered by EventBridge every 5 minutes (`SWEEP_AND_ALERT`).
Note: Donation auto-capture (`autoCaptureHolds`) and shelter demand recalculation
are owned exclusively by the Java Spring Boot backend, not this Lambda.
"""

from __future__ import annotations

import json
import logging
import time
from typing import Any, Dict, Optional

from shared.config import SweeperConfig, TableNames
from lambdas.backorder_sweeper_lambda.sweeper import run_pre_expiry_and_sweep
from lambdas.backorder_sweeper_lambda.write_repo import BackorderWriteRepository

logger = logging.getLogger()
logger.setLevel(logging.INFO)

_WRITE_REPO: Optional[BackorderWriteRepository] = None


def _get_write_repo() -> BackorderWriteRepository:
    global _WRITE_REPO
    if _WRITE_REPO is None:
        _WRITE_REPO = BackorderWriteRepository(tables=TableNames.from_env())
    return _WRITE_REPO


def _parse_payload(event: Dict[str, Any]) -> Dict[str, Any]:
    if not isinstance(event, dict):
        return {}
    if "body" in event and isinstance(event["body"], str):
        try:
            return json.loads(event["body"])
        except json.JSONDecodeError:
            return {}
    if "body" in event and isinstance(event["body"], dict):
        return event["body"]
    return event


def lambda_handler(event: Dict[str, Any], context: Any = None) -> Dict[str, Any]:
    """AWS Lambda entrypoint for pre-expiry alerts & 24h hold/claim expiry sweeps."""
    payload = _parse_payload(event)
    action = str(payload.get("action", "SWEEP_AND_ALERT")).upper()
    if action != "SWEEP_AND_ALERT":
        return {
            "error": "UNSUPPORTED_ACTION",
            "message": (
                f"Action '{action}' is not executed in backorder_sweeper_lambda. "
                "Donation auto-capture and shelter demand recalculation are owned by Java Spring Boot."
            ),
        }

    now_epoch = int(payload.get("nowEpoch", time.time()))
    dry_run = bool(payload.get("dryRun", False))

    repo = _get_write_repo()
    cfg = SweeperConfig.from_env()
    result = run_pre_expiry_and_sweep(
        repo=repo,
        now_epoch=now_epoch,
        config=cfg,
        dry_run=dry_run,
    )
    logger.info(
        "Sweeper complete: scanned=%s alerts=%s released=%s skipped=%s",
        result["scannedCount"],
        result["preExpiryAlertsCount"],
        result["releasedCount"],
        result["skippedConcurrentCount"],
    )
    return result
