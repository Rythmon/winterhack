"""Single Source of Truth for Blanket Run urgency, hold-cap, and volunteer-quota rules.

Policy Table:
+---------+-------------------------+--------------------------+----------------------------------+----------+
| Urgency | Rule 1: Max Hub Draw    | Rule 2: Max Hold %       | Rule 3: Volunteer Cap M &        | Hold TTL |
|         | (of available stock)    | of Shelter Demand        | Cooldown (2-3 days / 48-72h)     |          |
+---------+-------------------------+--------------------------+----------------------------------+----------+
| Level 1 | 70%                     | 60%                      | Enforced                         | 24h      |
| Level 2 | 80%                     | 70%                      | Enforced                         | 24h      |
| Level 3 | 90%                     | 80%                      | Bypassed                         | 24h      |
+---------+-------------------------+--------------------------+----------------------------------+----------+

Claim Lifecycle Separation (Rule 3):
- Holds / Reservations (`HOLD`, `CLAIMED`):
    Pre-pickup reservations. Count toward active order cap `M` if assigned to a volunteer,
    but NEVER trigger a post-delivery cooldown on their own.
- Active Volunteer Work (`PICKED_UP`, `NEEDS_REVIEW`):
    In-flight pickups. Count toward active order cap `M`.
- Fulfilled Volunteer Work (`DELIVERED`):
    Completed deliveries. ONLY `DELIVERED` claims trigger the 48-72h cooldown window
    (tracked via `deliveredAtEpoch`).
- Terminal Non-Deliveries (`EXPIRED`, `CANCELLED`):
    Strictly EXCLUDED from both active order cap `M` and cooldown windows.
    Expiry cleanup must remove/ignore any stale cached cooldown attributes.
"""

from __future__ import annotations

from dataclasses import dataclass
import math
import os
from typing import Any, Dict, Iterable, List, Optional, Sequence

HOLD_TTL_HOURS = 24
HOLD_TTL_SECONDS = HOLD_TTL_HOURS * 3600
SMALL_STOCK_FLOOR_THRESHOLD = 3

# Explicit status categories for Rule 3 cap M & cooldown enforcement
RESERVATION_HOLD_STATUSES = frozenset({"HOLD", "CLAIMED"})
ACTIVE_VOLUNTEER_WORK_STATUSES = frozenset({"PICKED_UP", "NEEDS_REVIEW"})
ACTIVE_QUOTA_STATUSES = RESERVATION_HOLD_STATUSES | ACTIVE_VOLUNTEER_WORK_STATUSES
FULFILLED_WORK_STATUSES = frozenset({"DELIVERED"})
INACTIVE_CLAIM_STATUSES = frozenset({"EXPIRED", "CANCELLED"})


@dataclass(frozen=True)
class UrgencyPolicy:
    """Policy parameters for a single urgency tier (Level 1, 2, or 3)."""

    level: int
    max_hub_draw_pct: float
    max_hold_demand_pct: float
    enforce_volunteer_cap_and_cooldown: bool
    hold_ttl_seconds: int = HOLD_TTL_SECONDS


URGENCY_POLICIES: Dict[int, UrgencyPolicy] = {
    1: UrgencyPolicy(
        level=1,
        max_hub_draw_pct=0.70,
        max_hold_demand_pct=0.60,
        enforce_volunteer_cap_and_cooldown=True,
        hold_ttl_seconds=HOLD_TTL_SECONDS,
    ),
    2: UrgencyPolicy(
        level=2,
        max_hub_draw_pct=0.80,
        max_hold_demand_pct=0.70,
        enforce_volunteer_cap_and_cooldown=True,
        hold_ttl_seconds=HOLD_TTL_SECONDS,
    ),
    3: UrgencyPolicy(
        level=3,
        max_hub_draw_pct=0.90,
        max_hold_demand_pct=0.80,
        enforce_volunteer_cap_and_cooldown=False,  # Level 3 bypasses Rule 3
        hold_ttl_seconds=HOLD_TTL_SECONDS,
    ),
}


@dataclass(frozen=True)
class VolunteerRuleConfig:
    """Configurable limits for Rule 3 (active order cap M and cooldown window)."""

    max_active_orders_m: int = int(os.getenv("VOLUNTEER_MAX_ACTIVE_ORDERS_M", "3"))
    cooldown_hours: int = int(os.getenv("VOLUNTEER_COOLDOWN_HOURS", "48"))  # 2-3 days (48-72h)


@dataclass(frozen=True)
class VolunteerEligibility:
    """Outcome of evaluating Rule 3 for a volunteer + urgency level."""

    eligible: bool
    urgency_level: int
    bypassed: bool
    active_orders_count: int
    max_active_orders_m: int
    in_cooldown: bool
    cooldown_ends_at_epoch: Optional[int]
    reason: str


def normalize_urgency(raw_urgency: Optional[int]) -> int:
    """Normalize urgency to canonical policy tiers 1, 2, or 3.

    Legacy v1.0 1..5 scores (e.g., 4 or 5) clamp cleanly to Level 3 (critical).
    """
    if raw_urgency is None:
        return 2
    val = int(raw_urgency)
    if val <= 1:
        return 1
    if val == 2:
        return 2
    return 3


def get_urgency_policy(urgency: Optional[int]) -> UrgencyPolicy:
    """Return the UrgencyPolicy row for the given normalized urgency tier."""
    return URGENCY_POLICIES[normalize_urgency(urgency)]


def _apply_pct_with_small_floor(count: int, pct: float) -> int:
    """Apply percentage cap with explicit small-count floor (<= 3 units never stalls to 0)."""
    if count <= 0:
        return 0
    floored = math.floor(count * pct)
    if count <= SMALL_STOCK_FLOOR_THRESHOLD:
        return max(1, floored)
    return floored


def max_hub_draw_qty(available: int, urgency: Optional[int]) -> int:
    """Rule 1: Maximum units drawable from a hub's initial available stock."""
    policy = get_urgency_policy(urgency)
    return _apply_pct_with_small_floor(available, policy.max_hub_draw_pct)


def max_hold_demand_qty(demand: int, urgency: Optional[int]) -> int:
    """Rule 2: Maximum units allocatable/holdable as a percentage of shelter demand."""
    policy = get_urgency_policy(urgency)
    return _apply_pct_with_small_floor(demand, policy.max_hold_demand_pct)


def compute_capped_allocation(
    available: int,
    demand: int,
    urgency: Optional[int],
    already_drawn_from_hub: int = 0,
    hub_initial_available: Optional[int] = None,
) -> int:
    """Compute final allocatable quantity enforcing min(Rule 1 remaining hub draw, Rule 2 demand cap).

    `hub_initial_available` ensures multi-stop batches from the same hub cannot exceed the
    hub's overall Rule 1 draw limit (e.g., 70% of initial stock at Level 1).
    """
    if available <= 0 or demand <= 0:
        return 0

    init_avail = available if hub_initial_available is None else max(available, hub_initial_available)
    rule1_total_hub_cap = max_hub_draw_qty(init_avail, urgency)
    rule1_remaining_cap = max(0, min(available, rule1_total_hub_cap - already_drawn_from_hub))
    rule2_demand_cap = max_hold_demand_qty(demand, urgency)
    return min(rule1_remaining_cap, rule2_demand_cap)


def evaluate_volunteer_eligibility(
    urgency: Optional[int],
    claim_records: Iterable[Dict[str, object]],
    now_epoch: int,
    config: Optional[VolunteerRuleConfig] = None,
) -> VolunteerEligibility:
    """Evaluate Rule 3 (active cap M & 2-3 day cooldown) for a volunteer.

    Status separation:
    - `EXPIRED` and `CANCELLED` claims are strictly ignored (even if stale timestamps exist).
    - `HOLD`, `CLAIMED`, `PICKED_UP`, `NEEDS_REVIEW` count toward active cap `M`.
    - ONLY `DELIVERED` claims (`deliveredAtEpoch`) trigger the cooldown window.
    - Level 3 bypasses Rule 3: a volunteer at cap M or in cooldown CAN accept Level 3 dispatches.
    """
    cfg = config or VolunteerRuleConfig()
    tier = normalize_urgency(urgency)
    policy = URGENCY_POLICIES[tier]

    active_count = 0
    latest_delivered_epoch: Optional[int] = None

    for rec in claim_records:
        status = str(rec.get("status", "")).upper()
        if status in INACTIVE_CLAIM_STATUSES:
            # Never let EXPIRED or CANCELLED records (or stale cooldown markers) count
            continue
        if status in ACTIVE_QUOTA_STATUSES:
            active_count += 1
        elif status in FULFILLED_WORK_STATUSES:
            delivered_epoch = rec.get("deliveredAtEpoch")
            if isinstance(delivered_epoch, (int, float)):
                ep = int(delivered_epoch)
                if latest_delivered_epoch is None or ep > latest_delivered_epoch:
                    latest_delivered_epoch = ep

    cooldown_sec = cfg.cooldown_hours * 3600
    cooldown_ends = (
        (latest_delivered_epoch + cooldown_sec) if latest_delivered_epoch is not None else None
    )
    in_cooldown = cooldown_ends is not None and now_epoch < cooldown_ends

    if not policy.enforce_volunteer_cap_and_cooldown:
        return VolunteerEligibility(
            eligible=True,
            urgency_level=tier,
            bypassed=True,
            active_orders_count=active_count,
            max_active_orders_m=cfg.max_active_orders_m,
            in_cooldown=in_cooldown,
            cooldown_ends_at_epoch=cooldown_ends,
            reason="LEVEL_3_BYPASS",
        )

    if active_count >= cfg.max_active_orders_m:
        return VolunteerEligibility(
            eligible=False,
            urgency_level=tier,
            bypassed=False,
            active_orders_count=active_count,
            max_active_orders_m=cfg.max_active_orders_m,
            in_cooldown=in_cooldown,
            cooldown_ends_at_epoch=cooldown_ends,
            reason="VOLUNTEER_CAP_REACHED",
        )

    if in_cooldown:
        return VolunteerEligibility(
            eligible=False,
            urgency_level=tier,
            bypassed=False,
            active_orders_count=active_count,
            max_active_orders_m=cfg.max_active_orders_m,
            in_cooldown=True,
            cooldown_ends_at_epoch=cooldown_ends,
            reason="VOLUNTEER_IN_COOLDOWN",
        )

    return VolunteerEligibility(
        eligible=True,
        urgency_level=tier,
        bypassed=False,
        active_orders_count=active_count,
        max_active_orders_m=cfg.max_active_orders_m,
        in_cooldown=False,
        cooldown_ends_at_epoch=cooldown_ends,
        reason="ELIGIBLE",
    )


def simulate_donation_capture_plan(
    donated_qty: int,
    item_type: str,
    backorder_requests: Sequence[Dict[str, Any]],
    now_epoch: int,
    auto_capture_holds: bool = False,
    existing_hub_available: int = 0,
) -> Dict[str, Any]:
    """Offline/reference policy simulation for Spring Boot `autoCaptureHolds` behavior.

    NOTE: Live donation writes & auto-capture execution are owned exclusively by the
    Java Spring Boot API (`POST /collection-points/{cpId}/donations`), never by Python Lambdas.
    - When `auto_capture_holds=False` (default): 100% of `donated_qty` routes to `available`.
    - When `auto_capture_holds=True`: reserves up to `min(Rule 1 hub draw, Rule 2 demand cap)`
      for active 24h backorders (Level 3 -> 2 -> 1, oldest first) and routes overflow to `available`.
    """
    if donated_qty <= 0:
        return {
            "autoCaptureHolds": auto_capture_holds,
            "capturedTotal": 0,
            "routedToAvailable": 0,
            "captures": [],
        }

    if not auto_capture_holds:
        return {
            "autoCaptureHolds": False,
            "capturedTotal": 0,
            "routedToAvailable": donated_qty,
            "captures": [],
        }

    ordered = sorted(
        (r for r in backorder_requests if str(r.get("itemType")) == item_type),
        key=lambda r: (
            -normalize_urgency(int(r.get("urgency", 2))),
            str(r.get("createdAt", "")),
            str(r.get("shelterId", "")),
        ),
    )

    hub_pool = max(0, existing_hub_available) + donated_qty
    donated_left = donated_qty
    hub_drawn_so_far = 0
    captures: List[Dict[str, Any]] = []
    expires_at = now_epoch + HOLD_TTL_SECONDS

    for req in ordered:
        if donated_left <= 0:
            break
        tier = normalize_urgency(int(req.get("urgency", 2)))
        total_need = int(req.get("needed", 0))
        already_held = int(req.get("inTransit", 0)) + int(req.get("fulfilled", 0))
        open_need = max(0, int(req.get("remainingNeed", total_need - already_held)))

        rule1_hub_cap = max_hub_draw_qty(hub_pool, tier)
        rule1_left = max(0, rule1_hub_cap - hub_drawn_so_far)
        rule2_demand_cap = max_hold_demand_qty(total_need, tier)
        rule2_left = max(0, rule2_demand_cap - already_held)

        capture_qty = min(donated_left, open_need, rule1_left, rule2_left)
        if capture_qty <= 0:
            continue

        donated_left -= capture_qty
        hub_drawn_so_far += capture_qty
        captures.append(
            {
                "shelterId": str(req["shelterId"]),
                "itemType": item_type,
                "urgency": tier,
                "captureQty": capture_qty,
                "holdExpiresAt": expires_at,
                "rule1HubCapQty": rule1_hub_cap,
                "rule2DemandCapQty": rule2_demand_cap,
            }
        )

    return {
        "autoCaptureHolds": True,
        "capturedTotal": donated_qty - donated_left,
        "routedToAvailable": donated_left,
        "captures": captures,
    }
