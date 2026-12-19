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
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.Put;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.Update;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Repository
public class ClaimRepository {

    // 5-item createClaim transaction indices
    public static final int IDX_IDEMPOTENCY = 0;
    public static final int IDX_STOCK = 1;
    public static final int IDX_SHELTER_REQUEST = 2;
    public static final int IDX_CLAIM = 3;
    public static final int IDX_LEDGER = 4;

    // Transition transaction indices (pickup / deliver / cancel)
    public static final int TX_IDX_CLAIM = 0;
    public static final int TX_IDX_STOCK = 1;
    public static final int TX_IDX_REQUEST = 2;

    private static final long IDEMPOTENCY_TTL_SECONDS = 86_400L; // 24h

    private final DynamoTxExecutor txExecutor;
    private final DynamoDbClient dynamoDbClient;
    private final TableNames tableNames;
    private final DynamoDbTable<Claim> claimTable;
    private final DynamoDbIndex<Claim> volunteerIndex;
    private final DynamoDbIndex<Claim> statusExpiresIndex;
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
        this.statusExpiresIndex = claimTable.index("status-expires-index");
        this.shelterItemIndex = claimTable.index("shelter-item-index");
    }

    // --- Reads (Enhanced Client) ---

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
                        .partitionValue(status.name())
                        .sortValue(nowEpochSeconds)
                        .build());
        return statusExpiresIndex.query(cond).stream()
                .flatMap(page -> page.items().stream())
                .toList();
    }

    // --- 5-Item Atomic Claim Creation ---

    public void createClaim(
            String scopedKey,
            String requestHash,
            String actorId,
            Claim claim,
            Instant now) {

        String nowIso = Timestamps.format(now);
        long ttlEpoch = now.getEpochSecond() + IDEMPOTENCY_TTL_SECONDS;

        // 0: Idempotency record
        TransactWriteItem idempotencyPut = TransactWriteItem.builder()
                .put(Put.builder()
                        .tableName(tableNames.idempotency())
                        .conditionExpression("attribute_not_exists(scopedKey)")
                        .item(Map.of(
                                "scopedKey", s(scopedKey),
                                "requestHash", s(requestHash),
                                "createdAt", s(nowIso),
                                "ttl", n(ttlEpoch)))
                        .build())
                .build();

        // 1: Stock reservation (available -> reserved, totalDonated unchanged)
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
                                ":qty", n(claim.getQuantity()),
                                ":one", n(1)))
                        .build())
                .build();

        // 2: ShelterRequest reservation (status = OPEN, optimistic lock on requestVersion, enough remainingNeed)
        TransactWriteItem shelterRequestUpdate = TransactWriteItem.builder()
                .update(Update.builder()
                        .tableName(tableNames.shelterRequests())
                        .key(Map.of(
                                "shelterId", s(claim.getShelterId()),
                                "itemType", s(claim.getItemType())))
                        .updateExpression("SET inTransit = inTransit + :qty, remainingNeed = remainingNeed - :qty, #v = #v + :one")
                        .conditionExpression("attribute_exists(shelterId) AND #status = :open AND #v = :reqVer AND remainingNeed >= :qty")
                        .expressionAttributeNames(Map.of(
                                "#status", "status",
                                "#v", "version"))
                        .expressionAttributeValues(Map.of(
                                ":open", s("OPEN"),
                                ":qty", n(claim.getQuantity()),
                                ":reqVer", n(claim.getRequestVersion()),
                                ":one", n(1)))
                        .build())
                .build();

        // 3: Claim item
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
                                Map.entry("quantity", n(claim.getQuantity())),
                                Map.entry("status", s(claim.getStatus().name())),
                                Map.entry("requestVersion", n(claim.getRequestVersion())),
                                Map.entry("version", n(claim.getVersion())),
                                Map.entry("volunteerId", s(claim.getVolunteerId())),
                                Map.entry("createdAt", s(claim.getCreatedAt())),
                                Map.entry("updatedAt", s(claim.getUpdatedAt())),
                                Map.entry("expiresAt", n(claim.getExpiresAt()))
                        ))
                        .build())
                .build();

        // 4: StockLedger audit entry
        TransactWriteItem ledgerPut = StockLedgerItems.putItem(
                tableNames.stockLedger(),
                claim.getCpId(),
                claim.getItemType(),
                LedgerEventType.CLAIMED,
                claim.getQuantity(),
                actorId,
                claim.getClaimId(),
                now);

        txExecutor.execute(TransactWriteItemsRequest.builder()
                .transactItems(List.of(
                        idempotencyPut,
                        stockUpdate,
                        shelterRequestUpdate,
                        claimPut,
                        ledgerPut))
                .build());
    }

    // --- 2-Item Pickup Transaction (Claim + Ledger) ---

    public void pickupClaim(Claim claim, String actorId, Instant now) {
        String nowIso = Timestamps.format(now);

        TransactWriteItem claimUpdate = TransactWriteItem.builder()
                .update(Update.builder()
                        .tableName(tableNames.claims())
                        .key(Map.of("claimId", s(claim.getClaimId())))
                        .updateExpression("SET #status = :pickedUp, updatedAt = :now, #v = #v + :one")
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
                claim.getQuantity(),
                actorId,
                claim.getClaimId(),
                now);

        txExecutor.execute(TransactWriteItemsRequest.builder()
                .transactItems(List.of(claimUpdate, ledgerPut))
                .build());
    }

    // --- 4-Item Deliver Transaction (Claim + Stock + ShelterRequest + Ledger) ---

    public void deliverClaim(Claim claim, String actorId, Instant now) {
        String nowIso = Timestamps.format(now);

        TransactWriteItem claimUpdate = TransactWriteItem.builder()
                .update(Update.builder()
                        .tableName(tableNames.claims())
                        .key(Map.of("claimId", s(claim.getClaimId())))
                        .updateExpression("SET #status = :delivered, updatedAt = :now, #v = #v + :one")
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
                        .expressionAttributeValues(Map.of(":qty", n(claim.getQuantity()), ":one", n(1)))
                        .build())
                .build();

        TransactWriteItem requestUpdate = TransactWriteItem.builder()
                .update(Update.builder()
                        .tableName(tableNames.shelterRequests())
                        .key(Map.of("shelterId", s(claim.getShelterId()), "itemType", s(claim.getItemType())))
                        .updateExpression("SET inTransit = inTransit - :qty, fulfilled = fulfilled + :qty, unfulfilled = unfulfilled - :qty, #v = #v + :one")
                        .conditionExpression("attribute_exists(shelterId) AND unfulfilled >= :qty AND inTransit >= :qty")
                        .expressionAttributeNames(Map.of("#v", "version"))
                        .expressionAttributeValues(Map.of(":qty", n(claim.getQuantity()), ":one", n(1)))
                        .build())
                .build();

        TransactWriteItem ledgerPut = StockLedgerItems.putItem(
                tableNames.stockLedger(),
                claim.getCpId(),
                claim.getItemType(),
                LedgerEventType.DELIVERED,
                claim.getQuantity(),
                actorId,
                claim.getClaimId(),
                now);

        txExecutor.execute(TransactWriteItemsRequest.builder()
                .transactItems(List.of(claimUpdate, stockUpdate, requestUpdate, ledgerPut))
                .build());
    }

    // --- Separate Conditional Update to Flip ShelterRequest to FULFILLED ---

    public void tryMarkRequestFulfilled(String shelterId, String itemType) {
        try {
            dynamoDbClient.updateItem(UpdateItemRequest.builder()
                    .tableName(tableNames.shelterRequests())
                    .key(Map.of("shelterId", s(shelterId), "itemType", s(itemType)))
                    .updateExpression("SET #status = :fulfilled, #v = #v + :one")
                    .conditionExpression("attribute_exists(shelterId) AND #status = :open AND unfulfilled = :zero")
                    .expressionAttributeNames(Map.of("#status", "status", "#v", "version"))
                    .expressionAttributeValues(Map.of(
                            ":fulfilled", s("FULFILLED"),
                            ":open", s("OPEN"),
                            ":zero", n(0),
                            ":one", n(1)))
                    .build());
        } catch (ConditionalCheckFailedException ignored) {
            // Still has unfulfilled > 0 or already flipped to FULFILLED
        }
    }

    // --- 4-Item Cancel Transaction (only before pickup: CLAIMED -> CANCELLED) ---

    public void cancelClaim(Claim claim, String actorId, Instant now) {
        String nowIso = Timestamps.format(now);

        TransactWriteItem claimUpdate = TransactWriteItem.builder()
                .update(Update.builder()
                        .tableName(tableNames.claims())
                        .key(Map.of("claimId", s(claim.getClaimId())))
                        .updateExpression("SET #status = :cancelled, updatedAt = :now, #v = #v + :one")
                        .conditionExpression("attribute_exists(claimId) AND volunteerId = :actor AND #status = :claimed")
                        .expressionAttributeNames(Map.of("#status", "status", "#v", "version"))
                        .expressionAttributeValues(Map.of(
                                ":cancelled", s(ClaimStatus.CANCELLED.name()),
                                ":claimed", s(ClaimStatus.CLAIMED.name()),
                                ":actor", s(actorId),
                                ":now", s(nowIso),
                                ":one", n(1)))
                        .build())
                .build();

        TransactWriteItem stockUpdate = TransactWriteItem.builder()
                .update(Update.builder()
                        .tableName(tableNames.stock())
                        .key(Map.of("cpId", s(claim.getCpId()), "itemType", s(claim.getItemType())))
                        .updateExpression("SET reserved = reserved - :qty, available = available + :qty, #v = #v + :one")
                        .conditionExpression("attribute_exists(cpId) AND reserved >= :qty")
                        .expressionAttributeNames(Map.of("#v", "version"))
                        .expressionAttributeValues(Map.of(":qty", n(claim.getQuantity()), ":one", n(1)))
                        .build())
                .build();

        TransactWriteItem requestUpdate = TransactWriteItem.builder()
                .update(Update.builder()
                        .tableName(tableNames.shelterRequests())
                        .key(Map.of("shelterId", s(claim.getShelterId()), "itemType", s(claim.getItemType())))
                        .updateExpression("SET inTransit = inTransit - :qty, remainingNeed = remainingNeed + :qty, #v = #v + :one")
                        .conditionExpression("attribute_exists(shelterId) AND inTransit >= :qty")
                        .expressionAttributeNames(Map.of("#v", "version"))
                        .expressionAttributeValues(Map.of(":qty", n(claim.getQuantity()), ":one", n(1)))
                        .build())
                .build();

        TransactWriteItem ledgerPut = StockLedgerItems.putItem(
                tableNames.stockLedger(),
                claim.getCpId(),
                claim.getItemType(),
                LedgerEventType.RELEASED,
                claim.getQuantity(),
                actorId,
                claim.getClaimId(),
                now);

        txExecutor.execute(TransactWriteItemsRequest.builder()
                .transactItems(List.of(claimUpdate, stockUpdate, requestUpdate, ledgerPut))
                .build());
    }

    private static AttributeValue s(String val) {
        return AttributeValue.builder().s(val).build();
    }

    private static AttributeValue n(long val) {
        return AttributeValue.builder().n(Long.toString(val)).build();
    }
}