import argparse
import os
import uuid
from datetime import datetime, timezone
from decimal import Decimal
import boto3
from botocore.exceptions import ClientError

REGION = os.getenv("AWS_REGION", "ap-southeast-2")
ENDPOINT = os.getenv("DYNAMODB_ENDPOINT")


def build_dynamodb_resource():
    kwargs = {"region_name": REGION}
    if ENDPOINT:
        kwargs.update({
            "endpoint_url": ENDPOINT,
            "aws_access_key_id": "local",
            "aws_secret_access_key": "local",
        })
    return boto3.resource("dynamodb", **kwargs)


def register_attr(attr_defs: dict[str, str], attr_name: str, attr_type: str) -> None:
    if attr_type not in ("S", "N", "B"):
        raise ValueError(f"Unsupported DynamoDB key type '{attr_type}' for '{attr_name}'")
    existing = attr_defs.get(attr_name)
    if existing is not None and existing != attr_type:
        raise ValueError(
            f"Conflicting types for attribute '{attr_name}': '{existing}' vs '{attr_type}'"
        )
    attr_defs[attr_name] = attr_type


def ensure_table(
    dynamodb,
    name: str,
    pk: str,
    sk: str | None = None,
    pk_type: str = "S",
    sk_type: str = "S",
    gsis: list[dict] | None = None,
) -> None:
    key_schema = [{"AttributeName": pk, "KeyType": "HASH"}]
    attr_defs: dict[str, str] = {}
    register_attr(attr_defs, pk, pk_type)

    if sk:
        key_schema.append({"AttributeName": sk, "KeyType": "RANGE"})
        register_attr(attr_defs, sk, sk_type)

    params: dict = {
        "TableName": name,
        "KeySchema": key_schema,
        "BillingMode": "PAY_PER_REQUEST",
    }

    if gsis:
        gsi_defs = []
        for gsi in gsis:
            gsi_keys = [{"AttributeName": gsi["pk"], "KeyType": "HASH"}]
            register_attr(attr_defs, gsi["pk"], gsi.get("pk_type", "S"))
            if gsi.get("sk"):
                gsi_keys.append({"AttributeName": gsi["sk"], "KeyType": "RANGE"})
                register_attr(attr_defs, gsi["sk"], gsi.get("sk_type", "S"))
            gsi_defs.append({
                "IndexName": gsi["name"],
                "KeySchema": gsi_keys,
                "Projection": {"ProjectionType": "ALL"},
            })
        params["GlobalSecondaryIndexes"] = gsi_defs

    params["AttributeDefinitions"] = [
        {"AttributeName": k, "AttributeType": v} for k, v in attr_defs.items()
    ]

    try:
        table = dynamodb.create_table(**params)
        print(f"Creating table {name} ...")
        table.wait_until_exists()
        print(f"Table {name} is ACTIVE")
    except ClientError as e:
        if e.response["Error"]["Code"] != "ResourceInUseException":
            raise
        print(f"Table {name} already exists (skipped creation; schema/GSIs not altered)")


def ensure_all_tables(dynamodb) -> None:
    ensure_table(dynamodb, "BlanketRun_CollectionPoints", "cpId")
    ensure_table(dynamodb, "BlanketRun_Shelters", "shelterId")
    ensure_table(dynamodb, "BlanketRun_Stock", "cpId", "itemType")
    ensure_table(dynamodb, "BlanketRun_StockLedger", "cpId", "eventKey")
    ensure_table(
        dynamodb,
        "BlanketRun_ShelterRequests",
        "shelterId",
        "itemType",
        gsis=[{"name": "status-index", "pk": "status", "sk": "shelterItemKey"}],
    )
    ensure_table(
        dynamodb,
        "BlanketRun_Claims",
        "claimId",
        gsis=[
            {"name": "volunteerId-index", "pk": "volunteerId", "sk": "createdAtClaimId"},
            {
                "name": "active-expiry-index",
                "pk": "activeExpiryPk",
                "sk": "expiresAt",
                "sk_type": "N",
            },
            {"name": "for_inventory_manager", "pk": "cpid", "sk": "shelterid"},
            {"name": "shelter-item-index", "pk": "shelterItemKey", "sk": "statusCreatedAtClaimId"},
        ],
    )
    ensure_table(dynamodb, "BlanketRun_Idempotency", "scopedKey")
    ensure_table(
        dynamodb,
        "BlanketRun_Donations",
        "donationId",
        gsis=[
            {"name": "cpId-index", "pk": "cpId", "sk": "createdAt"},
            {"name": "donorId-index", "pk": "donorId", "sk": "createdAt"},
        ],
    )
    ensure_table(
        dynamodb,
        "BlanketRun_DonationRequests",
        "requestId",
        gsis=[
            {"name": "volunteerId-index", "pk": "volunteerId", "sk": "createdAt"},
            {"name": "status-index", "pk": "status", "sk": "createdAt"},
        ],
    )
    ensure_table(
        dynamodb,
        "BlanketRun_Donations",
        "donationId",
        gsis=[
            {"name": "cpId-index", "pk": "cpId", "sk": "createdAt"},
            {"name": "donorId-index", "pk": "donorId", "sk": "createdAt"},
        ],
    )


def put_items(dynamodb, table_name: str, items: list[dict]) -> None:
    table = dynamodb.Table(table_name)
    for item in items:
        table.put_item(Item=item)
    print(f"Seeded {len(items)} items into {table_name}")


def seed_data(dynamodb) -> None:
    now = datetime.now(timezone.utc).isoformat().replace("+00:00", "Z")

    collection_points = [
        {
            "cpId": "cp-1",
            "name": "Civil Lines Community Hub",
            "lat": Decimal("25.4530"),
            "lng": Decimal("81.8330"),
            "address": "14 MG Marg, Civil Lines, Prayagraj",
            "active": True,
        },
        {
            "cpId": "cp-2",
            "name": "Teliyarganj Campus Drop-off",
            "lat": Decimal("25.4920"),
            "lng": Decimal("81.8639"),
            "address": "MNNIT Gate 1, Teliyarganj, Prayagraj",
            "active": True,
        },
        {
            "cpId": "cp-3",
            "name": "Katra Winter Relief Desk",
            "lat": Decimal("25.4645"),
            "lng": Decimal("81.8520"),
            "address": "University Road, Katra, Prayagraj",
            "active": True,
        },
    ]
    put_items(dynamodb, "BlanketRun_CollectionPoints", collection_points)

    shelters = [
        {
            "shelterId": "sh-1",
            "name": "Junction Night Shelter",
            "lat": Decimal("25.4448"),
            "lng": Decimal("81.8256"),
            "address": "Near Prayagraj Junction Platform 1",
            "contact": "+91-9876543210",
            "urgency": 5,
        },
        {
            "shelterId": "sh-2",
            "name": "Sangam Ghat Relief Camp",
            "lat": Decimal("25.4310"),
            "lng": Decimal("81.8840"),
            "address": "Parade Ground, Daraganj, Prayagraj",
            "contact": "+91-9876543211",
            "urgency": 4,
        },
        {
            "shelterId": "sh-3",
            "name": "Naini Rain Basera",
            "lat": Decimal("25.3880"),
            "lng": Decimal("81.8690"),
            "address": "ADA Colony, Naini, Prayagraj",
            "contact": "+91-9876543212",
            "urgency": 3,
        },
    ]
    put_items(dynamodb, "BlanketRun_Shelters", shelters)

    stock_items = [
        {
            "cpId": "cp-1",
            "itemType": "BLANKET",
            "available": 45,
            "reserved": 0,
            "delivered": 0,
            "totalDonated": 45,
            "version": 1,
            "updatedAt": now,
        },
        {
            "cpId": "cp-1",
            "itemType": "JACKET_ADULT",
            "available": 20,
            "reserved": 0,
            "delivered": 0,
            "totalDonated": 20,
            "version": 1,
            "updatedAt": now,
        },
        {
            "cpId": "cp-2",
            "itemType": "BLANKET",
            "available": 30,
            "reserved": 0,
            "delivered": 0,
            "totalDonated": 30,
            "version": 1,
            "updatedAt": now,
        },
        {
            "cpId": "cp-2",
            "itemType": "JACKET_ADULT",
            "available": 25,
            "reserved": 0,
            "delivered": 0,
            "totalDonated": 25,
            "version": 1,
            "updatedAt": now,
        },
        {
            "cpId": "cp-3",
            "itemType": "BLANKET",
            "available": 15,
            "reserved": 0,
            "delivered": 0,
            "totalDonated": 15,
            "version": 1,
            "updatedAt": now,
        },
    ]
    put_items(dynamodb, "BlanketRun_Stock", stock_items)

    ledger_items = []
    for s in stock_items:
        event_id = str(uuid.uuid4())
        ledger_items.append({
            "cpId": s["cpId"],
            "eventKey": f"{now}#{event_id}",
            "eventId": event_id,
            "eventType": "DONATED",
            "itemType": s["itemType"],
            "qty": s["totalDonated"],
            "actorId": "seed-script",
            "createdAt": now,
            "note": "Initial seeded inventory",
        })
    put_items(dynamodb, "BlanketRun_StockLedger", ledger_items)

    shelter_requests = [
        {
            "shelterId": "sh-1",
            "itemType": "BLANKET",
            "needed": 40,
            "fulfilled": 0,
            "inTransit": 0,
            "remainingNeed": 40,
            "unfulfilled": 40,
            "status": "OPEN",
            "version": 1,
            "updatedAt": now,
        },
        {
            "shelterId": "sh-1",
            "itemType": "JACKET_ADULT",
            "needed": 15,
            "fulfilled": 0,
            "inTransit": 0,
            "remainingNeed": 15,
            "unfulfilled": 15,
            "status": "OPEN",
            "version": 1,
            "updatedAt": now,
        },
        {
            "shelterId": "sh-2",
            "itemType": "BLANKET",
            "needed": 60,
            "fulfilled": 0,
            "inTransit": 0,
            "remainingNeed": 60,
            "unfulfilled": 60,
            "status": "OPEN",
            "version": 1,
            "updatedAt": now,
        },
        {
            "shelterId": "sh-3",
            "itemType": "JACKET_ADULT",
            "needed": 20,
            "fulfilled": 0,
            "inTransit": 0,
            "remainingNeed": 20,
            "unfulfilled": 20,
            "status": "OPEN",
            "version": 1,
            "updatedAt": now,
        },
    ]
    for r in shelter_requests:
        r["shelterItemKey"] = f"{r['shelterId']}#{r['itemType']}"
    put_items(dynamodb, "BlanketRun_ShelterRequests", shelter_requests)


def parse_args():
    parser = argparse.ArgumentParser(
        description="Create and seed Blanket Run DynamoDB tables."
    )
    parser.add_argument(
        "--create-tables",
        action="store_true",
        help="Create tables if missing (enabled automatically when DYNAMODB_ENDPOINT is set).",
    )
    parser.add_argument(
        "--skip-seed",
        action="store_true",
        help="Create tables only; do not write sample seed items.",
    )
    return parser.parse_args()


def main() -> None:
    args = parse_args()
    dynamodb = build_dynamodb_resource()
    target = ENDPOINT if ENDPOINT else f"AWS ({REGION})"
    print(f"Target DynamoDB: {target}")

    if args.create_tables or ENDPOINT:
        ensure_all_tables(dynamodb)

    if not args.skip_seed:
        seed_data(dynamodb)


if __name__ == "__main__":
    main()