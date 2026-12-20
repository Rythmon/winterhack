package com.blanketrun.stream;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.DynamodbEvent;
import com.amazonaws.services.lambda.runtime.events.models.dynamodb.StreamRecord;
import com.blanketrun.util.Timestamps;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import software.amazon.awssdk.services.dynamodb.model.Update;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Lightweight DynamoDB Stream Lambda for BlanketRun_Claims (no Spring context startup).
 *
 * <p>Reconciles BlanketRun_ShelterRequests (inTransit -= qty, remainingNeed += qty) exactly once
 * whenever backorder_sweeper_lambda transitions a HOLD or CLAIMED record to EXPIRED.
 */
public class ClaimsExpiryStreamHandler implements RequestHandler<DynamodbEvent, Map<String, Object>> {

    private static final Set<String> RESERVATION_STATUSES = Set.of("HOLD", "CLAIMED");

    private final DynamoDbClient dynamoDbClient;
    private final String claimsTable;
    private final String shelterRequestsTable;

    public ClaimsExpiryStreamHandler() {
        this(
                buildDefaultClient(),
                envOrDefault("CLAIMS_TABLE", "BlanketRun_Claims"),
                envOrDefault("SHELTER_REQUESTS_TABLE", "BlanketRun_ShelterRequests"));
    }

    public ClaimsExpiryStreamHandler(
            DynamoDbClient dynamoDbClient,
            String claimsTable,
            String shelterRequestsTable) {
        this.dynamoDbClient = dynamoDbClient;
        this.claimsTable = claimsTable;
        this.shelterRequestsTable = shelterRequestsTable;
    }

    @Override
    public Map<String, Object> handleRequest(DynamodbEvent event, Context context) {
        int seen = 0;
        int reconciled = 0;
        int skipped = 0;
        List<Map<String, String>> batchItemFailures = new ArrayList<>();

        if (event != null && event.getRecords() != null) {
            for (DynamodbEvent.DynamodbStreamRecord record : event.getRecords()) {
                seen++;
                String seq = (record.getDynamodb() != null && record.getDynamodb().getSequenceNumber() != null)
                        ? record.getDynamodb().getSequenceNumber()
                        : record.getEventID();
                try {
                    if (!"MODIFY".equals(record.getEventName())) {
                        skipped++;
                        continue;
                    }
                    StreamRecord ddb = record.getDynamodb();
                    if (ddb == null || ddb.getNewImage() == null) {
                        skipped++;
                        continue;
                    }

                    Map<String, com.amazonaws.services.lambda.runtime.events.models.dynamodb.AttributeValue> oldImg =
                            ddb.getOldImage() == null ? Map.of() : ddb.getOldImage();
                    Map<String, com.amazonaws.services.lambda.runtime.events.models.dynamodb.AttributeValue> newImg =
                            ddb.getNewImage();

                    String oldStatus = strVal(oldImg.get("status"));
                    String newStatus = strVal(newImg.get("status"));
                    boolean alreadyReconciled = boolVal(newImg.get("shelterRequestReconciled"));

                    if (!"EXPIRED".equalsIgnoreCase(newStatus)
                            || (oldStatus != null && !RESERVATION_STATUSES.contains(oldStatus.toUpperCase()))
                            || alreadyReconciled) {
                        skipped++;
                        continue;
                    }

                    String claimId = strVal(newImg.get("claimId"));
                    String shelterId = strVal(newImg.get("shelterId"));
                    String itemType = strVal(newImg.get("itemType"));
                    int qty = intVal(newImg.get("qty"));

                    if (claimId == null || shelterId == null || itemType == null || qty <= 0) {
                        skipped++;
                        continue;
                    }

                    if (reconcileOnce(claimId, shelterId, itemType, qty, Instant.now())) {
                        reconciled++;
                    } else {
                        skipped++;
                    }
                } catch (Exception ex) {
                    if (seq != null && !seq.isBlank()) {
                        batchItemFailures.add(Map.of("itemIdentifier", seq));
                    }
                }
            }
        }

        return Map.of(
                "seen", seen,
                "reconciled", reconciled,
                "skipped", skipped,
                "batchItemFailures", batchItemFailures);
    }

    boolean reconcileOnce(String claimId, String shelterId, String itemType, int qty, Instant now) {
        String nowIso = Timestamps.format(now);
        TransactWriteItem claimGuard = TransactWriteItem.builder()
                .update(Update.builder()
                        .tableName(claimsTable)
                        .key(Map.of("claimId", AttributeValue.fromS(claimId)))
                        .updateExpression("SET shelterRequestReconciled = :true, updatedAt = :now, #v = if_not_exists(#v, :zero) + :one REMOVE activeExpiryPk")
                        .conditionExpression("attribute_exists(claimId) AND #st = :expired AND (attribute_not_exists(shelterRequestReconciled) OR shelterRequestReconciled = :false)")
                        .expressionAttributeNames(Map.of("#st", "status", "#v", "version"))
                        .expressionAttributeValues(Map.of(
                                ":expired", AttributeValue.fromS("EXPIRED"),
                                ":true", AttributeValue.fromBool(true),
                                ":false", AttributeValue.fromBool(false),
                                ":now", AttributeValue.fromS(nowIso),
                                ":zero", AttributeValue.fromN("0"),
                                ":one", AttributeValue.fromN("1")))
                        .build())
                .build();

        TransactWriteItem requestUpdate = TransactWriteItem.builder()
                .update(Update.builder()
                        .tableName(shelterRequestsTable)
                        .key(Map.of(
                                "shelterId", AttributeValue.fromS(shelterId),
                                "itemType", AttributeValue.fromS(itemType)))
                        .updateExpression("SET inTransit = inTransit - :qty, remainingNeed = remainingNeed + :qty, updatedAt = :now, #v = if_not_exists(#v, :zero) + :one")
                        .conditionExpression("attribute_exists(shelterId) AND inTransit >= :qty")
                        .expressionAttributeNames(Map.of("#v", "version"))
                        .expressionAttributeValues(Map.of(
                                ":qty", AttributeValue.fromN(Integer.toString(qty)),
                                ":now", AttributeValue.fromS(nowIso),
                                ":zero", AttributeValue.fromN("0"),
                                ":one", AttributeValue.fromN("1")))
                        .build())
                .build();

        try {
            dynamoDbClient.transactWriteItems(TransactWriteItemsRequest.builder()
                    .transactItems(List.of(claimGuard, requestUpdate))
                    .build());
            return true;
        } catch (TransactionCanceledException ignored) {
            return false;
        }
    }

    private static DynamoDbClient buildDefaultClient() {
        String region = envOrDefault("AWS_REGION", "ap-south-1");
        String endpoint = System.getenv("AWS_DYNAMODB_ENDPOINT");
        var builder = DynamoDbClient.builder()
                .region(Region.of(region))
                .httpClientBuilder(UrlConnectionHttpClient.builder());
        if (endpoint != null && !endpoint.isBlank()) {
            builder.endpointOverride(URI.create(endpoint));
        }
        return builder.build();
    }

    private static String envOrDefault(String name, String fallback) {
        String value = System.getenv(name);
        return (value == null || value.isBlank()) ? fallback : value;
    }

    private static String strVal(com.amazonaws.services.lambda.runtime.events.models.dynamodb.AttributeValue attr) {
        return attr == null ? null : attr.getS();
    }

    private static boolean boolVal(com.amazonaws.services.lambda.runtime.events.models.dynamodb.AttributeValue attr) {
        return attr != null && Boolean.TRUE.equals(attr.getBOOL());
    }

    private static int intVal(com.amazonaws.services.lambda.runtime.events.models.dynamodb.AttributeValue attr) {
        if (attr == null || attr.getN() == null) {
            return 0;
        }
        try {
            return (int) Double.parseDouble(attr.getN());
        } catch (NumberFormatException ex) {
            return 0;
        }
    }
}
