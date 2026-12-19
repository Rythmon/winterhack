#!/usr/bin/env bash
set -euo pipefail

BASE_URL="${BASE_URL:-http://localhost:8080}"
ITEM_TYPE="${ITEM_TYPE:-BLANKET}"

request_json() {
  local method="$1"
  local url="$2"
  shift 2
  local tmp_body
  tmp_body=$(mktemp)
  local status
  status=$(curl -sS -o "$tmp_body" -w "%{http_code}" -X "$method" "$url" "$@")
  if [ "$status" -lt 200 ] || [ "$status" -ge 300 ]; then
    echo "ERROR: $method $url returned HTTP $status" >&2
    cat "$tmp_body" >&2
    rm -f "$tmp_body"
    return 1
  fi
  cat "$tmp_body"
  rm -f "$tmp_body"
}

echo "=== 0. Health check ==="
request_json GET "$BASE_URL/health" | jq

echo "=== 0b. Resolve seeded collection point & shelter ==="
CP_ID="${CP_ID:-$(request_json GET "$BASE_URL/collection-points" | jq -r '.[0].cpId // "cp-1"')}"
SHELTER_ID="${SHELTER_ID:-$(request_json GET "$BASE_URL/shelters" | jq -r '.[0].shelterId // "shelter-1"')}"
echo "Using CP_ID=$CP_ID SHELTER_ID=$SHELTER_ID"

echo "=== 1. Donor submits donation (SUBMITTED; stock unchanged) ==="
DONATION_JSON=$(request_json POST "$BASE_URL/collection-points/$CP_ID/donations" \
  -H "Content-Type: application/json" \
  -H "X-Actor-Id: donor-e2e" \
  -H "Idempotency-Key: $(uuidgen)" \
  -d "{\"itemType\":\"$ITEM_TYPE\",\"qty\":6,\"note\":\"e2e smoke test\"}")
echo "$DONATION_JSON" | jq
DONATION_ID=$(echo "$DONATION_JSON" | jq -r '.donationId')
test "$(echo "$DONATION_JSON" | jq -r '.status')" = "SUBMITTED"

echo "=== 2. Coordinator views SUBMITTED inbox & donor checks /donations/mine ==="
request_json GET "$BASE_URL/donations?status=SUBMITTED" | jq "map(select(.donationId == \"$DONATION_ID\"))"
request_json GET "$BASE_URL/donations/mine" -H "X-Actor-Id: donor-e2e" | jq ".[0]"

echo "=== 3. Coordinator confirms donation (SUBMITTED -> RECEIVED; credits stock) ==="
CONFIRMED_JSON=$(request_json POST "$BASE_URL/donations/$DONATION_ID/confirm" \
  -H "X-Actor-Id: coord-e2e")
echo "$CONFIRMED_JSON" | jq
test "$(echo "$CONFIRMED_JSON" | jq -r '.status')" = "RECEIVED"

echo "=== 4. Upsert open shelter need ==="
EXISTING_VER=$(request_json GET "$BASE_URL/shelters/$SHELTER_ID" \
  | jq -r --arg it "$ITEM_TYPE" '[.requests[]? | select(.itemType == $it) | .version] | first // empty')

if [ -n "$EXISTING_VER" ]; then
  UPSERT_PAYLOAD=$(jq -nc --arg it "$ITEM_TYPE" --argjson ev "$EXISTING_VER" \
    '{itemType: $it, needed: 10, expectedVersion: $ev}')
else
  UPSERT_PAYLOAD=$(jq -nc --arg it "$ITEM_TYPE" \
    '{itemType: $it, needed: 10}')
fi

NEED_JSON=$(request_json PUT "$BASE_URL/shelters/$SHELTER_ID/requests" \
  -H "Content-Type: application/json" \
  -d "$UPSERT_PAYLOAD")
echo "$NEED_JSON" | jq
REQ_VERSION=$(echo "$NEED_JSON" | jq -r '.version')

echo "=== 5. Volunteer creates claim (REQUESTED; stock not yet reserved) ==="
CLAIM_JSON=$(request_json POST "$BASE_URL/claims" \
  -H "Content-Type: application/json" \
  -H "X-Actor-Id: vol-e2e" \
  -H "Idempotency-Key: $(uuidgen)" \
  -d "{\"cpId\":\"$CP_ID\",\"itemType\":\"$ITEM_TYPE\",\"shelterId\":\"$SHELTER_ID\",\"quantity\":4,\"requestVersion\":$REQ_VERSION}")
echo "$CLAIM_JSON" | jq
CLAIM_ID=$(echo "$CLAIM_JSON" | jq -r '.claimId')
test "$(echo "$CLAIM_JSON" | jq -r '.status')" = "REQUESTED"

echo "=== 6. Coordinator lists REQUESTED claims & approves (REQUESTED -> CLAIMED) ==="
request_json GET "$BASE_URL/claims?status=REQUESTED" | jq "map(select(.claimId == \"$CLAIM_ID\"))"
APPROVED_JSON=$(request_json POST "$BASE_URL/claims/$CLAIM_ID/approve" \
  -H "X-Actor-Id: coord-e2e")
echo "$APPROVED_JSON" | jq
test "$(echo "$APPROVED_JSON" | jq -r '.status')" = "CLAIMED"

echo "=== 7. Volunteer lists /claims/mine, picks up, and delivers ==="
request_json GET "$BASE_URL/claims/mine" -H "X-Actor-Id: vol-e2e" | jq "map(select(.claimId == \"$CLAIM_ID\"))"

PICKED_JSON=$(request_json POST "$BASE_URL/claims/$CLAIM_ID/pickup" \
  -H "X-Actor-Id: vol-e2e")
test "$(echo "$PICKED_JSON" | jq -r '.status')" = "PICKED_UP"

DELIVERED_JSON=$(request_json POST "$BASE_URL/claims/$CLAIM_ID/deliver" \
  -H "X-Actor-Id: vol-e2e")
echo "$DELIVERED_JSON" | jq
test "$(echo "$DELIVERED_JSON" | jq -r '.status')" = "DELIVERED"

echo "=== 8. Negative & non-reserving checks (decline REQUESTED + cancel REQUESTED) ==="
DECLINE_CLAIM_ID=$(request_json POST "$BASE_URL/claims" \
  -H "Content-Type: application/json" \
  -H "X-Actor-Id: vol-e2e" \
  -H "Idempotency-Key: $(uuidgen)" \
  -d "{\"cpId\":\"$CP_ID\",\"itemType\":\"$ITEM_TYPE\",\"shelterId\":\"$SHELTER_ID\",\"quantity\":1,\"requestVersion\":$REQ_VERSION}" \
  | jq -r '.claimId')
request_json POST "$BASE_URL/claims/$DECLINE_CLAIM_ID/decline" -H "X-Actor-Id: coord-e2e" \
  | jq -e '.status == "DECLINED"' >/dev/null

CANCEL_REQ_CLAIM_ID=$(request_json POST "$BASE_URL/claims" \
  -H "Content-Type: application/json" \
  -H "X-Actor-Id: vol-e2e" \
  -H "Idempotency-Key: $(uuidgen)" \
  -d "{\"cpId\":\"$CP_ID\",\"itemType\":\"$ITEM_TYPE\",\"shelterId\":\"$SHELTER_ID\",\"quantity\":1,\"requestVersion\":$REQ_VERSION}" \
  | jq -r '.claimId')
request_json POST "$BASE_URL/claims/$CANCEL_REQ_CLAIM_ID/cancel" -H "X-Actor-Id: vol-e2e" \
  | jq -e '.status == "CANCELLED"' >/dev/null

echo "=== 9. Dashboard snapshot ==="
request_json GET "$BASE_URL/dashboard" | jq

echo "ALL E2E SMOKE CHECKS PASSED."