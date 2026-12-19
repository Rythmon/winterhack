"""Strongly-typed domain models shared by Blanket Run Lambdas and unit tests."""

from __future__ import annotations

from dataclasses import dataclass, field
from datetime import datetime, timezone
from typing import Dict, List, Optional


def utc_now_iso() -> str:
    """Return current UTC time formatted as ISO-8601 string matching v1.0 schema."""
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


@dataclass
class CollectionPoint:
    """Donation collection hub with coordinates and itemized available stock."""

    cp_id: str
    name: str
    lat: float
    lng: float
    active: bool = True
    available_stock: Dict[str, int] = field(default_factory=dict)

    def total_available(self) -> int:
        return sum(max(0, qty) for qty in self.available_stock.values())


@dataclass
class Shelter:
    """Recipient shelter with coordinates, spatial cluster assignment, and urgency (1..3)."""

    shelter_id: str
    name: str
    lat: float
    lng: float
    urgency: int = 2  # Policy tiers: 1 (standard), 2 (elevated), 3 (critical)
    cluster_id: Optional[str] = None
    address: str = ""
    contact: str = ""


@dataclass
class ShelterDemand:
    """Open demand for a single (shelter, itemType) pair."""

    shelter_id: str
    item_type: str
    needed: int
    reserved: int  # Maps to ShelterRequests.inTransit (or reserved)
    delivered: int  # Maps to ShelterRequests.fulfilled (or delivered)
    status: str = "OPEN"
    remaining_need: Optional[int] = None

    @property
    def open_qty(self) -> int:
        """Compute live allocatable demand: max(0, needed - reserved - delivered)."""
        if self.status.upper() in {"FULFILLED", "CLOSED"}:
            return 0
        if self.remaining_need is not None:
            return max(0, self.remaining_need)
        return max(0, self.needed - self.reserved - self.delivered)


@dataclass
class BatchStop:
    """A single shelter delivery stop inside a proposed truck batch."""

    shelter_id: str
    shelter_name: str
    lat: float
    lng: float
    urgency: int
    stop_order: int
    items: Dict[str, int]

    @property
    def total_units(self) -> int:
        return sum(self.items.values())

    def to_dict(self) -> Dict[str, object]:
        return {
            "shelterId": self.shelter_id,
            "shelterName": self.shelter_name,
            "lat": self.lat,
            "lng": self.lng,
            "urgency": self.urgency,
            "stopOrder": self.stop_order,
            "totalUnits": self.total_units,
            "items": dict(self.items),
        }


@dataclass
class ProposedBatch:
    """Advisory single-hub truck dispatch plan produced by optimizer_lambda."""

    batch_id: str
    cluster_id: str
    cp_id: str
    cp_name: str
    truck_type: str
    truck_capacity: int
    total_units: int
    estimated_distance_km: float
    estimated_cost: float
    depletion_penalty: float
    items: Dict[str, int]
    stops: List[BatchStop]
    currency: str = "INR"
    cost_advisory_note: str = "ADVISORY_COMPARISON_ONLY_NOT_BILLING"
    hub_to_centroid_km: float = 0.0
    distance_source: str = "HAVERSINE_FALLBACK"
    estimated_duration_sec: Optional[int] = None

    def to_dict(self) -> Dict[str, object]:
        return {
            "batchId": self.batch_id,
            "clusterId": self.cluster_id,
            "cpId": self.cp_id,
            "cpName": self.cp_name,
            "truckType": self.truck_type,
            "truckCapacity": self.truck_capacity,
            "totalUnits": self.total_units,
            "estimatedDistanceKm": round(self.estimated_distance_km, 2),
            "hubToCentroidKm": round(self.hub_to_centroid_km, 2),
            "distanceSource": self.distance_source,
            "estimatedDurationSec": self.estimated_duration_sec,
            "estimatedCost": round(self.estimated_cost, 2),
            "currency": self.currency,
            "costNote": self.cost_advisory_note,
            "depletionPenalty": round(self.depletion_penalty, 2),
            "items": dict(self.items),
            "stops": [s.to_dict() for s in self.stops],
        }


@dataclass(frozen=True)
class CachedHubClusterDistance:
    """Cached road distance between a collection point (hub) and a cluster centroid."""

    cp_id: str
    cluster_id: str
    road_distance_km: float
    source: str  # "GRAPHHOPPER_CACHED" | "HAVERSINE_FALLBACK"
    updated_at: str
    duration_sec: Optional[int] = None
    centroid_lat: Optional[float] = None
    centroid_lng: Optional[float] = None
    profile: str = "car"

    def to_dict(self) -> Dict[str, object]:
        return {
            "cpId": self.cp_id,
            "clusterId": self.cluster_id,
            "roadDistanceKm": round(self.road_distance_km, 3),
            "durationSec": self.duration_sec,
            "source": self.source,
            "centroidLat": self.centroid_lat,
            "centroidLng": self.centroid_lng,
            "profile": self.profile,
            "updatedAt": self.updated_at,
        }


@dataclass
class UnmetShelterNeed:
    """Demand that could not be scheduled cleanly into a proposed truck batch."""

    shelter_id: str
    shelter_name: str
    cluster_id: Optional[str]
    urgency: int
    item_type: str
    remaining_demand: int
    reason: str
    hold_eligible: bool = True
    hold_ttl_hours: int = 24
    max_hold_quota_qty: int = 0

    def to_dict(self) -> Dict[str, object]:
        return {
            "shelterId": self.shelter_id,
            "shelterName": self.shelter_name,
            "clusterId": self.cluster_id,
            "urgency": self.urgency,
            "itemType": self.item_type,
            "remainingDemand": self.remaining_demand,
            "reason": self.reason,
            "holdEligible": self.hold_eligible,
            "holdTtlHours": self.hold_ttl_hours,
            "maxHoldQuotaQty": self.max_hold_quota_qty,
        }


@dataclass
class ClusterSummary:
    """In-memory cluster centroid and occupancy summary."""

    cluster_id: str
    centroid_lat: float
    centroid_lng: float
    member_count: int
    shelter_ids: List[str]

    def to_dict(self) -> Dict[str, object]:
        return {
            "clusterId": self.cluster_id,
            "centroidLat": self.centroid_lat,
            "centroidLng": self.centroid_lng,
            "memberCount": self.member_count,
            "shelterIds": list(self.shelter_ids),
        }
