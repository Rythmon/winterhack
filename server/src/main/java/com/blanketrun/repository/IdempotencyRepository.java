package com.blanketrun.repository;

import com.blanketrun.config.TableNames;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;

@Repository
public class IdempotencyRepository {

    private final DynamoDbClient dynamoDb;
    private final TableNames tableNames;

    public IdempotencyRepository(DynamoDbClient dynamoDb, TableNames tableNames) {
        this.dynamoDb = dynamoDb;
        this.tableNames = tableNames;
    }

    public record IdempotencyRecord(
            String scopedKey,
            String requestHash,
            long ttlEpochSeconds,
            Instant createdAt,
            String donationId
    ) {
        public IdempotencyRecord(String scopedKey, String requestHash, long ttlEpochSeconds, Instant createdAt) {
            this(scopedKey, requestHash, ttlEpochSeconds, createdAt, null);
        }

        public boolean isExpired(long nowEpochSeconds) {
            return ttlEpochSeconds < nowEpochSeconds;
        }
    }

    public Optional<IdempotencyRecord> findByScopedKey(String scopedKey) {
        GetItemRequest request = GetItemRequest.builder()
                .tableName(tableNames.idempotency())
                .key(Map.of("scopedKey", AttributeValue.fromS(scopedKey)))
                .consistentRead(true)
                .build();

        Map<String, AttributeValue> item = dynamoDb.getItem(request).item();
        if (item == null || item.isEmpty()) {
            return Optional.empty();
        }

        String hash = item.get("requestHash").s();
        long ttl = Long.parseLong(item.get("ttl").n());
        Instant createdAt = item.containsKey("createdAt")
                ? Instant.parse(item.get("createdAt").s())
                : Instant.EPOCH;
        String donationId = item.containsKey("donationId") ? item.get("donationId").s() : null;

        return Optional.of(new IdempotencyRecord(scopedKey, hash, ttl, createdAt, donationId));
    }
}