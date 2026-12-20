# Backend Auto-Deployment with GitHub Actions

This repository is configured to validate, test, and auto-deploy **only the backend** AWS Lambda functions on pushes to `main` (the frontend is untouched).

## Workflows

- [backend-ci.yml](../.github/workflows/backend-ci.yml) — Runs on pull requests and pushes to `main` touching backend files. No AWS credentials required.
  - Validates and lints `template.yaml` with `sam validate --lint`.
  - Runs unit tests for `python-lambdas/` (Python 3.12).
  - Runs unit tests for `server/` (Java 21, excluding DynamoDB Local integration tests and `OpenApiExportTest`).
  - Runs unit tests for `AWS-Service/` (Java 17, excluding `@Tag("aws-integration")`).
- [backend-deploy.yml](../.github/workflows/backend-deploy.yml) — Runs on pushes to `main` (and manual `workflow_dispatch`). Only rebuilds and redeploys the backend service(s) that actually changed:
  - `server/**` → `BlanketRun-ApiFunction` (and `BlanketRun-ClaimsExpiryReconciler` if it exists in AWS)
  - `AWS-Service/**` → `BlanketRun-ShelterRequestStreamProcessor`
  - `python-lambdas/**` → `BlanketRun-OptimizerLambda`, `BlanketRun-ClusterAssignerLambda`, `BlanketRun-BackorderSweeperLambda`

Deploys use `aws lambda update-function-code` (plus `publish-version` + `update-alias` if a `live` alias exists, e.g., for SnapStart). They do **not** run `sam deploy` against live DynamoDB tables, Cognito, or API Gateway.

## One-Time AWS & GitHub Setup

Replace `<GITHUB_ORG>/<GITHUB_REPO>` with your actual GitHub repository (for example, `alice/winterhack`).

### 1. Create the GitHub OIDC Identity Provider (if not already present)

```bash
aws iam create-open-id-connect-provider \
  --url https://token.actions.githubusercontent.com \
  --client-id-list sts.amazonaws.com \
  --thumbprint-list 6938fd4d98bab03faadb97b34396831e3780aea1
```

### 2. Create the least-privilege IAM deploy role

Save as `trust-policy.json`:

```json
{
  "Version": "2012-10-17",
  "Statement": [
    {
      "Effect": "Allow",
      "Principal": {
        "Federated": "arn:aws:iam::902785551026:oidc-provider/token.actions.githubusercontent.com"
      },
      "Action": "sts:AssumeRoleWithWebIdentity",
      "Condition": {
        "StringEquals": {
          "token.actions.githubusercontent.com:aud": "sts.amazonaws.com"
        },
        "StringLike": {
          "token.actions.githubusercontent.com:sub": "repo:<GITHUB_ORG>/<GITHUB_REPO>:ref:refs/heads/main"
        }
      }
    }
  ]
}
```

Save as `deploy-policy.json`:

```json
{
  "Version": "2012-10-17",
  "Statement": [
    {
      "Sid": "UpdateBlanketRunLambdas",
      "Effect": "Allow",
      "Action": [
        "lambda:GetFunction",
        "lambda:GetFunctionConfiguration",
        "lambda:UpdateFunctionCode",
        "lambda:PublishVersion",
        "lambda:GetAlias",
        "lambda:UpdateAlias"
      ],
      "Resource": [
        "arn:aws:lambda:ap-southeast-2:902785551026:function:BlanketRun-ApiFunction",
        "arn:aws:lambda:ap-southeast-2:902785551026:function:BlanketRun-ApiFunction:*",
        "arn:aws:lambda:ap-southeast-2:902785551026:function:BlanketRun-ClaimsExpiryReconciler",
        "arn:aws:lambda:ap-southeast-2:902785551026:function:BlanketRun-ClaimsExpiryReconciler:*",
        "arn:aws:lambda:ap-southeast-2:902785551026:function:BlanketRun-ShelterRequestStreamProcessor",
        "arn:aws:lambda:ap-southeast-2:902785551026:function:BlanketRun-ShelterRequestStreamProcessor:*",
        "arn:aws:lambda:ap-southeast-2:902785551026:function:BlanketRun-OptimizerLambda",
        "arn:aws:lambda:ap-southeast-2:902785551026:function:BlanketRun-OptimizerLambda:*",
        "arn:aws:lambda:ap-southeast-2:902785551026:function:BlanketRun-ClusterAssignerLambda",
        "arn:aws:lambda:ap-southeast-2:902785551026:function:BlanketRun-ClusterAssignerLambda:*",
        "arn:aws:lambda:ap-southeast-2:902785551026:function:BlanketRun-BackorderSweeperLambda",
        "arn:aws:lambda:ap-southeast-2:902785551026:function:BlanketRun-BackorderSweeperLambda:*"
      ]
    }
  ]
}
```

Create the role and attach the inline policy:

```bash
aws iam create-role \
  --role-name BlanketRun-GitHubDeployRole \
  --assume-role-policy-document file://trust-policy.json

aws iam put-role-policy \
  --role-name BlanketRun-GitHubDeployRole \
  --policy-name BlanketRunLambdaCodeDeploy \
  --policy-document file://deploy-policy.json
```

### 3. Add GitHub Repository Variables

In GitHub → **Settings → Secrets and variables → Actions → Variables**, add:

| Variable | Required | Value |
|---|---|---|
| `AWS_DEPLOY_ROLE_ARN` | Yes | `arn:aws:iam::902785551026:role/BlanketRun-GitHubDeployRole` |
| `AWS_REGION` | No | Defaults to `ap-southeast-2` |
| `AWS_ACCOUNT_ID` | No | Defaults to `902785551026` |
| `API_BASE_URL` | No | Your HTTP API base URL (enables automatic `GET /health` smoke check after API deploy) |

*(Note: Ensure the new DynamoDB tables `BlanketRun_Donations`, `BlanketRun_DonationRequests`, `BlanketRun_CommunityRequests`, `BlanketRun_CommunityRuns` and Cognito groups described in [README.md](../README.md) are already provisioned before deploying `server/`.)*

### 4. Manual Deploys & Optional Full SAM Deploy

- You can trigger a deploy anytime from **Actions → Backend Deploy (AWS Lambda) → Run workflow** and choose which service(s) to deploy.
- If you later move the entire stack under CloudFormation/SAM, `template.yaml` now passes `sam validate --lint`.
