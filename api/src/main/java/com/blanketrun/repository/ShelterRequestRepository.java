package com.blanketrun.repository;

import com.blanketrun.config.TableNames;
import com.blanketrun.model.ItemType;
import com.blanketrun.model.RequestStatus;
import com.blanketrun.model.ShelterRequest;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbIndex;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable;
import software.amazon.awssdk.enhanced.dynamodb.Key;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;
import software.amazon.awssdk.enhanced.dynamodb.model.GetItemEnhancedRequest;
import software.amazon.awssdk.enhanced.dynamodb.model.QueryConditional;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Repository
public class ShelterRequestRepository {

    private final DynamoDbClient dynamoDbClient;
    private final DynamoDbTable<ShelterRequest> table;
    private final DynamoDbIndex<ShelterRequest> statusIndex;
    private final TableNames tableNames;

    public ShelterRequestRepository(DynamoDbClient dynamoDbClient,
                                    DynamoDbEnhancedClient enhancedClient,
                                    TableNames tableNames) {
        this.dynamoDbClient = dynamoDbClient;
        this.tableNames = tableNames;
        this.table = enhancedClient.table(
                tableNames.shelterRequests(),
                TableSchema.fromBean(ShelterRequest.class)
        );
        this.statusIndex = this.table.index("status-index");
    }

    public List<ShelterRequest> findByStatus(String status) {
        QueryConditional keyEqual = QueryConditional.keyEqualTo(
                Key.builder().partitionValue(status).build()
        );
        return statusIndex.query(keyEqual)
                .stream()
                .flatMap(page -> page.items().stream())
                .toList();
    }

    public List<ShelterRequest> findByShelterId(String shelterId) {
        QueryConditional keyEqual = QueryConditional.keyEqualTo(
                Key.builder().partitionValue(shelterId).build()
        );
        return table.query(keyEqual).items().stream().toList();
    }

    public Optional<ShelterRequest> findByKey(String shelterId, String itemType) {
        Key key = Key.builder()
                .partitionValue(shelterId)
                .sortValue(itemType)
                .build();
        GetItemEnhancedRequest request = GetItemEnhancedRequest.builder()
                .key(key)
                .consistentRead(true)
                .build();
        return Optional.ofNullable(table.getItem(request));
    }

    public void createRequest(String shelterId, ItemType itemType, int needed) {
        String now = Instant.now().toString();
        RequestStatus initialStatus = (needed == 0) ? RequestStatus.FULFILLED : RequestStatus.OPEN;

        Map<String, AttributeValue> item = Map.of(
                "shelterId", AttributeValue.fromS(shelterId),
                "itemType", AttributeValue.fromS(itemType.name()),
                "needed", AttributeValue.fromN(String.valueOf(needed)),
                "fulfilled", AttributeValue.fromN("0"),
                "inTransit", AttributeValue.fromN("0"),
                "remainingNeed", AttributeValue.fromN(String.valueOf(needed)),
                "unfulfilled", AttributeValue.fromN(String.valueOf(needed)),
                "status", AttributeValue.fromS(initialStatus.name()),
                "version", AttributeValue.fromN("1"),
                "updatedAt", AttributeValue.fromS(now)
        );

        dynamoDbClient.putItem(PutItemRequest.builder()
                .tableName(tableNames.shelterRequests())
                .item(item)
                .conditionExpression("attribute_not_exists(shelterId) AND attribute_not_exists(itemType)")
                .build());
    }

    public void updateRequest(String shelterId,
                              ItemType itemType,
                              int newNeeded,
                              int delta,
                              RequestStatus newStatus,
                              long expectedVersion) {
        String now = Instant.now().toString();

        dynamoDbClient.updateItem(UpdateItemRequest.builder()
                .tableName(tableNames.shelterRequests())
                .key(Map.of(
                        "shelterId", AttributeValue.fromS(shelterId),
                        "itemType", AttributeValue.fromS(itemType.name())
                ))
                .updateExpression(
                        "SET needed = :newNeeded, #st = :newStatus, version = version + :one, updatedAt = :now " +
                                "ADD remainingNeed :delta, unfulfilled :delta"
                )
                .conditionExpression("version = :expectedVersion AND fulfilled <= :newNeeded")
                .expressionAttributeNames(Map.of("#st", "status"))
                .expressionAttributeValues(Map.of(
                        ":newNeeded", AttributeValue.fromN(String.valueOf(newNeeded)),
                        ":newStatus", AttributeValue.fromS(newStatus.name()),
                        ":one", AttributeValue.fromN("1"),
                        ":now", AttributeValue.fromS(now),
                        ":delta", AttributeValue.fromN(String.valueOf(delta)),
                        ":expectedVersion", AttributeValue.fromN(String.valueOf(expectedVersion))
                ))
                .build());
    }
}