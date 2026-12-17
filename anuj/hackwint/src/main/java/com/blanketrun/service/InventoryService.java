package com.blanketrun.service;

import com.blanketrun.config.DynamoDbProperties;
import com.blanketrun.exception.ConflictException;
import com.blanketrun.model.InventoryItem;
import com.blanketrun.model.StockLedgerEntry;
import com.blanketrun.repository.InventoryRepository;
import com.blanketrun.repository.StockLedgerRepository;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.Put;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import software.amazon.awssdk.services.dynamodb.model.Update;

/**
 * Handles atomic stock donations against {@code BlanketRun_Stock} and
 * {@code BlanketRun_StockLedger} using low-level {@link DynamoDbClient} transactions.
 */
@Service
public class InventoryService {

    public static final String EVENT_TYPE_DONATION = "DONATION";
    public static final String DEFAULT_ACTOR_ID = "COORDINATOR";

    private final DynamoDbClient dynamoDbClient;
    private final DynamoDbProperties properties;
    private final InventoryRepository inventoryRepository;
    private final StockLedgerRepository stockLedgerRepository;

    public InventoryService(
            DynamoDbClient dynamoDbClient,
            DynamoDbProperties properties,
            InventoryRepository inventoryRepository,
            StockLedgerRepository stockLedgerRepository) {
        this.dynamoDbClient = dynamoDbClient;
        this.properties = properties;
        this.inventoryRepository = inventoryRepository;
        this.stockLedgerRepository = stockLedgerRepository;
    }

    /**
     * Convenience overload defaulting {@code actorId} to {@link #DEFAULT_ACTOR_ID}.
     */
    public InventoryItem recordDonation(
            String cpId,
            String itemType,
            Integer qty,
            String note,
            String eventId) {
        return recordDonation(cpId, itemType, qty, note, DEFAULT_ACTOR_ID, eventId);
    }

    /**
     * Atomically records a donation by incrementing {@code available} and {@code totalDonated}
     * in {@code BlanketRun_Stock} and appending a {@code DONATION} record to
     * {@code BlanketRun_StockLedger} in a single {@code TransactWriteItems} call.
     */
    public InventoryItem recordDonation(
            String cpId,
            String itemType,
            Integer qty,
            String note,
            String actorId,
            String eventId) {
        String normalizedCpId = requireNonBlank(cpId, "cpId");
        String normalizedItemType = requireNonBlank(itemType, "itemType");
        String normalizedActorId = requireNonBlank(actorId, "actorId");
        String normalizedEventId = requireNonBlank(eventId, "eventId");
        if (qty == null || qty <= 0) {
            throw new IllegalArgumentException("Donation quantity must be greater than zero");
        }

        String nowIso = Instant.now().toString();
        String eventKey = buildDonationEventKey(normalizedEventId);
        String normalizedNote = (note != null && !note.trim().isEmpty()) ? note.trim() : null;

        String stockTable = properties.getDynamodb().getTables().getStock();
        String ledgerTable = properties.getDynamodb().getTables().getStockLedger();

        Map<String, AttributeValue> stockKey = new HashMap<>();
        stockKey.put("cpId", AttributeValue.fromS(normalizedCpId));
        stockKey.put("itemType", AttributeValue.fromS(normalizedItemType));

        Map<String, AttributeValue> updateValues = new HashMap<>();
        updateValues.put(":zero", AttributeValue.fromN("0"));
        updateValues.put(":one", AttributeValue.fromN("1"));
        updateValues.put(":qty", AttributeValue.fromN(String.valueOf(qty)));
        updateValues.put(":now", AttributeValue.fromS(nowIso));

        Update stockUpdate = Update.builder()
                .tableName(stockTable)
                .key(stockKey)
                .updateExpression(
                        "SET available = if_not_exists(available, :zero) + :qty, "
                                + "reserved = if_not_exists(reserved, :zero), "
                                + "delivered = if_not_exists(delivered, :zero), "
                                + "totalDonated = if_not_exists(totalDonated, :zero) + :qty, "
                                + "version = if_not_exists(version, :zero) + :one, "
                                + "updatedAt = :now"
                )
                .expressionAttributeValues(updateValues)
                .build();

        Map<String, AttributeValue> ledgerItem = new HashMap<>();
        ledgerItem.put("cpId", AttributeValue.fromS(normalizedCpId));
        ledgerItem.put("eventKey", AttributeValue.fromS(eventKey));
        ledgerItem.put("eventId", AttributeValue.fromS(normalizedEventId));
        ledgerItem.put("eventType", AttributeValue.fromS(EVENT_TYPE_DONATION));
        ledgerItem.put("itemType", AttributeValue.fromS(normalizedItemType));
        ledgerItem.put("qty", AttributeValue.fromN(String.valueOf(qty)));
        ledgerItem.put("actorId", AttributeValue.fromS(normalizedActorId));
        ledgerItem.put("createdAt", AttributeValue.fromS(nowIso));
        if (normalizedNote != null) {
            ledgerItem.put("note", AttributeValue.fromS(normalizedNote));
        }

        Put ledgerPut = Put.builder()
                .tableName(ledgerTable)
                .item(ledgerItem)
                .conditionExpression("attribute_not_exists(eventKey)")
                .build();

        TransactWriteItemsRequest txRequest = TransactWriteItemsRequest.builder()
                .transactItems(Arrays.asList(
                        TransactWriteItem.builder().update(stockUpdate).build(),
                        TransactWriteItem.builder().put(ledgerPut).build()
                ))
                .build();

        try {
            dynamoDbClient.transactWriteItems(txRequest);
        } catch (TransactionCanceledException ex) {
            List<CancellationReason> reasons = ex.cancellationReasons();
            if (reasons != null && reasons.size() > 1
                    && "ConditionalCheckFailed".equals(reasons.get(1).code())) {
                return handleDuplicateLedgerEvent(
                        normalizedCpId,
                        eventKey,
                        normalizedItemType,
                        qty,
                        normalizedActorId,
                        normalizedNote,
                        ex
                );
            }
            throw new ConflictException("Donation transaction failed", ex);
        }

        return inventoryRepository.findById(normalizedCpId, normalizedItemType)
                .orElseGet(() -> {
                    InventoryItem fallback = new InventoryItem();
                    fallback.setCpId(normalizedCpId);
                    fallback.setItemType(normalizedItemType);
                    fallback.setAvailable(qty);
                    fallback.setReserved(0);
                    fallback.setDelivered(0);
                    fallback.setTotalDonated(qty);
                    fallback.setVersion(1L);
                    fallback.setUpdatedAt(nowIso);
                    return fallback;
                });
    }

    private InventoryItem handleDuplicateLedgerEvent(
            String cpId,
            String eventKey,
            String itemType,
            Integer qty,
            String actorId,
            String note,
            TransactionCanceledException ex) {
        StockLedgerEntry existing = stockLedgerRepository.findById(cpId, eventKey)
                .orElseThrow(() -> new ConflictException(
                        "Donation event conflict for eventKey: " + eventKey, ex));

        boolean matches = EVENT_TYPE_DONATION.equals(existing.getEventType())
                && itemType.equals(existing.getItemType())
                && qty.equals(existing.getQty())
                && actorId.equals(existing.getActorId())
                && Objects.equals(note, existing.getNote());

        if (!matches) {
            throw new ConflictException(
                    "Donation eventKey '" + eventKey + "' reused with different payload", ex);
        }

        return inventoryRepository.findById(cpId, itemType)
                .orElseThrow(() -> new ConflictException(
                        "Stock item missing for idempotent donation: " + cpId + "/" + itemType, ex));
    }

    public static String buildDonationEventKey(String eventId) {
        return EVENT_TYPE_DONATION + "#" + eventId;
    }

    private String requireNonBlank(String value, String fieldName) {
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException(fieldName + " must not be blank");
        }
        return value.trim();
    }
}
