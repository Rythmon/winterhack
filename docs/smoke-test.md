# Blanket Run API Smoke Checklist

Manual smoke checks against local Spring Boot (`http://localhost:8080`) backed by Docker `dynamodb-local` (`http://localhost:8000`).

## Setup (fresh baseline)

```bash
docker restart dynamodb-local && sleep 3
DYNAMODB_ENDPOINT=http://localhost:8000 /opt/anaconda3/bin/python scripts/seed.py
```

In a separate terminal inside `server/`:

```bash
AWS_DYNAMODB_ENDPOINT=http://localhost:8000 mvn -Plocal spring-boot:run
```

Baseline seeded totals: `totalDonated: 135`, `totalAvailable: 135`, `totalInTransit: 0`, `totalDelivered: 0`, `openNeeds: 135`.

## All 9 routes overview

> Rows 1–4 are verified from local runs. Confirm exact paths, methods, and status codes for rows 5–9 against `openapi.json`.

| # | Method & Path | Expected Status | Notes | Verified |
|---|---|---|---|---|
| 1 | `GET /dashboard` | `200` | Aggregated totals across stock and open requests | [ ] |
| 2 | `GET /collection-points` | `200` | 3 seeded hubs with `stockSummary` | [ ] |
| 3 | `GET /shelters` | `200` | 3 seeded shelters with nested `requests` (`remainingNeed` / `unfulfilled` non-null) | [ ] |
| 4 | `POST /collection-points/{cpId}/donations` | `201` | Increments existing stock (`BLANKET`) and creates new `itemType` (`SHAWL`) | [ ] |
| 5 | `GET /matches` *(confirm in `openapi.json`)* | `200` *(expected)* | Ranked collection point → open shelter matches | [ ] |
| 6 | `POST /claims` *(confirm in `openapi.json`)* | `201` *(expected)* | Atomic claim (`TransactWriteItems` + idempotency key) | [ ] |
| 7 | `Route 7 (fill from openapi.json)` | `TBD` | Verify path, request body, and status code | [ ] |
| 8 | `Route 8 (fill from openapi.json)` | `TBD` | Verify path, request body, and status code | [ ] |
| 9 | `Route 9 (fill from openapi.json)` | `TBD` | Verify path, request body, and status code | [ ] |

## Happy-path checks

### 1. `GET /dashboard` → `200`
```bash
curl -i http://localhost:8080/dashboard
```
Expect `HTTP/1.1 200` and:
```json
{"totalDonated":135,"totalAvailable":135,"totalInTransit":0,"totalDelivered":0,"openNeeds":135}
```

### 2. `GET /collection-points` → `200`
```bash
curl -i http://localhost:8080/collection-points
```
Expect `HTTP/1.1 200` with 3 hubs (`cp-1`, `cp-2`, `cp-3`) and non-empty `stockSummary` maps.

### 3. `GET /shelters` → `200`
```bash
curl -i http://localhost:8080/shelters
```
Expect `HTTP/1.1 200` with 3 shelters (`sh-1`, `sh-2`, `sh-3`); every request row should have numeric `remainingNeed` and `unfulfilled` (not `null`).

### 4. `POST /collection-points/cp-1/donations` (`BLANKET`, existing stock) → `201`
```bash
curl -i -X POST http://localhost:8080/collection-points/cp-1/donations \
  -H "Content-Type: application/json" \
  -H "X-Actor-Id: coord-1" \
  -d '{"itemType":"BLANKET","qty":10,"note":"Smoke test blanket donation"}'
```
Expect `HTTP/1.1 201` with `available: 55`, `totalDonated: 55`, `version: 2`.

### 5. `POST /collection-points/cp-1/donations` (`SHAWL`, new item type) → `201`
```bash
curl -i -X POST http://localhost:8080/collection-points/cp-1/donations \
  -H "Content-Type: application/json" \
  -H "X-Actor-Id: coord-1" \
  -d '{"itemType":"SHAWL","qty":5,"note":"Smoke test shawl donation"}'
```
Expect `HTTP/1.1 201` with `itemType: "SHAWL"`, `available: 5`, `totalDonated: 5`, `version: 1` (assuming fresh seed).

### 6. Re-check `GET /dashboard` after both donations → `200`
```bash
curl -i http://localhost:8080/dashboard
```
Expect `totalDonated: 150` and `totalAvailable: 150` (`135 + 10 + 5`).

### 7. Remaining 5 routes (routes 5–9)
Add `curl -i` commands here after copying their paths and schemas from `openapi.json`.

## Negative & `GlobalExceptionHandler` checks

- [ ] **`GET /nope` → `404` (`NOT_FOUND`)**
  ```bash
  curl -i http://localhost:8080/nope
  ```
  Expect `HTTP/1.1 404` and `ApiError` JSON with `"code":"NOT_FOUND"`.

- [ ] **`DELETE /dashboard` → `405` (`METHOD_NOT_ALLOWED`)**
  ```bash
  curl -i -X DELETE http://localhost:8080/dashboard
  ```
  Expect `HTTP/1.1 405`, an `Allow` response header (typically `GET,HEAD`), and `ApiError` JSON with `"code":"METHOD_NOT_ALLOWED"`.

- [ ] **Malformed JSON → `400` (`INVALID_REQUEST_BODY`)**
  ```bash
  curl -i -X POST http://localhost:8080/collection-points/cp-1/donations \
    -H "Content-Type: application/json" \
    -d '{bad'
  ```
  Expect `HTTP/1.1 400` and:
  ```json
  {"code":"INVALID_REQUEST_BODY","message":"Malformed JSON or invalid field value","details":{}}
  ```

- [ ] **Unsupported `Content-Type` → `415` (`UNSUPPORTED_MEDIA_TYPE`)** *(optional extra check)*
  ```bash
  curl -i -X POST http://localhost:8080/collection-points/cp-1/donations \
    -H "Content-Type: text/plain" \
    -d 'hi'
  ```
  Expect `HTTP/1.1 415` and `ApiError` JSON with `"code":"UNSUPPORTED_MEDIA_TYPE"`.

## Running & committing

```bash
git add docs/smoke-test.md
git commit -m "docs: add API smoke test checklist"
```
