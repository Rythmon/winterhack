# Blanket Run — DynamoDB Streams & AWS Lambda Integration

## 1. Architecture & Event Flow

```
ShelterRequestService (upsertRequest / closeRequest)
        │
        ▼  UpdateItem / PutItem
BlanketRun_ShelterRequests (Stream: NEW_AND_OLD_IMAGES)
        │
        ▼  Event Source Mapping (BatchSize=10, Window=1s, ReportBatchItemFailures)
BlanketRun-ShelterRequestStreamProcessor (AWS Lambda, java17)
        │  com.blanketrun.lambda.ShelterRequestStreamLambdaHandler
        │  1. Convert Lambda DynamodbEvent -> ShelterRequestStreamRecord
        │  2. ShelterRequestStreamProcessor.processRecords(...)
        │  3. ClaimReviewService.reconcileRequest(...)
        │     - Acquire short-lived lease on BlanketRun_ShelterRequests
        │     - Strongly consistent GetItem on BlanketRun_ShelterRequests
        │     - Query BlanketRun_Claims (GSI: shelter-item-index)
        │     - Conditionally transition oldest CLAIMED (then PICKED_UP) -> NEEDS_REVIEW
        │     - Release lease conditionally
        ▼
BlanketRun_Claims (status = NEEDS_REVIEW, previousStatus preserved, activeExpiryPk removed)
```

- **No stock release:** Transitioning a claim to `NEEDS_REVIEW` never modifies `BlanketRun_Stock` or `BlanketRun_ShelterRequests.inTransit`.
- **No Tomcat / no expiry scheduler:** `ShelterRequestStreamLambdaHandler` initializes `DynamoDbClient` (with `DefaultCredentialsProvider`), repositories, `ClaimReviewService`, and `ShelterRequestStreamProcessor` directly via static lazy initialization.

---

## 2. Handler & Dependencies

- **Handler class:** `com.blanketrun.lambda.ShelterRequestStreamLambdaHandler`
- **Implemented interface:** `RequestHandler<DynamodbEvent, StreamsEventResponse>`
- **Dependencies added in `pom.xml`:**
  - `com.amazonaws:aws-lambda-java-core:1.2.3`
  - `com.amazonaws:aws-lambda-java-events:3.11.6`
- **Packaging (`maven-shade-plugin`):**
  - `./mvnw clean package` produces **both**:
    - `target/blanket-run-0.0.1-SNAPSHOT.jar` — Spring Boot executable JAR (unchanged)
    - `target/blanket-run-0.0.1-SNAPSHOT-lambda.jar` — Shaded Lambda deployment JAR (excludes `spring-boot-starter-tomcat` / `spring-boot-starter-web` / `spring-webmvc`)

---

## 3. Lambda Configuration

| Setting | Value |
|---------|-------|
| Function Name | `BlanketRun-ShelterRequestStreamProcessor` |
| Region | `ap-southeast-2` |
| Runtime | `java17` (runs Java 11-compiled bytecode) |
| Handler | `com.blanketrun.lambda.ShelterRequestStreamLambdaHandler` |
| Memory / Timeout | `512 MB` / `30s` |
| Auth | `DefaultCredentialsProvider` (Lambda execution role; no static credentials) |
| Environment Variables | `COLLECTION_POINTS_TABLE`, `STOCK_TABLE`, `SHELTERS_TABLE`, `SHELTER_REQUESTS_TABLE`, `CLAIMS_TABLE`, `STOCK_LEDGER_TABLE` |

---

## 4. Least-Privilege IAM Role (`BlanketRun-ShelterRequestStreamLambdaRole`)

Trust policy principal: `lambda.amazonaws.com`

Inline policy (`BlanketRun-ShelterRequestStreamLambdaPolicy`):
- **CloudWatch Logs:** `logs:CreateLogGroup`, `logs:CreateLogStream`, `logs:PutLogEvents` on `/aws/lambda/BlanketRun-ShelterRequestStreamProcessor*`
- **DynamoDB Streams:** `dynamodb:GetRecords`, `dynamodb:GetShardIterator`, `dynamodb:DescribeStream`, `dynamodb:ListStreams` on `BlanketRun_ShelterRequests` stream ARN
- **`BlanketRun_ShelterRequests`:** `dynamodb:GetItem`, `dynamodb:UpdateItem`
- **`BlanketRun_Claims`:** `dynamodb:GetItem`, `dynamodb:Query`, `dynamodb:UpdateItem`
- **`BlanketRun_Claims/index/shelter-item-index`:** `dynamodb:Query`
- **SQS Dead Letter Queue (`StreamDLQSendMessage`):** `sqs:SendMessage` on `arn:aws:sqs:ap-southeast-2:902785551026:BlanketRun-StreamDLQ`

No `Scan`, `DeleteItem`, `PutItem`, `*`, or `AdministratorAccess` permissions are granted.

---

## 5. Event Source Mapping Configuration

| Setting | Value |
|---------|-------|
| UUID | `acc4ec6b-fef1-461c-8107-606617c94b69` |
| Event Source ARN | `arn:aws:dynamodb:ap-southeast-2:902785551026:table/BlanketRun_ShelterRequests/stream/2026-12-17T07:51:52.920` |
| Starting Position | `LATEST` |
| Batch Size | `10` |
| Batching Window | `1` second |
| Function Response Type | `ReportBatchItemFailures` |
| Maximum Retry Attempts | `3` |
| Bisect Batch on Function Error | `true` |
| OnFailure DLQ Destination | `arn:aws:sqs:ap-southeast-2:902785551026:BlanketRun-StreamDLQ` (SSE-SQS enabled, 4-day retention) |

---

## 6. Retry, Partial Batch Failure & DLQ Recovery Behaviour

- Every `DynamodbStreamRecord` is converted into `ShelterRequestStreamRecord` preserving `sequenceNumber`.
- If a record fails conversion or `ClaimReviewService.reconcileRequest(...)` throws an exception, its `sequenceNumber` is returned in `StreamsEventResponse.BatchItemFailure.itemIdentifier`.
- Successful records in the same batch are **not** marked failed and are not retried.
- Duplicate or out-of-order retries are safe because `ClaimReviewService` acquires a per-request lease, reads `BlanketRun_ShelterRequests` with `ConsistentRead=true`, and uses conditional `UpdateItem` on `BlanketRun_Claims`.
- If a failed record exhausts 3 retries and bisection, AWS Lambda delivers its stream metadata (including shard ID, sequence number, and table/stream ARN) to `BlanketRun-StreamDLQ`.

### DLQ Inspection & Recovery Procedure
1. **Inspect failed messages (without deleting):**
   ```bash
   aws sqs receive-message \
     --queue-url https://sqs.ap-southeast-2.amazonaws.com/902785551026/BlanketRun-StreamDLQ \
     --max-number-of-messages 10 \
     --region ap-southeast-2 \
     --profile anujparihar
   ```
2. **Diagnose root cause** in CloudWatch Logs (`/aws/lambda/BlanketRun-ShelterRequestStreamProcessor`) using the `requestContext` / `sequenceNumber` from the DLQ message.
3. **Reconcile safely:** Because `ClaimReviewService.reconcileRequest(shelterId, itemType, null)` is idempotent and reads authoritative state from `BlanketRun_ShelterRequests`, trigger reconciliation for the affected `(shelterId, itemType)` (or replay via `ShelterRequestStreamProcessor`) after fixing the underlying cause, then delete the resolved message from `BlanketRun-StreamDLQ` using its `ReceiptHandle`.

---

## 7. Build, Test, Deploy & Operations Commands

### Unit & Packaging
```bash
./mvnw clean test
./mvnw clean package
```

### Live Verification Suites (Opt-In)
```bash
# Read-only preflight
./mvnw test -Dgroups=aws-preflight -Daws.preflight.tests=true -Dspring.profiles.active=local

# Live DynamoDB transactions & concurrency
./mvnw test -Dgroups=aws-integration -Daws.integration.tests=true -Dspring.profiles.active=local

# Live DynamoDB Streams -> Lambda E2E
./mvnw test -Dgroups=aws-streams-e2e -Daws.streams.e2e.tests=true -Dspring.profiles.active=local
```

### Redeploy Lambda
```bash
./mvnw clean package
aws lambda update-function-code \
  --function-name BlanketRun-ShelterRequestStreamProcessor \
  --zip-file fileb://target/blanket-run-0.0.1-SNAPSHOT-lambda.jar \
  --region ap-southeast-2 \
  --profile anujparihar
```

### CloudWatch Logs Troubleshooting
```bash
aws logs tail /aws/lambda/BlanketRun-ShelterRequestStreamProcessor \
  --since 15m --region ap-southeast-2 --profile anujparihar --format short
```

### Safely Disable or Remove Event Source Mapping
```bash
# Disable temporarily
aws lambda update-event-source-mapping \
  --uuid acc4ec6b-fef1-461c-8107-606617c94b69 \
  --no-enabled \
  --region ap-southeast-2 \
  --profile anujparihar

# Delete permanently
aws lambda delete-event-source-mapping \
  --uuid acc4ec6b-fef1-461c-8107-606617c94b69 \
  --region ap-southeast-2 \
  --profile anujparihar
```
