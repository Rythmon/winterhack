"""Pure business logic for the Blanket Run Clustered-Shelter Batch & Truck Optimizer.

Design principles:
- Strictly advisory/read-only on inventory and route cache (never mutates DynamoDB or calls
  GraphHopper synchronously).
- Uses fixed server-locked truck rates (SMALL=15 INR/km, BIG=25 INR/km) for advisory comparison.
- Resolves `(cpId, clusterId)` stem road distances via `DistanceResolver` (BlanketRun_RouteCache
  with `HAVERSINE_FALLBACK` only on cache miss or stale centroid shift).
- Enforces the shared urgency policy table (shared/policy.py):
  - Rule 1 (Max Hub Draw %: 70% / 80% / 90% of initial available stock per CP).
  - Rule 2 (Max Hold % of Demand: 60% / 70% / 80% of shelter demand, combined via min()).
- Single-hub dispatch per batch (1 CollectionPoint -> 1..K stops in 1 Cluster).
- Explicit SMALL vs BIG (and hybrid) truck comparison, orphan-leg pruning, and soft hub buffer.
"""

from __future__ import annotations

from dataclasses import dataclass
import math
from typing import Dict, List, Optional, Sequence, Tuple
import uuid

from shared.config import GraphHopperConfig, OptimizerConfig, TruckSpec
from shared.distance_cache import DistanceResolver
from shared.geo import compute_centroid, estimate_route_km, haversine_km
from shared.models import (
    BatchStop,
    CachedHubClusterDistance,
    CollectionPoint,
    ProposedBatch,
    Shelter,
    ShelterDemand,
    UnmetShelterNeed,
    utc_now_iso,
)
from shared.policy import (
    HOLD_TTL_HOURS,
    max_hold_demand_qty,
    max_hub_draw_qty,
    normalize_urgency,
)


@dataclass
class _TruckPlan:
    """Internal representation of one packed truck inside a candidate multi-truck plan."""

    truck_spec: TruckSpec
    stops: List[BatchStop]
    distance_km: float
    hub_to_centroid_km: float
    distance_source: str
    estimated_duration_sec: Optional[int]
    transport_cost: float
    total_units: int
    items: Dict[str, int]


@dataclass
class _CandidateDispatch:
    """Scored candidate plan for dispatching from one CP to one cluster."""

    cp: CollectionPoint
    truck_plans: List[_TruckPlan]
    total_units: int
    total_transport_cost: float
    depletion_penalty: float
    weighted_urgency: float
    score_per_unit: float


def _compute_hub_buffer_floor(initial_avail: int, cfg: OptimizerConfig) -> int:
    """Compute the soft safety buffer floor for one item at one hub."""
    if initial_avail <= cfg.hub_buffer_min_units:
        return 0
    ratio_floor = int(math.floor(initial_avail * cfg.hub_buffer_ratio))
    return min(initial_avail - 1, max(cfg.hub_buffer_min_units, ratio_floor))


def _compute_depletion_penalty(
    cp_id: str,
    planned_items: Dict[str, int],
    remaining_stock: Dict[str, Dict[str, int]],
    initial_stock: Dict[str, Dict[str, int]],
    cfg: OptimizerConfig,
) -> float:
    """Calculate soft penalty for dipping into a CP's safety buffer."""
    penalty = 0.0
    cp_rem = remaining_stock.get(cp_id, {})
    cp_init = initial_stock.get(cp_id, {})
    for item_type, qty_used in planned_items.items():
        if qty_used <= 0:
            continue
        before = cp_rem.get(item_type, 0)
        after = max(0, before - qty_used)
        init_qty = cp_init.get(item_type, before)
        floor = _compute_hub_buffer_floor(init_qty, cfg)
        if after < floor:
            prev_dip = max(0, floor - before)
            new_dip = max(0, floor - after)
            incremental_dip = max(0, new_dip - prev_dip)
            penalty += incremental_dip * cfg.depletion_penalty_per_unit
    return round(penalty, 2)


def _compute_inter_stop_km(
    ordered_stops: Sequence[Tuple[str, float, float]],
    road_factor: float,
) -> float:
    """Compute intra-cluster stop-to-stop road distance after reaching the cluster."""
    if len(ordered_stops) <= 1:
        return 0.0
    total = 0.0
    for idx in range(len(ordered_stops) - 1):
        _, lat1, lng1 = ordered_stops[idx]
        _, lat2, lng2 = ordered_stops[idx + 1]
        total += haversine_km(lat1, lng1, lat2, lng2) * road_factor
    return round(total, 2)


def _pack_allocations_into_trucks(
    cp: CollectionPoint,
    cluster_id: str,
    centroid: Tuple[float, float],
    stem_distance: CachedHubClusterDistance,
    shelter_map: Dict[str, Shelter],
    allocations: Dict[str, Dict[str, int]],
    truck_sequence: Sequence[TruckSpec],
    cfg: OptimizerConfig,
) -> Optional[List[_TruckPlan]]:
    """Pack per-shelter multi-item allocations into a fixed sequence of trucks."""
    total_units = sum(sum(items.values()) for items in allocations.values())
    total_capacity = sum(t.capacity_units for t in truck_sequence)
    if total_units == 0 or total_units > total_capacity:
        return None

    ordered_shelter_ids = sorted(
        allocations.keys(),
        key=lambda sid: (
            -normalize_urgency(shelter_map[sid].urgency),
            haversine_km(cp.lat, cp.lng, shelter_map[sid].lat, shelter_map[sid].lng),
            sid,
        ),
    )

    pending: Dict[str, Dict[str, int]] = {
        sid: dict(allocations[sid]) for sid in ordered_shelter_ids
    }

    plans: List[_TruckPlan] = []
    for spec in truck_sequence:
        cap_left = spec.capacity_units
        truck_stops_raw: Dict[str, Dict[str, int]] = {}
        truck_items: Dict[str, int] = {}

        for sid in ordered_shelter_ids:
            if cap_left <= 0:
                break
            if len(truck_stops_raw) >= cfg.max_stops_per_batch and sid not in truck_stops_raw:
                continue
            s_items = pending.get(sid, {})
            if not s_items:
                continue

            stop_take: Dict[str, int] = {}
            for item_type in sorted(s_items.keys()):
                qty_needed = s_items[item_type]
                if qty_needed <= 0 or cap_left <= 0:
                    continue
                take = min(qty_needed, cap_left)
                if take > 0:
                    stop_take[item_type] = take
                    s_items[item_type] -= take
                    cap_left -= take
                    truck_items[item_type] = truck_items.get(item_type, 0) + take

            pending[sid] = {k: v for k, v in s_items.items() if v > 0}
            if stop_take:
                truck_stops_raw[sid] = stop_take

        if not truck_stops_raw:
            continue

        stop_coords = [
            (sid, shelter_map[sid].lat, shelter_map[sid].lng)
            for sid in truck_stops_raw
        ]
        # Order stops inside the cluster via nearest-neighbor from hub/centroid
        ordered_route_ids, _ = estimate_route_km(
            origin=centroid if len(stop_coords) > 1 else (cp.lat, cp.lng),
            stops=stop_coords,
            road_factor=cfg.road_tortuosity_factor,
        )
        ordered_stop_tuples = [
            (sid, shelter_map[sid].lat, shelter_map[sid].lng)
            for sid in ordered_route_ids
        ]
        inter_stop_km = _compute_inter_stop_km(ordered_stop_tuples, cfg.road_tortuosity_factor)
        total_route_km = round(stem_distance.road_distance_km + inter_stop_km, 2)

        stops: List[BatchStop] = []
        for idx, sid in enumerate(ordered_route_ids, start=1):
            sh = shelter_map[sid]
            stops.append(
                BatchStop(
                    shelter_id=sid,
                    shelter_name=sh.name,
                    lat=sh.lat,
                    lng=sh.lng,
                    urgency=normalize_urgency(sh.urgency),
                    stop_order=idx,
                    items=truck_stops_raw[sid],
                )
            )

        transport_cost = round(spec.flat_fee + (spec.per_km_cost * total_route_km), 2)
        plans.append(
            _TruckPlan(
                truck_spec=spec,
                stops=stops,
                distance_km=total_route_km,
                hub_to_centroid_km=stem_distance.road_distance_km,
                distance_source=stem_distance.source,
                estimated_duration_sec=stem_distance.duration_sec,
                transport_cost=transport_cost,
                total_units=sum(truck_items.values()),
                items=truck_items,
            )
        )

    if any(bool(items) for items in pending.values()):
        return None
    return plans


def _choose_optimal_truck_plans(
    cp: CollectionPoint,
    cluster_id: str,
    centroid: Tuple[float, float],
    stem_distance: CachedHubClusterDistance,
    shelter_map: Dict[str, Shelter],
    allocations: Dict[str, Dict[str, int]],
    cfg: OptimizerConfig,
) -> List[_TruckPlan]:
    """Compare SMALL-only, BIG-only, and hybrid truck combinations and return lowest cost."""
    total_units = sum(sum(items.values()) for items in allocations.values())
    if total_units <= 0:
        return []

    small = cfg.small_truck
    big = cfg.big_truck
    candidate_fleets: List[List[TruckSpec]] = []

    max_big = max(1, math.ceil(total_units / big.capacity_units))
    for num_big in range(0, max_big + 1):
        rem = max(0, total_units - num_big * big.capacity_units)
        num_small = math.ceil(rem / small.capacity_units) if rem > 0 else 0
        if num_big == 0 and num_small == 0:
            continue
        candidate_fleets.append([big] * num_big + [small] * num_small)

    if len(allocations) > cfg.max_stops_per_batch:
        candidate_fleets.append([small] * math.ceil(len(allocations) / cfg.max_stops_per_batch))

    best_plans: Optional[List[_TruckPlan]] = None
    best_cost = float("inf")
    seen_signatures = set()

    for fleet in candidate_fleets:
        sig = tuple(t.truck_type for t in fleet)
        if sig in seen_signatures:
            continue
        seen_signatures.add(sig)

        packed = _pack_allocations_into_trucks(
            cp=cp,
            cluster_id=cluster_id,
            centroid=centroid,
            stem_distance=stem_distance,
            shelter_map=shelter_map,
            allocations=allocations,
            truck_sequence=fleet,
            cfg=cfg,
        )
        if not packed:
            continue
        total_cost = sum(p.transport_cost for p in packed)
        tie_key = (round(total_cost, 2), len(packed))
        if best_plans is None or tie_key < (round(best_cost, 2), len(best_plans)):
            best_cost = total_cost
            best_plans = packed

    return best_plans or []


def _build_cp_candidate_for_cluster(
    cp: CollectionPoint,
    cluster_id: str,
    centroid: Tuple[float, float],
    stem_distance: CachedHubClusterDistance,
    cluster_shelter_ids: Sequence[str],
    shelter_map: Dict[str, Shelter],
    remaining_demand: Dict[str, Dict[str, int]],
    initial_demand: Dict[str, Dict[str, int]],
    planned_for_shelter: Dict[str, Dict[str, int]],
    remaining_stock: Dict[str, Dict[str, int]],
    initial_stock: Dict[str, Dict[str, int]],
    hub_drawn: Dict[str, Dict[str, int]],
    cfg: OptimizerConfig,
) -> Optional[_CandidateDispatch]:
    """Build and score the best single-hub allocation from `cp` to a cluster."""
    cp_avail = dict(remaining_stock.get(cp.cp_id, {}))
    if not any(v > 0 for v in cp_avail.values()):
        return None

    cp_init = initial_stock.get(cp.cp_id, {})
    cp_already_drawn = dict(hub_drawn.get(cp.cp_id, {}))

    prioritized_shelters = sorted(
        cluster_shelter_ids,
        key=lambda sid: (
            -normalize_urgency(shelter_map[sid].urgency),
            haversine_km(cp.lat, cp.lng, shelter_map[sid].lat, shelter_map[sid].lng),
            sid,
        ),
    )

    allocations: Dict[str, Dict[str, int]] = {}

    for sid in prioritized_shelters:
        s_demand = remaining_demand.get(sid, {})
        if not s_demand:
            continue

        tier = normalize_urgency(shelter_map[sid].urgency)
        tentative_stop: Dict[str, int] = {}

        for item_type in sorted(s_demand.keys()):
            rem_need = s_demand[item_type]
            avail_qty = cp_avail.get(item_type, 0)
            if rem_need <= 0 or avail_qty <= 0:
                continue

            if cfg.apply_urgency_policy_caps:
                init_hub_qty = cp_init.get(item_type, avail_qty)
                rule1_total_cap = max_hub_draw_qty(init_hub_qty, tier)
                drawn_so_far = cp_already_drawn.get(item_type, 0)
                rule1_left = max(0, min(avail_qty, rule1_total_cap - drawn_so_far))

                init_shelter_need = initial_demand[sid][item_type]
                rule2_total_cap = max_hold_demand_qty(init_shelter_need, tier)
                already_planned = planned_for_shelter.get(sid, {}).get(item_type, 0)
                rule2_left = max(0, rule2_total_cap - already_planned)

                take = min(rem_need, rule1_left, rule2_left)
            else:
                take = min(rem_need, avail_qty)

            if take > 0:
                tentative_stop[item_type] = take

        stop_total = sum(tentative_stop.values())
        if stop_total == 0:
            continue

        is_urgent = tier >= cfg.urgent_bypass_level
        if stop_total < cfg.min_stop_dispatch_qty and not is_urgent:
            continue

        allocations[sid] = tentative_stop
        for item_type, qty in tentative_stop.items():
            cp_avail[item_type] = cp_avail.get(item_type, 0) - qty
            cp_already_drawn[item_type] = cp_already_drawn.get(item_type, 0) + qty

    if not allocations:
        return None

    truck_plans = _choose_optimal_truck_plans(
        cp=cp,
        cluster_id=cluster_id,
        centroid=centroid,
        stem_distance=stem_distance,
        shelter_map=shelter_map,
        allocations=allocations,
        cfg=cfg,
    )
    if not truck_plans:
        return None

    filtered_plans: List[_TruckPlan] = []
    for plan in truck_plans:
        has_urgent_stop = any(s.urgency >= cfg.urgent_bypass_level for s in plan.stops)
        if plan.total_units < cfg.min_batch_dispatch_qty and not has_urgent_stop:
            continue
        filtered_plans.append(plan)

    if not filtered_plans:
        return None

    total_units = sum(p.total_units for p in filtered_plans)
    total_transport_cost = round(sum(p.transport_cost for p in filtered_plans), 2)

    combined_items: Dict[str, int] = {}
    weighted_urgency_sum = 0.0
    for plan in filtered_plans:
        for k, v in plan.items.items():
            combined_items[k] = combined_items.get(k, 0) + v
        for stop in plan.stops:
            weighted_urgency_sum += stop.urgency * stop.total_units

    depletion_penalty = _compute_depletion_penalty(
        cp_id=cp.cp_id,
        planned_items=combined_items,
        remaining_stock=remaining_stock,
        initial_stock=initial_stock,
        cfg=cfg,
    )

    avg_urgency = weighted_urgency_sum / max(1, total_units)
    score_per_unit = (total_transport_cost + depletion_penalty) / max(1, total_units) - (
        avg_urgency * 0.25
    )

    return _CandidateDispatch(
        cp=cp,
        truck_plans=filtered_plans,
        total_units=total_units,
        total_transport_cost=total_transport_cost,
        depletion_penalty=depletion_penalty,
        weighted_urgency=avg_urgency,
        score_per_unit=round(score_per_unit, 4),
    )


def optimize_distributions(
    collection_points: Sequence[CollectionPoint],
    shelters: Sequence[Shelter],
    demands: Sequence[ShelterDemand],
    config: Optional[OptimizerConfig] = None,
    cluster_filter: Optional[Sequence[str]] = None,
    route_cache: Optional[Dict[Tuple[str, str], CachedHubClusterDistance]] = None,
    gh_config: Optional[GraphHopperConfig] = None,
) -> Dict[str, object]:
    """Compute advisory single-hub truck batches and unmet hold-eligible demand."""
    cfg = config or OptimizerConfig.from_env()
    resolver = DistanceResolver(
        cache_entries=route_cache,
        road_tortuosity_factor=cfg.road_tortuosity_factor,
        gh_config=gh_config,
    )

    active_cps = [cp for cp in collection_points if cp.active and cp.total_available() > 0]
    shelter_map: Dict[str, Shelter] = {s.shelter_id: s for s in shelters}

    # Compute full cluster centroids across all member shelters (not just those with open demand)
    all_cluster_members: Dict[str, List[Tuple[float, float]]] = {}
    for sh in shelters:
        cid = sh.cluster_id or f"unclustered:{sh.shelter_id}"
        all_cluster_members.setdefault(cid, []).append((sh.lat, sh.lng))
    cluster_centroids: Dict[str, Tuple[float, float]] = {
        cid: compute_centroid(pts) for cid, pts in all_cluster_members.items()
    }

    initial_stock: Dict[str, Dict[str, int]] = {
        cp.cp_id: dict(cp.available_stock) for cp in active_cps
    }
    remaining_stock: Dict[str, Dict[str, int]] = {
        cp.cp_id: dict(cp.available_stock) for cp in active_cps
    }
    hub_drawn: Dict[str, Dict[str, int]] = {cp.cp_id: {} for cp in active_cps}

    initial_demand: Dict[str, Dict[str, int]] = {}
    remaining_demand: Dict[str, Dict[str, int]] = {}
    planned_for_shelter: Dict[str, Dict[str, int]] = {}

    for d in demands:
        if d.shelter_id not in shelter_map:
            continue
        qty = d.open_qty
        if qty <= 0:
            continue
        i_map = initial_demand.setdefault(d.shelter_id, {})
        i_map[d.item_type] = i_map.get(d.item_type, 0) + qty
        r_map = remaining_demand.setdefault(d.shelter_id, {})
        r_map[d.item_type] = r_map.get(d.item_type, 0) + qty

    clusters: Dict[str, List[str]] = {}
    allowed_clusters = set(cluster_filter) if cluster_filter else None
    for sid, item_map in remaining_demand.items():
        if not item_map:
            continue
        sh = shelter_map[sid]
        cid = sh.cluster_id or f"unclustered:{sid}"
        if allowed_clusters is not None and cid not in allowed_clusters:
            continue
        clusters.setdefault(cid, []).append(sid)

    ordered_cluster_ids = sorted(
        clusters.keys(),
        key=lambda cid: (
            -max(normalize_urgency(shelter_map[sid].urgency) for sid in clusters[cid]),
            -sum(sum(remaining_demand[sid].values()) for sid in clusters[cid]),
            cid,
        ),
    )

    proposed_batches: List[ProposedBatch] = []

    for cid in ordered_cluster_ids:
        cluster_sids = clusters[cid]
        centroid = cluster_centroids[cid]
        while True:
            candidates: List[_CandidateDispatch] = []
            for cp in active_cps:
                stem_dist = resolver.resolve_hub_to_cluster(
                    cp=cp,
                    cluster_id=cid,
                    centroid_lat=centroid[0],
                    centroid_lng=centroid[1],
                )
                cand = _build_cp_candidate_for_cluster(
                    cp=cp,
                    cluster_id=cid,
                    centroid=centroid,
                    stem_distance=stem_dist,
                    cluster_shelter_ids=cluster_sids,
                    shelter_map=shelter_map,
                    remaining_demand=remaining_demand,
                    initial_demand=initial_demand,
                    planned_for_shelter=planned_for_shelter,
                    remaining_stock=remaining_stock,
                    initial_stock=initial_stock,
                    hub_drawn=hub_drawn,
                    cfg=cfg,
                )
                if cand is not None:
                    candidates.append(cand)

            if not candidates:
                break

            winner = min(
                candidates,
                key=lambda c: (c.score_per_unit, -c.total_units, c.cp.cp_id),
            )

            for plan in winner.truck_plans:
                batch_id = f"batch-{uuid.uuid4().hex[:10]}"
                share = plan.total_units / max(1, winner.total_units)
                truck_penalty = round(winner.depletion_penalty * share, 2)

                proposed_batches.append(
                    ProposedBatch(
                        batch_id=batch_id,
                        cluster_id=cid,
                        cp_id=winner.cp.cp_id,
                        cp_name=winner.cp.name,
                        truck_type=plan.truck_spec.truck_type,
                        truck_capacity=plan.truck_spec.capacity_units,
                        total_units=plan.total_units,
                        estimated_distance_km=plan.distance_km,
                        hub_to_centroid_km=plan.hub_to_centroid_km,
                        distance_source=plan.distance_source,
                        estimated_duration_sec=plan.estimated_duration_sec,
                        estimated_cost=plan.transport_cost,
                        depletion_penalty=truck_penalty,
                        items=plan.items,
                        stops=plan.stops,
                    )
                )

                for item_type, qty in plan.items.items():
                    remaining_stock[winner.cp.cp_id][item_type] = max(
                        0, remaining_stock[winner.cp.cp_id].get(item_type, 0) - qty
                    )
                    hub_drawn[winner.cp.cp_id][item_type] = (
                        hub_drawn[winner.cp.cp_id].get(item_type, 0) + qty
                    )
                for stop in plan.stops:
                    s_planned = planned_for_shelter.setdefault(stop.shelter_id, {})
                    for item_type, qty in stop.items.items():
                        s_planned[item_type] = s_planned.get(item_type, 0) + qty
                        cur = remaining_demand[stop.shelter_id].get(item_type, 0)
                        nxt = max(0, cur - qty)
                        if nxt == 0:
                            remaining_demand[stop.shelter_id].pop(item_type, None)
                        else:
                            remaining_demand[stop.shelter_id][item_type] = nxt

            if not any(remaining_demand.get(sid) for sid in cluster_sids):
                break

    unmet_shelters: List[UnmetShelterNeed] = []
    for cid in ordered_cluster_ids:
        for sid in sorted(clusters[cid]):
            s_rem = remaining_demand.get(sid, {})
            if not s_rem:
                continue
            sh = shelter_map[sid]
            tier = normalize_urgency(sh.urgency)
            total_rem_for_shelter = sum(s_rem.values())
            for item_type, rem_qty in sorted(s_rem.items()):
                init_need = initial_demand[sid][item_type]
                already_planned = planned_for_shelter.get(sid, {}).get(item_type, 0)
                rule2_cap = max_hold_demand_qty(init_need, tier)

                global_item_avail = sum(
                    remaining_stock[cp.cp_id].get(item_type, 0) for cp in active_cps
                )
                if not active_cps:
                    reason = "NO_ACTIVE_COLLECTION_POINT"
                elif global_item_avail <= 0:
                    reason = "INSUFFICIENT_GLOBAL_STOCK"
                elif cfg.apply_urgency_policy_caps and already_planned >= rule2_cap:
                    reason = "POLICY_CAP_HELD_FOR_BACKORDER"
                elif (
                    total_rem_for_shelter < cfg.min_stop_dispatch_qty
                    and tier < cfg.urgent_bypass_level
                ):
                    reason = "BELOW_MIN_DISPATCH_THRESHOLD"
                elif cfg.apply_urgency_policy_caps:
                    reason = "POLICY_CAP_HELD_FOR_BACKORDER"
                else:
                    reason = "BELOW_MIN_BATCH_THRESHOLD"

                unmet_shelters.append(
                    UnmetShelterNeed(
                        shelter_id=sid,
                        shelter_name=sh.name,
                        cluster_id=sh.cluster_id,
                        urgency=tier,
                        item_type=item_type,
                        remaining_demand=rem_qty,
                        reason=reason,
                        hold_eligible=True,
                        hold_ttl_hours=HOLD_TTL_HOURS,
                        max_hold_quota_qty=rule2_cap,
                    )
                )

    small_count = sum(1 for b in proposed_batches if b.truck_type == "SMALL")
    big_count = sum(1 for b in proposed_batches if b.truck_type == "BIG")

    return {
        "advisoryOnly": True,
        "policyCapsApplied": cfg.apply_urgency_policy_caps,
        "currency": "INR",
        "ratesLocked": {
            "SMALL": cfg.small_truck.per_km_cost,
            "BIG": cfg.big_truck.per_km_cost,
        },
        "generatedAt": utc_now_iso(),
        "summary": {
            "totalBatches": len(proposed_batches),
            "smallTrucks": small_count,
            "bigTrucks": big_count,
            "totalUnitsPlanned": sum(b.total_units for b in proposed_batches),
            "totalEstimatedCost": round(sum(b.estimated_cost for b in proposed_batches), 2),
            "totalDepletionPenalty": round(sum(b.depletion_penalty for b in proposed_batches), 2),
            "unmetItemsCount": len(unmet_shelters),
            "unmetUnits": sum(u.remaining_demand for u in unmet_shelters),
            "holdEligibleUnits": sum(
                u.remaining_demand for u in unmet_shelters if u.hold_eligible
            ),
        },
        "proposedBatches": [b.to_dict() for b in proposed_batches],
        "unmetShelters": [u.to_dict() for u in unmet_shelters],
    }
