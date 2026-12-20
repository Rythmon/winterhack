"""Create all BlanketRun_* tables + GSIs in DynamoDB Local and seed sample test data.

Run inside the Docker network (no local boto3 needed on Windows):
    docker compose run --rm --entrypoint python optimizer-lambda scripts/setup_local_ddb.py

Inspect current local DynamoDB contents after invoking Lambdas:
    docker compose run --rm --entrypoint python optimizer-lambda scripts/setup_local_ddb.py --inspect
"""

from __future__ import annotations

import argparse
from decimal import Decimal
import os
import time
from typing import Any, Dict, List

import boto3
from botocore.exceptions import ClientError


def _get_ddb():
    endpoint_url = os.getenv("DYNAMODB_ENDPOINT_URL", "http://localhost:8000")
    region = os.getenv("AWS_DEFAULT_REGION", "ap-southeast-2")
    return (
        boto3.client("dynamodb", endpoint_url=endpoint_url, region_name=region),
        boto3.resource("dynamodb", endpoint_url=endpoint_url, region_name=region),
    )


def _create_table_if_missing(client: Any, spec: Dict[str, Any]) -> None:
    name = spec["TableName"]
    try:
        client.describe_table(TableName=name)
        print(f"  [exists]  {name}")
    except ClientError as exc:
        if exc.response["Error"]["Code"] != "ResourceNotFoundException":
            raise
        client.create_table(**spec)
        print(f"  [created] {name}")


def ensure_tables(client: Any) -> None:
    table_specs: List[Dict[str, Any]] = [
        {
            "TableName": "BlanketRun_Donations",
            "BillingMode": "PAY_PER_REQUEST",
            "KeySchema": [{"AttributeName": "donationId", "KeyType": "HASH"}],
            "AttributeDefinitions": [
                {"AttributeName": name, "AttributeType": "S"}
                for name in ("donationId", "cpId", "donorId", "createdAt")
            ],
            "GlobalSecondaryIndexes": [
                {
                    "IndexName": f"{name}-index",
                    "KeySchema": [
                        {"AttributeName": name, "KeyType": "HASH"},
                        {"AttributeName": "createdAt", "KeyType": "RANGE"},
                    ],
                    "Projection": {"ProjectionType": "ALL"},
                }
                for name in ("cpId", "donorId")
            ],
        },
        {
            "TableName": "BlanketRun_DonationRequests",
            "BillingMode": "PAY_PER_REQUEST",
            "KeySchema": [{"AttributeName": "requestId", "KeyType": "HASH"}],
            "AttributeDefinitions": [
                {"AttributeName": name, "AttributeType": "S"}
                for name in ("requestId", "volunteerId", "status", "createdAt")
            ],
            "GlobalSecondaryIndexes": [
                {
                    "IndexName": f"{name}-index",
                    "KeySchema": [
                        {"AttributeName": name, "KeyType": "HASH"},
                        {"AttributeName": "createdAt", "KeyType": "RANGE"},
                    ],
                    "Projection": {"ProjectionType": "ALL"},
                }
                for name in ("volunteerId", "status")
            ],
        },
        *[
            {
                "TableName": table,
                "BillingMode": "PAY_PER_REQUEST",
                "KeySchema": [{"AttributeName": "id", "KeyType": "HASH"}],
                "AttributeDefinitions": [{"AttributeName": "id", "AttributeType": "S"}],
            }
            for table in ("BlanketRun_CommunityRequests", "BlanketRun_CommunityRuns")
        ],
        {
            "TableName": "BlanketRun_Workflow",
            "BillingMode": "PAY_PER_REQUEST",
            "KeySchema": [{"AttributeName": "pk", "KeyType": "HASH"}, {"AttributeName": "sk", "KeyType": "RANGE"}],
            "AttributeDefinitions": [
                {"AttributeName": name, "AttributeType": "S"}
                for name in ("pk", "sk", "g1pk", "g1sk", "g3pk", "g3sk")
            ],
            "GlobalSecondaryIndexes": [
                {
                    "IndexName": f"{prefix}-index",
                    "KeySchema": [
                        {"AttributeName": f"{prefix}pk", "KeyType": "HASH"},
                        {"AttributeName": f"{prefix}sk", "KeyType": "RANGE"},
                    ],
                    "Projection": {"ProjectionType": "ALL"},
                }
                for prefix in ("g1", "g3")
            ],
        },
        {
            "TableName": "BlanketRun_CollectionPoints",
            "BillingMode": "PAY_PER_REQUEST",
            "KeySchema": [{"AttributeName": "cpId", "KeyType": "HASH"}],
            "AttributeDefinitions": [{"AttributeName": "cpId", "AttributeType": "S"}],
        },
        {
            "TableName": "BlanketRun_Stock",
            "BillingMode": "PAY_PER_REQUEST",
            "KeySchema": [
                {"AttributeName": "cpId", "KeyType": "HASH"},
                {"AttributeName": "itemType", "KeyType": "RANGE"},
            ],
            "AttributeDefinitions": [
                {"AttributeName": "cpId", "AttributeType": "S"},
                {"AttributeName": "itemType", "AttributeType": "S"},
            ],
        },
        {
            "TableName": "BlanketRun_Shelters",
            "BillingMode": "PAY_PER_REQUEST",
            "KeySchema": [{"AttributeName": "shelterId", "KeyType": "HASH"}],
            "AttributeDefinitions": [{"AttributeName": "shelterId", "AttributeType": "S"}],
        },
        {
            "TableName": "BlanketRun_ShelterRequests",
            "BillingMode": "PAY_PER_REQUEST",
            "KeySchema": [
                {"AttributeName": "shelterId", "KeyType": "HASH"},
                {"AttributeName": "itemType", "KeyType": "RANGE"},
            ],
            "AttributeDefinitions": [
                {"AttributeName": "shelterId", "AttributeType": "S"},
                {"AttributeName": "itemType", "AttributeType": "S"},
                {"AttributeName": "status", "AttributeType": "S"},
                {"AttributeName": "shelterItemKey", "AttributeType": "S"},
            ],
            "GlobalSecondaryIndexes": [
                {
                    "IndexName": "status-index",
                    "KeySchema": [
                        {"AttributeName": "status", "KeyType": "HASH"},
                        {"AttributeName": "shelterItemKey", "KeyType": "RANGE"},
                    ],
                    "Projection": {"ProjectionType": "ALL"},
                }
            ],
        },
        {
            "TableName": "BlanketRun_Claims",
            "BillingMode": "PAY_PER_REQUEST",
            "KeySchema": [{"AttributeName": "claimId", "KeyType": "HASH"}],
            "AttributeDefinitions": [
                {"AttributeName": "claimId", "AttributeType": "S"},
                {"AttributeName": "activeExpiryPk", "AttributeType": "S"},
                {"AttributeName": "expiresAt", "AttributeType": "N"},
                {"AttributeName": "cpId", "AttributeType": "S"},
                {"AttributeName": "status", "AttributeType": "S"},
                {"AttributeName": "statusCreatedAtClaimId", "AttributeType": "S"},
                {"AttributeName": "shelterItemKey", "AttributeType": "S"},
                {"AttributeName": "volunteerId", "AttributeType": "S"},
                {"AttributeName": "createdAtClaimId", "AttributeType": "S"},
            ],
            "GlobalSecondaryIndexes": [
                {
                    "IndexName": "active-expiry-index",
                    "KeySchema": [
                        {"AttributeName": "activeExpiryPk", "KeyType": "HASH"},
                        {"AttributeName": "expiresAt", "KeyType": "RANGE"},
                    ],
                    "Projection": {"ProjectionType": "ALL"},
                },
                {
                    "IndexName": "status-expires-index",
                    "KeySchema": [
                        {"AttributeName": "status", "KeyType": "HASH"},
                        {"AttributeName": "expiresAt", "KeyType": "RANGE"},
                    ],
                    "Projection": {"ProjectionType": "ALL"},
                },
                {
                    "IndexName": "cp-claims-index",
                    "KeySchema": [
                        {"AttributeName": "cpId", "KeyType": "HASH"},
                        {"AttributeName": "statusCreatedAtClaimId", "KeyType": "RANGE"},
                    ],
                    "Projection": {"ProjectionType": "ALL"},
                },
                {
                    "IndexName": "shelter-item-index",
                    "KeySchema": [
                        {"AttributeName": "shelterItemKey", "KeyType": "HASH"},
                        {"AttributeName": "statusCreatedAtClaimId", "KeyType": "RANGE"},
                    ],
                    "Projection": {"ProjectionType": "ALL"},
                },
                {
                    "IndexName": "volunteerId-index",
                    "KeySchema": [
                        {"AttributeName": "volunteerId", "KeyType": "HASH"},
                        {"AttributeName": "createdAtClaimId", "KeyType": "RANGE"},
                    ],
                    "Projection": {"ProjectionType": "ALL"},
                },
            ],
        },
        {
            "TableName": "BlanketRun_StockLedger",
            "BillingMode": "PAY_PER_REQUEST",
            "KeySchema": [
                {"AttributeName": "cpId", "KeyType": "HASH"},
                {"AttributeName": "eventKey", "KeyType": "RANGE"},
            ],
            "AttributeDefinitions": [
                {"AttributeName": "cpId", "AttributeType": "S"},
                {"AttributeName": "eventKey", "AttributeType": "S"},
            ],
        },
        {
            "TableName": "BlanketRun_RouteCache",
            "BillingMode": "PAY_PER_REQUEST",
            "KeySchema": [
                {"AttributeName": "cpId", "KeyType": "HASH"},
                {"AttributeName": "clusterId", "KeyType": "RANGE"},
            ],
            "AttributeDefinitions": [
                {"AttributeName": "cpId", "AttributeType": "S"},
                {"AttributeName": "clusterId", "AttributeType": "S"},
            ],
        },
        {
            "TableName": "BlanketRun_Idempotency",
            "BillingMode": "PAY_PER_REQUEST",
            "KeySchema": [{"AttributeName": "scopedKey", "KeyType": "HASH"}],
            "AttributeDefinitions": [{"AttributeName": "scopedKey", "AttributeType": "S"}],
        },
        {
            "TableName": "BlanketRun_Donations",
            "BillingMode": "PAY_PER_REQUEST",
            "KeySchema": [{"AttributeName": "donationId", "KeyType": "HASH"}],
            "AttributeDefinitions": [
                {"AttributeName": "donationId", "AttributeType": "S"},
                {"AttributeName": "cpId", "AttributeType": "S"},
                {"AttributeName": "donorId", "AttributeType": "S"},
                {"AttributeName": "createdAt", "AttributeType": "S"},
            ],
            "GlobalSecondaryIndexes": [
                {
                    "IndexName": "cpId-index",
                    "KeySchema": [
                        {"AttributeName": "cpId", "KeyType": "HASH"},
                        {"AttributeName": "createdAt", "KeyType": "RANGE"},
                    ],
                    "Projection": {"ProjectionType": "ALL"},
                },
                {
                    "IndexName": "donorId-index",
                    "KeySchema": [
                        {"AttributeName": "donorId", "KeyType": "HASH"},
                        {"AttributeName": "createdAt", "KeyType": "RANGE"},
                    ],
                    "Projection": {"ProjectionType": "ALL"},
                },
            ],
        },
        {
            "TableName": "BlanketRun_DonationRequests",
            "BillingMode": "PAY_PER_REQUEST",
            "KeySchema": [{"AttributeName": "requestId", "KeyType": "HASH"}],
            "AttributeDefinitions": [
                {"AttributeName": "requestId", "AttributeType": "S"},
                {"AttributeName": "volunteerId", "AttributeType": "S"},
                {"AttributeName": "status", "AttributeType": "S"},
                {"AttributeName": "createdAt", "AttributeType": "S"},
            ],
            "GlobalSecondaryIndexes": [
                {
                    "IndexName": "volunteerId-index",
                    "KeySchema": [
                        {"AttributeName": "volunteerId", "KeyType": "HASH"},
                        {"AttributeName": "createdAt", "KeyType": "RANGE"},
                    ],
                    "Projection": {"ProjectionType": "ALL"},
                },
                {
                    "IndexName": "status-index",
                    "KeySchema": [
                        {"AttributeName": "status", "KeyType": "HASH"},
                        {"AttributeName": "createdAt", "KeyType": "RANGE"},
                    ],
                    "Projection": {"ProjectionType": "ALL"},
                },
            ],
        },
        {
            "TableName": "BlanketRun_CommunityRequests",
            "BillingMode": "PAY_PER_REQUEST",
            "KeySchema": [{"AttributeName": "id", "KeyType": "HASH"}],
            "AttributeDefinitions": [{"AttributeName": "id", "AttributeType": "S"}],
        },
        {
            "TableName": "BlanketRun_CommunityRuns",
            "BillingMode": "PAY_PER_REQUEST",
            "KeySchema": [{"AttributeName": "id", "KeyType": "HASH"}],
            "AttributeDefinitions": [{"AttributeName": "id", "AttributeType": "S"}],
        },
    ]

    print("Ensuring DynamoDB Local tables & GSIs...")
    for spec in table_specs:
        _create_table_if_missing(client, spec)


def seed_sample_data(ddb: Any) -> None:
    now_iso = "2026-12-18T14:00:00Z"
    now_epoch = int(time.time())

    # 1. Collection Points
    cp_tbl = ddb.Table("BlanketRun_CollectionPoints")
    for cp in [
        {"cpId": "cp-fc-road", "name": "FC Road Collection Hub", "lat": Decimal("18.5204"), "lng": Decimal("73.8415"), "address": "FC Road, Pune", "coordinatorId": "coord-1", "active": True, "createdAt": now_iso},
        {"cpId": "cp-kothrud", "name": "Kothrud Depot", "lat": Decimal("18.5074"), "lng": Decimal("73.8077"), "address": "Kothrud, Pune", "coordinatorId": "coord-2", "active": True, "createdAt": now_iso},
        {"cpId": "cp-nigdi", "name": "Nigdi Collection Hub", "lat": Decimal("18.6575"), "lng": Decimal("73.7705"), "address": "Nigdi, Pune", "coordinatorId": "coord-3", "active": True, "createdAt": now_iso},
    ]:
        cp_tbl.put_item(Item=cp)

    # 2. Stock
    stock_tbl = ddb.Table("BlanketRun_Stock")
    for st in [
        {"cpId": "cp-fc-road", "itemType": "BLANKET", "available": 150, "reserved": 12, "delivered": 10, "totalDonated": 172, "version": 3, "updatedAt": now_iso},
        {"cpId": "cp-fc-road", "itemType": "JACKET_ADULT", "available": 80, "reserved": 8, "delivered": 5, "totalDonated": 93, "version": 2, "updatedAt": now_iso},
        {"cpId": "cp-fc-road", "itemType": "SWEATER_KID", "available": 50, "reserved": 0, "delivered": 0, "totalDonated": 50, "version": 1, "updatedAt": now_iso},
        {"cpId": "cp-kothrud", "itemType": "BLANKET", "available": 20, "reserved": 0, "delivered": 0, "totalDonated": 20, "version": 1, "updatedAt": now_iso},
        {"cpId": "cp-nigdi", "itemType": "BLANKET", "available": 8, "reserved": 0, "delivered": 0, "totalDonated": 8, "version": 1, "updatedAt": now_iso},
    ]:
        stock_tbl.put_item(Item=st)

    # 3. Shelters
    sh_tbl = ddb.Table("BlanketRun_Shelters")
    for sh in [
        {"shelterId": "sh-deccan", "name": "Deccan Shelter", "lat": Decimal("18.5158"), "lng": Decimal("73.8418"), "urgency": 3, "clusterId": "cls-001", "address": "Deccan, Pune", "contact": "+91-9000000001", "shelterUserId": "sh-user-1", "createdAt": now_iso},
        {"shelterId": "sh-swargate", "name": "Swargate Shelter", "lat": Decimal("18.5018"), "lng": Decimal("73.8636"), "urgency": 2, "clusterId": "cls-001", "address": "Swargate, Pune", "contact": "+91-9000000002", "shelterUserId": "sh-user-2", "createdAt": now_iso},
        {"shelterId": "sh-shivajinagar", "name": "Shivajinagar Transit Shelter", "lat": Decimal("18.5308"), "lng": Decimal("73.8475"), "urgency": 3, "address": "Shivajinagar, Pune", "contact": "+91-9000000003", "shelterUserId": "sh-user-3", "createdAt": now_iso},
    ]:
        sh_tbl.put_item(Item=sh)

    # 4. ShelterRequests
    req_tbl = ddb.Table("BlanketRun_ShelterRequests")
    for rq in [
        {"shelterId": "sh-deccan", "itemType": "BLANKET", "needed": 60, "inTransit": 10, "fulfilled": 0, "remainingNeed": 50, "unfulfilled": 60, "status": "OPEN", "version": 1, "updatedAt": now_iso},
        {"shelterId": "sh-deccan", "itemType": "JACKET_ADULT", "needed": 35, "inTransit": 0, "fulfilled": 5, "remainingNeed": 30, "unfulfilled": 30, "status": "OPEN", "version": 1, "updatedAt": now_iso},
        {"shelterId": "sh-swargate", "itemType": "BLANKET", "needed": 50, "inTransit": 0, "fulfilled": 0, "remainingNeed": 50, "unfulfilled": 50, "status": "OPEN", "version": 1, "updatedAt": now_iso},
        {"shelterId": "sh-swargate", "itemType": "SWEATER_KID", "needed": 30, "inTransit": 0, "fulfilled": 0, "remainingNeed": 30, "unfulfilled": 30, "status": "OPEN", "version": 1, "updatedAt": now_iso},
        {"shelterId": "sh-shivajinagar", "itemType": "BLANKET", "needed": 25, "inTransit": 0, "fulfilled": 0, "remainingNeed": 25, "unfulfilled": 25, "status": "OPEN", "version": 1, "updatedAt": now_iso},
    ]:
        req_tbl.put_item(Item=rq)

    # 5. RouteCache (1 cached GraphHopper entry for cp-fc-road -> cls-001)
    rc_tbl = ddb.Table("BlanketRun_RouteCache")
    rc_tbl.put_item(
        Item={
            "cpId": "cp-fc-road",
            "clusterId": "cls-001",
            "roadDistanceKm": Decimal("2.85"),
            "durationSec": 420,
            "source": "GRAPHHOPPER_CACHED",
            "centroidLat": Decimal("18.5088"),
            "centroidLng": Decimal("73.8527"),
            "profile": "car",
            "updatedAt": now_iso,
        }
    )

    # 6. Claims (1 expired hold + 1 expiring-soon claim for sweeper testing)
    clm_tbl = ddb.Table("BlanketRun_Claims")
    for clm in [
        {
            "claimId": "clm-local-expired",
            "cpId": "cp-fc-road",
            "shelterId": "sh-swargate",
            "itemType": "BLANKET",
            "qty": 12,
            "status": "HOLD",
            "activeExpiryPk": "ACTIVE",
            "expiresAt": now_epoch - 600,
            "partialNotifySent": False,
            "shelterItemKey": "sh-swargate#BLANKET",
            "statusCreatedAtClaimId": f"HOLD#{now_iso}#clm-local-expired",
            "createdAtClaimId": f"{now_iso}#clm-local-expired",
            "createdAt": now_iso,
            "updatedAt": now_iso,
        },
        {
            "claimId": "clm-local-expiring",
            "volunteerId": "vol-1",
            "cpId": "cp-fc-road",
            "shelterId": "sh-deccan",
            "itemType": "JACKET_ADULT",
            "qty": 8,
            "status": "CLAIMED",
            "activeExpiryPk": "ACTIVE",
            "expiresAt": now_epoch + 1800,
            "partialNotifySent": False,
            "shelterItemKey": "sh-deccan#JACKET_ADULT",
            "statusCreatedAtClaimId": f"CLAIMED#{now_iso}#clm-local-expiring",
            "createdAtClaimId": f"{now_iso}#clm-local-expiring",
            "createdAt": now_iso,
            "updatedAt": now_iso,
        },
    ]:
        clm_tbl.put_item(Item=clm)

    print("Seeded sample data into DynamoDB Local successfully.")


def inspect_tables(ddb: Any) -> None:
    for tbl_name in [
        "BlanketRun_Shelters",
        "BlanketRun_Stock",
        "BlanketRun_Claims",
        "BlanketRun_StockLedger",
        "BlanketRun_RouteCache",
    ]:
        items = ddb.Table(tbl_name).scan().get("Items", [])
        print(f"\n=== {tbl_name} ({len(items)} items) ===")
        for item in items:
            print(" ", item)


def main() -> None:
    parser = argparse.ArgumentParser(description="Setup/inspect Blanket Run DynamoDB Local.")
    parser.add_argument("--inspect", action="store_true", help="Print current items from local tables")
    args = parser.parse_args()

    client, ddb = _get_ddb()
    if args.inspect:
        inspect_tables(ddb)
        return

    ensure_tables(client)
    seed_sample_data(ddb)


if __name__ == "__main__":
    main()
