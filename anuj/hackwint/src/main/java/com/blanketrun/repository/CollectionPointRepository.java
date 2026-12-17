package com.blanketrun.repository;

import com.blanketrun.config.DynamoDbProperties;
import com.blanketrun.model.CollectionPoint;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable;
import software.amazon.awssdk.enhanced.dynamodb.Key;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;

/**
 * Data access repository for {@code blanket_run_collection_points}.
 */
@Repository
public class CollectionPointRepository {

    private final DynamoDbTable<CollectionPoint> table;

    public CollectionPointRepository(
            DynamoDbEnhancedClient enhancedClient,
            DynamoDbProperties properties) {
        this.table = enhancedClient.table(
                properties.getDynamodb().getTables().getCollectionPoints(),
                TableSchema.fromBean(CollectionPoint.class)
        );
    }

    public Optional<CollectionPoint> findById(String cpId) {
        Key key = Key.builder().partitionValue(cpId).build();
        return Optional.ofNullable(table.getItem(key));
    }

    /**
     * Returns all collection points by iterating every DynamoDB scan page.
     * Intended for small reference-table list/match operations.
     */
    public List<CollectionPoint> findAll() {
        List<CollectionPoint> results = new ArrayList<>();
        table.scan().forEach(page -> results.addAll(page.items()));
        return results;
    }

    /**
     * Saves a collection point (intended for seeding and test setup).
     */
    public CollectionPoint save(CollectionPoint collectionPoint) {
        table.putItem(collectionPoint);
        return collectionPoint;
    }

    /**
     * Deletes a collection point by ID (intended for test cleanup only).
     */
    public void deleteByIdForTest(String cpId) {
        table.deleteItem(Key.builder().partitionValue(cpId).build());
    }
}
