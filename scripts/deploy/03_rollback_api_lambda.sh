#!/usr/bin/env bash
set -euo pipefail

PROFILE="${AWS_PROFILE:-anujparihar}"
REGION="ap-southeast-2"
FUNCTION_NAME="BlanketRun-ApiFunction"
BACKUP_ZIP="${1:-}"

if [[ -z "$BACKUP_ZIP" || ! -f "$BACKUP_ZIP" ]]; then
  echo "Usage: $0 <path-to-backup-zip-from-.lambda-backups>" >&2
  exit 1
fi

echo "Rolling back $FUNCTION_NAME using $BACKUP_ZIP..."
aws lambda update-function-code \
  --function-name "$FUNCTION_NAME" \
  --zip-file "fileb://${BACKUP_ZIP}" \
  --profile "$PROFILE" \
  --region "$REGION" >/dev/null

aws lambda wait function-updated --function-name "$FUNCTION_NAME" --profile "$PROFILE" --region "$REGION"
echo "Rollback complete. Verify /health and CloudWatch Logs."
