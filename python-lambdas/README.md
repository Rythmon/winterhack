# Blanket Run — Optimization, Spatial Clustering & 24h Hold Lifecycle (AWS ARM64)

**Blanket Run** helps volunteer networks distribute donated winter essentials (`BLANKET`, `JACKET_ADULT`, `SWEATER_KID`, `SHAWL`) from collection hubs to nearby shelters without race conditions, stock over-allocation, or wasted truck runs.

This repository contains the **Python 3.12+ (AWS Graviton / ARM64)** Lambdas, the shared urgency & quota policy engine, least-privilege IAM policies, sample test events, and the full Java Spring Boot backend integration guide.

---

## 1. Architecture & Strict Ownership Boundaries

```mermaid
flowchart LR
    UI["Amplify / Frontend"] --> SB["Java Spring Boot API\n(Auth, Claims, Donations, ShelterRequests, TransactWriteItems)"]
    SB -->|"Sync Invoke (Read-Only)"| L1["optimizer_lambda\n(Batch & Truck Planner)"]
    SB -->|"Sync Invoke / Stream"| L2["cluster_assigner_lambda\n(Haversine Clusterer)"]
    EB["EventBridge (5 min)"] -->|"Scheduled Trigger"| L3["backorder_sweeper_lambda\n(Pre-Expiry Alerts + 24h Stock Release)"]

    L1 -.->|"GetItem / Query / Scan ONLY"| DDB[("Amazon DynamoDB\nBlanketRun_*")]
    L2 -->|"Update clusterId on Shelters ONLY"| DDB
    L3 -->|"TransactWriteItems:\nClaims + Stock + StockLedger ONLY"| DDB
    SB -->|"TransactWriteItems:\nClaims, Stock, ShelterRequests, Ledger, Idempotency"| DDB
    DDB -.->|"Claims Stream (EXPIRED)"| SB
    L3 -.->|"Pre-Expiry Alert"| SNS["Amazon SNS (Optional)"]
```

### Component Ownership Table
| Component | Allowed Writes / Actions | Strictly Forbidden |
|---|---|---|
| **Frontend (Amplify + Leaflet)** | Renders collection hubs, cluster centroids, and delivery polylines via **Leaflet** | Never computes truck scoring or mutates DynamoDB directly |
| **Java Spring Boot API** | Owns HTTP API, Cognito RBAC, `POST /collection-points/{cpId}/donations` (`autoCaptureHolds`), `POST /claims`, `POST /batches/dispatch`, coordinator hold diversion, and all `BlanketRun_ShelterRequests` demand recalculations (`inTransit`, `remainingNeed`, `version`, idempotency) | Never duplicates spatial clustering or truck-packing heuristics |
| **`optimizer_lambda`** | **Strictly read-only** (`GetItem`, `Query`, `Scan`) across `CollectionPoints`, `Stock`, `Shelters`, `ShelterRequests`, and `BlanketRun_RouteCache`; uses locked INR rates (`SMALL=15 INR/km`, `BIG=25 INR/km`) | **Never** calls `TransactWriteItems`, **never** calls GraphHopper live, and **rejects** request-level rate overrides |
| **`cluster_assigner_lambda`** | Updates `clusterId` + `clusterAssignedAt` on `BlanketRun_Shelters`; refreshes `(cpId, clusterId)` road distances in `BlanketRun_RouteCache` via GraphHopper (with Haversine fallback) | **Never** touches `Stock`, `ShelterRequests`, or `Claims` |
| **`backorder_sweeper_lambda`** | Updates `partialNotifySent` on `BlanketRun_Claims`; atomically expires 24h `HOLD`/`CLAIMED` records (`Claims.status -> EXPIRED`, `Stock.reserved -> available`, `StockLedger` `RELEASED` `"EXPIRED"`) | **Never** mutates `BlanketRun_ShelterRequests` (`inTransit` / `remainingNeed`) and **never** runs donation auto-capture |

---

## 2. Directory Tree & Module Ownership

```text
├── README.md
├── requirements.txt                         # Minimal runtime deps (boto3; AWS Lambda runtime includes it)
├── requirements-dev.txt                     # Local dev/test deps (pytest, moto)
├── shared/
│   ├── config.py                            # Env-var config (locked SMALL=15 / BIG=25 INR/km, GraphHopperConfig, TableNames)
│   ├── distance_cache.py                    # DistanceResolver (GRAPHHOPPER_CACHED / HAVERSINE_FALLBACK) & offline GraphHopper client
│   ├── geo.py                               # Haversine distance, centroid math, greedy nearest-neighbor route estimator
│   ├── models.py                            # Typed domain models + utc_now_iso()
│   ├── policy.py                            # Single Source of Truth: Urgency tiers (1..3), Rules 1-3, status separation, offline autoCapture sim
│   └── dynamo_repo.py                       # Read-only + shelter-cluster metadata DynamoDB adapter
├── lambdas/
│   ├── optimizer_lambda/
│   │   ├── handler.py                       # AWS Lambda entrypoint (direct SDK or API Gateway)
│   │   └── optimizer.py                     # Policy-capped single-hub multi-item SMALL vs BIG truck optimizer
│   ├── cluster_assigner_lambda/
│   │   ├── handler.py                       # Direct invoke, DynamoDB Stream (loop-guarded), and manual recluster
│   │   └── cluster_assigner.py              # Haversine cluster assignment + manual recluster_all_shelters helper
│   └── backorder_sweeper_lambda/
│       ├── handler.py                       # EventBridge 5-min sweeper entrypoint (`SWEEP_AND_ALERT`)
│       ├── sweeper.py                       # Pre-expiry alert pass & 24h expired hold/claim stock release logic
│       └── write_repo.py                    # Isolated TransactWriteItems repo (Claims, Stock, StockLedger ONLY)
├── iam/
│   ├── optimizer_lambda_policy.json         # Read-only least-privilege policy
│   ├── cluster_assigner_lambda_policy.json  # Metadata-only update on BlanketRun_Shelters
│   └── backorder_sweeper_lambda_policy.json # Scoped to active-expiry-index + Claims, Stock, StockLedger + optional SNS
├── events/                                  # Sample JSON payloads for Lambda Console & API testing
├── docs/
│   ├── api-audit-and-schema.md              # Endpoint, GSI & DynamoDB/JSON attribute audit
│   ├── springboot-handoff.md                # Complete backend documentation & copy-paste Spring Boot contract
│   └── deployment-arm64.md                  # ARM64/Graviton packaging (pure Python vs native aarch64), tuning & cold starts
└── tests/
    ├── test_policy.py                       # Urgency table, 1-3 rounding, Rule 3 status/cooldown, autoCaptureHolds false/true
    ├── test_distance_cache.py               # GRAPHHOPPER_CACHED vs HAVERSINE_FALLBACK, centroid-snap & stale shift edge cases
    ├── test_optimizer.py                    # Policy caps, BIG vs SMALL trucks, orphan pruning, hub buffer, holdEligible
    ├── test_cluster_assigner.py             # Nearest cluster, radius/capacity limits, re-cluster, stream loop guard
    ├── test_backorder_sweeper.py            # Pre-expiry alerts, 24h expiry release, narrowed write-boundary assertions
    └── run_local_demo.py                    # End-to-end mocked local execution of all 3 Lambdas + policy simulation
```

---

## 3. Urgency Policy Table (Single Source of Truth: [shared/policy.py](shared/policy.py))

| Urgency | Rule 1: Max Hub Draw (of available stock) | Rule 2: Max Hold % of Demand | Rule 3: Volunteer Cap `M` & Cooldown (2–3 days / 48–72h) | Hold TTL |
| :--- | :--- | :--- | :--- | :--- |
| **Level 1** | **70%** | **60%** | **Enforced** | **24h** (`86400s`) |
| **Level 2** | **80%** | **70%** | **Enforced** | **24h** (`86400s`) |
| **Level 3** | **90%** | **80%** | **Bypassed** | **24h** (`86400s`) |

### Policy Precedence, Rounding & Rule 3 Status Separation
1. **`min(Rule 1, Rule 2)` precedence:** Rule 2 (`60%`/`70%`/`80%` of demand) is always combined via `min()` with Rule 1 (`70%`/`80%`/`90%` of hub available stock). Abundant stock never bypasses Rule 2's demand cap.
2. **Small-count floor (`1–3` units):** Counts `>= 4` use `math.floor(count * pct)`. Counts `1..3` use `max(1, math.floor(count * pct))` so small donations/needs never stall to `0`.
3. **Rule 3 claim status separation:**
   - **Holds / Reservations (`HOLD`, `CLAIMED`):** Count toward active order cap `M` when assigned to a volunteer, but **never** trigger a cooldown.
   - **Active Volunteer Work (`PICKED_UP`, `NEEDS_REVIEW`):** Count toward active order cap `M`.
   - **Fulfilled Volunteer Work (`DELIVERED`):** **Only `DELIVERED`** claims trigger the 48–72h cooldown (`deliveredAtEpoch`).
   - **Terminal Non-Deliveries (`EXPIRED`, `CANCELLED`):** Strictly excluded from both cap `M` and cooldown windows; sweeper expiry clears `activeExpiryPk` and any stale `cooldownEligibleAt` fields.
   - **Level 3 Bypass:** A volunteer currently at cap `M` or inside a cooldown window **can** still accept Level 3 dispatches.

---

## 4. Donation Auto-Capture (`autoCaptureHolds`) & 24h Sweeper Lifecycle

1. **Donations (`POST /collection-points/{cpId}/donations`) — Owned by Java Spring Boot:**
   - Accepts `autoCaptureHolds` (boolean, **default `false`**).
   - When `false`: 100% of donated quantity goes directly to `BlanketRun_Stock.available` + `BlanketRun_StockLedger` (`DONATED`).
   - When `true`: Spring Boot inspects active 24h holds inside its `TransactWriteItems` flow, reserves up to `min(Rule 1, Rule 2)` (prioritizing Level 3 → 2 → 1), and routes any overflow to `available`.
2. **Pre-Expiry Alerts & 24h Expiry Release (`backorder_sweeper_lambda`):**
   - Triggered by EventBridge every 5 minutes.
   - Queries canonical sparse `active-expiry-index` (`activeExpiryPk = "ACTIVE"`, `expiresAt <= now + alertWindow`).
   - Marks `partialNotifySent = true` and emits pre-expiry reminders before 24h expiry.
   - For expired items (`expiresAt < nowEpoch`), atomically sets `Claims.status = EXPIRED` (removing `activeExpiryPk` and stale cooldown fields), moves `Stock.reserved` back to `Stock.available`, and appends a `StockLedger` `RELEASED` (`note = "EXPIRED"`) entry—without mutating `BlanketRun_ShelterRequests`.
   - Spring Boot reconciles `ShelterRequests.inTransit` and `remainingNeed` via its claim transaction path or a DynamoDB Stream listener on `BlanketRun_Claims` (`MODIFY` → `EXPIRED`) with version/idempotency guards.

---

## 5. DynamoDB Tables & Canonical GSIs

| Table | Keys | Canonical GSIs (Projection: `ALL`) |
|---|---|---|
| `BlanketRun_CollectionPoints` | PK: `cpId` (`S`) | — |
| `BlanketRun_Stock` | PK: `cpId` (`S`), SK: `itemType` (`S`) | — |
| `BlanketRun_Shelters` | PK: `shelterId` (`S`) | — (`clusterId`, `clusterAssignedAt`, `urgency`) |
| `BlanketRun_ShelterRequests` | PK: `shelterId` (`S`), SK: `itemType` (`S`) | `status-index`: PK `status` (`S`), SK `shelterItemKey` (`S`) |
| `BlanketRun_Claims` | PK: `claimId` (`S`) | `active-expiry-index`: PK `activeExpiryPk` (`S`), SK `expiresAt` (`N`)<br>`shelter-item-index`: PK `shelterItemKey` (`S`), SK `statusCreatedAtClaimId` (`S`)<br>`volunteerId-index`: PK `volunteerId` (`S`), SK `createdAtClaimId` (`S`)<br>`cp-claims-index`: PK `cpId` (`S`), SK `statusCreatedAtClaimId` (`S`) |
| `BlanketRun_StockLedger` | PK: `cpId` (`S`), SK: `eventKey` (`S`) | — |
| `BlanketRun_Idempotency` | PK: `scopedKey` (`S`) | TTL enabled on `ttl` (`N`) |
| `BlanketRun_RouteCache` | PK: `cpId` (`S`), SK: `clusterId` (`S`) | Cached `(cpId, clusterId)` GraphHopper `roadDistanceKm`, `durationSec`, `source`, `centroidLat/Lng`, `updatedAt` |

*(Note: `status-expires-index` from early drafts is retired in favor of sparse `active-expiry-index`.)*

---

## 6. Local Setup, Tests & ARM64 Packaging

### Local Testing (Zero AWS Credentials Needed)
```powershell
python -m unittest discover -s tests -v
python tests/run_local_demo.py
```

### ARM64 / Graviton Packaging Note
- `Compress-Archive -Path shared, lambdas -DestinationPath dist/blanket-run-lambdas.zip -Force` is valid **only because** these Lambdas use **100% pure Python stdlib** + runtime-provided `boto3`.
- If you ever add third-party packages with compiled extensions (e.g., `pydantic-core`, `numpy`, `orjson`), you **must** build Linux `aarch64` wheels (or build inside an `arm64` SAM/Docker container)—never zip Windows/macOS binaries. See [docs/deployment-arm64.md](docs/deployment-arm64.md) for the exact `pip --platform manylinux2014_aarch64` and Docker commands.

---

## 7. Backend & Ops Documentation
- **Complete Java Spring Boot Backend Architecture & Integration Guide:** [docs/springboot-backend-guide.md](docs/springboot-backend-guide.md)
- **Quick Handoff Contract & Sample Payloads:** [docs/springboot-handoff.md](docs/springboot-handoff.md)
- **API, GSI & Schema Audit:** [docs/api-audit-and-schema.md](docs/api-audit-and-schema.md)
- **ARM64 Deployment, Env Vars & Cold-Start Tuning:** [docs/deployment-arm64.md](docs/deployment-arm64.md)
