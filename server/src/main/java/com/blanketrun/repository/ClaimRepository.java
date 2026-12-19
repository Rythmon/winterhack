package com.blanketrun.repository;

import com.blanketrun.config.TableNames;
import com.blanketrun.model.Claim;
import com.blanketrun.model.ClaimStatus;
import com.blanketrun.model.LedgerEventType;
import com.blanketrun.util.Timestamps;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbIndex;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable;
import software.amazon.awssdk.enhanced.dynamodb.Key;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;
import software.amazon.awssdk.enhanced.dynamodb.model.QueryConditional;
import software.amazon.awssdk.enhanced.dynamodb.model.QueryEnhancedRequest;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionCheck;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.Put;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.Update;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Repository
public class ClaimRepository {

    public static final int IDX_IDEMPOTENCY = 0;
    public static final int IDX_STOCK = 1;
    public static final int IDX_SHELTER_REQUEST = 2;
    public static final int IDX_CLAIM = 3;
    public static final int IDX_LEDGER = 4;

    public static final int TX_IDX_CLAIM = 0;
    public static final int TX_IDX_STOCK = 1;
    public static final int TX_IDX_REQUEST = 2;

    private static final long IDEMPOTENCY_TTL_SECONDS = 86_400L; // 24h

    private final DynamoTxExecutor txExecutor;
    private final DynamoDbClient dynamoDbClient;
    private final TableNames tableNames;
    private final DynamoDbTable<Claim> claimTable;
    private final DynamoDbIndex<Claim> volunteerIndex;
    private final DynamoDbIndex<Claim> activeExpiryIndex;
    private final DynamoDbIndex<Claim> shelterItemIndex;

    public ClaimRepository(
            DynamoTxExecutor txExecutor,
            DynamoDbClient dynamoDbClient,
            DynamoDbEnhancedClient enhancedClient,
            TableNames tableNames) {
        this.txExecutor = txExecutor;
        this.dynamoDbClient = dynamoDbClient;
        this.tableNames = tableNames;
        this.claimTable = enhancedClient.table(tableNames.claims(), TableSchema.fromBean(Claim.class));
        this.volunteerIndex = claimTable.index("volunteerId-index");
        this.activeExpiryIndex = claimTable.index("active-expiry-index");
        this.shelterItemIndex = claimTable.index("shelter-item-index");
    }

    public Optional<Claim> findById(String claimId) {
        Claim item = claimTable.getItem(Key.builder().partitionValue(claimId).build());
        return Optional.ofNullable(item);
    }

    public Optional<Claim> findByIdConsistent(String claimId) {
        Claim item = claimTable.getItem(r -> r
                .key(Key.builder().partitionValue(claimId).build())
                .consistentRead(true));
        return Optional.ofNullable(item);
    }

    public List<Claim> findByVolunteerId(String volunteerId) {
        QueryConditional cond = QueryConditional.keyEqualTo(
                Key.builder().partitionValue(volunteerId).build());
        return volunteerIndex.query(cond).stream()
                .flatMap(page -> page.items().stream())
                .toList();
    }

    public List<Claim> findByStatus(ClaimStatus status) {
        if (status == ClaimStatus.CLAIMED) {
            QueryEnhancedRequest req = QueryEnhancedRequest.builder()
                    .queryConditional(QueryConditional.keyEqualTo(
                            Key.builder().partitionValue("ACTIVE").build()))
                    .scanIndexForward(true)
                    .build();
            return activeExpiryIndex.query(req).stream()
                    .flatMap(page -> page.items().stream())
                    .filter(c -> c.getStatus() == status)
                    .toList();
        }
        return claimTable.scan().items().stream()
                .filter(c -> c.getStatus() == status)
                .sorted(Comparator.comparing(Claim::getCreatedAt, Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
    }

    public List<Claim> findAll() {
        return claimTable.scan().items().stream()
                .sorted(Comparator.comparing(Claim::getCreatedAt, Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
    }

    public List<Claim> findByShelterItemKey(String shelterItemKey) {
        QueryConditional cond = QueryConditional.keyEqualTo(
                Key.builder().partitionValue(shelterItemKey).build());
        return shelterItemIndex.query(cond).stream()
                .flatMap(page -> page.items().stream())
                .toList();
    }

    public List<Claim> findExpiredByStatus(ClaimStatus status, long nowEpochSeconds) {
        QueryConditional cond = QueryConditional.sortLessThanOrEqualTo(
                Key.builder()
                        .partitionValue("ACTIVE")
                        .sortValue(nowEpochSeconds)
                        .build());
        return activeExpiryIndex.query(cond).stream()
                .flatMap(page -> page.items().stream())
                .filter(c -> c.getStatus() == status)
                .toList();
    }

    /**
     * Request time: writes idempotency + REQUESTED claim while checking stock availability
     * and open shelter need without reserving stock or mutating inTransit/remainingNeed.
     */
    public void createClaim(
            String scopedKey,
            String requestHash,
            String actorId,
            Claim claim,
            Instant now) {

        String nowIso = Timestamps.format(now);
        long nowEpoch = now.getEpochSecond();
        long ttlEpoch = nowEpoch + IDEMPOTENCY_TTL_SECONDS;

        TransactWriteItem idempotencyPut = TransactWriteItem.builder()
                .put(Put.builder()
                        .tableName(tableNames.idempotency())
                        .item(Map.of(
                                "scopedKey", s(scopedKey),
                                "requestHash", s(requestHash),
                                "actorId", s(actorId),
                                "claimId", s(claim.getClaimId()),
                                "createdAt", s(nowIso),
                                "ttl", n(ttlEpoch)))
                        .conditionExpression("attribute_not_exists(scopedKey) OR #ttl <= :nowEpoch")
                        .expressionAttributeNames(Map.of("#ttl", "ttl"))
                        .expressionAttributeValues(Map.of(":nowEpoch", n(nowEpoch)))
                        .build())
                .build();

        TransactWriteItem stockCheck = TransactWriteItem.builder()
                .conditionCheck(ConditionCheck.builder()
                        .tableName(tableNames.stock())
                        .key(Map.of(
                                "cpId", s(claim.getCpId()),
                                "itemType", s(claim.getItemType())))
                        .conditionExpression("attribute_exists(cpId) AND available >= :qty")
                        .expressionAttributeValues(Map.of(":qty", n(claim.getQty())))
                        .build())
                .build();

        TransactWriteItem shelterRequestCheck = TransactWriteItem.builder()
                .conditionCheck(ConditionCheck.builder()
                        .tableName(tableNames.shelterRequests())
                        .key(Map.of(
                                "shelterId", s(claim.getShelterId()),
                                "itemType", s(claim.getItemType())))
                        .conditionExpression("attribute_exists(shelterId) AND #status = :open AND remainingNeed >= :qty")
                        .expressionAttributeNames(Map.of("#status", "status"))
                        .expressionAttributeValues(Map.of(
                                ":open", s("OPEN"),
                                ":qty", n(claim.getQty())))
                        .build())
                .build();

        TransactWriteItem claimPut = TransactWriteItem.builder()
                .put(Put.builder()
                        .tableName(tableNames.claims())
                        .conditionExpression("attribute_not_exists(claimId)")
                        .item(Map.ofEntries(
                                Map.entry("claimId", s(claim.getClaimId())),
                                Map.entry("cpId", s(claim.getCpId())),
                                Map.entry("itemType", s(claim.getItemType())),
                                Map.entry("shelterId", s(claim.getShelterId())),
                                Map.entry("shelterItemKey", s(claim.getShelterItemKey())),
                                Map.entry("qty", n(claim.getQty())),
                                Map.entry("status", s(ClaimStatus.REQUESTED.name())),
                                Map.entry("requestVersion", n(claim.getRequestVersion())),
                                Map.entry("version", n(claim.getVersion())),
                                Map.entry("volunteerId", s(claim.getVolunteerId())),
                                Map.entry("createdAt", s(claim.getCreatedAt())),
                                Map.entry("updatedAt", s(claim.getUpdatedAt())),
                                Map.entry("expiresAt", n(claim.getExpiresAt())),
                                Map.entry("createdAtClaimId", s(claim.getCreatedAt() + "#" + claim.getClaimId())),
                                Map.entry("statusCreatedAtClaimId", s(ClaimStatus.REQUESTED.name() + "#" + claim.getCreatedAt() + "#" + claim.getClaimId()))
                        ))
                        .build())
                .build();

        txExecutor.execute(TransactWriteItemsRequest.builder()
                .transactItems(List.of(
                        idempotencyPut,
                        stockCheck,
                        shelterRequestCheck,
                        claimPut))
                .build());
    }

    /**
     * Approval: reserves stock, updates shelter request inTransit/remainingNeed,
     * transitions REQUESTED -> CLAIMED, resets expiresAt, and writes CLAIMED ledger entry.
     */
    public void approveClaim(Claim claim, String actorId, Instant now, Instant newExpiresAt) {
        String nowIso = Timestamps.format(now);
        long expiresEpoch = newExpiresAt.getEpochSecond();

        TransactWriteItem claimUpdate = TransactWriteItem.builder()
                .update(Update.builder()
                        .tableName(tableNames.claims())
                        .key(Map.of("claimId", s(claim.getClaimId())))
                        .updateExpression("SET #status = :claimed, updatedAt = :now, expiresAt = :expiresAt, activeExpiryPk = :activePk, statusCreatedAtClaimId = :scid, #v = #v + :one")
                        .conditionExpression("attribute_exists(claimId) AND #status = :requested")
                        .expressionAttributeNames(Map.of("#status", "status", "#v", "version"))
                        .expressionAttributeValues(Map.of(
                                ":claimed", s(ClaimStatus.CLAIMED.name()),
                                ":requested", s(ClaimStatus.REQUESTED.name()),
                                ":now", s(nowIso),
                                ":expiresAt", n(expiresEpoch),
                                ":activePk", s("ACTIVE"),
                                ":scid", s(ClaimStatus.CLAIMED.name() + "#" + claim.getCreatedAt() + "#" + claim.getClaimId()),
                                ":one", n(1)))
                        .build())
                .build();

        TransactWriteItem stockUpdate = TransactWriteItem.builder()
                .update(Update.builder()
                        .tableName(tableNames.stock())
                        .key(Map.of(
                                "cpId", s(claim.getCpId()),
                                "itemType", s(claim.getItemType())))
                        .updateExpression("SET available = available - :qty, reserved = reserved + :qty, #v = #v + :one")
                        .conditionExpression("attribute_exists(cpId) AND available >= :qty")
                        .expressionAttributeNames(Map.of("#v", "version"))
                        .expressionAttributeValues(Map.of(
                                ":qty", n(claim.getQty()),
                                ":one", n(1)))
                        .build())
                .build();

        TransactWriteItem shelterRequestUpdate = TransactWriteItem.builder()
                .update(Update.builder()
                        .tableName(tableNames.shelterRequests())
                        .key(Map.of(
                                "shelterId", s(claim.getShelterId()),
                                "itemType", s(claim.getItemType())))
                        .updateExpression("SET inTransit = inTransit + :qty, remainingNeed = remainingNeed - :qty")
                        .conditionExpression("attribute_exists(shelterId) AND #status = :open AND remainingNeed >= :qty")
                        .expressionAttributeNames(Map.of("#status", "status"))
                        .expressionAttributeValues(Map.of(
                                ":open", s("OPEN"),
                                ":qty", n(claim.getQty())))
                        .build())
                .build();

        TransactWriteItem ledgerPut = StockLedgerItems.putItem(
                tableNames.stockLedger(),
                claim.getCpId(),
                claim.getItemType(),
                LedgerEventType.CLAIMED,
                claim.getQty(),
                actorId,
                claim.getClaimId(),
                now);

        txExecutor.execute(TransactWriteItemsRequest.builder()
                .transactItems(List.of(claimUpdate, stockUpdate, shelterRequestUpdate, ledgerPut))
                .build());
    }

    public void declineClaim(Claim claim, String actorId, Instant now) {
        String nowIso = Timestamps.format(now);

        TransactWriteItem claimUpdate = TransactWriteItem.builder()
                .update(Update.builder()
                        .tableName(tableNames.claims())
                        .key(Map.of("claimId", s(claim.getClaimId())))
                        .updateExpression("SET #status = :declined, updatedAt = :now, updatedBy = :actor, #v = #v + :one")
                        .conditionExpression("attribute_exists(claimId) AND #status = :requested")
                        .expressionAttributeNames(Map.of("#status", "status", "#v", "version"))
                        .expressionAttributeValues(Map.of(
                                ":declined", s(ClaimStatus.DECLINED.name()),
                                ":requested", s(ClaimStatus.REQUESTED.name()),
                                ":now", s(nowIso),
                                ":actor", s(actorId),
                                ":one", n(1)))
                        .build())
                .build();

        txExecutor.execute(TransactWriteItemsRequest.builder()
                .transactItems(List.of(claimUpdate))
                .build());
    }

    public void cancelRequestedClaim(Claim claim, String actorId, Instant now) {
        String nowIso = Timestamps.format(now);

        TransactWriteItem claimUpdate = TransactWriteItem.builder()
                .update(Update.builder()
                        .tableName(tableNames.claims())
                        .key(Map.of("claimId", s(claim.getClaimId())))
                        .updateExpression("SET #status = :cancelled, updatedAt = :now, #v = #v + :one REMOVE activeExpiryPk")
                        .conditionExpression("attribute_exists(claimId) AND volunteerId = :actor AND #status = :requested")
                        .expressionAttributeNames(Map.of("#status", "status", "#v", "version"))
                        .expressionAttributeValues(Map.of(
                                ":cancelled", s(ClaimStatus.CANCELLED.name()),
                                ":requested", s(ClaimStatus.REQUESTED.name()),
                                ":actor", s(actorId),
                                ":now", s(nowIso),
                                ":one", n(1)))
                        .build())
                .build();

        txExecutor.execute(TransactWriteItemsRequest.builder()
                .transactItems(List.of(claimUpdate))
                .build());
    }

    public void pickupClaim(Claim claim, String actorId, Instant now) {
        String nowIso = Timestamps.format(now);

        TransactWriteItem claimUpdate = TransactWriteItem.builder()
                .update(Update.builder()
                        .tableName(tableNames.claims())
                        .key(Map.of("claimId", s(claim.getClaimId())))
                        .updateExpression("SET #status = :pickedUp, updatedAt = :now, #v = #v + :one REMOVE activeExpiryPk")
                        .conditionExpression("attribute_exists(claimId) AND volunteerId = :actor AND #status = :claimed AND expiresAt >= :nowEpoch")
                        .expressionAttributeNames(Map.of("#status", "status", "#v", "version"))
                        .expressionAttributeValues(Map.of(
                                ":pickedUp", s(ClaimStatus.PICKED_UP.name()),
                                ":claimed", s(ClaimStatus.CLAIMED.name()),
                                ":actor", s(actorId),
                                ":now", s(nowIso),
                                ":nowEpoch", n(now.getEpochSecond()),
                                ":one", n(1)))
                        .build())
                .build();

        TransactWriteItem ledgerPut = StockLedgerItems.putItem(
                tableNames.stockLedger(),
                claim.getCpId(),
                claim.getItemType(),
                LedgerEventType.PICKED_UP,
                claim.getQty(),
                actorId,
                claim.getClaimId(),
                now);

        txExecutor.execute(TransactWriteItemsRequest.builder()
                .transactItems(List.of(claimUpdate, ledgerPut))
                .build());
    }

    public void deliverClaim(Claim claim, String actorId, Instant now) {
        String nowIso = Timestamps.format(now);

        TransactWriteItem claimUpdate = TransactWriteItem.builder()
                .update(Update.builder()
                        .tableName(tableNames.claims())
                        .key(Map.of("claimId", s(claim.getClaimId())))
                        .updateExpression("SET #status = :delivered, updatedAt = :now, #v = #v + :one REMOVE activeExpiryPk")
                        .conditionExpression("attribute_exists(claimId) AND volunteerId = :actor AND #status = :pickedUp")
                        .expressionAttributeNames(Map.of("#status", "status", "#v", "version"))
                        .expressionAttributeValues(Map.of(
                                ":delivered", s(ClaimStatus.DELIVERED.name()),
                                ":pickedUp", s(ClaimStatus.PICKED_UP.name()),
                                ":actor", s(actorId),
                                ":now", s(nowIso),
                                ":one", n(1)))
                        .build())
                .build();

        TransactWriteItem stockUpdate = TransactWriteItem.builder()
                .update(Update.builder()
                        .tableName(tableNames.stock())
                        .key(Map.of("cpId", s(claim.getCpId()), "itemType", s(claim.getItemType())))
                        .updateExpression("SET reserved = reserved - :qty, delivered = delivered + :qty, #v = #v + :one")
                        .conditionExpression("attribute_exists(cpId) AND reserved >= :qty")
                        .expressionAttributeNames(Map.of("#v", "version"))
                        .expressionAttributeValues(Map.of(":qty", n(claim.getQty()), ":one", n(1)))
                        .build())
                .build();

        TransactWriteItem requestUpdate = TransactWriteItem.builder()
                .update(Update.builder()
                        .tableName(tableNames.shelterRequests())
                        .key(Map.of("shelterId", s(claim.getShelterId()), "itemType", s(claim.getItemType())))
                        .updateExpression("SET inTransit = inTransit - :qty, fulfilled = fulfilled + :qty, unfulfilled = unfulfilled - :qty")
                        .conditionExpression("attribute_exists(shelterId) AND unfulfilled >= :qty AND inTransit >= :qty")
                        .expressionAttributeValues(Map.of(":qty", n(claim.getQty())))
                        .build())
                .build();

        TransactWriteItem ledgerPut = StockLedgerItems.putItem(
                tableNames.stockLedger(),
                claim.getCpId(),
                claim.getItemType(),
                LedgerEventType.DELIVERED,
                claim.getQty(),
                actorId,
                claim.getClaimId(),
                now);

        txExecutor.execute(TransactWriteItemsRequest.builder()
                .transactItems(List.of(claimUpdate, stockUpdate, requestUpdate, ledgerPut))
                .build());
    }

    public void tryMarkRequestFulfilled(String shelterId, String itemType) {
        try {
            dynamoDbClient.updateItem(UpdateItemRequest.builder()
                    .tableName(tableNames.shelterRequests())
                    .key(Map.of("shelterId", s(shelterId), "itemType", s(itemType)))
                    .updateExpression("SET #status = :fulfilled")
                    .conditionExpression("attribute_exists(shelterId) AND #status = :open AND unfulfilled = :zero")
                    .expressionAttributeNames(Map.of("#status", "status"))
                    .expressionAttributeValues(Map.of(
                            ":fulfilled", s("FULFILLED"),
                            ":open", s("OPEN"),
                            ":zero", n(0)))
                    .build());
        } catch (ConditionalCheckFailedException ignored) {
        }
    }

    public void cancelClaim(Claim claim, String actorId, Instant now) {
        String nowIso = Timestamps.format(now);

        TransactWriteItem claimUpdate = TransactWriteItem.builder()
                .update(Update.builder()
                        .tableName(tableNames.claims())
                        .key(Map.of("claimId", s(claim.getClaimId())))
                        .updateExpression("SET #status = :cancelled, updatedAt = :now, #v = #v + :one REMOVE activeExpiryPk")
                        .conditionExpression("attribute_exists(claimId) AND volunteerId = :actor AND #status IN (:claimed, :pickedUp)")
                        .expressionAttributeNames(Map.of("#status", "status", "#v", "version"))
                        .expressionAttributeValues(Map.of(
                                ":cancelled", s(ClaimStatus.CANCELLED.name()),
                                ":claimed", s(ClaimStatus.CLAIMED.name()),
                                ":pickedUp", s(ClaimStatus.PICKED_UP.name()),
                                ":actor", s(actorId),
                                ":now", s(nowIso),
                                ":one", n(1)))
                        .build())
                .build();

        txExecutor.execute(buildReleaseTransaction(claim, claimUpdate, actorId, now));
    }

    /**
     * Reuses the release transaction for EXPIRED claims when expiring lazily.
     */
    public void expireClaim(Claim claim, String actorId, Instant now) {
        String nowIso = Timestamps.format(now);

        TransactWriteItem claimUpdate = TransactWriteItem.builder()
                .update(Update.builder()
                        .tableName(tableNames.claims())
                        .key(Map.of("claimId", s(claim.getClaimId())))
                        .updateExpression("SET #status = :expired, updatedAt = :now, #v = #v + :one REMOVE activeExpiryPk")
                        .conditionExpression("attribute_exists(claimId) AND #status = :claimed AND expiresAt <= :nowEpoch")
                        .expressionAttributeNames(Map.of("#status", "status", "#v", "version"))
                        .expressionAttributeValues(Map.of(
                                ":expired", s(ClaimStatus.EXPIRED.name()),
                                ":claimed", s(ClaimStatus.CLAIMED.name()),
                                ":now", s(nowIso),
                                ":nowEpoch", n(now.getEpochSecond()),
                                ":one", n(1)))
                        .build())
                .build();

        txExecutor.execute(buildReleaseTransaction(claim, claimUpdate, actorId, now));
    }

    /**
     * When the sweeper is deployed, do only the ShelterRequests reconciliation.
     */
    public void reconcileShelterRequestOnExpiry(Claim claim) {
        try {
            dynamoDbClient.updateItem(UpdateItemRequest.builder()
                    .tableName(tableNames.shelterRequests())
                    .key(Map.of("shelterId", s(claim.getShelterId()), "itemType", s(claim.getItemType())))
                    .updateExpression("SET inTransit = inTransit - :qty, remainingNeed = remainingNeed + :qty")
                    .conditionExpression("attribute_exists(shelterId) AND inTransit >= :qty")
                    .expressionAttributeValues(Map.of(":qty", n(claim.getQty())))
                    .build());
        } catch (ConditionalCheckFailedException ignored) {
        }
    }

    private TransactWriteItemsRequest buildReleaseTransaction(
            Claim claim,
            TransactWriteItem claimUpdate,
            String actorId,
            Instant now) {

        TransactWriteItem stockUpdate = TransactWriteItem.builder()
                .update(Update.builder()
                        .tableName(tableNames.stock())
                        .key(Map.of("cpId", s(claim.getCpId()), "itemType", s(claim.getItemType())))
                        .updateExpression("SET reserved = reserved - :qty, available = available + :qty, #v = #v + :one")
                        .conditionExpression("attribute_exists(cpId) AND reserved >= :qty")
                        .expressionAttributeNames(Map.of("#v", "version"))
                        .expressionAttributeValues(Map.of(":qty", n(claim.getQty()), ":one", n(1)))
                        .build())
                .build();

        TransactWriteItem requestUpdate = TransactWriteItem.builder()
                .update(Update.builder()
                        .tableName(tableNames.shelterRequests())
                        .key(Map.of("shelterId", s(claim.getShelterId()), "itemType", s(claim.getItemType())))
                        .updateExpression("SET inTransit = inTransit - :qty, remainingNeed = remainingNeed + :qty")
                        .conditionExpression("attribute_exists(shelterId) AND inTransit >= :qty")
                        .expressionAttributeValues(Map.of(":qty", n(claim.getQty())))
                        .build())
                .build();

        TransactWriteItem ledgerPut = StockLedgerItems.putItem(
                tableNames.stockLedger(),
                claim.getCpId(),
                claim.getItemType(),
                LedgerEventType.RELEASED,
                claim.getQty(),
                actorId,
                claim.getClaimId(),
                now);

        return TransactWriteItemsRequest.builder()
                .transactItems(List.of(claimUpdate, stockUpdate, requestUpdate, ledgerPut))
                .build();
    }

    private static AttributeValue s(String val) {
        return AttributeValue.builder().s(val).build();
    }

    private static AttributeValue n(long val) {
        return AttributeValue.builder().n(Long.toString(val)).build();
    }
}