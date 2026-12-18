package com.blanketrun.repository;

import com.blanketrun.config.DynamoDbProperties;
import com.blanketrun.model.ShelterRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbIndex;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable;
import software.amazon.awssdk.enhanced.dynamodb.Key;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;
import software.amazon.awssdk.enhanced.dynamodb.model.GetItemEnhancedRequest;
import software.amazon.awssdk.enhanced.dynamodb.model.QueryConditional;
import software.amazon.awssdk.enhanced.dynamodb.model.QueryEnhancedRequest;

/**
 * Data access repository for {@code blanket_run_shelter_requests} and its
 * {@code status-requests-index} GSI.
 * Runtime updates use conditional optimistic locking and transactions in the service layer.
 */
@Repository
public class ShelterRequestRepository {

    private final DynamoDbTable<ShelterRequest> table;
    private final DynamoDbIndex<ShelterRequest> statusRequestsIndex;

    public ShelterRequestRepository(
            DynamoDbEnhancedClient enhancedClient,
            DynamoDbProperties properties) {
        this.table = enhancedClient.table(
                properties.getDynamodb().getTables().getShelterRequests(),
                TableSchema.fromBean(ShelterRequest.class)
        );
        this.statusRequestsIndex = this.table.index(ShelterRequest.STATUS_INDEX);
    }

    public Optional<ShelterRequest> findById(String shelterId, String itemType) {
        Key key = Key.builder().partitionValue(shelterId).sortValue(itemType).build();
        return Optional.ofNullable(table.getItem(key));
    }

    /**
     * Strongly consistent base-table lookup for transaction retries and post-lease reconciliation.
     */
    public Optional<ShelterRequest> findByIdConsistent(String shelterId, String itemType) {
        Key key = Key.builder().partitionValue(shelterId).sortValue(itemType).build();
        GetItemEnhancedRequest request = GetItemEnhancedRequest.builder()
                .key(key)
                .consistentRead(true)
                .build();
        return Optional.ofNullable(table.getItem(request));
    }

    /**
     * Queries all item requests for a single shelter, iterating all result pages.
     */
    public List<ShelterRequest> findByShelterId(String shelterId) {
        List<ShelterRequest> results = new ArrayList<>();
        QueryConditional conditional = QueryConditional.keyEqualTo(
                Key.builder().partitionValue(shelterId).build()
        );
        table.query(conditional).forEach(page -> results.addAll(page.items()));
        return results;
    }

    /**
     * Queries all shelter requests with a given status (e.g., {@code OPEN}) using
     * {@code status-requests-index}, iterating all result pages.
     */
    public List<ShelterRequest> findByStatus(String status) {
        List<ShelterRequest> results = new ArrayList<>();
        QueryEnhancedRequest request = QueryEnhancedRequest.builder()
                .queryConditional(QueryConditional.keyEqualTo(
                        Key.builder().partitionValue(status).build()
                ))
                .build();
        statusRequestsIndex.query(request).forEach(page -> results.addAll(page.items()));
        return results;
    }

    /**
     * Iterates all scan pages for shelter listing, matching, and dashboard open-needs aggregation.
     */
    public List<ShelterRequest> findAll() {
        List<ShelterRequest> results = new ArrayList<>();
        table.scan().forEach(page -> results.addAll(page.items()));
        return results;
    }

    /**
     * Unconditional put intended only for test setup and seeding.
     * Runtime updates must use conditional optimistic locking in the service layer.
     */
    public ShelterRequest saveForTest(ShelterRequest request) {
        table.putItem(request);
        return request;
    }

    /**
     * Deletes a shelter request by composite key (intended for test cleanup only).
     */
    public void deleteByIdForTest(String shelterId, String itemType) {
        table.deleteItem(Key.builder().partitionValue(shelterId).sortValue(itemType).build());
    }
}
