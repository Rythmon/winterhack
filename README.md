![Blanket Run — Winter Relief Logistics](docs/assets/hero-banner.jpg)

# Blanket Run

**Real-time winter relief logistics across Donors, Volunteers, and Collection Hubs.**

Live app: **[https://winterhack.amplify.app/](https://winterhack.amplify.app/)**  
API Gateway (`ap-southeast-2`): `https://wg31d4btjd.execute-api.ap-southeast-2.amazonaws.com`

<p>
  <img src="https://img.shields.io/badge/React_19-20232A?style=flat-square&logo=react&logoColor=61DAFB" alt="React 19" />
  <img src="https://img.shields.io/badge/Vite-646CFF?style=flat-square&logo=vite&logoColor=white" alt="Vite" />
  <img src="https://img.shields.io/badge/Leaflet-199900?style=flat-square&logo=leaflet&logoColor=white" alt="Leaflet" />
  <img src="https://img.shields.io/badge/Java_21-ED8B00?style=flat-square&logo=openjdk&logoColor=white" alt="Java 21" />
  <img src="https://img.shields.io/badge/Spring_Boot_3-6DB33F?style=flat-square&logo=springboot&logoColor=white" alt="Spring Boot 3" />
  <img src="https://img.shields.io/badge/Python_3.12-3776AB?style=flat-square&logo=python&logoColor=white" alt="Python 3.12" />
  <img src="https://img.shields.io/badge/AWS_Amplify-FF9900?style=flat-square&logo=awsamplify&logoColor=white" alt="AWS Amplify" />
  <img src="https://img.shields.io/badge/Amazon_Cognito-DD344C?style=flat-square&logo=amazonaws&logoColor=white" alt="Amazon Cognito" />
  <img src="https://img.shields.io/badge/API_Gateway-FF4F8B?style=flat-square&logo=amazonapigateway&logoColor=white" alt="API Gateway" />
  <img src="https://img.shields.io/badge/AWS_Lambda-FF9900?style=flat-square&logo=awslambda&logoColor=white" alt="AWS Lambda" />
  <img src="https://img.shields.io/badge/Amazon_DynamoDB-4053D6?style=flat-square&logo=amazondynamodb&logoColor=white" alt="Amazon DynamoDB" />
  <img src="https://img.shields.io/badge/Amazon_SQS-FF4F8B?style=flat-square&logo=amazonsqs&logoColor=white" alt="Amazon SQS" />
  <img src="https://img.shields.io/badge/EventBridge-FF4F8B?style=flat-square&logo=amazoneventbridge&logoColor=white" alt="EventBridge" />
</p>

---

## The Problem

During winter cold waves, relief drives fail for two mundane reasons:

1. **Blind donations** — donors drop blankets at whichever hub is closest, even when that hub already has a surplus and another shelter is short on jackets or shawls.
2. **Double-booked stock** — two volunteers claim the same pile of blankets at once, or a claim expires in someone's queue while people wait at a night shelter.

**Blanket Run** turns every shelter request into an automatic distribution plan backed by atomic DynamoDB transactions. When hub stock can cover a request, it creates a ready-to-drive delivery run from the nearest hub. Whatever the hubs cannot cover immediately becomes an open **Clothing needed** shortage for donors.

---

## End-to-End Logistics Flow

```mermaid
flowchart TD
    V["Volunteer raises shelter request"] --> OPT["OptimizerLambda checks hub stock & distance"]
    OPT -->|"Stock available at hub"| RUN["Creates Delivery Run (hub -> shelter)"]
    OPT -->|"Unmet gap > 0"| SHORT["Opens Shortage in Donate -> Clothing needed"]

    SHORT --> DON["Donor lists items & drops at hub"]
    DON --> INBOX["Inventory Manager confirms receipt"]
    INBOX -->|"Atomic credit"| STOCK["Hub Stock + StockLedger updated"]

    RUN --> TAKE["Volunteer claims run"]
    TAKE --> APPROVE["Inventory Manager approves run"]
    APPROVE -->|"TransactWriteItems"| RES["Stock reserved & run in transit"]
    RES --> DEL["Volunteer marks picked up & delivered"]
    DEL --> DONE["Delivered KPI & shelter fulfillment updated"]
```

---

## AWS Serverless Architecture

Everything runs serverless in **`ap-southeast-2`**:

![Blanket Run AWS Serverless Architecture](docs/assets/aws-architecture.jpg)

### How We Put Each AWS Service to Best Use

Rather than using serverless as a buzzword, each AWS service is matched to the exact workload it fits best:

- **Amazon DynamoDB (Transactions, Single-Table GSIs, Streams, Cache):**
  - `TransactWriteItems` + optimistic locking (`version`) + `Idempotency-Key` guarantee zero overselling when multiple volunteers claim the same hub stock simultaneously.
  - `BlanketRun_Workflow` (`pk`, `sk`, `g1-index`, `g3-index`) models needs, delivery runs, and open shortages in a single table for fast index lookups instead of table scans.
  - `BlanketRun_RouteCache` stores precomputed `(cpId, clusterId)` stem distances so distribution planning never blocks on external routing APIs.
- **AWS Lambda (Polyglot Right-Sizing: Java 21, Java 17, Python 3.12 ARM64):**
  - `BlanketRun-ApiFunction` (**Java 21 / Spring Boot 3**): strict Cognito JWT verification, Spring Security role guards, and transactional inventory state machines.
  - `BlanketRun-OptimizerLambda` (**Python 3.12 ARM64**): read-only advisory allocation, urgency caps, and truck cost modeling, invoked synchronously by the API.
  - `BlanketRun-ClusterAssignerLambda` (**Python 3.12 ARM64**): triggered by `BlanketRun_Shelters` **DynamoDB Streams** to incrementally cluster shelters and refresh `RouteCache` off the read path.
  - `BlanketRun-ShelterRequestStreamProcessor` (**Java 17**): triggered by `BlanketRun_ShelterRequests` **DynamoDB Streams** to reconcile claims asynchronously, paired with **Amazon SQS (`BlanketRun-StreamDLQ`)** so failed stream records are captured for replay rather than lost.
  - `BlanketRun-BackorderSweeperLambda` (**Python 3.12 ARM64**): scheduled every 5 minutes via **Amazon EventBridge** to expire overdue claims and return reserved units to `available` with `RELEASED` audit entries in `BlanketRun_StockLedger`.
- **Amazon Cognito + API Gateway HTTP API:**
  - Cognito User Pools (`ap-southeast-2_mE0t7kv1Y`) + `cognito:groups` separate `DONOR`, `VOLUNTEER`, and `INVENTORY_MANAGER` access. The backend verifies JWKS signatures and `token_use=access` directly instead of trusting client headers.
- **AWS Amplify:**
  - Builds and hosts the React 19 + Vite + Leaflet frontend at **[https://winterhack.amplify.app/](https://winterhack.amplify.app/)** directly from `main`.

### Deployed Lambda Functions

| Function | Runtime | Trigger | Responsibility |
| :--- | :--- | :--- | :--- |
| `BlanketRun-ApiFunction` | Java 21 | API Gateway | REST API, Cognito JWT validation, role guards, atomic stock & workflow transactions |
| `BlanketRun-ShelterRequestStreamProcessor` | Java 17 | DynamoDB Stream (`BlanketRun_ShelterRequests`) | Reconciles claims when shelter needs change; routes failures to `BlanketRun-StreamDLQ` |
| `BlanketRun-OptimizerLambda` | Python 3.12 | Invoked by `ApiFunction` | Allocates requests from nearest hubs with available stock and computes unmet shortages |
| `BlanketRun-ClusterAssignerLambda` | Python 3.12 | DynamoDB Stream (`BlanketRun_Shelters`) | Clusters nearby shelters and refreshes `BlanketRun_RouteCache` |
| `BlanketRun-BackorderSweeperLambda` | Python 3.12 | EventBridge (5 min schedule) | Expires overdue claims and releases reserved inventory back to `available` |

---

## Portals & Role Access

Authentication is enforced via **Amazon Cognito** (`ap-southeast-2_mE0t7kv1Y`). Every API request validates the Cognito access token (`token_use=access`, JWKS signature, `cognito:groups`) on the backend.

| Role | Routes | What they do |
| :--- | :--- | :--- |
| **Donor** (`DONOR`) | `#/donate`, `#/my-donations`, `#/runs`, `#/profile` | View open shortages (**Clothing needed**), pick nearest hub, log drop-offs, track confirmation status |
| **Volunteer** (`VOLUNTEER`) | `#/raise`, `#/runs`, `#/my-runs`, `#/profile` | Raise shelter requests on the Prayagraj map, claim open runs, mark pickups and deliveries |
| **Inventory Manager** (`INVENTORY_MANAGER`) | `#/`, `#/inbox`, `#/requests`, `#/deliveries`, `#/hubs`, `#/shelters`, `#/profile` | Confirm donor drop-offs, approve/decline volunteer runs, audit hub stock, review deliveries |

---

## Optimizations & Engineering Strengths

### 1. Nearest-Hub Allocation & Automatic Shortage Splitting
- When a volunteer raises a shelter request, `WorkflowService` queries confirmed hub stock (`available - openCommitted`) and invokes `BlanketRun-OptimizerLambda` (`allocate_community`).
- Active hubs are ranked by Haversine distance (`_km`) so runs always dispatch from the closest hubs first.
- Whatever hubs can supply becomes ready-to-claim delivery runs; any remainder (`unmetQty > 0`) is atomically published as an open shortage in **Donate → Clothing needed**, and automatically closed as donations arrive.

### 2. Spatial Shelter Clustering & Route Caching (`ClusterAssignerLambda`)
- Listening to `BlanketRun_Shelters` DynamoDB Streams, new or relocated shelters are incrementally assigned to the nearest spatial cluster within `cluster_radius_km` and `max_shelters_per_cluster` (never running full $O(N)$ re-clustering on read endpoints).
- Precomputes `(cpId, clusterId)` distances into `BlanketRun_RouteCache` so the optimizer resolves stem distances via cache lookup (with Haversine fallback on cache miss or centroid drift) instead of blocking on external routing APIs.

### 3. Urgency-Weighted Batching & Server-Locked Truck Optimization (`optimizer.py`)
- Strictly read-only on inventory and route cache.
- Applies shared urgency policy caps (`70% / 80% / 90%` max hub draw per collection point and `60% / 70% / 80%` max demand hold) so one shelter cannot drain an entire hub.
- Evaluates `SMALL` (`15 INR/km`) vs. `BIG` (`25 INR/km`) and hybrid truck dispatches with orphan-leg pruning and soft hub buffers, with truck rates locked server-side.

### 4. Zero-Oversell Concurrency & Self-Healing Inventory
- **Atomic reservations:** Stock confirmations, workflow planning, and claim approvals use DynamoDB `TransactWriteItems` with optimistic locking (`version`) and `Idempotency-Key` deduplication. Tested locally with 20 concurrent threads competing for 5 units — 5 succeeded, 15 were rejected, 0 oversold.
- **Automated expiry (`BackorderSweeperLambda`):** Runs every 5 minutes on EventBridge to expire overdue claims, release reserved units back to `available`, and append `RELEASED` events to `BlanketRun_StockLedger`.
- **Stream reconciliation (`ShelterRequestStreamProcessor`):** Reacts to `BlanketRun_ShelterRequests` stream events to reconcile affected claims asynchronously, backed by `BlanketRun-StreamDLQ` (SQS).

### 5. Zero-Trust Cognito Auth
- Every API request validates the Cognito access JWT (`token_use=access`, JWKS signature, `cognito:groups`) on the backend rather than trusting client-supplied headers.

---

## Repository Layout

```text
├── client/          # React 19 + Vite + Leaflet frontend (Amplify)
├── server/          # Java 21 Spring Boot 3 API Lambda (BlanketRun-ApiFunction)
├── AWS-Service/     # Java 17 DynamoDB Stream processor Lambda
├── python-lambdas/  # Optimizer, ClusterAssigner, and BackorderSweeper (Python 3.12)
└── scripts/         # Seed scripts and AWS deployment helpers
```

---

## Local Development

### Frontend (`client/`)

```bash
cd client
npm install
npm run lint
npm run build
npm run dev
```

### Main Backend (`server/` — Java 21 + Maven)

```bash
cd server
mvn -B clean test
```

*(Note: `ClaimLifecycleIntegrationTest` and `ClaimConcurrencyIntegrationTest` expect DynamoDB Local on `http://localhost:8000`.)*

### Stream Processor (`AWS-Service/`)

```bash
cd AWS-Service
./mvnw test
```

### Python Lambdas (`python-lambdas/`)

```bash
cd python-lambdas
python3 -m unittest discover -s tests -p "test_*.py" -v
```
## Testing & Verification

Every core reliability claim is backed by automated unit, invariant, and chaos tests (**94/94 passing** without requiring live AWS or Docker):

| Layer | Suite | Coverage | Result |
| :--- | :--- | :--- | :--- |
| **Workflow & Stock Conservation** | `server/src/test/java/com/blanketrun/service/WorkflowStockConservationTest.java` | Drives `WorkflowService` + `WorkflowStore` end-to-end against an atomic in-memory fake of `BlanketRun_Workflow` and `BlanketRun_Stock` (`createNeed` → `replanNeed` → `requestRun` → `decideRun` → `backoff` → `pickup`). Asserts `available + reserved + inTransit == initialTotal` and `openCommitted <= available` after **every transaction**, verifies out-of-order approval fails with `FCFS_ORDER`, and confirms post-pickup backoff is rejected with `INVALID_BACKOFF`. | 3/3 passed |
| **Optimizer Zero-Oversell Property Test** | `python-lambdas/tests/test_optimizer_invariants.py` | Seeded randomized suite generating **2,000** random scenarios across hubs, shelters (urgencies 1–5), and demands. Asserts no hub is drawn below zero, no shelter receives more than it needs, Rule 1 & Rule 2 caps are never exceeded, `planned + unmet == demand`, and identical inputs produce identical plans. | 2,000 trials passed |
| **Sweeper Idempotency & Chaos Races** | `python-lambdas/tests/test_sweeper_idempotency.py` | Verifies repeated sweeps release zero duplicate holds or SNS alerts, then runs **500** randomized trials with overlapping EventBridge sweeps and 50% simulated lost transaction races (`SKIPPED_CONCURRENT_STATE`) + competing workers. Asserts zero double-releases, exact `available + reserved` conservation, and full convergence after recovery. | 500 trials passed |
| **Security, Policy & Unit Suites** | `server/src/test/` & `python-lambdas/tests/` | Cognito JWT signature/group RBAC (`CognitoJwtCryptoSecurityTest`, `CognitoSecurityTest`), API validation/error shapes, `UrgencyPolicyEngine`, `ClaimsExpiryStreamHandler`, `ClusterAssigner`, and `DistanceResolver` caching/Haversine fallback. | 61/61 Java + 33/33 Python |

*(Plus DynamoDB Local integration tests `ClaimLifecycleIntegrationTest` and `ClaimConcurrencyIntegrationTest` — run separately when DynamoDB Local is up on `http://localhost:8000`.)*

### Run the Test Suites

```bash
# Java 21 unit, security & stock-conservation tests (61 tests)
cd server
mvn -B test -Dtest='!ClaimLifecycleIntegrationTest,!ClaimConcurrencyIntegrationTest,!OpenApiExportTest'

# Python 3.12 optimizer, policy, cluster, distance-cache & sweeper tests (33 tests)
cd ../python-lambdas
python3 -m unittest discover -s tests -p "test_*.py" -v

# Java 17 DynamoDB Stream processor tests
cd ../AWS-Service
./mvnw test

# Frontend lint & production build
cd ../client
npm run lint && npm run build
```
