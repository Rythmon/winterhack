#!/usr/bin/env bash
set -euo pipefail

PROFILE="${AWS_PROFILE:-anujparihar}"
REGION="ap-southeast-2"
EXPECTED_ACCOUNT="902785551026"
ROLE_NAME="BlanketRun-ApiRole"
POLICY_NAME="BlanketRunNewTablesAccess"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

ACTUAL_ACCOUNT=$(aws sts get-caller-identity --profile "$PROFILE" --region "$REGION" --query Account --output text)
if [[ "$ACTUAL_ACCOUNT" != "$EXPECTED_ACCOUNT" ]]; then
  echo "ERROR: Expected AWS account $EXPECTED_ACCOUNT but got $ACTUAL_ACCOUNT" >&2
  exit 1
fi

echo "Attaching additive inline policy '$POLICY_NAME' to role '$ROLE_NAME' (existing BlanketRunDynamoAccess is untouched)..."
aws iam put-role-policy \
  --role-name "$ROLE_NAME" \
  --policy-name "$POLICY_NAME" \
  --policy-document "file://${SCRIPT_DIR}/BlanketRun-NewTablesPolicy.json" \
  --profile "$PROFILE"

echo "Verified current inline policies on $ROLE_NAME:"
aws iam list-role-policies --role-name "$ROLE_NAME" --profile "$PROFILE" --output json
