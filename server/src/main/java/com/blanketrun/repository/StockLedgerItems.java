package com.blanketrun.repository;

import com.blanketrun.model.LedgerEventType;
import com.blanketrun.util.Timestamps;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.Put;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

public final class StockLedgerItems {

    private StockLedgerItems() {
    }

    public static TransactWriteItem putItem(
            String ledgerTableName,
            String cpId,
            String itemType,
            LedgerEventType eventType,
            int qty,
            String actorId,
            String claimId,
            Instant now) {
        return putItem(ledgerTableName, cpId, itemType, eventType, qty, actorId, claimId, null, now);
    }

    public static TransactWriteItem putItem(
            String ledgerTableName,
            String cpId,
            String itemType,
            LedgerEventType eventType,
            int qty,
            String actorId,
            String claimId,
            String note,
            Instant now) {

        String nowIso = Timestamps.format(now);
        String eventId = UUID.randomUUID().toString();
        String eventKey = nowIso + "#" + eventId;

        Map<String, AttributeValue> item = new LinkedHashMap<>();
        item.put("cpId", AttributeValue.fromS(cpId));
        item.put("eventKey", AttributeValue.fromS(eventKey));
        item.put("eventId", AttributeValue.fromS(eventId));
        item.put("eventType", AttributeValue.fromS(eventType.name()));
        item.put("itemType", AttributeValue.fromS(itemType));
        item.put("qty", AttributeValue.fromN(Integer.toString(qty)));
        item.put("createdAt", AttributeValue.fromS(nowIso));

        if (actorId != null && !actorId.isBlank()) {
            item.put("actorId", AttributeValue.fromS(actorId.trim()));
        }
        if (claimId != null && !claimId.isBlank()) {
            item.put("claimId", AttributeValue.fromS(claimId));
        }
        if (note != null && !note.isBlank()) {
            item.put("note", AttributeValue.fromS(note.trim()));
        }

        return TransactWriteItem.builder()
                .put(Put.builder()
                        .tableName(ledgerTableName)
                        .item(item)
                        .build())
                .build();
    }
}