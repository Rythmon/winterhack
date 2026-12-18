package com.blanketrun.repository;

import com.blanketrun.config.DynamoDbProperties;
import com.blanketrun.model.Shelter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable;
import software.amazon.awssdk.enhanced.dynamodb.Key;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;

/**
 * Data access repository for {@code blanket_run_shelters}.
 */
@Repository
public class ShelterRepository {

    private final DynamoDbTable<Shelter> table;

    public ShelterRepository(
            DynamoDbEnhancedClient enhancedClient,
            DynamoDbProperties properties) {
        this.table = enhancedClient.table(
                properties.getDynamodb().getTables().getShelters(),
                TableSchema.fromBean(Shelter.class)
        );
    }

    public Optional<Shelter> findById(String shelterId) {
        Key key = Key.builder().partitionValue(shelterId).build();
        return Optional.ofNullable(table.getItem(key));
    }

    /**
     * Returns all shelters by iterating every DynamoDB scan page.
     * Intended for small reference-table list/match operations.
     */
    public List<Shelter> findAll() {
        List<Shelter> results = new ArrayList<>();
        table.scan().forEach(page -> results.addAll(page.items()));
        return results;
    }

    /**
     * Saves a shelter (intended for seeding and test setup).
     */
    public Shelter save(Shelter shelter) {
        table.putItem(shelter);
        return shelter;
    }

    /**
     * Deletes a shelter by ID (intended for test cleanup only).
     */
    public void deleteByIdForTest(String shelterId) {
        table.deleteItem(Key.builder().partitionValue(shelterId).build());
    }
}
