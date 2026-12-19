#!/usr/bin/env bash
set -euo pipefail

PROFILE="${AWS_PROFILE:-anujparihar}"
REGION="ap-southeast-2"
POOL_ID="ap-southeast-2_mE0t7kv1Y"

echo "1. Adding custom:shelterId attribute to User Pool $POOL_ID (if not already present)..."
aws cognito-idp add-custom-attributes \
  --user-pool-id "$POOL_ID" \
  --custom-attributes Name=shelterId,AttributeDataType=String,Mutable=true \
  --profile "$PROFILE" --region "$REGION" || true

echo "2. Creating required Cognito groups..."
for grp in DONOR VOLUNTEER SHELTER INVENTORY_MANAGER; do
  aws cognito-idp create-group \
    --user-pool-id "$POOL_ID" \
    --group-name "$grp" \
    --description "Blanket Run $grp role" \
    --profile "$PROFILE" --region "$REGION" >/dev/null 2>&1 || echo "Group $grp already exists"
done

echo "3. Creating 4 test users and assigning groups..."
prompt_if_empty() {
  local var_name="$1"
  local label="$2"
  if [[ -z "${!var_name:-}" ]]; then
    read -rsp "Enter permanent password for ${label}: " val
    echo
    printf -v "$var_name" '%s' "$val"
  fi
}

prompt_if_empty DONOR_TEST_PASSWORD "donor.test@blanketrun.local"
prompt_if_empty VOLUNTEER_TEST_PASSWORD "volunteer.test@blanketrun.local"
prompt_if_empty SHELTER_TEST_PASSWORD "shelter.test@blanketrun.local"
prompt_if_empty MANAGER_TEST_PASSWORD "manager.test@blanketrun.local"

create_test_user() {
  local email="$1"
  local password="$2"
  local group="$3"
  local shelter_id="${4:-}"

  local attrs="Name=email,Value=${email} Name=email_verified,Value=true Name=custom:role,Value=${group}"
  if [[ -n "$shelter_id" ]]; then
    attrs="${attrs} Name=custom:shelterId,Value=${shelter_id}"
  fi

  aws cognito-idp admin-create-user \
    --user-pool-id "$POOL_ID" \
    --username "$email" \
    --user-attributes $attrs \
    --message-action SUPPRESS \
    --profile "$PROFILE" --region "$REGION" >/dev/null 2>&1 || echo "User $email already exists"

  aws cognito-idp admin-set-user-password \
    --user-pool-id "$POOL_ID" \
    --username "$email" \
    --password "$password" \
    --permanent \
    --profile "$PROFILE" --region "$REGION"

  aws cognito-idp admin-add-user-to-group \
    --user-pool-id "$POOL_ID" \
    --username "$email" \
    --group-name "$group" \
    --profile "$PROFILE" --region "$REGION"

  echo "Configured $email -> group=$group"
}

create_test_user "donor.test@blanketrun.local" "$DONOR_TEST_PASSWORD" "DONOR"
create_test_user "volunteer.test@blanketrun.local" "$VOLUNTEER_TEST_PASSWORD" "VOLUNTEER"
create_test_user "shelter.test@blanketrun.local" "$SHELTER_TEST_PASSWORD" "SHELTER" "shelter-1"
create_test_user "manager.test@blanketrun.local" "$MANAGER_TEST_PASSWORD" "INVENTORY_MANAGER"
