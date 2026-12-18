package com.blanketrun.repository;

import com.blanketrun.config.DynamoDbProperties;
import com.blanketrun.model.StockLedgerEntry;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable;
import software.amazon.awssdk.enhanced.dynamodb.Key;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;
import software.amazon.awssdk.enhanced.dynamodb.model.QueryConditional;
import software.amazon.awssdk.enhanced.dynamodb.model.QueryEnhancedRequest;

/**
 * Data access repository for append-only {@code blanket_run_stock_ledger}.
 * Runtime ledger entries are written inside DynamoDB transactions in the service layer.
 */
@Repository
public class StockLedgerRepository {

    private final DynamoDbTable<StockLedgerEntry> table;

    public StockLedgerRepository(
            DynamoDbEnhancedClient enhancedClient,
            DynamoDbProperties properties) {
        this.table = enhancedClient.table(
                properties.getDynamodb().getTables().getStockLedger(),
                TableSchema.fromBean(StockLedgerEntry.class)
        );
    }

    public Optional<StockLedgerEntry> findById(String cpId, String eventKey) {
        Key key = Key.builder().partitionValue(cpId).sortValue(eventKey).build();
        return Optional.ofNullable(table.getItem(key));
    }

    /**
     * Queries audit ledger entries for a collection point, newest-first across all pages.
     */
    public List<StockLedgerEntry> findByCpId(String cpId) {
        List<StockLedgerEntry> results = new ArrayList<>();
        QueryEnhancedRequest request = QueryEnhancedRequest.builder()
                .queryConditional(QueryConditional.keyEqualTo(
                        Key.builder().partitionValue(cpId).build()
                ))
                .scanIndexForward(false)
                .build();
        table.query(request).forEach(page -> results.addAll(page.items()));
        return results;
    }

    /**
     * Unconditional put intended only for test setup and seeding.
     */
    public StockLedgerEntry saveForTest(StockLedgerEntry entry) {
        table.putItem(entry);
        return entry;
    }

    /**
     * Deletes a ledger entry by composite key (intended for test cleanup only).
     */
    public void deleteByIdForTest(String cpId, String eventKey) {
        table.deleteItem(Key.builder().partitionValue(cpId).sortValue(eventKey).build());
    }
}
