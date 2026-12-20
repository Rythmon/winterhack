# Local workflow test

This setup keeps Blanket Run business data in DynamoDB Local. It does not use the live API, live DynamoDB, or Cognito. The frontend map still loads OpenStreetMap tiles.

## Start

From the repository root, with Docker Desktop running:

```bash
LOCAL_DDB_PORT=8001 docker compose -f python-lambdas/docker-compose.yml up -d --build dynamodb-local optimizer-lambda
LOCAL_DDB_PORT=8001 docker compose -f python-lambdas/docker-compose.yml run --rm --no-deps --entrypoint python optimizer-lambda scripts/setup_local_ddb.py
```

The seed command creates local tables and sample hubs/stock. Run it only for a fresh test database because it overwrites the sample hub and stock rows. DynamoDB Local runs in memory, so stopping its container clears the data.

Start the API in another terminal:

```bash
cd server
mvn -Plocal spring-boot:run -Dspring-boot.run.profiles=local
```

The API listens at `http://127.0.0.1:8081`. The local optimizer is at port 9001 and DynamoDB Local is at port 8001. Those ports avoid existing services at 8080 and 8000.

Start the frontend in a third terminal:

```bash
cd client
npm run dev
```

Open the URL Vite prints, normally `http://localhost:5173/`. The tracked `.env.development` sends its `/api` calls to the local API. Sign in with any password using one of these test accounts:

| Account | Role |
| --- | --- |
| `donor@local` | Donor |
| `volunteer@local` | Volunteer |
| `manager@local` | Inventory manager |

Sign out and sign in as another account to test approvals. Local test sign-in persists across refreshes in the same browser tab. Volunteer role approval is recorded locally but does not change Cognito groups; use `volunteer@local` to continue the delivery flow.

## Check

`http://127.0.0.1:8081/health` should show `"profile":"local"`. To test allocation, sign in as `volunteer@local`, raise a shelter need with a Pune location and coordinates, then open Nearby runs. Sample blanket stock is spread over three hubs. Sign in as `manager@local` to approve a requested run.

## Stop

Stop Vite and Maven with Ctrl+C. To remove the isolated containers and their in-memory data:

```bash
LOCAL_DDB_PORT=8001 docker compose -f python-lambdas/docker-compose.yml down
```
