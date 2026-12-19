# Blanket Run

Winter relief logistics platform coordinating donated blankets and warm clothing across **Donors**, **Volunteers**, **Shelters**, and **Inventory Managers**.

## Architecture

- **Frontend (`client/`)**: React 19 + Vite + `react-router-dom` (`HashRouter`) + Leaflet (OpenStreetMap) + AWS Amplify (`ap-southeast-2`, hosted at `https://winterhack.amplify.app/`).
- **Main Backend (`server/`)**: Java 21 + Spring Boot 3.5.14 + Spring Security OAuth2 Resource Server (Cognito JWT) + AWS SDK v2 DynamoDB Enhanced Client (`BlanketRun-ApiFunction`).
- **Stream Processor (`AWS-Service/`)**: Java 17 Lambda (`BlanketRun-ShelterRequestStreamProcessor`) listening to `BlanketRun_ShelterRequests` DynamoDB Streams with SQS DLQ (`BlanketRun-StreamDLQ`).
- **Optimization & Expiry Lambdas (`python-lambdas/`)**: ARM64 Python 3.12 Lambdas (`optimizer_lambda`, `cluster_assigner_lambda`, `backorder_sweeper_lambda`).

## Roles & Cognito Groups

Authentication uses Amazon Cognito (`ap-southeast-2_mE0t7kv1Y`, Client `1v5fcj2r8t1k053ivf8504mtae`). The backend validates Cognito **access** JWTs (`token_use=access`, `client_id`, issuer, signature via JWKS) and maps `cognito:groups` (or `custom:role` fallback):

- `DONOR`: `/donate`, `/my-donations`, `/profile`
- `VOLUNTEER`: `/runs`, `/my-runs`, `/raise`, `/profile`
- `SHELTER`: `/shelter`, `/profile` (isolated to own `custom:shelterId`)
- `INVENTORY_MANAGER`: `/`, `/inbox`, `/requests`, `/donation-requests`, `/hubs`, `/shelters`, `/profile`

Demo Mode (`blanket-run-demo=true`) is strictly isolated in the frontend (`client/src/api.js`) and never calls production AWS endpoints.

## DynamoDB Tables (`ap-southeast-2`)

- `BlanketRun_CollectionPoints` (PK `cpId`)
- `BlanketRun_Stock` (PK `cpId`, SK `itemType`)
- `BlanketRun_Shelters` (PK `shelterId`)
- `BlanketRun_ShelterRequests` (PK `shelterId`, SK `itemType`, GSI `status-index` [`status`/`shelterItemKey`], Stream `NEW_AND_OLD_IMAGES`)
- `BlanketRun_Claims` (PK `claimId`, GSIs `active-expiry-index` [`activeExpiryPk`/`expiresAt`], `volunteerId-index` [`volunteerId`/`createdAtClaimId`], `shelter-item-index` [`shelterItemKey`/`statusCreatedAtClaimId`], `for_inventory_manager` [`cpid`/`shelterid`])
- `BlanketRun_StockLedger` (PK `cpId`, SK `eventKey`)
- `BlanketRun_Idempotency` (PK `scopedKey`)
- `BlanketRun_RouteCache` (PK `cpId`, SK `clusterId`)
- `BlanketRun_Donations` (PK `donationId`, GSIs `cpId-index`, `donorId-index`) — *must be provisioned in AWS before deploying updated `server/`*
- `BlanketRun_DonationRequests` (PK `requestId`, GSIs `volunteerId-index`, `status-index`) — *must be provisioned in AWS before deploying updated `server/`*

## Local Setup & Testing

```bash
# Frontend (Vite + ESLint)
cd client && npm install && npm run lint && npm run build

# Main Backend (requires Java 21 + Maven or Docker)
docker run --rm -v "$PWD/server":/workspace -w /workspace maven:3.9-eclipse-temurin-21 mvn -B clean test

# Stream Processor (Java 11+)
cd AWS-Service && ./mvnw test

# Python Lambdas
cd python-lambdas && python3 -m unittest discover -s tests -p "test_*.py" -v
```

## Deployment Runbook (Do Not Run Without Approval)

1. Provision `BlanketRun_Donations` (`donationId`, GSIs `cpId-index`, `donorId-index`) and `BlanketRun_DonationRequests` (`requestId`, GSIs `volunteerId-index`, `status-index`) in `ap-southeast-2`.
2. Create Cognito groups (`DONOR`, `VOLUNTEER`, `SHELTER`, `INVENTORY_MANAGER`) and assign test users in User Pool `ap-southeast-2_mE0t7kv1Y` (set `custom:shelterId` for `SHELTER` users).
3. Run `sam validate && sam build && sam deploy` (verify change set first so existing `BlanketRun-ApiFunction` and `BlanketRun-ShelterRequestStreamProcessor` are updated safely without replacing live DynamoDB tables).
4. Set Amplify env vars (`VITE_API_BASE_URL`, `VITE_COGNITO_USER_POOL_ID`, `VITE_COGNITO_USER_POOL_CLIENT_ID`) on `main`.
5. Run smoke tests: `/health` (`200`), Cognito login per role, `POST /collection-points/{cpId}/donations` -> `POST /donations/{id}/confirm`, `POST /claims` -> `POST /claims/{id}/approve` -> `pickup` -> `deliver`, and `POST /donation-requests` -> `/decision` -> linked donation.
