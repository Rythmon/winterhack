"""AWS Lambda entrypoint for Blanket Run Clustered-Shelter Batch & Truck Optimizer.

ARM64 / Graviton compatible.
- Strictly advisory & read-only: never mutates DynamoDB and never calls GraphHopper live.
- Rejects coordinator/request-level truck rate overrides (`SMALL=15 INR/km`, `BIG=25 INR/km`).
"""

from __future__ import annotations

import json
import logging
from typing import Any, Dict, Optional

from shared.config import GraphHopperConfig, OptimizerConfig, TableNames
from shared.dynamo_repo import BlanketRunRepository
from lambdas.optimizer_lambda.optimizer import optimize_distributions

logger = logging.getLogger()
logger.setLevel(logging.INFO)

_REPO: Optional[BlanketRunRepository] = None

# Request-level keys that must NEVER be overridden by callers
_FORBIDDEN_RATE_KEYS = frozenset(
    {
        "truckConfig",
        "smallRatePerKm",
        "bigRatePerKm",
        "smallFlatFee",
        "bigFlatFee",
        "smallCapacityUnits",
        "bigCapacityUnits",
    }
)


def _get_repo() -> BlanketRunRepository:
    global _REPO
    if _REPO is None:
        _REPO = BlanketRunRepository(tables=TableNames.from_env())
    return _REPO


def _parse_event_body(event: Dict[str, Any]) -> Dict[str, Any]:
    """Support direct Lambda invoke payloads as well as API Gateway proxy events."""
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


def _is_http_proxy_event(event: Any) -> bool:
    return isinstance(event, dict) and "requestContext" in event and "http" in event.get("requestContext", {})


def _build_config_from_event(payload: Dict[str, Any]) -> OptimizerConfig:
    """Build OptimizerConfig using server-locked truck specs/rates (never caller-overridden)."""
    base = OptimizerConfig.from_env()
    return OptimizerConfig(
        small_truck=base.small_truck,
        big_truck=base.big_truck,
        min_stop_dispatch_qty=int(payload.get("minStopDispatchQty", base.min_stop_dispatch_qty)),
        min_batch_dispatch_qty=int(payload.get("minBatchDispatchQty", base.min_batch_dispatch_qty)),
        urgent_bypass_level=int(payload.get("urgentBypassLevel", base.urgent_bypass_level)),
        hub_buffer_ratio=float(payload.get("hubBufferRatio", base.hub_buffer_ratio)),
        hub_buffer_min_units=int(payload.get("hubBufferMinUnits", base.hub_buffer_min_units)),
        depletion_penalty_per_unit=float(
            payload.get("depletionPenaltyPerUnit", base.depletion_penalty_per_unit)
        ),
        road_tortuosity_factor=float(
            payload.get("roadTortuosityFactor", base.road_tortuosity_factor)
        ),
        max_stops_per_batch=int(payload.get("maxStopsPerBatch", base.max_stops_per_batch)),
        apply_urgency_policy_caps=bool(
            payload.get("applyUrgencyPolicyCaps", base.apply_urgency_policy_caps)
        ),
    )


def lambda_handler(event: Dict[str, Any], context: Any = None) -> Dict[str, Any]:
    """AWS Lambda entrypoint for advisory batch & truck optimization."""
    payload = _parse_event_body(event)
    if payload.get("action") == "ALLOCATE_COMMUNITY":
        from lambdas.optimizer_lambda.community import allocate_community
        result = allocate_community(payload)
        if _is_http_proxy_event(event):
            return {"statusCode": 200, "headers": {"Content-Type": "application/json"}, "body": json.dumps(result)}
        return result

    # Reject any attempt by a caller/coordinator to override locked transport rates or truck specs
    attempted_overrides = sorted(k for k in _FORBIDDEN_RATE_KEYS if k in payload and payload[k] is not None)
    if attempted_overrides:
        err_body = {
            "error": "FORBIDDEN_RATE_OVERRIDE",
            "message": (
                "Truck transport rates (SMALL=15 INR/km, BIG=25 INR/km) and capacities "
                "are locked to server configuration and cannot be overridden per request."
            ),
            "rejectedFields": attempted_overrides,
        }
        if _is_http_proxy_event(event):
            return {
                "statusCode": 400,
                "headers": {"Content-Type": "application/json"},
                "body": json.dumps(err_body),
            }
        return err_body

    cluster_ids = payload.get("clusterIds")
    cp_ids = payload.get("cpIds")
    cfg = _build_config_from_event(payload)

    repo = _get_repo()
    collection_points = repo.load_collection_points_with_stock(
        only_active=True,
        cp_filter=cp_ids,
    )
    shelters = repo.load_shelters()
    demands = repo.load_open_shelter_demands()
    route_cache = repo.load_route_cache(cp_filter=cp_ids, cluster_filter=cluster_ids)

    result = optimize_distributions(
        collection_points=collection_points,
        shelters=shelters,
        demands=demands,
        config=cfg,
        cluster_filter=cluster_ids,
        route_cache=route_cache,
        gh_config=GraphHopperConfig.from_env(),
    )

    logger.info(
        "Optimization complete: batches=%s units=%s unmet=%s cacheEntries=%s",
        result["summary"]["totalBatches"],
        result["summary"]["totalUnitsPlanned"],
        result["summary"]["unmetUnits"],
        len(route_cache),
    )

    if _is_http_proxy_event(event):
        return {
            "statusCode": 200,
            "headers": {"Content-Type": "application/json"},
            "body": json.dumps(result),
        }
    return result
