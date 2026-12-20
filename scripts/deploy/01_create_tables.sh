#!/usr/bin/env bash
set -euo pipefail

PROFILE="${AWS_PROFILE:-default}"
REGION="${AWS_REGION:-ap-southeast-2}"
EXPECTED_ACCOUNT="${AWS_ACCOUNT_ID:-902785551026}"

ACTUAL_ACCOUNT=$(aws sts get-caller-identity --profile "$PROFILE" --region "$REGION" --query Account --output text)
if [[ "$ACTUAL_ACCOUNT" != "$EXPECTED_ACCOUNT" ]]; then
  echo "ERROR: Expected AWS account $EXPECTED_ACCOUNT but got $ACTUAL_ACCOUNT" >&2
  exit 1
fi
echo "Verified AWS account=$ACTUAL_ACCOUNT region=$REGION"

verify_or_create_table() {
  local table_name="$1"
  local expected_pk="$2"
  shift 2
  local create_args=("$@")

  if aws dynamodb describe-table --table-name "$table_name" --profile "$PROFILE" --region "$REGION" >/dev/null 2>&1; then
    local actual_pk
    actual_pk=$(aws dynamodb describe-table --table-name "$table_name" --profile "$PROFILE" --region "$REGION" \
      --query "Table.KeySchema[?KeyType=='HASH'].AttributeName | [0]" --output text)
    if [[ "$actual_pk" != "$expected_pk" ]]; then
      echo "ERROR: Existing table $table_name has PK '$actual_pk', expected '$expected_pk'. Aborting safely." >&2
      exit 1
    fi
    echo "OK (exists, schema compatible): $table_name (PK=$actual_pk)"
  else
    echo "Creating $table_name ..."
    aws dynamodb create-table \
      --table-name "$table_name" \
      --billing-mode PAY_PER_REQUEST \
      --profile "$PROFILE" \
      --region "$REGION" \
      "${create_args[@]}" >/dev/null
    aws dynamodb wait table-exists --table-name "$table_name" --profile "$PROFILE" --region "$REGION"
    echo "CREATED: $table_name"
  fi
}

# 1. BlanketRun_Donations (PK donationId, GSIs cpId-index, donorId-index)
verify_or_create_table "BlanketRun_Donations" "donationId" \
  --attribute-definitions \
    AttributeName=donationId,AttributeType=S \
    AttributeName=cpId,AttributeType=S \
    AttributeName=donorId,AttributeType=S \
    AttributeName=createdAt,AttributeType=S \
  --key-schema AttributeName=donationId,KeyType=HASH \
  --global-secondary-indexes '[
    {
      "IndexName": "cpId-index",
      "KeySchema": [
        {"AttributeName": "cpId", "KeyType": "HASH"},
        {"AttributeName": "createdAt", "KeyType": "RANGE"}
      ],
      "Projection": {"ProjectionType": "ALL"}
    },
    {
      "IndexName": "donorId-index",
      "KeySchema": [
        {"AttributeName": "donorId", "KeyType": "HASH"},
        {"AttributeName": "createdAt", "KeyType": "RANGE"}
      ],
      "Projection": {"ProjectionType": "ALL"}
    }
  ]'

# 2. BlanketRun_DonationRequests (PK requestId, GSIs volunteerId-index, status-index)
verify_or_create_table "BlanketRun_DonationRequests" "requestId" \
  --attribute-definitions \
    AttributeName=requestId,AttributeType=S \
    AttributeName=volunteerId,AttributeType=S \
    AttributeName=status,AttributeType=S \
    AttributeName=createdAt,AttributeType=S \
  --key-schema AttributeName=requestId,KeyType=HASH \
  --global-secondary-indexes '[
    {
      "IndexName": "volunteerId-index",
      "KeySchema": [
        {"AttributeName": "volunteerId", "KeyType": "HASH"},
        {"AttributeName": "createdAt", "KeyType": "RANGE"}
      ],
      "Projection": {"ProjectionType": "ALL"}
    },
    {
      "IndexName": "status-index",
      "KeySchema": [
        {"AttributeName": "status", "KeyType": "HASH"},
        {"AttributeName": "createdAt", "KeyType": "RANGE"}
      ],
      "Projection": {"ProjectionType": "ALL"}
    }
  ]'

# 3. BlanketRun_CommunityRequests (PK id)
verify_or_create_table "BlanketRun_CommunityRequests" "id" \
  --attribute-definitions AttributeName=id,AttributeType=S \
  --key-schema AttributeName=id,KeyType=HASH

# 4. BlanketRun_CommunityRuns (PK id)
verify_or_create_table "BlanketRun_CommunityRuns" "id" \
  --attribute-definitions AttributeName=id,AttributeType=S \
  --key-schema AttributeName=id,KeyType=HASH

echo "All four tables verified/created."
