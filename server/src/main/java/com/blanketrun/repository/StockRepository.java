package com.blanketrun.repository;

import com.blanketrun.config.TableNames;
import com.blanketrun.model.Stock;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable;
import software.amazon.awssdk.enhanced.dynamodb.Key;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;
import software.amazon.awssdk.enhanced.dynamodb.model.GetItemEnhancedRequest;
import software.amazon.awssdk.enhanced.dynamodb.model.QueryConditional;
import software.amazon.awssdk.services.dynamodb.model.*;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;

@Repository
public class StockRepository {

    private static final DateTimeFormatter EVENT_TS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSSSS'Z'")
                    .withZone(ZoneOffset.UTC);
    private static final long IDEMPOTENCY_TTL_SECONDS = Duration.ofHours(24).toSeconds();

    private final DynamoTxExecutor txExecutor;
    private final DynamoDbTable<Stock> table;
    private final TableNames tableNames;

    public StockRepository(DynamoTxExecutor txExecutor,
                           DynamoDbEnhancedClient enhancedClient,
                           TableNames tableNames) {
        this.txExecutor = txExecutor;
        this.tableNames = tableNames;
        this.table = enhancedClient.table(
                tableNames.stock(),
                TableSchema.fromBean(Stock.class)
        );
    }

    public List<Stock> findByCpId(String cpId) {
        QueryConditional keyEqual = QueryConditional.keyEqualTo(
                Key.builder().partitionValue(cpId).build()
        );
        return table.query(keyEqual).items().stream().toList();
    }

    public Optional<Stock> findByKey(String cpId, String itemType) {
        Key key = Key.builder()
                .partitionValue(cpId)
                .sortValue(itemType)
                .build();

        GetItemEnhancedRequest request = GetItemEnhancedRequest.builder()
                .key(key)
                .consistentRead(true)
                .build();
        return Optional.ofNullable(table.getItem(request));
    }

    public List<Stock> findAll() {
        return table.scan().items().stream().toList();
    }

    public void recordDonation(
            String cpId,
            String itemType,
            int qty,
            String actorId,
            String note,
            String scopedKey,
            String requestHash) {

        Instant nowInstant = Instant.now();
        String now = EVENT_TS.format(nowInstant);
        long nowEpochSeconds = nowInstant.getEpochSecond();
        long ttlEpochSeconds = nowEpochSeconds + IDEMPOTENCY_TTL_SECONDS;

        String eventId = UUID.randomUUID().toString();
        String eventKey = now + "#" + eventId;

        Put putIdempotency = Put.builder()
                .tableName(tableNames.idempotency())
                .item(Map.of(
                        "scopedKey", AttributeValue.fromS(scopedKey),
                        "requestHash", AttributeValue.fromS(requestHash),
                        "ttl", AttributeValue.fromN(String.valueOf(ttlEpochSeconds)),
                        "createdAt", AttributeValue.fromS(now)
                ))
                .conditionExpression("attribute_not_exists(#ttl) OR #ttl < :now")
                .expressionAttributeNames(Map.of("#ttl", "ttl"))
                .expressionAttributeValues(Map.of(
                        ":now", AttributeValue.fromN(String.valueOf(nowEpochSeconds))
                ))
                .build();

        Update updateStock = Update.builder()
                .tableName(tableNames.stock())
                .key(Map.of(
                        "cpId", AttributeValue.fromS(cpId),
                        "itemType", AttributeValue.fromS(itemType)
                ))
                .updateExpression(
                        "SET reserved = if_not_exists(reserved, :zero), " +
                                "delivered = if_not_exists(delivered, :zero), " +
                                "version = if_not_exists(version, :zero) + :one, " +
                                "updatedAt = :now " +
                                "ADD available :q, totalDonated :q"
                )
                .expressionAttributeValues(Map.of(
                        ":q", AttributeValue.fromN(String.valueOf(qty)),
                        ":zero", AttributeValue.fromN("0"),
                        ":one", AttributeValue.fromN("1"),
                        ":now", AttributeValue.fromS(now)
                ))
                .build();

        Map<String, AttributeValue> ledgerItem = new HashMap<>();
        ledgerItem.put("cpId", AttributeValue.fromS(cpId));
        ledgerItem.put("eventKey", AttributeValue.fromS(eventKey));
        ledgerItem.put("eventId", AttributeValue.fromS(eventId));
        ledgerItem.put("eventType", AttributeValue.fromS("DONATED"));
        ledgerItem.put("itemType", AttributeValue.fromS(itemType));
        ledgerItem.put("qty", AttributeValue.fromN(String.valueOf(qty)));
        ledgerItem.put("createdAt", AttributeValue.fromS(now));
        if (actorId != null && !actorId.isBlank()) {
            ledgerItem.put("actorId", AttributeValue.fromS(actorId.trim()));
        }
        if (note != null && !note.isBlank()) {
            ledgerItem.put("note", AttributeValue.fromS(note.trim()));
        }

        Put putLedger = Put.builder()
                .tableName(tableNames.stockLedger())
                .item(ledgerItem)
                .build();

        txExecutor.execute(TransactWriteItemsRequest.builder()
                .transactItems(
                        TransactWriteItem.builder().put(putIdempotency).build(), // index 0
                        TransactWriteItem.builder().update(updateStock).build(), // index 1
                        TransactWriteItem.builder().put(putLedger).build()       // index 2
                )
                .build());
    }
}