#!/usr/bin/env bash
set -euo pipefail

PROFILE="${AWS_PROFILE:-default}"
REGION="${AWS_REGION:-ap-southeast-2}"
EXPECTED_ACCOUNT="${AWS_ACCOUNT_ID:-902785551026}"
FUNCTION_NAME="BlanketRun-ApiFunction"
ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
BUILD_DIR="${ROOT_DIR}/.aws-sam/build/BlanketRunApiFunction"
BACKUP_DIR="${ROOT_DIR}/.lambda-backups"
ZIP_PATH="/tmp/blanketrun-api-function.zip"

ACTUAL_ACCOUNT=$(aws sts get-caller-identity --profile "$PROFILE" --region "$REGION" --query Account --output text)
if [[ "$ACTUAL_ACCOUNT" != "$EXPECTED_ACCOUNT" ]]; then
  echo "ERROR: Expected AWS account $EXPECTED_ACCOUNT but got $ACTUAL_ACCOUNT" >&2
  exit 1
fi

if [[ ! -d "$BUILD_DIR/com" || ! -d "$BUILD_DIR/lib" ]]; then
  echo "ERROR: $BUILD_DIR does not look like a valid SAM Java build output. Run 'sam build' first." >&2
  exit 1
fi

echo "1. Inspecting existing $FUNCTION_NAME configuration..."
CURRENT_CONFIG=$(aws lambda get-function --function-name "$FUNCTION_NAME" --profile "$PROFILE" --region "$REGION" --output json)
echo "$CURRENT_CONFIG" | python3 -c "import sys,json; c=json.load(sys.stdin)['Configuration']; print('Runtime:', c['Runtime'], 'Handler:', c['Handler'], 'Arch:', c['Architectures'], 'Memory:', c['MemorySize'], 'Timeout:', c['Timeout'], 'Role:', c['Role'])"

echo "2. Creating backup of current Lambda code & publishing backup version..."
mkdir -p "$BACKUP_DIR"
STAMP=$(date +%Y%m%d-%H%M%S)
BACKUP_URL=$(echo "$CURRENT_CONFIG" | python3 -c "import sys,json; print(json.load(sys.stdin)['Code']['Location'])")
curl -sSL "$BACKUP_URL" -o "${BACKUP_DIR}/${FUNCTION_NAME}-${STAMP}.zip"
BACKUP_VERSION=$(aws lambda publish-version --function-name "$FUNCTION_NAME" --description "Pre-deploy backup ${STAMP}" --profile "$PROFILE" --region "$REGION" --query Version --output text)
echo "Backup saved: ${BACKUP_DIR}/${FUNCTION_NAME}-${STAMP}.zip (Lambda Version: $BACKUP_VERSION)"

echo "3. Packaging $BUILD_DIR (root-level com/, lib/, application.properties)..."
rm -f "$ZIP_PATH"
(cd "$BUILD_DIR" && zip -qr "$ZIP_PATH" .)
ls -lh "$ZIP_PATH"

echo "4. Updating $FUNCTION_NAME code..."
aws lambda update-function-code \
  --function-name "$FUNCTION_NAME" \
  --zip-file "fileb://${ZIP_PATH}" \
  --profile "$PROFILE" \
  --region "$REGION" >/dev/null
aws lambda wait function-updated --function-name "$FUNCTION_NAME" --profile "$PROFILE" --region "$REGION"

echo "5. Preserving existing environment variables and adding COGNITO_CLIENT_ID..."
MERGED_ENV=$(python3 -c "
import subprocess, json
cfg = json.loads(subprocess.check_output(['aws','lambda','get-function-configuration','--function-name','$FUNCTION_NAME','--profile','$PROFILE','--region','$REGION','--output','json']))
env = cfg.get('Environment', {}).get('Variables', {})
env['BLANKETRUN_SECURITY_ENABLED'] = env.get('BLANKETRUN_SECURITY_ENABLED', 'true')
env['COGNITO_USER_POOL_ID'] = 'ap-southeast-2_mE0t7kv1Y'
env['COGNITO_CLIENT_ID'] = '1v5fcj2r8t1k053ivf8504mtae'
env['BLANKETRUN_LAMBDAS_MODE'] = 'aws'
env['BLANKETRUN_CLAIMS_SWEEPER_DEPLOYED'] = 'true'
env['BLANKETRUN_POLICY_ENFORCE_CAPS'] = 'true'
env['OPTIMIZER_FUNCTION_NAME'] = 'BlanketRun-OptimizerLambda'
env['CLUSTER_ASSIGNER_FUNCTION_NAME'] = 'BlanketRun-ClusterAssignerLambda'
env['SWEEPER_FUNCTION_NAME'] = 'BlanketRun-BackorderSweeperLambda'
print(json.dumps({'Variables': env}))
")

aws lambda update-function-configuration \
  --function-name "$FUNCTION_NAME" \
  --environment "$MERGED_ENV" \
  --profile "$PROFILE" \
  --region "$REGION" >/dev/null
aws lambda wait function-updated --function-name "$FUNCTION_NAME" --profile "$PROFILE" --region "$REGION"

echo "6. Verifying updated $FUNCTION_NAME configuration..."
aws lambda get-function-configuration --function-name "$FUNCTION_NAME" --profile "$PROFILE" --region "$REGION" \
  --query "{FunctionName:FunctionName,Runtime:Runtime,Handler:Handler,Architectures:Architectures,MemorySize:MemorySize,Timeout:Timeout,Role:Role,Environment:Environment.Variables,LastUpdateStatus:LastUpdateStatus}" \
  --output json
