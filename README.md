# winterhack — Blanket Run Backend

Spring Boot 3 (Java 21) + AWS Lambda (SnapStart) + DynamoDB.

## Structure
- `server/` — Spring Boot REST API
- `stream-processor/` — DynamoDB Streams Lambda (mid-route shelter changes)
- `scripts/` — Demo seed and reset scripts
- `docs/` — OpenAPI export & Postman collection
- `template.yaml` — AWS SAM infrastructure
- `anuj/` — Teammate backend & DynamoDB Streams work (from `origin/main`)

## Local Run
```bash
cd server && AWS_DYNAMODB_ENDPOINT=http://localhost:8000 mvn -Plocal spring-boot:run
```
