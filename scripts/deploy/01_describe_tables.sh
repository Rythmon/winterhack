#!/usr/bin/env bash
set -euo pipefail

PROFILE="${AWS_PROFILE:-anujparihar}"
REGION="ap-southeast-2"

for t in BlanketRun_Donations BlanketRun_DonationRequests BlanketRun_CommunityRequests BlanketRun_CommunityRuns; do
  echo "=== $t ==="
  aws dynamodb describe-table --table-name "$t" --profile "$PROFILE" --region "$REGION" \
    --query "Table.{Status:TableStatus,Billing:BillingModeSummary.BillingMode,Keys:KeySchema,GSIs:GlobalSecondaryIndexes[].{Name:IndexName,Keys:KeySchema,Status:IndexStatus}}" \
    --output json || echo "NOT FOUND: $t"
done
