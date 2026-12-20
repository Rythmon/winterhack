#!/usr/bin/env bash
set -euo pipefail

PROFILE="${AWS_PROFILE:-default}"
REGION="${AWS_REGION:-ap-southeast-2}"
EXPECTED_ACCOUNT="${AWS_ACCOUNT_ID:-902785551026}"
ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
BUILD_ROOT="${ROOT_DIR}/.aws-sam/build-python"

OPT_FN_NAME="BlanketRun-OptimizerLambda"
CLS_FN_NAME="BlanketRun-ClusterAssignerLambda"
SWP_FN_NAME="BlanketRun-BackorderSweeperLambda"
CLS_DLQ_NAME="BlanketRun-ClusterAssignerDLQ"

ACTUAL_ACCOUNT=$(aws sts get-caller-identity --profile "$PROFILE" --region "$REGION" --query Account --output text)
if [[ "$ACTUAL_ACCOUNT" != "$EXPECTED_ACCOUNT" ]]; then
  echo "ERROR: Expected AWS account $EXPECTED_ACCOUNT but got $ACTUAL_ACCOUNT" >&2
  exit 1
fi

TRUST_POLICY='{"Version":"2012-10-17","Statement":[{"Effect":"Allow","Principal":{"Service":"lambda.amazonaws.com"},"Action":"sts:AssumeRole"}]}'

ensure_role() {
  local role_name="$1"
  local policy_json="$2"
  if ! aws iam get-role --role-name "$role_name" --profile "$PROFILE" >/dev/null 2>&1; then
    aws iam create-role --role-name "$role_name" --assume-role-policy-document "$TRUST_POLICY" --profile "$PROFILE" >/dev/null
    aws iam attach-role-policy --role-name "$role_name" --policy-arn "arn:aws:iam::aws:policy/service-role/AWSLambdaBasicExecutionRole" --profile "$PROFILE"
  fi
  aws iam put-role-policy --role-name "$role_name" --policy-name "${role_name}Policy" --policy-document "$policy_json" --profile "$PROFILE"
  aws iam get-role --role-name "$role_name" --profile "$PROFILE" --query "Role.Arn" --output text
}

echo "1. Ensuring ${CLS_DLQ_NAME}..."
DLQ_URL=$(aws sqs create-queue --queue-name "$CLS_DLQ_NAME" --attributes MessageRetentionPeriod=1209600 --profile "$PROFILE" --region "$REGION" --query QueueUrl --output text)
DLQ_ARN=$(aws sqs get-queue-attributes --queue-url "$DLQ_URL" --attribute-names QueueArn --profile "$PROFILE" --region "$REGION" --query "Attributes.QueueArn" --output text)
echo "DLQ ARN: $DLQ_ARN"

echo "2. Ensuring least-privilege IAM roles..."
OPT_ROLE_ARN=$(ensure_role "BlanketRun-OptimizerRole" '{
  "Version":"2012-10-17",
  "Statement":[{
    "Effect":"Allow",
    "Action":["dynamodb:GetItem","dynamodb:BatchGetItem","dynamodb:Query","dynamodb:Scan"],
    "Resource":[
      "arn:aws:dynamodb:ap-southeast-2:902785551026:table/BlanketRun_CollectionPoints",
      "arn:aws:dynamodb:ap-southeast-2:902785551026:table/BlanketRun_Stock",
      "arn:aws:dynamodb:ap-southeast-2:902785551026:table/BlanketRun_Shelters",
      "arn:aws:dynamodb:ap-southeast-2:902785551026:table/BlanketRun_ShelterRequests",
      "arn:aws:dynamodb:ap-southeast-2:902785551026:table/BlanketRun_ShelterRequests/index/status-index",
      "arn:aws:dynamodb:ap-southeast-2:902785551026:table/BlanketRun_RouteCache"
    ]
  }]
}')

SHELTERS_STREAM_ARN=$(aws dynamodb describe-table --table-name BlanketRun_Shelters --profile "$PROFILE" --region "$REGION" --query "Table.LatestStreamArn" --output text)
CLS_ROLE_ARN=$(ensure_role "BlanketRun-ClusterAssignerRole" "{
  \"Version\":\"2012-10-17\",
  \"Statement\":[
    {\"Effect\":\"Allow\",\"Action\":[\"dynamodb:GetItem\",\"dynamodb:Query\",\"dynamodb:Scan\"],\"Resource\":[
      \"arn:aws:dynamodb:ap-southeast-2:902785551026:table/BlanketRun_CollectionPoints\",
      \"arn:aws:dynamodb:ap-southeast-2:902785551026:table/BlanketRun_Stock\"
    ]},
    {\"Effect\":\"Allow\",\"Action\":[\"dynamodb:GetItem\",\"dynamodb:Scan\",\"dynamodb:UpdateItem\"],\"Resource\":\"arn:aws:dynamodb:ap-southeast-2:902785551026:table/BlanketRun_Shelters\"},
    {\"Effect\":\"Allow\",\"Action\":[\"dynamodb:GetItem\",\"dynamodb:Query\",\"dynamodb:PutItem\",\"dynamodb:UpdateItem\",\"dynamodb:BatchWriteItem\"],\"Resource\":\"arn:aws:dynamodb:ap-southeast-2:902785551026:table/BlanketRun_RouteCache\"},
    {\"Effect\":\"Allow\",\"Action\":[\"dynamodb:DescribeStream\",\"dynamodb:GetRecords\",\"dynamodb:GetShardIterator\",\"dynamodb:ListStreams\"],\"Resource\":\"${SHELTERS_STREAM_ARN}\"},
    {\"Effect\":\"Allow\",\"Action\":[\"sqs:SendMessage\"],\"Resource\":\"${DLQ_ARN}\"}
  ]
}")

SWP_ROLE_ARN=$(ensure_role "BlanketRun-BackorderSweeperRole" '{
  "Version":"2012-10-17",
  "Statement":[
    {"Effect":"Allow","Action":["dynamodb:Query"],"Resource":"arn:aws:dynamodb:ap-southeast-2:902785551026:table/BlanketRun_Claims/index/active-expiry-index"},
    {"Effect":"Allow","Action":["dynamodb:GetItem","dynamodb:UpdateItem","dynamodb:ConditionCheckItem"],"Resource":[
      "arn:aws:dynamodb:ap-southeast-2:902785551026:table/BlanketRun_Claims",
      "arn:aws:dynamodb:ap-southeast-2:902785551026:table/BlanketRun_Stock"
    ]},
    {"Effect":"Allow","Action":["dynamodb:PutItem"],"Resource":"arn:aws:dynamodb:ap-southeast-2:902785551026:table/BlanketRun_StockLedger"}
  ]
}')

echo "Waiting 8s for IAM role propagation..."
sleep 8

deploy_py_fn() {
  local build_subdir="$1"
  local fn_name="$2"
  local handler="$3"
  local role_arn="$4"
  local env_json="$5"
  local zip_file="/tmp/${fn_name}.zip"

  rm -f "$zip_file"
  (cd "${BUILD_ROOT}/${build_subdir}" && zip -qr "$zip_file" .)

  if aws lambda get-function --function-name "$fn_name" --profile "$PROFILE" --region "$REGION" >/dev/null 2>&1; then
    aws lambda update-function-code --function-name "$fn_name" --zip-file "fileb://${zip_file}" --profile "$PROFILE" --region "$REGION" >/dev/null
    aws lambda wait function-updated --function-name "$fn_name" --profile "$PROFILE" --region "$REGION"
    aws lambda update-function-configuration --function-name "$fn_name" --handler "$handler" --runtime python3.12 --role "$role_arn" --timeout 30 --memory-size 512 --environment "$env_json" --profile "$PROFILE" --region "$REGION" >/dev/null
    aws lambda wait function-updated --function-name "$fn_name" --profile "$PROFILE" --region "$REGION"
  else
    aws lambda create-function --function-name "$fn_name" --runtime python3.12 --architectures arm64 --role "$role_arn" --handler "$handler" --timeout 30 --memory-size 512 --zip-file "fileb://${zip_file}" --environment "$env_json" --profile "$PROFILE" --region "$REGION" >/dev/null
    aws lambda wait function-active --function-name "$fn_name" --profile "$PROFILE" --region "$REGION"
  fi
  echo "Deployed: $fn_name"
}

echo "3. Deploying Python Lambdas..."
deploy_py_fn "OptimizerLambda" "$OPT_FN_NAME" "lambdas.optimizer_lambda.handler.lambda_handler" "$OPT_ROLE_ARN" \
  '{"Variables":{"CLAIMS_TABLE":"BlanketRun_Claims","COLLECTION_POINTS_TABLE":"BlanketRun_CollectionPoints","SHELTER_REQUESTS_TABLE":"BlanketRun_ShelterRequests","SHELTERS_TABLE":"BlanketRun_Shelters","STOCK_TABLE":"BlanketRun_Stock","ROUTE_CACHE_TABLE":"BlanketRun_RouteCache"}}'

deploy_py_fn "ClusterAssignerLambda" "$CLS_FN_NAME" "lambdas.cluster_assigner_lambda.handler.lambda_handler" "$CLS_ROLE_ARN" \
  '{"Variables":{"COLLECTION_POINTS_TABLE":"BlanketRun_CollectionPoints","SHELTERS_TABLE":"BlanketRun_Shelters","STOCK_TABLE":"BlanketRun_Stock","ROUTE_CACHE_TABLE":"BlanketRun_RouteCache"}}'

deploy_py_fn "BackorderSweeperLambda" "$SWP_FN_NAME" "lambdas.backorder_sweeper_lambda.handler.lambda_handler" "$SWP_ROLE_ARN" \
  '{"Variables":{"CLAIMS_TABLE":"BlanketRun_Claims","STOCK_TABLE":"BlanketRun_Stock","STOCK_LEDGER_TABLE":"BlanketRun_StockLedger","HOLD_TTL_SECONDS":"86400","PRE_EXPIRY_ALERT_WINDOW_SEC":"7200"}}'

echo "4. Wiring BlanketRun_Shelters Stream -> ${CLS_FN_NAME}..."
EXISTING_ESM=$(aws lambda list-event-source-mappings --function-name "$CLS_FN_NAME" --event-source-arn "$SHELTERS_STREAM_ARN" --profile "$PROFILE" --region "$REGION" --query "EventSourceMappings[0].UUID" --output text)
if [[ "$EXISTING_ESM" == "None" || -z "$EXISTING_ESM" ]]; then
  aws lambda create-event-source-mapping \
    --function-name "$CLS_FN_NAME" \
    --event-source-arn "$SHELTERS_STREAM_ARN" \
    --starting-position LATEST \
    --batch-size 10 \
    --maximum-retry-attempts 3 \
    --bisect-batch-on-function-error \
    --function-response-types ReportBatchItemFailures \
    --destination-config "{\"OnFailure\":{\"Destination\":\"${DLQ_ARN}\"}}" \
    --profile "$PROFILE" --region "$REGION" >/dev/null
  echo "Created Shelters EventSourceMapping"
else
  echo "Shelters EventSourceMapping already exists: $EXISTING_ESM"
fi

echo "5. Wiring EventBridge 5-minute schedule -> ${SWP_FN_NAME}..."
RULE_ARN=$(aws events put-rule --name BlanketRun-BackorderSweeperSchedule --schedule-expression "rate(5 minutes)" --state ENABLED --profile "$PROFILE" --region "$REGION" --query RuleArn --output text)
SWP_ARN=$(aws lambda get-function-configuration --function-name "$SWP_FN_NAME" --profile "$PROFILE" --region "$REGION" --query FunctionArn --output text)
aws lambda add-permission --function-name "$SWP_FN_NAME" --statement-id AllowEventBridgeSweeper --action lambda:InvokeFunction --principal events.amazonaws.com --source-arn "$RULE_ARN" --profile "$PROFILE" --region "$REGION" >/dev/null 2>&1 || true
aws events put-targets --rule BlanketRun-BackorderSweeperSchedule --targets "[{\"Id\":\"BackorderSweeperTarget\",\"Arn\":\"${SWP_ARN}\",\"Input\":\"{\\\"action\\\":\\\"SWEEP_AND_ALERT\\\",\\\"dryRun\\\":false}\"}]" --profile "$PROFILE" --region "$REGION" >/dev/null

echo "6. Granting BlanketRun-ApiRole invoke permission on all three Python Lambdas..."
OPT_ARN=$(aws lambda get-function-configuration --function-name "$OPT_FN_NAME" --profile "$PROFILE" --region "$REGION" --query FunctionArn --output text)
CLS_ARN=$(aws lambda get-function-configuration --function-name "$CLS_FN_NAME" --profile "$PROFILE" --region "$REGION" --query FunctionArn --output text)
aws iam put-role-policy --role-name BlanketRun-ApiRole --policy-name BlanketRunPythonLambdasInvoke --policy-document "{\"Version\":\"2012-10-17\",\"Statement\":[{\"Effect\":\"Allow\",\"Action\":\"lambda:InvokeFunction\",\"Resource\":[\"${OPT_ARN}\",\"${CLS_ARN}\",\"${SWP_ARN}\"]}]}" --profile "$PROFILE"

echo "ALL THREE PYTHON LAMBDAS, STREAM MAPPING, SCHEDULE AND IAM COMPLETE!"
