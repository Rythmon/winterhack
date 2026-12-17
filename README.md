# Blanket Run — Backend

Spring Boot 3 (Java 21) + AWS Lambda (SnapStart) + DynamoDB.

## Structure
- `api/` — Spring Boot REST API
- `stream-processor/` — DynamoDB Streams Lambda (mid-route shelter changes)
- `scripts/` — Demo seed and reset scripts
- `docs/` — OpenAPI export & Postman collection
- `template.yaml` — AWS SAM infrastructure

## Local Run
```bash
cd api && mvn -Plocal spring-boot:run