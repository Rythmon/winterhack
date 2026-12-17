package com.blanketrun.repository;

import com.blanketrun.config.DynamoDbProperties;
import com.blanketrun.model.InventoryItem;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable;
import software.amazon.awssdk.enhanced.dynamodb.Key;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;
import software.amazon.awssdk.enhanced.dynamodb.model.QueryConditional;

/**
 * Data access repository for {@code blanket_run_inventory}.
 * Runtime donations and reservations use atomic expressions/transactions in the service layer.
 */
@Repository
public class InventoryRepository {

    private final DynamoDbTable<InventoryItem> table;

    public InventoryRepository(
            DynamoDbEnhancedClient enhancedClient,
            DynamoDbProperties properties) {
        this.table = enhancedClient.table(
                properties.getDynamodb().getTables().getStock(),
                TableSchema.fromBean(InventoryItem.class)
        );
    }

    public Optional<InventoryItem> findById(String cpId, String itemType) {
        Key key = Key.builder().partitionValue(cpId).sortValue(itemType).build();
        return Optional.ofNullable(table.getItem(key));
    }

    /**
     * Queries all item types for a single collection point, iterating all result pages.
     */
    public List<InventoryItem> findByCpId(String cpId) {
        List<InventoryItem> results = new ArrayList<>();
        QueryConditional conditional = QueryConditional.keyEqualTo(
                Key.builder().partitionValue(cpId).build()
        );
        table.query(conditional).forEach(page -> results.addAll(page.items()));
        return results;
    }

    /**
     * Iterates all scan pages for dashboard/stock summary aggregation at hackathon scale.
     */
    public List<InventoryItem> findAll() {
        List<InventoryItem> results = new ArrayList<>();
        table.scan().forEach(page -> results.addAll(page.items()));
        return results;
    }

    /**
     * Unconditional put intended only for test setup and seeding.
     * Runtime stock updates must use atomic expressions or transactions in the service layer.
     */
    public InventoryItem saveForTest(InventoryItem item) {
        table.putItem(item);
        return item;
    }

    /**
     * Deletes an inventory item by composite key (intended for test cleanup only).
     */
    public void deleteByIdForTest(String cpId, String itemType) {
        table.deleteItem(Key.builder().partitionValue(cpId).sortValue(itemType).build());
    }
}
