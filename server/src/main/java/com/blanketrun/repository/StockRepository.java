package com.blanketrun.repository;

import com.blanketrun.config.TableNames;
import com.blanketrun.model.LedgerEventType;
import com.blanketrun.model.Stock;
import com.blanketrun.util.Timestamps;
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
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Repository
public class StockRepository {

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
        String now = Timestamps.format(nowInstant);
        long nowEpochSeconds = nowInstant.getEpochSecond();
        long ttlEpochSeconds = nowEpochSeconds + IDEMPOTENCY_TTL_SECONDS;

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

        TransactWriteItem updateStock = buildDonationStockUpdate(cpId, itemType, qty, now);
        TransactWriteItem putLedger = buildDonationLedgerPut(
                cpId, itemType, qty, actorId, null, note, nowInstant);

        txExecutor.execute(TransactWriteItemsRequest.builder()
                .transactItems(
                        TransactWriteItem.builder().put(putIdempotency).build(),
                        updateStock,
                        putLedger
                )
                .build());
    }

    TransactWriteItem buildDonationStockUpdate(String cpId, String itemType, int qty, String nowIso) {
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
                        ":now", AttributeValue.fromS(nowIso)
                ))
                .build();
        return TransactWriteItem.builder().update(updateStock).build();
    }

    TransactWriteItem buildDonationLedgerPut(
            String cpId,
            String itemType,
            int qty,
            String actorId,
            String refId,
            String note,
            Instant nowInstant) {
        return StockLedgerItems.putItem(
                tableNames.stockLedger(),
                cpId,
                itemType,
                LedgerEventType.DONATED,
                qty,
                actorId,
                refId,
                note,
                nowInstant
        );
    }
}