package com.blanketrun.service;

import com.blanketrun.config.DynamoDbProperties;
import com.blanketrun.exception.ConflictException;
import com.blanketrun.exception.ResourceNotFoundException;
import com.blanketrun.model.ShelterRequest;
import com.blanketrun.repository.ShelterRequestRepository;
import java.time.Instant;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;

/**
 * Manages {@code BlanketRun_ShelterRequests} creation and updates with optimistic locking
 * ({@code expectedVersion}) and {@code needed >= fulfilled} protection.
 */
@Service
public class ShelterRequestService {

    private final DynamoDbClient dynamoDbClient;
    private final DynamoDbProperties properties;
    private final ShelterRequestRepository shelterRequestRepository;

    public ShelterRequestService(
            DynamoDbClient dynamoDbClient,
            DynamoDbProperties properties,
            ShelterRequestRepository shelterRequestRepository) {
        this.dynamoDbClient = dynamoDbClient;
        this.properties = properties;
        this.shelterRequestRepository = shelterRequestRepository;
    }

    /**
     * Creates a new shelter request when {@code expectedVersion} is {@code null} or {@code 0},
     * or updates an existing request when {@code expectedVersion > 0}.
     */
    public ShelterRequest upsertRequest(
            String shelterId,
            String itemType,
            Integer needed,
            Long expectedVersion) {
        String normalizedShelterId = requireNonBlank(shelterId, "shelterId");
        String normalizedItemType = requireNonBlank(itemType, "itemType");
        if (needed == null || needed < 0) {
            throw new IllegalArgumentException("needed must be zero or greater");
        }
        if (expectedVersion != null && expectedVersion < 0) {
            throw new IllegalArgumentException("expectedVersion must not be negative");
        }

        if (expectedVersion == null || expectedVersion == 0L) {
            return createRequest(normalizedShelterId, normalizedItemType, needed);
        }
        return updateRequest(normalizedShelterId, normalizedItemType, needed, expectedVersion);
    }

    /**
     * Explicitly closes an existing shelter request using optimistic locking
     * ({@code expectedVersion}). Preserves {@code needed}, {@code fulfilled}, {@code inTransit},
     * {@code remainingNeed}, and {@code unfulfilled}; increments {@code version} so the
     * DynamoDB Streams processor handles downstream {@code NEEDS_REVIEW} flagging.
     */
    public ShelterRequest closeRequest(
            String shelterId,
            String itemType,
            Long expectedVersion) {
        String normalizedShelterId = requireNonBlank(shelterId, "shelterId");
        String normalizedItemType = requireNonBlank(itemType, "itemType");
        if (expectedVersion == null || expectedVersion <= 0L) {
            throw new IllegalArgumentException("expectedVersion must be greater than zero");
        }

        String shelterItemKey = ShelterRequest.buildShelterItemKey(normalizedShelterId, normalizedItemType);
        ShelterRequest existing = shelterRequestRepository.findById(normalizedShelterId, normalizedItemType)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Shelter request not found for " + shelterItemKey));

        long currentVersion = existing.getVersion() != null ? existing.getVersion() : 0L;
        if (currentVersion != expectedVersion) {
            throw new ConflictException(
                    "Stale expectedVersion for " + shelterItemKey
                            + ": expected " + expectedVersion + " but found " + currentVersion);
        }
        if (ShelterRequest.STATUS_CLOSED.equals(existing.getStatus())) {
            throw new ConflictException("Shelter request is already CLOSED for " + shelterItemKey);
        }

        String nowIso = Instant.now().toString();
        String tableName = properties.getDynamodb().getTables().getShelterRequests();

        Map<String, AttributeValue> key = new HashMap<>();
        key.put("shelterId", AttributeValue.fromS(normalizedShelterId));
        key.put("itemType", AttributeValue.fromS(normalizedItemType));

        Map<String, AttributeValue> values = new HashMap<>();
        values.put(":closedStatus", AttributeValue.fromS(ShelterRequest.STATUS_CLOSED));
        values.put(":expectedVersion", AttributeValue.fromN(String.valueOf(expectedVersion)));
        values.put(":one", AttributeValue.fromN("1"));
        values.put(":now", AttributeValue.fromS(nowIso));

        UpdateItemRequest closeUpdate = UpdateItemRequest.builder()
                .tableName(tableName)
                .key(key)
                .conditionExpression("version = :expectedVersion AND #status <> :closedStatus")
                .updateExpression("SET #status = :closedStatus, version = version + :one, updatedAt = :now")
                .expressionAttributeNames(Collections.singletonMap("#status", "status"))
                .expressionAttributeValues(values)
                .build();

        try {
            dynamoDbClient.updateItem(closeUpdate);
        } catch (ConditionalCheckFailedException ex) {
            throw new ConflictException(
                    "Concurrent update conflict closing " + shelterItemKey, ex);
        }

        return shelterRequestRepository.findById(normalizedShelterId, normalizedItemType)
                .orElseGet(() -> {
                    existing.setStatus(ShelterRequest.STATUS_CLOSED);
                    existing.setVersion(expectedVersion + 1);
                    existing.setUpdatedAt(nowIso);
                    return existing;
                });
    }

    private ShelterRequest createRequest(String shelterId, String itemType, int needed) {
        String nowIso = Instant.now().toString();
        String status = resolveStatus(null, needed, 0);
        String shelterItemKey = ShelterRequest.buildShelterItemKey(shelterId, itemType);
        String tableName = properties.getDynamodb().getTables().getShelterRequests();

        Map<String, AttributeValue> item = new HashMap<>();
        item.put("shelterId", AttributeValue.fromS(shelterId));
        item.put("itemType", AttributeValue.fromS(itemType));
        item.put("needed", AttributeValue.fromN(String.valueOf(needed)));
        item.put("fulfilled", AttributeValue.fromN("0"));
        item.put("inTransit", AttributeValue.fromN("0"));
        item.put("remainingNeed", AttributeValue.fromN(String.valueOf(needed)));
        item.put("unfulfilled", AttributeValue.fromN(String.valueOf(needed)));
        item.put("status", AttributeValue.fromS(status));
        item.put("shelterItemKey", AttributeValue.fromS(shelterItemKey));
        item.put("version", AttributeValue.fromN("1"));
        item.put("updatedAt", AttributeValue.fromS(nowIso));

        PutItemRequest putRequest = PutItemRequest.builder()
                .tableName(tableName)
                .item(item)
                .conditionExpression("attribute_not_exists(shelterId) AND attribute_not_exists(itemType)")
                .build();

        try {
            dynamoDbClient.putItem(putRequest);
        } catch (ConditionalCheckFailedException ex) {
            throw new ConflictException(
                    "Shelter request already exists for " + shelterItemKey, ex);
        }

        ShelterRequest created = new ShelterRequest();
        created.setShelterId(shelterId);
        created.setItemType(itemType);
        created.setNeeded(needed);
        created.setFulfilled(0);
        created.setInTransit(0);
        created.setRemainingNeed(needed);
        created.setUnfulfilled(needed);
        created.setStatus(status);
        created.setShelterItemKey(shelterItemKey);
        created.setVersion(1L);
        created.setUpdatedAt(nowIso);
        return created;
    }

    private ShelterRequest updateRequest(
            String shelterId,
            String itemType,
            int needed,
            long expectedVersion) {
        String shelterItemKey = ShelterRequest.buildShelterItemKey(shelterId, itemType);
        ShelterRequest existing = shelterRequestRepository.findById(shelterId, itemType)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Shelter request not found for " + shelterItemKey));

        long currentVersion = existing.getVersion() != null ? existing.getVersion() : 0L;
        if (currentVersion != expectedVersion) {
            throw new ConflictException(
                    "Stale expectedVersion for " + shelterItemKey
                            + ": expected " + expectedVersion + " but found " + currentVersion);
        }

        int fulfilled = existing.getFulfilled() != null ? existing.getFulfilled() : 0;
        int inTransit = existing.getInTransit() != null ? existing.getInTransit() : 0;
        if (needed < fulfilled) {
            throw new ConflictException(
                    "Cannot reduce needed (" + needed + ") below fulfilled ("
                            + fulfilled + ") for " + shelterItemKey);
        }

        int newRemainingNeed = needed - fulfilled - inTransit;
        int newUnfulfilled = needed - fulfilled;
        String newStatus = resolveStatus(existing.getStatus(), needed, fulfilled);
        String nowIso = Instant.now().toString();
        String tableName = properties.getDynamodb().getTables().getShelterRequests();

        Map<String, AttributeValue> key = new HashMap<>();
        key.put("shelterId", AttributeValue.fromS(shelterId));
        key.put("itemType", AttributeValue.fromS(itemType));

        Map<String, AttributeValue> values = new HashMap<>();
        values.put(":needed", AttributeValue.fromN(String.valueOf(needed)));
        values.put(":remainingNeed", AttributeValue.fromN(String.valueOf(newRemainingNeed)));
        values.put(":unfulfilled", AttributeValue.fromN(String.valueOf(newUnfulfilled)));
        values.put(":status", AttributeValue.fromS(newStatus));
        values.put(":shelterItemKey", AttributeValue.fromS(shelterItemKey));
        values.put(":one", AttributeValue.fromN("1"));
        values.put(":now", AttributeValue.fromS(nowIso));
        values.put(":expectedVersion", AttributeValue.fromN(String.valueOf(expectedVersion)));
        values.put(":expectedFulfilled", AttributeValue.fromN(String.valueOf(fulfilled)));
        values.put(":expectedInTransit", AttributeValue.fromN(String.valueOf(inTransit)));

        UpdateItemRequest updateRequest = UpdateItemRequest.builder()
                .tableName(tableName)
                .key(key)
                .conditionExpression(
                        "version = :expectedVersion AND fulfilled = :expectedFulfilled "
                                + "AND inTransit = :expectedInTransit"
                )
                .updateExpression(
                        "SET needed = :needed, remainingNeed = :remainingNeed, "
                                + "unfulfilled = :unfulfilled, #status = :status, "
                                + "shelterItemKey = :shelterItemKey, version = version + :one, "
                                + "updatedAt = :now"
                )
                .expressionAttributeNames(Collections.singletonMap("#status", "status"))
                .expressionAttributeValues(values)
                .build();

        try {
            dynamoDbClient.updateItem(updateRequest);
        } catch (ConditionalCheckFailedException ex) {
            throw new ConflictException(
                    "Concurrent update conflict for " + shelterItemKey, ex);
        }

        return shelterRequestRepository.findById(shelterId, itemType)
                .orElseGet(() -> {
                    ShelterRequest fallback = new ShelterRequest();
                    fallback.setShelterId(shelterId);
                    fallback.setItemType(itemType);
                    fallback.setNeeded(needed);
                    fallback.setFulfilled(fulfilled);
                    fallback.setInTransit(inTransit);
                    fallback.setRemainingNeed(newRemainingNeed);
                    fallback.setUnfulfilled(newUnfulfilled);
                    fallback.setStatus(newStatus);
                    fallback.setShelterItemKey(shelterItemKey);
                    fallback.setVersion(expectedVersion + 1);
                    fallback.setUpdatedAt(nowIso);
                    return fallback;
                });
    }

    /**
     * Preserves {@code CLOSED} requests; otherwise marks {@code FULFILLED} only when
     * {@code fulfilled >= needed}, and {@code OPEN} otherwise.
     */
    public static String resolveStatus(String currentStatus, int needed, int fulfilled) {
        if (ShelterRequest.STATUS_CLOSED.equals(currentStatus)) {
            return ShelterRequest.STATUS_CLOSED;
        }
        return fulfilled >= needed
                ? ShelterRequest.STATUS_FULFILLED
                : ShelterRequest.STATUS_OPEN;
    }

    private String requireNonBlank(String value, String fieldName) {
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException(fieldName + " must not be blank");
        }
        return value.trim();
    }
}
