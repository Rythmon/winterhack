"""AWS Lambda entrypoint for Blanket Run Shelter Cluster Assignment & Route Cache Refresh.

Supports:
1. Direct / Spring Boot invocation:
   - {"action": "ASSIGN_SHELTER", "shelterId": "sh-swargate"}
   - {"action": "RECLUSTER_ALL", "dryRun": true}
   - {"action": "REFRESH_ROUTE_CACHE", "clusterIds": ["cls-001"]}
2. DynamoDB Streams on BlanketRun_Shelters (INSERT or coordinate-changing MODIFY).
   - Guards against self-trigger loops by skipping MODIFY events where lat/lng did not change
     and clusterId is already populated.
   - Populates/refreshes GraphHopper `(cpId, clusterId)` road distances into `BlanketRun_RouteCache`
     outside the hot optimizer path.
"""

from __future__ import annotations

import json
import logging
from typing import Any, Dict, Iterable, List, Optional, Set

from shared.config import ClusterConfig, GraphHopperConfig, OptimizerConfig, TableNames
from shared.distance_cache import build_route_cache_entry
from shared.dynamo_repo import BlanketRunRepository
from shared.models import Shelter, utc_now_iso
from shared.policy import normalize_urgency
from lambdas.cluster_assigner_lambda.cluster_assigner import (
    assign_cluster_for_shelter,
    build_cluster_summaries,
    recluster_all_shelters,
)

logger = logging.getLogger()
logger.setLevel(logging.INFO)

_REPO: Optional[BlanketRunRepository] = None


def _get_repo() -> BlanketRunRepository:
    global _REPO
    if _REPO is None:
        _REPO = BlanketRunRepository(tables=TableNames.from_env())
    return _REPO


def _ddb_num(attr: Optional[Dict[str, Any]], default: float = 0.0) -> float:
    if not attr:
        return default
    if "N" in attr:
        return float(attr["N"])
    return default


def _ddb_str(attr: Optional[Dict[str, Any]], default: Optional[str] = None) -> Optional[str]:
    if not attr:
        return default
    if "S" in attr:
        return str(attr["S"])
    return default


def _shelter_from_ddb_image(image: Dict[str, Any]) -> Shelter:
    return Shelter(
        shelter_id=str(_ddb_str(image.get("shelterId"), "")),
        name=str(_ddb_str(image.get("name"), "")),
        lat=_ddb_num(image.get("lat"), 0.0),
        lng=_ddb_num(image.get("lng"), 0.0),
        urgency=normalize_urgency(int(_ddb_num(image.get("urgency"), 2))),
        cluster_id=_ddb_str(image.get("clusterId")),
        address=str(_ddb_str(image.get("address"), "")),
        contact=str(_ddb_str(image.get("contact"), "")),
    )


def _should_process_stream_record(record: Dict[str, Any]) -> bool:
    """Prevent infinite loops when this Lambda itself updates clusterId on Shelters."""
    event_name = record.get("eventName")
    if event_name not in {"INSERT", "MODIFY"}:
        return False

    new_img = record.get("dynamodb", {}).get("NewImage") or {}
    if event_name == "INSERT":
        return not bool(_ddb_str(new_img.get("clusterId")))

    old_img = record.get("dynamodb", {}).get("OldImage") or {}
    old_lat = _ddb_num(old_img.get("lat"), 0.0)
    old_lng = _ddb_num(old_img.get("lng"), 0.0)
    new_lat = _ddb_num(new_img.get("lat"), 0.0)
    new_lng = _ddb_num(new_img.get("lng"), 0.0)
    coords_changed = (old_lat != new_lat) or (old_lng != new_lng)
    missing_cluster = not bool(_ddb_str(new_img.get("clusterId")))
    return coords_changed or missing_cluster


def _refresh_route_cache_for_clusters(
    repo: BlanketRunRepository,
    cluster_ids: Iterable[str],
    shelters: List[Shelter],
) -> int:
    """Refresh `(cpId, clusterId)` road distances via GraphHopper (with Haversine fallback)."""
    target_cids = {cid for cid in cluster_ids if cid}
    if not target_cids:
        return 0
    if not hasattr(repo, "upsert_route_cache_entries"):
        return 0

    summaries = build_cluster_summaries(shelters)
    cps = repo.load_collection_points_with_stock(only_active=True)
    if not cps:
        return 0

    gh_cfg = GraphHopperConfig.from_env()
    road_factor = OptimizerConfig.from_env().road_tortuosity_factor
    entries = []
    for cid in sorted(target_cids):
        summary = summaries.get(cid)
        if summary is None:
            continue
        for cp in cps:
            entries.append(
                build_route_cache_entry(
                    cp=cp,
                    cluster_id=cid,
                    centroid_lat=summary.centroid_lat,
                    centroid_lng=summary.centroid_lng,
                    gh_config=gh_cfg,
                    road_tortuosity_factor=road_factor,
                )
            )
    return repo.upsert_route_cache_entries(entries)


def _handle_dynamo_stream(
    records: List[Dict[str, Any]],
    repo: BlanketRunRepository,
    cfg: ClusterConfig,
) -> Dict[str, Any]:
    all_shelters = repo.load_shelters()
    shelter_index: Dict[str, Shelter] = {s.shelter_id: s for s in all_shelters}

    results: List[Dict[str, Any]] = []
    affected_clusters: Set[str] = set()
    batch_item_failures: List[Dict[str, str]] = []

    for rec in records:
        seq = (rec.get("dynamodb") or {}).get("SequenceNumber") or rec.get("eventID")
        try:
            if not _should_process_stream_record(rec):
                continue
            new_img = rec.get("dynamodb", {}).get("NewImage") or {}
            target = _shelter_from_ddb_image(new_img)
            if not target.shelter_id:
                continue
            prev_cluster = target.cluster_id
            shelter_index[target.shelter_id] = target
            outcome = assign_cluster_for_shelter(
                target=target,
                existing_shelters=list(shelter_index.values()),
                config=cfg,
            )
            if outcome.changed:
                repo.update_shelter_cluster(
                    shelter_id=target.shelter_id,
                    cluster_id=outcome.cluster_id,
                    assigned_at=utc_now_iso(),
                )
                target.cluster_id = outcome.cluster_id
            affected_clusters.add(outcome.cluster_id)
            if prev_cluster:
                affected_clusters.add(prev_cluster)
            results.append(outcome.to_dict())
        except Exception as exc:
            logger.exception("Failed processing shelter stream record seq=%s: %s", seq, exc)
            if seq:
                batch_item_failures.append({"itemIdentifier": str(seq)})

    cache_refreshed = _refresh_route_cache_for_clusters(
        repo=repo,
        cluster_ids=affected_clusters,
        shelters=list(shelter_index.values()),
    )
    return {
        "mode": "DYNAMODB_STREAM",
        "processed": len(results),
        "routeCacheEntriesRefreshed": cache_refreshed,
        "assignments": results,
        "batchItemFailures": batch_item_failures,
    }


def _parse_payload(event: Dict[str, Any]) -> Dict[str, Any]:
    if "body" in event and isinstance(event["body"], str):
        try:
            return json.loads(event["body"])
        except json.JSONDecodeError:
            return {}
    if "body" in event and isinstance(event["body"], dict):
        return event["body"]
    return event


def lambda_handler(event: Dict[str, Any], context: Any = None) -> Dict[str, Any]:
    """AWS Lambda entrypoint for shelter cluster assignment & route-cache refresh."""
    repo = _get_repo()
    base_cfg = ClusterConfig.from_env()

    if isinstance(event, dict) and "Records" in event:
        return _handle_dynamo_stream(event["Records"], repo, base_cfg)

    payload = _parse_payload(event)
    cfg = ClusterConfig(
        cluster_radius_km=float(payload.get("clusterRadiusKm", base_cfg.cluster_radius_km)),
        max_shelters_per_cluster=int(
            payload.get("maxSheltersPerCluster", base_cfg.max_shelters_per_cluster)
        ),
        cluster_id_prefix=str(payload.get("clusterIdPrefix", base_cfg.cluster_id_prefix)),
    )
    action = str(payload.get("action", "ASSIGN_SHELTER")).upper()

    # Path A: Explicit route-cache refresh (e.g., when a new CP is added or scheduled warmup)
    if action == "REFRESH_ROUTE_CACHE":
        shelters = repo.load_shelters()
        summaries = build_cluster_summaries(shelters)
        target_cids = payload.get("clusterIds") or list(summaries.keys())
        refreshed = _refresh_route_cache_for_clusters(repo, target_cids, shelters)
        return {
            "action": "REFRESH_ROUTE_CACHE",
            "clustersEvaluated": len(target_cids),
            "routeCacheEntriesRefreshed": refreshed,
        }

    # Path B: Manual admin re-clustering
    if action == "RECLUSTER_ALL":
        dry_run = bool(payload.get("dryRun", True))
        shelters = repo.load_shelters()
        plan = recluster_all_shelters(shelters=shelters, config=cfg)
        refreshed = 0
        if not dry_run:
            now_iso = utc_now_iso()
            shelter_map = {s.shelter_id: s for s in shelters}
            for item in plan["assignments"]:
                if item["changed"]:
                    repo.update_shelter_cluster(
                        shelter_id=item["shelterId"],
                        cluster_id=item["newClusterId"],
                        assigned_at=now_iso,
                    )
                if item["shelterId"] in shelter_map:
                    shelter_map[item["shelterId"]].cluster_id = item["newClusterId"]
            refreshed = _refresh_route_cache_for_clusters(
                repo,
                [c["clusterId"] for c in plan["clusters"]],
                list(shelter_map.values()),
            )
        plan["dryRun"] = dry_run
        plan["routeCacheEntriesRefreshed"] = refreshed
        return plan

    # Path C: Single shelter assignment (Spring Boot call on create or coordinate update)
    shelter_id = payload.get("shelterId")
    if not shelter_id:
        return {"error": "VALIDATION_ERROR", "message": "shelterId is required"}

    all_shelters = repo.load_shelters()
    existing_map = {s.shelter_id: s for s in all_shelters}

    if "lat" in payload and "lng" in payload:
        existing = existing_map.get(shelter_id)
        target = Shelter(
            shelter_id=str(shelter_id),
            name=str(payload.get("name", existing.name if existing else shelter_id)),
            lat=float(payload["lat"]),
            lng=float(payload["lng"]),
            urgency=normalize_urgency(int(payload.get("urgency", existing.urgency if existing else 2))),
            cluster_id=payload.get("clusterId", existing.cluster_id if existing else None),
        )
        existing_map[shelter_id] = target
    else:
        target = existing_map.get(shelter_id) or repo.get_shelter(str(shelter_id))
        if target is None:
            return {"error": "SHELTER_NOT_FOUND", "message": f"Shelter {shelter_id} not found"}

    dry_run = bool(payload.get("dryRun", False))
    prev_cluster_id = target.cluster_id
    outcome = assign_cluster_for_shelter(
        target=target,
        existing_shelters=list(existing_map.values()),
        config=cfg,
    )
    refreshed = 0
    if not dry_run:
        if outcome.changed:
            repo.update_shelter_cluster(
                shelter_id=target.shelter_id,
                cluster_id=outcome.cluster_id,
                assigned_at=utc_now_iso(),
            )
            target.cluster_id = outcome.cluster_id
        # Refresh route cache on cluster join / creation / coordinate move
        affected = {outcome.cluster_id}
        if prev_cluster_id:
            affected.add(prev_cluster_id)
        refreshed = _refresh_route_cache_for_clusters(
            repo=repo,
            cluster_ids=affected,
            shelters=list(existing_map.values()),
        )

    result = outcome.to_dict()
    result["dryRun"] = dry_run
    result["routeCacheEntriesRefreshed"] = refreshed
    logger.info(
        "Cluster assignment shelter=%s cluster=%s isNew=%s cacheRefreshed=%s",
        target.shelter_id,
        outcome.cluster_id,
        outcome.is_new_cluster,
        refreshed,
    )
    return result
