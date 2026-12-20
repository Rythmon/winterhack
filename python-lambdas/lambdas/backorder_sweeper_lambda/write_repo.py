"""Isolated DynamoDB transactional write repository for backorder_sweeper_lambda.

IMPORTANT ARCHITECTURAL BOUNDARY:
- Used ONLY by `backorder_sweeper_lambda` (never imported by `optimizer_lambda`).
- Narrowed write scope: mutates ONLY `BlanketRun_Claims` (status -> EXPIRED, partialNotifySent),
  `BlanketRun_Stock` (reserved -> available), and `BlanketRun_StockLedger` (RELEASED / EXPIRED).
- NEVER mutates `BlanketRun_ShelterRequests` (`inTransit` / `remainingNeed` recalculation is owned
  by the Java Spring Boot backend / claim transaction path).
"""

from __future__ import annotations

from decimal import Decimal
import json
import logging
import os
from typing import Any, Dict, List, Optional
import uuid

from shared.config import TableNames
from shared.models import utc_now_iso

try:
    from botocore.exceptions import ClientError
except ImportError:  # Allows local unit tests without boto3 installed
    class ClientError(Exception):  # type: ignore[no-redef]
        response: Dict[str, Any] = {}

logger = logging.getLogger(__name__)


def _to_int(val: Any, default: int = 0) -> int:
    if val is None:
        return default
    if isinstance(val, Decimal):
        return int(val)
    return int(val)


class BackorderWriteRepository:
    """Narrowly-scoped DynamoDB writer isolated to 24h pre-expiry alerts & expiry sweeps."""

    def __init__(
        self,
        tables: Optional[TableNames] = None,
        dynamodb_resource: Any = None,
        dynamodb_client: Any = None,
        sns_client: Any = None,
    ) -> None:
        self.tables = tables or TableNames.from_env()
        if dynamodb_resource is not None:
            self._ddb = dynamodb_resource
            self._client = dynamodb_client or dynamodb_resource.meta.client
        else:
            import boto3

            endpoint_url = os.getenv("DYNAMODB_ENDPOINT_URL") or None
            self._ddb = boto3.resource("dynamodb", endpoint_url=endpoint_url)
            self._client = dynamodb_client or boto3.client("dynamodb", endpoint_url=endpoint_url)
        self._sns = sns_client

    def query_active_expiring_claims(self, max_expires_at: int, limit: int = 100) -> List[Dict[str, Any]]:
        """Query active HOLD/CLAIMED records via canonical sparse `active-expiry-index`.

        GSI key schema: PK = activeExpiryPk ("ACTIVE"), SK = expiresAt (N).
        """
        from boto3.dynamodb.conditions import Key

        claims_table = self._ddb.Table(self.tables.claims)
        resp = claims_table.query(
            IndexName="active-expiry-index",
            KeyConditionExpression=Key("activeExpiryPk").eq("ACTIVE")
            & Key("expiresAt").lte(Decimal(str(max_expires_at))),
            Limit=limit,
        )
        return resp.get("Items", [])

    def mark_partial_notify_sent(self, claim_id: str, now_iso: Optional[str] = None) -> bool:
        """Idempotently flag `partialNotifySent = True` so volunteers aren't spammed."""
        claims_table = self._ddb.Table(self.tables.claims)
        ts = now_iso or utc_now_iso()
        try:
            claims_table.update_item(
                Key={"claimId": claim_id},
                UpdateExpression="SET partialNotifySent = :true, updatedAt = :now",
                ConditionExpression=(
                    "attribute_exists(claimId) AND "
                    "(attribute_not_exists(partialNotifySent) OR partialNotifySent = :false)"
                ),
                ExpressionAttributeValues={
                    ":true": True,
                    ":false": False,
                    ":now": ts,
                },
            )
            return True
        except ClientError as exc:
            if exc.response.get("Error", {}).get("Code") == "ConditionalCheckFailedException":
                return False
            raise

    def release_expired_hold_transaction(
        self,
        claim: Dict[str, Any],
        now_epoch: int,
        now_iso: Optional[str] = None,
    ) -> str:
        """Atomically expire a 24h hold/claim and return reserved stock to available.

        Transaction scope (3 items):
        0. BlanketRun_Claims: status -> EXPIRED, removes activeExpiryPk & stale cooldown attrs.
        1. BlanketRun_Stock: available += qty, reserved -= qty.
        2. BlanketRun_StockLedger: appends RELEASED (note="EXPIRED") audit entry.

        Does NOT mutate BlanketRun_ShelterRequests (owned by Spring Boot backend).
        """
        ts = now_iso or utc_now_iso()
        claim_id = str(claim["claimId"])
        cp_id = str(claim["cpId"])
        shelter_id = str(claim["shelterId"])
        item_type = str(claim["itemType"])
        qty = _to_int(claim.get("qty") if claim.get("qty") is not None else claim.get("quantity"), 0)
        event_id = uuid.uuid4().hex[:12]
        event_key = f"{ts}#{event_id}"

        transact_items: List[Dict[str, Any]] = [
            {
                "Update": {
                    "TableName": self.tables.claims,
                    "Key": {"claimId": {"S": claim_id}},
                    "UpdateExpression": (
                        "SET #st = :expired, updatedAt = :now "
                        "REMOVE activeExpiryPk, previousStatus, rerouteSuggestion, cooldownEligibleAt"
                    ),
                    "ConditionExpression": "(#st = :claimed OR #st = :hold) AND expiresAt < :nowEpoch",
                    "ExpressionAttributeNames": {"#st": "status"},
                    "ExpressionAttributeValues": {
                        ":expired": {"S": "EXPIRED"},
                        ":claimed": {"S": "CLAIMED"},
                        ":hold": {"S": "HOLD"},
                        ":now": {"S": ts},
                        ":nowEpoch": {"N": str(now_epoch)},
                    },
                }
            },
            {
                "Update": {
                    "TableName": self.tables.stock,
                    "Key": {"cpId": {"S": cp_id}, "itemType": {"S": item_type}},
                    "UpdateExpression": "ADD available :q, reserved :negQ SET updatedAt = :now",
                    "ConditionExpression": "reserved >= :q",
                    "ExpressionAttributeValues": {
                        ":q": {"N": str(qty)},
                        ":negQ": {"N": str(-qty)},
                        ":now": {"S": ts},
                    },
                }
            },
            {
                "Put": {
                    "TableName": self.tables.stock_ledger,
                    "Item": {
                        "cpId": {"S": cp_id},
                        "eventKey": {"S": event_key},
                        "eventId": {"S": event_id},
                        "eventType": {"S": "RELEASED"},
                        "itemType": {"S": item_type},
                        "qty": {"N": str(qty)},
                        "actorId": {"S": "system:backorder-sweeper"},
                        "claimId": {"S": claim_id},
                        "shelterId": {"S": shelter_id},
                        "note": {"S": "EXPIRED"},
                        "createdAt": {"S": ts},
                    },
                }
            },
        ]

        try:
            self._client.transact_write_items(TransactItems=transact_items)
            return "RELEASED"
        except ClientError as exc:
            if exc.response.get("Error", {}).get("Code") == "TransactionCanceledException":
                logger.info("Skipped claim %s due to concurrent state change.", claim_id)
                return "SKIPPED_CONCURRENT_STATE"
            raise

    def publish_pre_expiry_alerts(self, topic_arn: str, alerts: List[Dict[str, Any]]) -> int:
        """Publish pre-expiry partial-delivery reminders via SNS if configured."""
        if not topic_arn or not alerts:
            return 0
        if self._sns is None:
            import boto3

            self._sns = boto3.client("sns")
        sent = 0
        for alert in alerts:
            self._sns.publish(
                TopicArn=topic_arn,
                Subject=f"Blanket Run Hold Expiring Soon ({alert['claimId']})",
                Message=json.dumps(alert),
            )
            sent += 1
        return sent
