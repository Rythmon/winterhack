package com.blanketrun.service;

import com.blanketrun.config.DynamoDbProperties;
import com.blanketrun.model.Claim;
import com.blanketrun.model.ClaimStatus;
import com.blanketrun.model.ShelterRequest;
import com.blanketrun.model.StockLedgerEntry;
import com.blanketrun.repository.ClaimRepository;
import com.blanketrun.repository.ShelterRequestRepository;
import com.blanketrun.repository.StockLedgerRepository;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.enhanced.dynamodb.model.Page;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.Put;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import software.amazon.awssdk.services.dynamodb.model.Update;

/**
 * Scheduled worker that queries {@code active-expiry-index} across all four shards
 * ({@code CLAIMED#0}..{@code CLAIMED#3}) and atomically expires stale {@code CLAIMED} claims.
 */
@Service
public class ClaimExpiryScheduler {

    public static final String EVENT_EXPIRE = "EXPIRE";
    public static final String ACTOR_SYSTEM = "SYSTEM";

    private static final Logger log = LoggerFactory.getLogger(ClaimExpiryScheduler.class);

    private final DynamoDbClient dynamoDbClient;
    private final DynamoDbProperties properties;
    private final ClaimRepository claimRepository;
    private final ShelterRequestRepository shelterRequestRepository;
    private final StockLedgerRepository stockLedgerRepository;
    private final AtomicBoolean running = new AtomicBoolean(false);

    public ClaimExpiryScheduler(
            DynamoDbClient dynamoDbClient,
            DynamoDbProperties properties,
            ClaimRepository claimRepository,
            ShelterRequestRepository shelterRequestRepository,
            StockLedgerRepository stockLedgerRepository) {
        this.dynamoDbClient = dynamoDbClient;
        this.properties = properties;
        this.claimRepository = claimRepository;
        this.shelterRequestRepository = shelterRequestRepository;
        this.stockLedgerRepository = stockLedgerRepository;
    }

    /**
     * Runs on a configurable fixed delay to expire stale {@code CLAIMED} claims.
     * Guards against overlapping in-process executions.
     */
    @Scheduled(fixedDelayString = "${aws.dynamodb.expiry.fixed-delay-ms:60000}")
    public void runScheduledExpiry() {
        if (!running.compareAndSet(false, true)) {
            log.debug("Skipping expiry run because a previous execution is still active");
            return;
        }
        try {
            expireStaleClaims(Instant.now().getEpochSecond());
        } finally {
            running.set(false);
        }
    }

    /**
     * Processes expired {@code CLAIMED} claims across all four {@code active-expiry-index}
     * shards with bounded pagination. Returns the count of claims newly expired in this run.
     */
    public int expireStaleClaims(long nowEpochSeconds) {
        int pageSize = Math.max(1, properties.getDynamodb().getExpiry().getPageSize());
        int maxPagesPerShard = Math.max(1, properties.getDynamodb().getExpiry().getMaxPagesPerShard());
        int expiredCount = 0;

        for (int shard = 0; shard < ClaimRepository.EXPIRY_SHARD_COUNT; shard++) {
            String shardPk = ClaimRepository.expiryShardKey(shard);
            Map<String, AttributeValue> exclusiveStartKey = null;
            int pagesProcessed = 0;

            do {
                Page<Claim> page = claimRepository.findExpiredClaimsPage(
                        shardPk, nowEpochSeconds, exclusiveStartKey, pageSize
                );

                for (Claim claim : page.items()) {
                    if (claim == null
                            || claim.getStatus() != ClaimStatus.CLAIMED
                            || claim.getExpiresAt() == null
                            || claim.getExpiresAt() > nowEpochSeconds) {
                        continue;
                    }
                    try {
                        if (expireSingleClaim(claim, nowEpochSeconds)) {
                            expiredCount++;
                        }
                    } catch (Exception ex) {
                        log.error("Unexpected error expiring claimId={}: {}",
                                claim.getClaimId(), ex.getClass().getSimpleName(), ex);
                    }
                }

                exclusiveStartKey = page.lastEvaluatedKey();
                pagesProcessed++;
            } while (exclusiveStartKey != null
                    && !exclusiveStartKey.isEmpty()
                    && pagesProcessed < maxPagesPerShard);
        }

        log.info("Expiry run completed: nowEpoch={}, expiredCount={}", nowEpochSeconds, expiredCount);
        return expiredCount;
    }

    private boolean expireSingleClaim(Claim claim, long nowEpochSeconds) {
        String claimId = claim.getClaimId();
        Optional<ShelterRequest> reqOpt = shelterRequestRepository
                .findById(claim.getShelterId(), claim.getItemType());
        if (!reqOpt.isPresent()) {
            log.warn("Skipping expiry for claimId={}: ShelterRequest not found for {}",
                    claimId, claim.getShelterItemKey());
            return false;
        }

        ShelterRequest shelterReq = reqOpt.get();
        int qty = claim.getQty();
        int needed = shelterReq.getNeeded() != null ? shelterReq.getNeeded() : 0;
        int fulfilled = shelterReq.getFulfilled() != null ? shelterReq.getFulfilled() : 0;
        String currentReqStatus = shelterReq.getStatus();
        String newReqStatus = ShelterRequestService.resolveStatus(currentReqStatus, needed, fulfilled);

        String nowIso = Instant.ofEpochSecond(nowEpochSeconds).toString();
        String newStatusCreatedAtClaimId = Claim.buildStatusCreatedAtClaimId(
                ClaimStatus.EXPIRED, claim.getCreatedAt(), claimId
        );

        // 1. Update Claim -> EXPIRED, remove activeExpiryPk
        Map<String, AttributeValue> claimValues = new HashMap<>();
        claimValues.put(":claimed", AttributeValue.fromS(ClaimStatus.CLAIMED.name()));
        claimValues.put(":expired", AttributeValue.fromS(ClaimStatus.EXPIRED.name()));
        claimValues.put(":nowEpoch", AttributeValue.fromN(String.valueOf(nowEpochSeconds)));
        claimValues.put(":nowIso", AttributeValue.fromS(nowIso));
        claimValues.put(":statusCreatedAtClaimId", AttributeValue.fromS(newStatusCreatedAtClaimId));

        Update claimUpdate = Update.builder()
                .tableName(properties.getDynamodb().getTables().getClaims())
                .key(Collections.singletonMap("claimId", AttributeValue.fromS(claimId)))
                .conditionExpression("#status = :claimed AND expiresAt <= :nowEpoch")
                .updateExpression(
                        "SET #status = :expired, updatedAt = :nowIso, "
                                + "statusCreatedAtClaimId = :statusCreatedAtClaimId "
                                + "REMOVE activeExpiryPk"
                )
                .expressionAttributeNames(Collections.singletonMap("#status", "status"))
                .expressionAttributeValues(claimValues)
                .build();

        // 2. Update Stock: reserved -= qty, available += qty
        Map<String, AttributeValue> stockKey = new HashMap<>();
        stockKey.put("cpId", AttributeValue.fromS(claim.getCpId()));
        stockKey.put("itemType", AttributeValue.fromS(claim.getItemType()));

        Map<String, AttributeValue> stockValues = new HashMap<>();
        stockValues.put(":qty", AttributeValue.fromN(String.valueOf(qty)));
        stockValues.put(":nowIso", AttributeValue.fromS(nowIso));

        Update stockUpdate = Update.builder()
                .tableName(properties.getDynamodb().getTables().getStock())
                .key(stockKey)
                .conditionExpression("reserved >= :qty")
                .updateExpression(
                        "SET reserved = reserved - :qty, available = available + :qty, updatedAt = :nowIso"
                )
                .expressionAttributeValues(stockValues)
                .build();

        // 3. Update ShelterRequest: inTransit -= qty, remainingNeed += qty (do NOT bump version)
        Map<String, AttributeValue> reqKey = new HashMap<>();
        reqKey.put("shelterId", AttributeValue.fromS(claim.getShelterId()));
        reqKey.put("itemType", AttributeValue.fromS(claim.getItemType()));

        Map<String, AttributeValue> reqValues = new HashMap<>();
        reqValues.put(":qty", AttributeValue.fromN(String.valueOf(qty)));
        reqValues.put(":expectedFulfilled", AttributeValue.fromN(String.valueOf(fulfilled)));
        reqValues.put(":expectedNeeded", AttributeValue.fromN(String.valueOf(needed)));
        reqValues.put(":expectedStatus", AttributeValue.fromS(currentReqStatus));
        reqValues.put(":newStatus", AttributeValue.fromS(newReqStatus));
        reqValues.put(":nowIso", AttributeValue.fromS(nowIso));

        Update reqUpdate = Update.builder()
                .tableName(properties.getDynamodb().getTables().getShelterRequests())
                .key(reqKey)
                .conditionExpression(
                        "inTransit >= :qty AND fulfilled = :expectedFulfilled "
                                + "AND needed = :expectedNeeded AND #status = :expectedStatus"
                )
                .updateExpression(
                        "SET inTransit = inTransit - :qty, remainingNeed = remainingNeed + :qty, "
                                + "#status = :newStatus, updatedAt = :nowIso"
                )
                .expressionAttributeNames(Collections.singletonMap("#status", "status"))
                .expressionAttributeValues(reqValues)
                .build();

        // 4. Put StockLedgerEntry: EXPIRE#<claimId>
        String eventKey = ClaimTransactionService.buildLedgerEventKey(EVENT_EXPIRE, claimId);
        Map<String, AttributeValue> ledgerItem = new HashMap<>();
        ledgerItem.put("cpId", AttributeValue.fromS(claim.getCpId()));
        ledgerItem.put("eventKey", AttributeValue.fromS(eventKey));
        ledgerItem.put("eventId", AttributeValue.fromS(claimId));
        ledgerItem.put("eventType", AttributeValue.fromS(EVENT_EXPIRE));
        ledgerItem.put("itemType", AttributeValue.fromS(claim.getItemType()));
        ledgerItem.put("qty", AttributeValue.fromN(String.valueOf(qty)));
        ledgerItem.put("actorId", AttributeValue.fromS(ACTOR_SYSTEM));
        ledgerItem.put("claimId", AttributeValue.fromS(claimId));
        ledgerItem.put("shelterId", AttributeValue.fromS(claim.getShelterId()));
        ledgerItem.put("createdAt", AttributeValue.fromS(nowIso));

        Put ledgerPut = Put.builder()
                .tableName(properties.getDynamodb().getTables().getStockLedger())
                .item(ledgerItem)
                .conditionExpression("attribute_not_exists(eventKey)")
                .build();

        TransactWriteItemsRequest txRequest = TransactWriteItemsRequest.builder()
                .transactItems(Arrays.asList(
                        TransactWriteItem.builder().update(claimUpdate).build(),
                        TransactWriteItem.builder().update(stockUpdate).build(),
                        TransactWriteItem.builder().update(reqUpdate).build(),
                        TransactWriteItem.builder().put(ledgerPut).build()
                ))
                .build();

        try {
            dynamoDbClient.transactWriteItems(txRequest);
            log.info("Expired claimId={} (cpId={}, shelterId={}, itemType={}, qty={})",
                    claimId, claim.getCpId(), claim.getShelterId(), claim.getItemType(), qty);
            return true;
        } catch (TransactionCanceledException ex) {
            handleExpiryCancellation(claim, eventKey, ex);
            return false;
        }
    }

    private void handleExpiryCancellation(
            Claim claim,
            String eventKey,
            TransactionCanceledException ex) {
        String claimId = claim.getClaimId();
        List<CancellationReason> reasons = ex.cancellationReasons();

        if (isConditionalFailed(reasons, 0)) {
            log.info("Expiry skipped for claimId={}: claim state changed concurrently (picked up, cancelled, or already expired)",
                    claimId);
            return;
        }
        if (isConditionalFailed(reasons, 3)) {
            Optional<Claim> latestClaim = claimRepository.findById(claimId);
            Optional<StockLedgerEntry> ledger = stockLedgerRepository.findById(claim.getCpId(), eventKey);
            if (latestClaim.isPresent()
                    && latestClaim.get().getStatus() == ClaimStatus.EXPIRED
                    && ledger.isPresent()) {
                log.info("Expiry already completed idempotently for claimId={}", claimId);
            } else {
                log.warn("Duplicate ledger eventKey={} encountered for claimId={}", eventKey, claimId);
            }
            return;
        }
        if (isConditionalFailed(reasons, 1)) {
            log.error("Expiry failed for claimId={}: insufficient reserved stock", claimId);
            return;
        }
        if (isConditionalFailed(reasons, 2)) {
            log.warn("Expiry skipped for claimId={}: ShelterRequest inTransit/state conflict", claimId);
            return;
        }
        log.warn("Expiry transaction cancelled for claimId={}: {}", claimId, ex.getMessage());
    }

    private boolean isConditionalFailed(List<CancellationReason> reasons, int index) {
        return reasons != null
                && reasons.size() > index
                && "ConditionalCheckFailed".equals(reasons.get(index).code());
    }
}
