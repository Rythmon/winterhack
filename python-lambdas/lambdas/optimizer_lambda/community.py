"""Deterministic allocation of one volunteer-raised need across confirmed hub stock."""

from __future__ import annotations

from math import asin, cos, radians, sin, sqrt


def _km(a_lat: float, a_lng: float, b_lat: float, b_lng: float) -> float:
    d_lat = radians(b_lat - a_lat)
    d_lng = radians(b_lng - a_lng)
    h = sin(d_lat / 2) ** 2 + cos(radians(a_lat)) * cos(radians(b_lat)) * sin(d_lng / 2) ** 2
    return round(6371 * 2 * asin(min(1, sqrt(h))), 2)


def allocate_community(payload: dict) -> dict:
    need = payload["need"]
    remaining = int(need["unallocatedQty"])
    if remaining < 0:
        raise ValueError("unallocatedQty cannot be negative")
    item_type = need["itemType"]
    lat, lng = float(need["latitude"]), float(need["longitude"])
    candidates = []
    for hub in payload.get("hubs", []):
        available = max(0, int(hub.get("plannableQty", 0)))
        if not hub.get("active", True) or available == 0:
            continue
        distance = _km(float(hub["latitude"]), float(hub["longitude"]), lat, lng)
        candidates.append((distance, str(hub["hubId"]), available))
    candidates.sort(key=lambda row: (row[0], row[1]))

    legs = []
    for distance, hub_id, available in candidates:
        if remaining == 0:
            break
        qty = min(available, remaining)
        legs.append({
            "needId": need["needId"], "hubId": hub_id, "itemType": item_type,
            "qty": qty, "distanceKm": distance,
        })
        remaining -= qty
    return {"needId": need["needId"], "legs": legs, "unmetQty": remaining}
