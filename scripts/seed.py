import os
import uuid
from datetime import datetime, timezone
from decimal import Decimal
import boto3
from botocore.exceptions import ClientError

REGION = os.getenv("AWS_REGION", "ap-south-1")
ENDPOINT = os.getenv("DYNAMODB_ENDPOINT")

kwargs = {"region_name": REGION}
if ENDPOINT:
    kwargs.update({
        "endpoint_url": ENDPOINT,
        "aws_access_key_id": "local",
        "aws_secret_access_key": "local",
    })

dynamodb = boto3.resource("dynamodb", **kwargs)
now = datetime.now(timezone.utc).isoformat().replace("+00:00", "Z")


def ensure_table(name: str, pk: str, sk: str | None = None, gsis: list[dict] | None = None):
    key_schema = [{"AttributeName": pk, "KeyType": "HASH"}]
    attr_defs = {pk: "S"}
    if sk:
        key_schema.append({"AttributeName": sk, "KeyType": "RANGE"})
        attr_defs[sk] = "S"

    params = {
        "TableName": name,
        "KeySchema": key_schema,
        "BillingMode": "PAY_PER_REQUEST",
    }

    if gsis:
        gsi_defs = []
        for gsi in gsis:
            gsi_keys = [{"AttributeName": gsi["pk"], "KeyType": "HASH"}]
            attr_defs[gsi["pk"]] = "S"
            if gsi.get("sk"):
                gsi_keys.append({"AttributeName": gsi["sk"], "KeyType": "RANGE"})
                attr_defs[gsi["sk"]] = "S"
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
        dynamodb.create_table(**params)
        print(f"Created table {name}")
    except ClientError as e:
        if e.response["Error"]["Code"] != "ResourceInUseException":
            raise


def put_items(table_name: str, items: list[dict]):
    table = dynamodb.Table(table_name)
    for item in items:
        table.put_item(Item=item)
    print(f"Seeded {len(items)} items into {table_name}")


def seed():
    if ENDPOINT:
        print(f"Using local DynamoDB at {ENDPOINT}")
        ensure_table("BlanketRun_CollectionPoints", "cpId")
        ensure_table("BlanketRun_Shelters", "shelterId")
        ensure_table("BlanketRun_Stock", "cpId", "itemType")
        ensure_table("BlanketRun_StockLedger", "cpId", "eventKey")
        ensure_table(
                    "BlanketRun_ShelterRequests",
                    "shelterId",
                    "itemType",
                    gsis=[{"name": "status-index", "pk": "status"}],
                )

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
    put_items("BlanketRun_CollectionPoints", collection_points)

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
    put_items("BlanketRun_Shelters", shelters)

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
    put_items("BlanketRun_Stock", stock_items)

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
    put_items("BlanketRun_StockLedger", ledger_items)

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
    put_items("BlanketRun_ShelterRequests", shelter_requests)


if __name__ == "__main__":
    seed()
