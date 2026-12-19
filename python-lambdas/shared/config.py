"""Environment-driven configuration for Blanket Run ARM64 Lambdas."""

from __future__ import annotations

from dataclasses import dataclass, field
import os


def _env_float(name: str, default: float) -> float:
    raw = os.getenv(name)
    return float(raw) if raw not in (None, "") else default


def _env_int(name: str, default: int) -> int:
    raw = os.getenv(name)
    return int(raw) if raw not in (None, "") else default


@dataclass(frozen=True)
class TableNames:
    """DynamoDB table names injected via Lambda environment variables."""

    claims: str = "BlanketRun_Claims"
    collection_points: str = "BlanketRun_CollectionPoints"
    shelter_requests: str = "BlanketRun_ShelterRequests"
    shelters: str = "BlanketRun_Shelters"
    stock: str = "BlanketRun_Stock"
    stock_ledger: str = "BlanketRun_StockLedger"
    idempotency: str = "BlanketRun_Idempotency"
    route_cache: str = "BlanketRun_RouteCache"

    @classmethod
    def from_env(cls) -> "TableNames":
        return cls(
            claims=os.getenv("CLAIMS_TABLE", "BlanketRun_Claims"),
            collection_points=os.getenv("COLLECTION_POINTS_TABLE", "BlanketRun_CollectionPoints"),
            shelter_requests=os.getenv("SHELTER_REQUESTS_TABLE", "BlanketRun_ShelterRequests"),
            shelters=os.getenv("SHELTERS_TABLE", "BlanketRun_Shelters"),
            stock=os.getenv("STOCK_TABLE", "BlanketRun_Stock"),
            stock_ledger=os.getenv("STOCK_LEDGER_TABLE", "BlanketRun_StockLedger"),
            idempotency=os.getenv("IDEMPOTENCY_TABLE", "BlanketRun_Idempotency"),
            route_cache=os.getenv("ROUTE_CACHE_TABLE", "BlanketRun_RouteCache"),
        )


@dataclass(frozen=True)
class TruckSpec:
    """Fixed capacity and advisory INR cost parameters for a dispatch vehicle tier."""

    truck_type: str  # "SMALL" or "BIG"
    capacity_units: int
    flat_fee: float
    per_km_cost: float  # INR per km (locked via SMALL_RATE_PER_KM / BIG_RATE_PER_KM)


@dataclass(frozen=True)
class OptimizerConfig:
    """Tunable server-only parameters for the clustered-shelter batch & truck optimizer.

    Note: Truck rates (`SMALL_RATE_PER_KM=15`, `BIG_RATE_PER_KM=25`) and capacities are
    locked to server configuration and cannot be overridden per request.
    """

    small_truck: TruckSpec = field(
        default_factory=lambda: TruckSpec(
            truck_type="SMALL",
            capacity_units=_env_int("SMALL_TRUCK_CAPACITY", 50),
            flat_fee=_env_float("SMALL_TRUCK_FLAT_FEE", 250.0),
            per_km_cost=_env_float("SMALL_RATE_PER_KM", 15.0),
        )
    )
    big_truck: TruckSpec = field(
        default_factory=lambda: TruckSpec(
            truck_type="BIG",
            capacity_units=_env_int("BIG_TRUCK_CAPACITY", 150),
            flat_fee=_env_float("BIG_TRUCK_FLAT_FEE", 500.0),
            per_km_cost=_env_float("BIG_RATE_PER_KM", 25.0),
        )
    )
    min_stop_dispatch_qty: int = _env_int("MIN_STOP_DISPATCH_QTY", 5)
    min_batch_dispatch_qty: int = _env_int("MIN_BATCH_DISPATCH_QTY", 8)
    urgent_bypass_level: int = _env_int("URGENT_BYPASS_LEVEL", 3)
    hub_buffer_ratio: float = _env_float("HUB_BUFFER_RATIO", 0.20)
    hub_buffer_min_units: int = _env_int("HUB_BUFFER_MIN_UNITS", 5)
    depletion_penalty_per_unit: float = _env_float("DEPLETION_PENALTY_PER_UNIT", 8.0)
    road_tortuosity_factor: float = _env_float("ROAD_TORTUOSITY_FACTOR", 1.15)
    max_stops_per_batch: int = _env_int("MAX_STOPS_PER_BATCH", 6)
    apply_urgency_policy_caps: bool = True

    @classmethod
    def from_env(cls) -> "OptimizerConfig":
        return cls()


@dataclass(frozen=True)
class ClusterConfig:
    """Tunable parameters for shelter spatial clustering."""

    cluster_radius_km: float = _env_float("CLUSTER_RADIUS_KM", 5.0)
    max_shelters_per_cluster: int = _env_int("MAX_SHELTERS_PER_CLUSTER", 8)
    cluster_id_prefix: str = os.getenv("CLUSTER_ID_PREFIX", "cls-")

    @classmethod
    def from_env(cls) -> "ClusterConfig":
        return cls()


@dataclass(frozen=True)
class GraphHopperConfig:
    """Configuration for offline/background GraphHopper route cache population.

    Note: optimizer_lambda NEVER calls GraphHopper live; it reads BlanketRun_RouteCache
    and falls back to Haversine * roadTortuosityFactor only on cache miss.
    """

    base_url: str = os.getenv("GRAPHHOPPER_BASE_URL", "")
    api_key: str = os.getenv("GRAPHHOPPER_API_KEY", "")
    profile: str = os.getenv("GRAPHHOPPER_PROFILE", "car")
    timeout_sec: float = _env_float("GRAPHHOPPER_TIMEOUT_SEC", 3.0)
    centroid_snap_tolerance_km: float = _env_float("CENTROID_SNAP_TOLERANCE_KM", 0.02)
    centroid_shift_invalidate_km: float = _env_float("CENTROID_SHIFT_INVALIDATE_KM", 0.50)

    @classmethod
    def from_env(cls) -> "GraphHopperConfig":
        return cls()


@dataclass(frozen=True)
class SweeperConfig:
    """Tunable parameters for the 24h hold/backorder pre-expiry alert & expiry sweeper."""

    hold_ttl_seconds: int = _env_int("HOLD_TTL_SECONDS", 86400)  # 24h
    pre_expiry_alert_window_sec: int = _env_int("PRE_EXPIRY_ALERT_WINDOW_SEC", 7200)  # 2h before expiry
    max_sweep_batch_size: int = _env_int("MAX_SWEEP_BATCH_SIZE", 50)
    alert_sns_topic_arn: str = os.getenv("ALERT_SNS_TOPIC_ARN", "")

    @classmethod
    def from_env(cls) -> "SweeperConfig":
        return cls()
