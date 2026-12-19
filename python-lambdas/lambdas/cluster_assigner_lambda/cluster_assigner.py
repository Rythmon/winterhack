"""Pure business logic for Blanket Run Shelter Cluster Assignment.

Responsibilities:
- Assign a new or coordinate-updated shelter to the nearest existing cluster within
  `cluster_radius_km` and `max_shelters_per_cluster`, or mint a new `clusterId`.
- Provide an explicit, manual-only `recluster_all_shelters` helper for admin maintenance
  (never run full re-clustering on read endpoints).
"""

from __future__ import annotations

from dataclasses import dataclass
import hashlib
import re
from typing import Dict, List, Optional, Sequence, Set, Tuple

from shared.config import ClusterConfig
from shared.geo import compute_centroid, haversine_km
from shared.models import ClusterSummary, Shelter


@dataclass(frozen=True)
class ClusterAssignmentResult:
    """Outcome of assigning a single shelter to a spatial cluster."""

    shelter_id: str
    cluster_id: str
    previous_cluster_id: Optional[str]
    is_new_cluster: bool
    distance_to_centroid_km: float
    centroid_lat: float
    centroid_lng: float
    cluster_member_count: int
    changed: bool

    def to_dict(self) -> Dict[str, object]:
        return {
            "shelterId": self.shelter_id,
            "clusterId": self.cluster_id,
            "previousClusterId": self.previous_cluster_id,
            "isNewCluster": self.is_new_cluster,
            "distanceToCentroidKm": round(self.distance_to_centroid_km, 3),
            "centroidLat": self.centroid_lat,
            "centroidLng": self.centroid_lng,
            "clusterMemberCount": self.cluster_member_count,
            "changed": self.changed,
        }


def build_cluster_summaries(
    shelters: Sequence[Shelter],
    exclude_shelter_id: Optional[str] = None,
) -> Dict[str, ClusterSummary]:
    """Compute centroids and member counts for all currently clustered shelters."""
    grouped: Dict[str, List[Shelter]] = {}
    for sh in shelters:
        if exclude_shelter_id and sh.shelter_id == exclude_shelter_id:
            continue
        if not sh.cluster_id:
            continue
        grouped.setdefault(sh.cluster_id, []).append(sh)

    summaries: Dict[str, ClusterSummary] = {}
    for cid, members in grouped.items():
        lat, lng = compute_centroid([(m.lat, m.lng) for m in members])
        summaries[cid] = ClusterSummary(
            cluster_id=cid,
            centroid_lat=lat,
            centroid_lng=lng,
            member_count=len(members),
            shelter_ids=[m.shelter_id for m in members],
        )
    return summaries


def _generate_next_cluster_id(
    existing_ids: Set[str],
    prefix: str,
    seed_shelter_id: str,
) -> str:
    """Generate a clean readable clusterId like cls-001 (with hash fallback on collision)."""
    max_num = 0
    pattern = re.compile(rf"^{re.escape(prefix)}(\d+)$")
    for cid in existing_ids:
        match = pattern.match(cid)
        if match:
            max_num = max(max_num, int(match.group(1)))

    candidate = f"{prefix}{max_num + 1:03d}"
    if candidate not in existing_ids:
        return candidate

    digest = hashlib.sha256(seed_shelter_id.encode("utf-8")).hexdigest()[:8]
    return f"{prefix}{digest}"


def assign_cluster_for_shelter(
    target: Shelter,
    existing_shelters: Sequence[Shelter],
    config: Optional[ClusterConfig] = None,
) -> ClusterAssignmentResult:
    """Assign `target` shelter to an existing nearby cluster or create a new clusterId."""
    cfg = config or ClusterConfig.from_env()

    # Exclude target when computing existing centroids so moved shelters don't anchor to old pos
    summaries = build_cluster_summaries(existing_shelters, exclude_shelter_id=target.shelter_id)
    all_existing_ids: Set[str] = {
        s.cluster_id for s in existing_shelters if s.cluster_id
    }

    best_cluster: Optional[ClusterSummary] = None
    best_dist = float("inf")

    for summary in summaries.values():
        if summary.member_count >= cfg.max_shelters_per_cluster:
            continue
        dist_km = haversine_km(
            target.lat,
            target.lng,
            summary.centroid_lat,
            summary.centroid_lng,
        )
        if dist_km <= cfg.cluster_radius_km:
            # Nearest centroid wins; ties prefer fewer members then deterministic clusterId
            if (dist_km, summary.member_count, summary.cluster_id) < (
                best_dist,
                best_cluster.member_count if best_cluster else 999999,
                best_cluster.cluster_id if best_cluster else "",
            ):
                best_dist = dist_km
                best_cluster = summary

    if best_cluster is not None:
        # Recompute updated centroid including the newly assigned shelter
        member_coords = [
            (s.lat, s.lng)
            for s in existing_shelters
            if s.shelter_id != target.shelter_id and s.cluster_id == best_cluster.cluster_id
        ]
        member_coords.append((target.lat, target.lng))
        new_lat, new_lng = compute_centroid(member_coords)

        return ClusterAssignmentResult(
            shelter_id=target.shelter_id,
            cluster_id=best_cluster.cluster_id,
            previous_cluster_id=target.cluster_id,
            is_new_cluster=False,
            distance_to_centroid_km=best_dist,
            centroid_lat=new_lat,
            centroid_lng=new_lng,
            cluster_member_count=best_cluster.member_count + 1,
            changed=(target.cluster_id != best_cluster.cluster_id),
        )

    # No existing cluster within radius & soft limit -> create a new cluster
    new_cid = _generate_next_cluster_id(
        existing_ids=all_existing_ids,
        prefix=cfg.cluster_id_prefix,
        seed_shelter_id=target.shelter_id,
    )
    return ClusterAssignmentResult(
        shelter_id=target.shelter_id,
        cluster_id=new_cid,
        previous_cluster_id=target.cluster_id,
        is_new_cluster=True,
        distance_to_centroid_km=0.0,
        centroid_lat=round(target.lat, 6),
        centroid_lng=round(target.lng, 6),
        cluster_member_count=1,
        changed=(target.cluster_id != new_cid),
    )


def recluster_all_shelters(
    shelters: Sequence[Shelter],
    config: Optional[ClusterConfig] = None,
) -> Dict[str, object]:
    """Optional manual-only global re-clustering helper.

    WARNING: Do NOT run this on read endpoints (GET /shelters) or inside the optimizer.
    Re-clustering changes clusterIds globally and should only be triggered deliberately
    by an admin/coordinator during maintenance windows when no batches are in flight.
    """
    cfg = config or ClusterConfig.from_env()
    if not shelters:
        return {"totalShelters": 0, "changedCount": 0, "clusters": [], "assignments": []}

    # Sort deterministically so repeated dry-runs are reproducible
    ordered = sorted(shelters, key=lambda s: (s.lat, s.lng, s.shelter_id))

    clusters: Dict[str, List[Shelter]] = {}
    centroids: Dict[str, Tuple[float, float]] = {}
    assigned_map: Dict[str, str] = {}
    seq = 0

    for sh in ordered:
        best_cid: Optional[str] = None
        best_dist = float("inf")

        for cid, (c_lat, c_lng) in centroids.items():
            if len(clusters[cid]) >= cfg.max_shelters_per_cluster:
                continue
            d = haversine_km(sh.lat, sh.lng, c_lat, c_lng)
            if d <= cfg.cluster_radius_km and d < best_dist:
                best_dist = d
                best_cid = cid

        if best_cid is None:
            seq += 1
            best_cid = f"{cfg.cluster_id_prefix}{seq:03d}"
            clusters[best_cid] = []

        clusters[best_cid].append(sh)
        centroids[best_cid] = compute_centroid([(m.lat, m.lng) for m in clusters[best_cid]])
        assigned_map[sh.shelter_id] = best_cid

    assignments = []
    changed_count = 0
    for sh in sorted(shelters, key=lambda s: s.shelter_id):
        new_cid = assigned_map[sh.shelter_id]
        changed = sh.cluster_id != new_cid
        if changed:
            changed_count += 1
        assignments.append(
            {
                "shelterId": sh.shelter_id,
                "previousClusterId": sh.cluster_id,
                "newClusterId": new_cid,
                "changed": changed,
            }
        )

    cluster_list = [
        ClusterSummary(
            cluster_id=cid,
            centroid_lat=centroids[cid][0],
            centroid_lng=centroids[cid][1],
            member_count=len(members),
            shelter_ids=[m.shelter_id for m in members],
        ).to_dict()
        for cid, members in sorted(clusters.items())
    ]

    return {
        "totalShelters": len(shelters),
        "clusterCount": len(cluster_list),
        "changedCount": changed_count,
        "clusters": cluster_list,
        "assignments": assignments,
    }
