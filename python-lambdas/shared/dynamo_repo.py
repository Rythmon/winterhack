"""DynamoDB data-access helpers for Blanket Run advisory Lambdas.

Strict boundary:
- Never executes TransactWriteItems or mutates Stock.available / Stock.reserved.
- Only cluster_assigner_lambda writes cluster metadata (clusterId) onto BlanketRun_Shelters.
"""

from __future__ import annotations

from decimal import Decimal
import logging
import os
from typing import Any, Dict, List, Optional, Sequence, Tuple

from shared.config import TableNames
from shared.models import (
    CachedHubClusterDistance,
    CollectionPoint,
    Shelter,
    ShelterDemand,
    utc_now_iso,
)
from shared.policy import normalize_urgency

try:
    from botocore.exceptions import ClientError
except ImportError:  # Allows pure-Python unit tests & mocked demos without boto3 installed locally
    class ClientError(Exception):  # type: ignore[no-redef]
        response: Dict[str, Any] = {}

logger = logging.getLogger(__name__)


def _to_int(value: Any, default: int = 0) -> int:
    if value is None:
        return default
    if isinstance(value, Decimal):
        return int(value)
    return int(value)


def _to_float(value: Any, default: float = 0.0) -> float:
    if value is None:
        return default
    if isinstance(value, Decimal):
        return float(value)
    return float(value)


def _scan_all(table: Any, **kwargs: Any) -> List[Dict[str, Any]]:
    """Scan all pages of a DynamoDB table (used for small reference tables like Shelters/CPs)."""
    items: List[Dict[str, Any]] = []
    response = table.scan(**kwargs)
    items.extend(response.get("Items", []))
    while "LastEvaluatedKey" in response:
        response = table.scan(ExclusiveStartKey=response["LastEvaluatedKey"], **kwargs)
        items.extend(response.get("Items", []))
    return items


def _query_all(table: Any, **kwargs: Any) -> List[Dict[str, Any]]:
    """Query all pages of a DynamoDB table or GSI."""
    items: List[Dict[str, Any]] = []
    response = table.query(**kwargs)
    items.extend(response.get("Items", []))
    while "LastEvaluatedKey" in response:
        response = table.query(ExclusiveStartKey=response["LastEvaluatedKey"], **kwargs)
        items.extend(response.get("Items", []))
    return items


class BlanketRunRepository:
    """Lightweight DynamoDB repository shared across advisory Lambdas."""

    def __init__(
        self,
        tables: Optional[TableNames] = None,
        dynamodb_resource: Any = None,
    ) -> None:
        self.tables = tables or TableNames.from_env()
        if dynamodb_resource is not None:
            self._ddb = dynamodb_resource
        else:
            import boto3

            endpoint_url = os.getenv("DYNAMODB_ENDPOINT_URL") or None
            self._ddb = boto3.resource("dynamodb", endpoint_url=endpoint_url)

    def load_collection_points_with_stock(
        self,
        only_active: bool = True,
        cp_filter: Optional[List[str]] = None,
    ) -> List[CollectionPoint]:
        """Read collection points and attach live available stock per itemType."""
        cp_table = self._ddb.Table(self.tables.collection_points)
        stock_table = self._ddb.Table(self.tables.stock)

        raw_cps = _scan_all(cp_table)
        raw_stock = _scan_all(stock_table)

        stock_by_cp: Dict[str, Dict[str, int]] = {}
        for row in raw_stock:
            cp_id = str(row["cpId"])
            item_type = str(row["itemType"])
            available = max(0, _to_int(row.get("available"), 0))
            if available > 0:
                stock_by_cp.setdefault(cp_id, {})[item_type] = available

        allowed_ids = set(cp_filter) if cp_filter else None
        result: List[CollectionPoint] = []
        for row in raw_cps:
            cp_id = str(row["cpId"])
            active = bool(row.get("active", True))
            if only_active and not active:
                continue
            if allowed_ids is not None and cp_id not in allowed_ids:
                continue
            result.append(
                CollectionPoint(
                    cp_id=cp_id,
                    name=str(row.get("name", cp_id)),
                    lat=_to_float(row.get("lat")),
                    lng=_to_float(row.get("lng")),
                    active=active,
                    available_stock=stock_by_cp.get(cp_id, {}),
                )
            )
        return result

    def load_shelters(self) -> List[Shelter]:
        """Read all shelters from BlanketRun_Shelters."""
        shelter_table = self._ddb.Table(self.tables.shelters)
        raw_shelters = _scan_all(shelter_table)
        shelters: List[Shelter] = []
        for row in raw_shelters:
            shelters.append(
                Shelter(
                    shelter_id=str(row["shelterId"]),
                    name=str(row.get("name", row["shelterId"])),
                    lat=_to_float(row.get("lat")),
                    lng=_to_float(row.get("lng")),
                    urgency=normalize_urgency(_to_int(row.get("urgency"), 2)),
                    cluster_id=row.get("clusterId"),
                    address=str(row.get("address", "")),
                    contact=str(row.get("contact", "")),
                )
            )
        return shelters

    def get_shelter(self, shelter_id: str) -> Optional[Shelter]:
        """Fetch a single shelter by PK shelterId."""
        shelter_table = self._ddb.Table(self.tables.shelters)
        resp = shelter_table.get_item(Key={"shelterId": shelter_id})
        row = resp.get("Item")
        if not row:
            return None
        return Shelter(
            shelter_id=str(row["shelterId"]),
            name=str(row.get("name", shelter_id)),
            lat=_to_float(row.get("lat")),
            lng=_to_float(row.get("lng")),
            urgency=normalize_urgency(_to_int(row.get("urgency"), 2)),
            cluster_id=row.get("clusterId"),
            address=str(row.get("address", "")),
            contact=str(row.get("contact", "")),
        )

    def load_open_shelter_demands(self) -> List[ShelterDemand]:
        """Load open shelter requests using status-index GSI, falling back to scan if absent."""
        req_table = self._ddb.Table(self.tables.shelter_requests)
        try:
            from boto3.dynamodb.conditions import Key

            raw_reqs = _query_all(
                req_table,
                IndexName="status-index",
                KeyConditionExpression=Key("status").eq("OPEN"),
            )
        except ClientError as exc:
            code = exc.response.get("Error", {}).get("Code", "")
            logger.warning("status-index query failed (%s); falling back to table scan.", code)
            raw_reqs = _scan_all(req_table)

        demands: List[ShelterDemand] = []
        for row in raw_reqs:
            status = str(row.get("status", "OPEN"))
            if status.upper() != "OPEN":
                continue
            needed = _to_int(row.get("needed"), 0)
            # Support both v1.0 schema names (inTransit/fulfilled) and prompt aliases (reserved/delivered)
            reserved = _to_int(
                row.get("inTransit") if "inTransit" in row else row.get("reserved"),
                0,
            )
            delivered = _to_int(
                row.get("fulfilled") if "fulfilled" in row else row.get("delivered"),
                0,
            )
            remaining = (
                _to_int(row["remainingNeed"]) if "remainingNeed" in row and row["remainingNeed"] is not None else None
            )
            demand = ShelterDemand(
                shelter_id=str(row["shelterId"]),
                item_type=str(row["itemType"]),
                needed=needed,
                reserved=reserved,
                delivered=delivered,
                status=status,
                remaining_need=remaining,
            )
            if demand.open_qty > 0:
                demands.append(demand)
        return demands

    def update_shelter_cluster(
        self,
        shelter_id: str,
        cluster_id: str,
        assigned_at: Optional[str] = None,
    ) -> None:
        """Persist only clusterId metadata on BlanketRun_Shelters (never touches stock)."""
        shelter_table = self._ddb.Table(self.tables.shelters)
        ts = assigned_at or utc_now_iso()
        shelter_table.update_item(
            Key={"shelterId": shelter_id},
            UpdateExpression="SET clusterId = :cid, clusterAssignedAt = :ts, updatedAt = :ts",
            ConditionExpression="attribute_exists(shelterId)",
            ExpressionAttributeValues={
                ":cid": cluster_id,
                ":ts": ts,
            },
        )

    def load_route_cache(
        self,
        cp_filter: Optional[List[str]] = None,
        cluster_filter: Optional[List[str]] = None,
    ) -> Dict[Tuple[str, str], CachedHubClusterDistance]:
        """Load cached `(cpId, clusterId)` road distances from BlanketRun_RouteCache."""
        cache_table = self._ddb.Table(self.tables.route_cache)
        try:
            raw_rows = _scan_all(cache_table)
        except ClientError as exc:
            code = exc.response.get("Error", {}).get("Code", "")
            logger.warning("RouteCache scan failed (%s); falling back to Haversine.", code)
            return {}

        allowed_cps = set(cp_filter) if cp_filter else None
        allowed_clusters = set(cluster_filter) if cluster_filter else None
        result: Dict[Tuple[str, str], CachedHubClusterDistance] = {}
        for row in raw_rows:
            cp_id = str(row["cpId"])
            cluster_id = str(row["clusterId"])
            if allowed_cps is not None and cp_id not in allowed_cps:
                continue
            if allowed_clusters is not None and cluster_id not in allowed_clusters:
                continue
            dur = row.get("durationSec")
            result[(cp_id, cluster_id)] = CachedHubClusterDistance(
                cp_id=cp_id,
                cluster_id=cluster_id,
                road_distance_km=_to_float(row.get("roadDistanceKm"), 0.0),
                duration_sec=_to_int(dur) if dur is not None else None,
                source=str(row.get("source", "HAVERSINE_FALLBACK")),
                centroid_lat=_to_float(row["centroidLat"]) if row.get("centroidLat") is not None else None,
                centroid_lng=_to_float(row["centroidLng"]) if row.get("centroidLng") is not None else None,
                profile=str(row.get("profile", "car")),
                updated_at=str(row.get("updatedAt", "")),
            )
        return result

    def upsert_route_cache_entries(self, entries: Sequence[CachedHubClusterDistance]) -> int:
        """Persist refreshed `(cpId, clusterId)` GraphHopper distances into BlanketRun_RouteCache."""
        if not entries:
            return 0
        cache_table = self._ddb.Table(self.tables.route_cache)
        written = 0
        for entry in entries:
            item: Dict[str, Any] = {
                "cpId": entry.cp_id,
                "clusterId": entry.cluster_id,
                "roadDistanceKm": Decimal(str(round(entry.road_distance_km, 3))),
                "source": entry.source,
                "profile": entry.profile,
                "updatedAt": entry.updated_at,
            }
            if entry.duration_sec is not None:
                item["durationSec"] = int(entry.duration_sec)
            if entry.centroid_lat is not None:
                item["centroidLat"] = Decimal(str(entry.centroid_lat))
            if entry.centroid_lng is not None:
                item["centroidLng"] = Decimal(str(entry.centroid_lng))
            cache_table.put_item(Item=item)
            written += 1
        return written
