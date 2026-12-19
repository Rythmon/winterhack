package com.blanketrun.repository;

import com.blanketrun.config.DynamoDbProperties;
import com.blanketrun.model.Claim;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbIndex;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable;
import software.amazon.awssdk.enhanced.dynamodb.Key;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;
import software.amazon.awssdk.enhanced.dynamodb.model.Page;
import software.amazon.awssdk.enhanced.dynamodb.model.QueryConditional;
import software.amazon.awssdk.enhanced.dynamodb.model.QueryEnhancedRequest;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/**
 * Data access repository for {@code BlanketRun_Claims} and its GSIs
 * ({@code volunteerId-index}, {@code active-expiry-index}, and {@code shelter-item-index}).
 */
@Repository
public class ClaimRepository {

    public static final int EXPIRY_SHARD_COUNT = Claim.EXPIRY_SHARD_COUNT;

    private final DynamoDbTable<Claim> table;
    private final DynamoDbIndex<Claim> volunteerClaimsIndex;
    private final DynamoDbIndex<Claim> activeExpiryIndex;
    private final DynamoDbIndex<Claim> shelterItemClaimsIndex;

    public ClaimRepository(
            DynamoDbEnhancedClient enhancedClient,
            DynamoDbProperties properties) {
        this.table = enhancedClient.table(
                properties.getDynamodb().getTables().getClaims(),
                TableSchema.fromBean(Claim.class)
        );
        this.volunteerClaimsIndex = this.table.index(Claim.VOLUNTEER_ID_INDEX);
        this.activeExpiryIndex = this.table.index(Claim.ACTIVE_EXPIRY_INDEX);
        this.shelterItemClaimsIndex = this.table.index(Claim.SHELTER_ITEM_INDEX);
    }

    /**
     * Computes the sparse GSI partition key for an active {@code CLAIMED} claim.
     */
    public static String expiryShardKey(String claimId) {
        int shard = Math.floorMod(claimId.hashCode(), EXPIRY_SHARD_COUNT);
        return "CLAIMED#" + shard;
    }

    public static String expiryShardKey(int shardIndex) {
        return "CLAIMED#" + shardIndex;
    }

    public Optional<Claim> findById(String claimId) {
        Key key = Key.builder().partitionValue(claimId).build();
        return Optional.ofNullable(table.getItem(key));
    }

    /**
     * Queries all claims for a volunteer using {@code volunteer-claims-index},
     * ordered newest-first by {@code createdAtClaimId} across every page.
     */
    public List<Claim> findByVolunteerId(String volunteerId) {
        List<Claim> results = new ArrayList<>();
        QueryEnhancedRequest request = QueryEnhancedRequest.builder()
                .queryConditional(QueryConditional.keyEqualTo(
                        Key.builder().partitionValue(volunteerId).build()
                ))
                .scanIndexForward(false)
                .build();
        volunteerClaimsIndex.query(request).forEach(page -> results.addAll(page.items()));
        return results;
    }

    /**
     * Queries claims for a shelter and item type using {@code shelter-item-index},
     * optionally filtered by a status prefix on {@code statusCreatedAtClaimId}.
     * Iterates all result pages.
     */
    public List<Claim> findByShelterItemKeyAndStatusPrefix(
            String shelterItemKey,
            String statusPrefix) {
        List<Claim> results = new ArrayList<>();
        QueryConditional conditional = QueryConditional.sortBeginsWith(
                Key.builder()
                        .partitionValue(shelterItemKey)
                        .sortValue(statusPrefix)
                        .build()
        );
        shelterItemClaimsIndex.query(conditional).forEach(page -> results.addAll(page.items()));
        return results;
    }

    /**
     * Queries a single bounded page of claims for a shelter and item type using
     * {@code shelter-item-index} and a status prefix, ordered oldest-first.
     */
    public Page<Claim> findByShelterItemKeyAndStatusPrefixPage(
            String shelterItemKey,
            String statusPrefix,
            Map<String, AttributeValue> exclusiveStartKey,
            int limit) {
        QueryEnhancedRequest.Builder requestBuilder = QueryEnhancedRequest.builder()
                .queryConditional(QueryConditional.sortBeginsWith(
                        Key.builder()
                                .partitionValue(shelterItemKey)
                                .sortValue(statusPrefix)
                                .build()
                ))
                .scanIndexForward(true)
                .limit(limit);
        if (exclusiveStartKey != null && !exclusiveStartKey.isEmpty()) {
            requestBuilder.exclusiveStartKey(exclusiveStartKey);
        }

        Iterator<Page<Claim>> pages = shelterItemClaimsIndex.query(requestBuilder.build()).iterator();
        if (pages.hasNext()) {
            return pages.next();
        }
        return Page.builder(Claim.class).items(Collections.emptyList()).build();
    }

    /**
     * Queries a single bounded page of expired {@code CLAIMED} candidates in one shard
     * ({@code CLAIMED#0}..{@code CLAIMED#3}) where {@code expiresAt <= expiresAtUpperBound}.
     * Used by the scheduled expiry worker to paginate safely across all four shards.
     */
    public Page<Claim> findExpiredClaimsPage(
            String shardPk,
            long expiresAtUpperBound,
            Map<String, AttributeValue> exclusiveStartKey,
            int limit) {
        QueryEnhancedRequest.Builder requestBuilder = QueryEnhancedRequest.builder()
                .queryConditional(QueryConditional.sortLessThanOrEqualTo(
                        Key.builder()
                                .partitionValue(shardPk)
                                .sortValue(expiresAtUpperBound)
                                .build()
                ))
                .limit(limit);
        if (exclusiveStartKey != null && !exclusiveStartKey.isEmpty()) {
            requestBuilder.exclusiveStartKey(exclusiveStartKey);
        }

        Iterator<Page<Claim>> pages = activeExpiryIndex.query(requestBuilder.build()).iterator();
        if (pages.hasNext()) {
            return pages.next();
        }
        return Page.builder(Claim.class).items(Collections.emptyList()).build();
    }

    /**
     * Unconditional put intended only for test setup and seeding.
     * Runtime claim creation and transitions must use transactions in the service layer.
     */
    public Claim saveForTest(Claim claim) {
        table.putItem(claim);
        return claim;
    }

    /**
     * Deletes a claim by ID (intended for test cleanup only).
     */
    public void deleteByIdForTest(String claimId) {
        table.deleteItem(Key.builder().partitionValue(claimId).build());
    }
}
