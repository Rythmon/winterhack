package com.blanketrun.service;

import com.blanketrun.config.DynamoDbProperties;
import com.blanketrun.exception.ClaimOwnershipException;
import com.blanketrun.exception.ConflictException;
import com.blanketrun.exception.InsufficientStockException;
import com.blanketrun.exception.InvalidClaimStateException;
import com.blanketrun.exception.ResourceNotFoundException;
import com.blanketrun.model.Claim;
import com.blanketrun.model.ClaimStatus;
import com.blanketrun.model.ShelterRequest;
import com.blanketrun.model.StockLedgerEntry;
import com.blanketrun.repository.ClaimRepository;
import com.blanketrun.repository.ShelterRepository;
import com.blanketrun.repository.ShelterRequestRepository;
import com.blanketrun.repository.StockLedgerRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.Put;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import software.amazon.awssdk.services.dynamodb.model.Update;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;

/**
 * Orchestrates atomic claim creation, pickup, delivery, and cancellation across
 * {@code BlanketRun_Claims}, {@code BlanketRun_Stock}, {@code BlanketRun_ShelterRequests},
 * and {@code BlanketRun_StockLedger}.
 */
@Service
public class ClaimTransactionService {

    public static final String EVENT_RESERVE = "RESERVE";
    public static final String EVENT_DELIVER = "DELIVER";
    public static final String EVENT_CANCEL = "CANCEL";
    public static final String EVENT_EXPIRE = "EXPIRE";
    public static final String ACTOR_SYSTEM = "SYSTEM";

    private final DynamoDbClient dynamoDbClient;
    private final DynamoDbProperties properties;
    private final ClaimRepository claimRepository;
    private final ShelterRepository shelterRepository;
    private final ShelterRequestRepository shelterRequestRepository;
    private final StockLedgerRepository stockLedgerRepository;

    public ClaimTransactionService(
            DynamoDbClient dynamoDbClient,
            DynamoDbProperties properties,
            ClaimRepository claimRepository,
            ShelterRepository shelterRepository,
            ShelterRequestRepository shelterRequestRepository,
            StockLedgerRepository stockLedgerRepository) {
        this.dynamoDbClient = dynamoDbClient;
        this.properties = properties;
        this.claimRepository = claimRepository;
        this.shelterRepository = shelterRepository;
        this.shelterRequestRepository = shelterRequestRepository;
        this.stockLedgerRepository = stockLedgerRepository;
    }

    /**
     * Atomically creates a {@code CLAIMED} claim using deterministic ID + request-hash idempotency.
     */
    public Claim createClaim(
            String volunteerId,
            String cpId,
            String shelterId,
            String itemType,
            Integer qty,
            String idempotencyKey,
            Long expectedRequestVersion) {
        String normVolunteerId = requireNonBlank(volunteerId, "volunteerId");
        String normCpId = requireNonBlank(cpId, "cpId");
        String normShelterId = requireNonBlank(shelterId, "shelterId");
        String normItemType = requireNonBlank(itemType, "itemType");
        String normIdempotencyKey = requireNonBlank(idempotencyKey, "idempotencyKey");
        if (qty == null || qty <= 0) {
            throw new IllegalArgumentException("Claim quantity must be greater than zero");
        }
        if (expectedRequestVersion == null || expectedRequestVersion <= 0) {
            throw new IllegalArgumentException("expectedRequestVersion must be greater than zero");
        }

        String claimId = generateClaimId(normVolunteerId, normIdempotencyKey);
        String requestHash = generateRequestHash(normCpId, normShelterId, normItemType, qty);
        Instant now = Instant.now();
        String nowIso = now.toString();
        long expiresAt = now.getEpochSecond() + properties.getDynamodb().getClaimExpirySeconds();
        String shelterItemKey = Claim.buildShelterItemKey(normShelterId, normItemType);
        String createdAtClaimId = Claim.buildCreatedAtClaimId(nowIso, claimId);
        String statusCreatedAtClaimId =
                Claim.buildStatusCreatedAtClaimId(ClaimStatus.CLAIMED, nowIso, claimId);
        String activeExpiryPk = Claim.computeActiveExpiryPk(claimId, ClaimStatus.CLAIMED);

        // 1. Put Claim
        Map<String, AttributeValue> claimItem = new HashMap<>();
        claimItem.put("claimId", AttributeValue.fromS(claimId));
        claimItem.put("volunteerId", AttributeValue.fromS(normVolunteerId));
        claimItem.put("cpId", AttributeValue.fromS(normCpId));
        claimItem.put("shelterId", AttributeValue.fromS(normShelterId));
        claimItem.put("itemType", AttributeValue.fromS(normItemType));
        claimItem.put("qty", AttributeValue.fromN(String.valueOf(qty)));
        claimItem.put("status", AttributeValue.fromS(ClaimStatus.CLAIMED.name()));
        claimItem.put("requestVersion", AttributeValue.fromN(String.valueOf(expectedRequestVersion)));
        claimItem.put("idempotencyKey", AttributeValue.fromS(normIdempotencyKey));
        claimItem.put("requestHash", AttributeValue.fromS(requestHash));
        claimItem.put("shelterItemKey", AttributeValue.fromS(shelterItemKey));
        claimItem.put("createdAt", AttributeValue.fromS(nowIso));
        claimItem.put("createdAtClaimId", AttributeValue.fromS(createdAtClaimId));
        claimItem.put("updatedAt", AttributeValue.fromS(nowIso));
        claimItem.put("expiresAt", AttributeValue.fromN(String.valueOf(expiresAt)));
        claimItem.put("activeExpiryPk", AttributeValue.fromS(activeExpiryPk));
        claimItem.put("statusCreatedAtClaimId", AttributeValue.fromS(statusCreatedAtClaimId));

        Put claimPut = Put.builder()
                .tableName(properties.getDynamodb().getTables().getClaims())
                .item(claimItem)
                .conditionExpression("attribute_not_exists(claimId)")
                .build();

        // 2. Update Stock: available -= qty, reserved += qty
        Map<String, AttributeValue> stockValues = new HashMap<>();
        stockValues.put(":qty", AttributeValue.fromN(String.valueOf(qty)));
        stockValues.put(":zero", AttributeValue.fromN("0"));
        stockValues.put(":now", AttributeValue.fromS(nowIso));

        Update stockUpdate = Update.builder()
                .tableName(properties.getDynamodb().getTables().getStock())
                .key(stockKey(normCpId, normItemType))
                .conditionExpression("available >= :qty")
                .updateExpression(
                        "SET available = available - :qty, "
                                + "reserved = if_not_exists(reserved, :zero) + :qty, "
                                + "updatedAt = :now"
                )
                .expressionAttributeValues(stockValues)
                .build();

        // 3. Update ShelterRequest: inTransit += qty, remainingNeed -= qty (do NOT bump version)
        Map<String, AttributeValue> reqValues = new HashMap<>();
        reqValues.put(":expectedRequestVersion", AttributeValue.fromN(String.valueOf(expectedRequestVersion)));
        reqValues.put(":openStatus", AttributeValue.fromS(ShelterRequest.STATUS_OPEN));
        reqValues.put(":qty", AttributeValue.fromN(String.valueOf(qty)));
        reqValues.put(":zero", AttributeValue.fromN("0"));
        reqValues.put(":now", AttributeValue.fromS(nowIso));

        Update shelterReqUpdate = Update.builder()
                .tableName(properties.getDynamodb().getTables().getShelterRequests())
                .key(shelterRequestKey(normShelterId, normItemType))
                .conditionExpression(
                        "version = :expectedRequestVersion AND #status = :openStatus "
                                + "AND remainingNeed >= :qty"
                )
                .updateExpression(
                        "SET inTransit = if_not_exists(inTransit, :zero) + :qty, "
                                + "remainingNeed = remainingNeed - :qty, "
                                + "updatedAt = :now"
                )
                .expressionAttributeNames(Collections.singletonMap("#status", "status"))
                .expressionAttributeValues(reqValues)
                .build();

        // 4. Put StockLedgerEntry: RESERVE#<claimId>
        Put ledgerPut = buildLedgerPut(
                normCpId,
                EVENT_RESERVE,
                claimId,
                normItemType,
                qty,
                normVolunteerId,
                claimId,
                normShelterId,
                nowIso
        );

        TransactWriteItemsRequest txRequest = TransactWriteItemsRequest.builder()
                .transactItems(Arrays.asList(
                        TransactWriteItem.builder().put(claimPut).build(),
                        TransactWriteItem.builder().update(stockUpdate).build(),
                        TransactWriteItem.builder().update(shelterReqUpdate).build(),
                        TransactWriteItem.builder().put(ledgerPut).build()
                ))
                .build();

        try {
            dynamoDbClient.transactWriteItems(txRequest);
        } catch (TransactionCanceledException ex) {
            return handleCreateClaimCancellation(claimId, requestHash, ex);
        }

        Claim created = new Claim();
        created.setClaimId(claimId);
        created.setVolunteerId(normVolunteerId);
        created.setCpId(normCpId);
        created.setShelterId(normShelterId);
        created.setItemType(normItemType);
        created.setQty(qty);
        created.setStatus(ClaimStatus.CLAIMED);
        created.setPreviousStatus(null);
        created.setRequestVersion(expectedRequestVersion);
        created.setIdempotencyKey(normIdempotencyKey);
        created.setRequestHash(requestHash);
        created.setShelterItemKey(shelterItemKey);
        created.setCreatedAt(nowIso);
        created.setCreatedAtClaimId(createdAtClaimId);
        created.setUpdatedAt(nowIso);
        created.setExpiresAt(expiresAt);
        created.setActiveExpiryPk(activeExpiryPk);
        created.setStatusCreatedAtClaimId(statusCreatedAtClaimId);
        return created;
    }

    /**
     * Transitions a {@code CLAIMED} claim to {@code PICKED_UP} and removes {@code activeExpiryPk}.
     */
    public Claim pickupClaim(String claimId, String volunteerId) {
        String normClaimId = requireNonBlank(claimId, "claimId");
        String normVolunteerId = requireNonBlank(volunteerId, "volunteerId");

        Claim existing = requireClaim(normClaimId);
        requireOwnership(existing, normVolunteerId);
        if (existing.getStatus() != ClaimStatus.CLAIMED) {
            throw new InvalidClaimStateException(
                    "Only CLAIMED claims can be picked up; current status is " + existing.getStatus());
        }

        Instant now = Instant.now();
        long nowEpoch = now.getEpochSecond();
        if (existing.getExpiresAt() != null && existing.getExpiresAt() <= nowEpoch) {
            throw new InvalidClaimStateException("Claim " + normClaimId + " has expired");
        }

        String nowIso = now.toString();
        String newStatusCreatedAtClaimId = Claim.buildStatusCreatedAtClaimId(
                ClaimStatus.PICKED_UP, existing.getCreatedAt(), normClaimId
        );

        Map<String, AttributeValue> values = new HashMap<>();
        values.put(":claimed", AttributeValue.fromS(ClaimStatus.CLAIMED.name()));
        values.put(":pickedUp", AttributeValue.fromS(ClaimStatus.PICKED_UP.name()));
        values.put(":volunteerId", AttributeValue.fromS(normVolunteerId));
        values.put(":nowEpoch", AttributeValue.fromN(String.valueOf(nowEpoch)));
        values.put(":now", AttributeValue.fromS(nowIso));
        values.put(":statusCreatedAtClaimId", AttributeValue.fromS(newStatusCreatedAtClaimId));

        UpdateItemRequest updateRequest = UpdateItemRequest.builder()
                .tableName(properties.getDynamodb().getTables().getClaims())
                .key(Collections.singletonMap("claimId", AttributeValue.fromS(normClaimId)))
                .conditionExpression(
                        "#status = :claimed AND volunteerId = :volunteerId AND expiresAt > :nowEpoch"
                )
                .updateExpression(
                        "SET #status = :pickedUp, pickedUpAt = :now, updatedAt = :now, "
                                + "statusCreatedAtClaimId = :statusCreatedAtClaimId "
                                + "REMOVE activeExpiryPk"
                )
                .expressionAttributeNames(Collections.singletonMap("#status", "status"))
                .expressionAttributeValues(values)
                .build();

        try {
            dynamoDbClient.updateItem(updateRequest);
        } catch (ConditionalCheckFailedException ex) {
            throw new InvalidClaimStateException(
                    "Claim " + normClaimId + " can no longer be picked up", ex);
        }

        existing.setStatus(ClaimStatus.PICKED_UP);
        existing.setPickedUpAt(nowIso);
        existing.setUpdatedAt(nowIso);
        existing.setStatusCreatedAtClaimId(newStatusCreatedAtClaimId);
        existing.setActiveExpiryPk(null);
        return existing;
    }

    /**
     * Atomically transitions a {@code PICKED_UP} claim to {@code DELIVERED}, moves stock from
     * {@code reserved} to {@code delivered}, updates {@code ShelterRequest} fulfillment, and
     * writes a {@code DELIVER} ledger entry.
     */
    public Claim deliverClaim(String claimId, String actorId) {
        String normClaimId = requireNonBlank(claimId, "claimId");
        String normActorId = requireNonBlank(actorId, "actorId");

        Claim existing = requireClaim(normClaimId);
        requireOwnership(existing, normActorId);

        if (existing.getStatus() == ClaimStatus.DELIVERED) {
            return returnIfLedgerRecorded(
                    existing, EVENT_DELIVER, "Claim " + normClaimId + " is already delivered");
        }
        if (existing.getStatus() != ClaimStatus.PICKED_UP) {
            throw new InvalidClaimStateException(
                    "Only PICKED_UP claims can be delivered; current status is " + existing.getStatus());
        }

        int maxAttempts = 3; // initial attempt + max 2 retries for ShelterRequest contention
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            ShelterRequest shelterReq = shelterRequestRepository
                    .findByIdConsistent(existing.getShelterId(), existing.getItemType())
                    .orElseThrow(() -> new ResourceNotFoundException(
                            "Shelter request not found for " + existing.getShelterItemKey()));

            int qty = existing.getQty();
            int needed = shelterReq.getNeeded() != null ? shelterReq.getNeeded() : 0;
            int currentFulfilled = shelterReq.getFulfilled() != null ? shelterReq.getFulfilled() : 0;
            String currentReqStatus = shelterReq.getStatus();

            int newFulfilled = currentFulfilled + qty;
            int newUnfulfilled = needed - newFulfilled;
            String newReqStatus = ShelterRequestService.resolveStatus(currentReqStatus, needed, newFulfilled);

            String nowIso = Instant.now().toString();
            String newStatusCreatedAtClaimId = Claim.buildStatusCreatedAtClaimId(
                    ClaimStatus.DELIVERED, existing.getCreatedAt(), normClaimId
            );

            // 1. Update Claim
            Map<String, AttributeValue> claimValues = new HashMap<>();
            claimValues.put(":pickedUp", AttributeValue.fromS(ClaimStatus.PICKED_UP.name()));
            claimValues.put(":delivered", AttributeValue.fromS(ClaimStatus.DELIVERED.name()));
            claimValues.put(":volunteerId", AttributeValue.fromS(normActorId));
            claimValues.put(":now", AttributeValue.fromS(nowIso));
            claimValues.put(":statusCreatedAtClaimId", AttributeValue.fromS(newStatusCreatedAtClaimId));

            Update claimUpdate = Update.builder()
                    .tableName(properties.getDynamodb().getTables().getClaims())
                    .key(Collections.singletonMap("claimId", AttributeValue.fromS(normClaimId)))
                    .conditionExpression("#status = :pickedUp AND volunteerId = :volunteerId")
                    .updateExpression(
                            "SET #status = :delivered, deliveredAt = :now, updatedAt = :now, "
                                    + "statusCreatedAtClaimId = :statusCreatedAtClaimId "
                                    + "REMOVE activeExpiryPk"
                    )
                    .expressionAttributeNames(Collections.singletonMap("#status", "status"))
                    .expressionAttributeValues(claimValues)
                    .build();

            // 2. Update Stock: reserved -= qty, delivered += qty
            Map<String, AttributeValue> stockValues = new HashMap<>();
            stockValues.put(":qty", AttributeValue.fromN(String.valueOf(qty)));
            stockValues.put(":zero", AttributeValue.fromN("0"));
            stockValues.put(":now", AttributeValue.fromS(nowIso));

            Update stockUpdate = Update.builder()
                    .tableName(properties.getDynamodb().getTables().getStock())
                    .key(stockKey(existing.getCpId(), existing.getItemType()))
                    .conditionExpression("reserved >= :qty")
                    .updateExpression(
                            "SET reserved = reserved - :qty, "
                                    + "delivered = if_not_exists(delivered, :zero) + :qty, "
                                    + "updatedAt = :now"
                    )
                    .expressionAttributeValues(stockValues)
                    .build();

            // 3. Update ShelterRequest: inTransit -= qty, fulfilled += qty, unfulfilled, status
            Map<String, AttributeValue> reqValues = new HashMap<>();
            reqValues.put(":qty", AttributeValue.fromN(String.valueOf(qty)));
            reqValues.put(":expectedFulfilled", AttributeValue.fromN(String.valueOf(currentFulfilled)));
            reqValues.put(":expectedNeeded", AttributeValue.fromN(String.valueOf(needed)));
            reqValues.put(":expectedStatus", AttributeValue.fromS(currentReqStatus));
            reqValues.put(":newUnfulfilled", AttributeValue.fromN(String.valueOf(newUnfulfilled)));
            reqValues.put(":newStatus", AttributeValue.fromS(newReqStatus));
            reqValues.put(":now", AttributeValue.fromS(nowIso));

            Update reqUpdate = Update.builder()
                    .tableName(properties.getDynamodb().getTables().getShelterRequests())
                    .key(shelterRequestKey(existing.getShelterId(), existing.getItemType()))
                    .conditionExpression(
                            "inTransit >= :qty AND fulfilled = :expectedFulfilled "
                                    + "AND needed = :expectedNeeded AND #status = :expectedStatus"
                    )
                    .updateExpression(
                            "SET inTransit = inTransit - :qty, fulfilled = fulfilled + :qty, "
                                    + "unfulfilled = :newUnfulfilled, #status = :newStatus, "
                                    + "updatedAt = :now"
                    )
                    .expressionAttributeNames(Collections.singletonMap("#status", "status"))
                    .expressionAttributeValues(reqValues)
                    .build();

            // 4. Put StockLedgerEntry: DELIVER#<claimId>
            Put ledgerPut = buildLedgerPut(
                    existing.getCpId(),
                    EVENT_DELIVER,
                    normClaimId,
                    existing.getItemType(),
                    qty,
                    normActorId,
                    normClaimId,
                    existing.getShelterId(),
                    nowIso
            );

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
                existing.setStatus(ClaimStatus.DELIVERED);
                existing.setDeliveredAt(nowIso);
                existing.setUpdatedAt(nowIso);
                existing.setStatusCreatedAtClaimId(newStatusCreatedAtClaimId);
                existing.setActiveExpiryPk(null);
                return existing;
            } catch (TransactionCanceledException ex) {
                if (attempt < maxAttempts && isOnlyShelterRequestConflict(ex.cancellationReasons())) {
                    continue;
                }
                return handleTransitionCancellation(
                        normClaimId, existing.getCpId(), EVENT_DELIVER, ClaimStatus.DELIVERED, ex);
            }
        }
        throw new ConflictException("Deliver transaction failed after retries for " + normClaimId);
    }

    /**
     * Atomically cancels a {@code CLAIMED} claim, releases reserved stock back to {@code available},
     * restores {@code ShelterRequest} quantities, and writes a {@code CANCEL} ledger entry.
     */
    public Claim cancelClaim(String claimId, String volunteerId) {
        String normClaimId = requireNonBlank(claimId, "claimId");
        String normVolunteerId = requireNonBlank(volunteerId, "volunteerId");

        Claim existing = requireClaim(normClaimId);
        requireOwnership(existing, normVolunteerId);

        if (existing.getStatus() == ClaimStatus.CANCELLED) {
            return returnIfLedgerRecorded(
                    existing, EVENT_CANCEL, "Claim " + normClaimId + " is already cancelled");
        }
        if (existing.getStatus() != ClaimStatus.CLAIMED) {
            throw new InvalidClaimStateException(
                    "Only CLAIMED claims can be cancelled; current status is " + existing.getStatus());
        }

        int maxAttempts = 3; // initial attempt + max 2 retries for ShelterRequest contention
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            ShelterRequest shelterReq = shelterRequestRepository
                    .findByIdConsistent(existing.getShelterId(), existing.getItemType())
                    .orElseThrow(() -> new ResourceNotFoundException(
                            "Shelter request not found for " + existing.getShelterItemKey()));

            int qty = existing.getQty();
            int needed = shelterReq.getNeeded() != null ? shelterReq.getNeeded() : 0;
            int fulfilled = shelterReq.getFulfilled() != null ? shelterReq.getFulfilled() : 0;
            String currentReqStatus = shelterReq.getStatus();
            String newReqStatus = ShelterRequestService.resolveStatus(currentReqStatus, needed, fulfilled);

            String nowIso = Instant.now().toString();
            String newStatusCreatedAtClaimId = Claim.buildStatusCreatedAtClaimId(
                    ClaimStatus.CANCELLED, existing.getCreatedAt(), normClaimId
            );

            // 1. Update Claim
            Map<String, AttributeValue> claimValues = new HashMap<>();
            claimValues.put(":claimed", AttributeValue.fromS(ClaimStatus.CLAIMED.name()));
            claimValues.put(":cancelled", AttributeValue.fromS(ClaimStatus.CANCELLED.name()));
            claimValues.put(":volunteerId", AttributeValue.fromS(normVolunteerId));
            claimValues.put(":now", AttributeValue.fromS(nowIso));
            claimValues.put(":statusCreatedAtClaimId", AttributeValue.fromS(newStatusCreatedAtClaimId));

            Update claimUpdate = Update.builder()
                    .tableName(properties.getDynamodb().getTables().getClaims())
                    .key(Collections.singletonMap("claimId", AttributeValue.fromS(normClaimId)))
                    .conditionExpression("#status = :claimed AND volunteerId = :volunteerId")
                    .updateExpression(
                            "SET #status = :cancelled, updatedAt = :now, "
                                    + "statusCreatedAtClaimId = :statusCreatedAtClaimId "
                                    + "REMOVE activeExpiryPk"
                    )
                    .expressionAttributeNames(Collections.singletonMap("#status", "status"))
                    .expressionAttributeValues(claimValues)
                    .build();

            // 2. Update Stock: reserved -= qty, available += qty
            Map<String, AttributeValue> stockValues = new HashMap<>();
            stockValues.put(":qty", AttributeValue.fromN(String.valueOf(qty)));
            stockValues.put(":now", AttributeValue.fromS(nowIso));

            Update stockUpdate = Update.builder()
                    .tableName(properties.getDynamodb().getTables().getStock())
                    .key(stockKey(existing.getCpId(), existing.getItemType()))
                    .conditionExpression("reserved >= :qty")
                    .updateExpression(
                            "SET reserved = reserved - :qty, available = available + :qty, updatedAt = :now"
                    )
                    .expressionAttributeValues(stockValues)
                    .build();

            // 3. Update ShelterRequest: inTransit -= qty, remainingNeed += qty, status preserved/recalculated
            Map<String, AttributeValue> reqValues = new HashMap<>();
            reqValues.put(":qty", AttributeValue.fromN(String.valueOf(qty)));
            reqValues.put(":expectedFulfilled", AttributeValue.fromN(String.valueOf(fulfilled)));
            reqValues.put(":expectedNeeded", AttributeValue.fromN(String.valueOf(needed)));
            reqValues.put(":expectedStatus", AttributeValue.fromS(currentReqStatus));
            reqValues.put(":newStatus", AttributeValue.fromS(newReqStatus));
            reqValues.put(":now", AttributeValue.fromS(nowIso));

            Update reqUpdate = Update.builder()
                    .tableName(properties.getDynamodb().getTables().getShelterRequests())
                    .key(shelterRequestKey(existing.getShelterId(), existing.getItemType()))
                    .conditionExpression(
                            "inTransit >= :qty AND fulfilled = :expectedFulfilled "
                                    + "AND needed = :expectedNeeded AND #status = :expectedStatus"
                    )
                    .updateExpression(
                            "SET inTransit = inTransit - :qty, remainingNeed = remainingNeed + :qty, "
                                    + "#status = :newStatus, updatedAt = :now"
                    )
                    .expressionAttributeNames(Collections.singletonMap("#status", "status"))
                    .expressionAttributeValues(reqValues)
                    .build();

            // 4. Put StockLedgerEntry: CANCEL#<claimId>
            Put ledgerPut = buildLedgerPut(
                    existing.getCpId(),
                    EVENT_CANCEL,
                    normClaimId,
                    existing.getItemType(),
                    qty,
                    normVolunteerId,
                    normClaimId,
                    existing.getShelterId(),
                    nowIso
            );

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
                existing.setStatus(ClaimStatus.CANCELLED);
                existing.setUpdatedAt(nowIso);
                existing.setStatusCreatedAtClaimId(newStatusCreatedAtClaimId);
                existing.setActiveExpiryPk(null);
                return existing;
            } catch (TransactionCanceledException ex) {
                if (attempt < maxAttempts && isOnlyShelterRequestConflict(ex.cancellationReasons())) {
                    continue;
                }
                return handleTransitionCancellation(
                        normClaimId, existing.getCpId(), EVENT_CANCEL, ClaimStatus.CANCELLED, ex);
            }
        }
        throw new ConflictException("Cancel transaction failed after retries for " + normClaimId);
    }

    /**
     * Atomically reroutes a {@code CLAIMED}, {@code PICKED_UP}, or {@code NEEDS_REVIEW} claim
     * to a new shelter. Restores {@code previousStatus} (and {@code activeExpiryPk} if
     * {@code CLAIMED} and not yet expired); if {@code CLAIMED} has already passed {@code expiresAt},
     * expires the claim and releases stock/shelter reservations atomically instead.
     */
    public Claim rerouteClaim(String claimId, String newShelterId, String volunteerId) {
        String normClaimId = requireNonBlank(claimId, "claimId");
        String normNewShelterId = requireNonBlank(newShelterId, "newShelterId");
        String normVolunteerId = requireNonBlank(volunteerId, "volunteerId");

        Claim existing = requireClaim(normClaimId);
        requireOwnership(existing, normVolunteerId);

        ClaimStatus currentStatus = existing.getStatus();
        if (currentStatus != ClaimStatus.CLAIMED
                && currentStatus != ClaimStatus.PICKED_UP
                && currentStatus != ClaimStatus.NEEDS_REVIEW) {
            throw new InvalidClaimStateException(
                    "Only CLAIMED, PICKED_UP, or NEEDS_REVIEW claims can be rerouted; current status is "
                            + currentStatus);
        }

        if (normNewShelterId.equals(existing.getShelterId())) {
            throw new IllegalArgumentException(
                    "Destination shelter must be different from current shelter");
        }

        shelterRepository.findById(normNewShelterId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Destination shelter not found: " + normNewShelterId));

        ShelterRequest newReq = shelterRequestRepository
                .findById(normNewShelterId, existing.getItemType())
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Destination shelter request not found for "
                                + normNewShelterId + "#" + existing.getItemType()));

        int qty = existing.getQty();
        if (!ShelterRequest.STATUS_OPEN.equals(newReq.getStatus())) {
            throw new ConflictException(
                    "Destination shelter request is not OPEN: " + newReq.getStatus());
        }
        if (newReq.getRemainingNeed() == null || newReq.getRemainingNeed() < qty) {
            throw new ConflictException(
                    "Destination shelter request has insufficient remainingNeed");
        }

        long nowEpoch = Instant.now().getEpochSecond();
        ClaimStatus targetStatus = currentStatus;
        if (currentStatus == ClaimStatus.NEEDS_REVIEW) {
            ClaimStatus prev = existing.getPreviousStatus();
            if (prev != ClaimStatus.CLAIMED && prev != ClaimStatus.PICKED_UP) {
                throw new InvalidClaimStateException(
                        "NEEDS_REVIEW claim is missing valid previousStatus");
            }
            if (prev == ClaimStatus.CLAIMED
                    && existing.getExpiresAt() != null
                    && existing.getExpiresAt() <= nowEpoch) {
                return expireNeedsReviewClaim(existing, nowEpoch);
            }
            targetStatus = prev;
        }

        ShelterRequest oldReq = shelterRequestRepository
                .findById(existing.getShelterId(), existing.getItemType())
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Current shelter request not found for " + existing.getShelterItemKey()));

        int oldNeeded = oldReq.getNeeded() != null ? oldReq.getNeeded() : 0;
        int oldFulfilled = oldReq.getFulfilled() != null ? oldReq.getFulfilled() : 0;
        String oldReqStatus = oldReq.getStatus();
        String newOldReqStatus = ShelterRequestService.resolveStatus(oldReqStatus, oldNeeded, oldFulfilled);
        long newReqVersion = newReq.getVersion() != null ? newReq.getVersion() : 1L;

        String nowIso = Instant.ofEpochSecond(nowEpoch).toString();
        String newShelterItemKey = Claim.buildShelterItemKey(normNewShelterId, existing.getItemType());
        String newStatusCreatedAtClaimId = Claim.buildStatusCreatedAtClaimId(
                targetStatus, existing.getCreatedAt(), normClaimId
        );
        String restoredActiveExpiryPk = Claim.computeActiveExpiryPk(normClaimId, targetStatus);

        // 1. Update Claim
        Map<String, AttributeValue> claimValues = new HashMap<>();
        claimValues.put(":currentStatus", AttributeValue.fromS(currentStatus.name()));
        claimValues.put(":targetStatus", AttributeValue.fromS(targetStatus.name()));
        claimValues.put(":volunteerId", AttributeValue.fromS(normVolunteerId));
        claimValues.put(":oldShelterId", AttributeValue.fromS(existing.getShelterId()));
        claimValues.put(":newShelterId", AttributeValue.fromS(normNewShelterId));
        claimValues.put(":newShelterItemKey", AttributeValue.fromS(newShelterItemKey));
        claimValues.put(":newReqVersion", AttributeValue.fromN(String.valueOf(newReqVersion)));
        claimValues.put(":nowIso", AttributeValue.fromS(nowIso));
        claimValues.put(":newStatusCreatedAtClaimId", AttributeValue.fromS(newStatusCreatedAtClaimId));

        String claimUpdateExpr = "SET #status = :targetStatus, shelterId = :newShelterId, "
                + "shelterItemKey = :newShelterItemKey, requestVersion = :newReqVersion, "
                + "updatedAt = :nowIso, statusCreatedAtClaimId = :newStatusCreatedAtClaimId";
        String claimConditionExpr = "#status = :currentStatus AND volunteerId = :volunteerId "
                + "AND shelterId = :oldShelterId";
        if (restoredActiveExpiryPk != null) {
            claimValues.put(":activeExpiryPk", AttributeValue.fromS(restoredActiveExpiryPk));
            claimValues.put(":nowEpoch", AttributeValue.fromN(String.valueOf(nowEpoch)));
            claimConditionExpr += " AND expiresAt > :nowEpoch";
            claimUpdateExpr += ", activeExpiryPk = :activeExpiryPk REMOVE previousStatus, rerouteSuggestion";
        } else {
            claimUpdateExpr += " REMOVE previousStatus, rerouteSuggestion, activeExpiryPk";
        }

        Update claimUpdate = Update.builder()
                .tableName(properties.getDynamodb().getTables().getClaims())
                .key(Collections.singletonMap("claimId", AttributeValue.fromS(normClaimId)))
                .conditionExpression(claimConditionExpr)
                .updateExpression(claimUpdateExpr)
                .expressionAttributeNames(Collections.singletonMap("#status", "status"))
                .expressionAttributeValues(claimValues)
                .build();

        // 2. Update OLD ShelterRequest: inTransit -= qty, remainingNeed += qty
        Map<String, AttributeValue> oldReqValues = new HashMap<>();
        oldReqValues.put(":qty", AttributeValue.fromN(String.valueOf(qty)));
        oldReqValues.put(":oldFulfilled", AttributeValue.fromN(String.valueOf(oldFulfilled)));
        oldReqValues.put(":oldNeeded", AttributeValue.fromN(String.valueOf(oldNeeded)));
        oldReqValues.put(":oldStatus", AttributeValue.fromS(oldReqStatus));
        oldReqValues.put(":newOldStatus", AttributeValue.fromS(newOldReqStatus));
        oldReqValues.put(":nowIso", AttributeValue.fromS(nowIso));

        Update oldReqUpdate = Update.builder()
                .tableName(properties.getDynamodb().getTables().getShelterRequests())
                .key(shelterRequestKey(existing.getShelterId(), existing.getItemType()))
                .conditionExpression(
                        "inTransit >= :qty AND fulfilled = :oldFulfilled "
                                + "AND needed = :oldNeeded AND #status = :oldStatus"
                )
                .updateExpression(
                        "SET inTransit = inTransit - :qty, remainingNeed = remainingNeed + :qty, "
                                + "#status = :newOldStatus, updatedAt = :nowIso"
                )
                .expressionAttributeNames(Collections.singletonMap("#status", "status"))
                .expressionAttributeValues(oldReqValues)
                .build();

        // 3. Update NEW ShelterRequest: inTransit += qty, remainingNeed -= qty
        Map<String, AttributeValue> newReqValues = new HashMap<>();
        newReqValues.put(":newReqVersion", AttributeValue.fromN(String.valueOf(newReqVersion)));
        newReqValues.put(":openStatus", AttributeValue.fromS(ShelterRequest.STATUS_OPEN));
        newReqValues.put(":qty", AttributeValue.fromN(String.valueOf(qty)));
        newReqValues.put(":zero", AttributeValue.fromN("0"));
        newReqValues.put(":nowIso", AttributeValue.fromS(nowIso));

        Update newReqUpdate = Update.builder()
                .tableName(properties.getDynamodb().getTables().getShelterRequests())
                .key(shelterRequestKey(normNewShelterId, existing.getItemType()))
                .conditionExpression(
                        "version = :newReqVersion AND #status = :openStatus AND remainingNeed >= :qty"
                )
                .updateExpression(
                        "SET inTransit = if_not_exists(inTransit, :zero) + :qty, "
                                + "remainingNeed = remainingNeed - :qty, updatedAt = :nowIso"
                )
                .expressionAttributeNames(Collections.singletonMap("#status", "status"))
                .expressionAttributeValues(newReqValues)
                .build();

        TransactWriteItemsRequest txRequest = TransactWriteItemsRequest.builder()
                .transactItems(Arrays.asList(
                        TransactWriteItem.builder().update(claimUpdate).build(),
                        TransactWriteItem.builder().update(oldReqUpdate).build(),
                        TransactWriteItem.builder().update(newReqUpdate).build()
                ))
                .build();

        try {
            dynamoDbClient.transactWriteItems(txRequest);
        } catch (TransactionCanceledException ex) {
            List<CancellationReason> reasons = ex.cancellationReasons();
            if (isConditionalFailed(reasons, 0)) {
                Claim latest = claimRepository.findById(normClaimId).orElse(null);
                if (latest != null
                        && normNewShelterId.equals(latest.getShelterId())
                        && latest.getStatus() != ClaimStatus.NEEDS_REVIEW) {
                    return latest;
                }
                if (latest != null
                        && latest.getStatus() == ClaimStatus.NEEDS_REVIEW
                        && latest.getPreviousStatus() == ClaimStatus.CLAIMED
                        && latest.getExpiresAt() != null
                        && latest.getExpiresAt() <= Instant.now().getEpochSecond()) {
                    return expireNeedsReviewClaim(latest, Instant.now().getEpochSecond());
                }
                throw new InvalidClaimStateException(
                        "Claim " + normClaimId + " changed concurrently and cannot be rerouted", ex);
            }
            if (isConditionalFailed(reasons, 1) || isConditionalFailed(reasons, 2)) {
                throw new ConflictException(
                        "Reroute failed due to stale destination request, insufficient remainingNeed, "
                                + "or concurrent shelter modification",
                        ex);
            }
            throw new ConflictException("Reroute transaction failed", ex);
        }

        existing.setStatus(targetStatus);
        existing.setPreviousStatus(null);
        existing.setRerouteSuggestion(null);
        existing.setShelterId(normNewShelterId);
        existing.setShelterItemKey(newShelterItemKey);
        existing.setRequestVersion(newReqVersion);
        existing.setUpdatedAt(nowIso);
        existing.setStatusCreatedAtClaimId(newStatusCreatedAtClaimId);
        existing.setActiveExpiryPk(restoredActiveExpiryPk);
        return existing;
    }

    private Claim expireNeedsReviewClaim(Claim claim, long nowEpoch) {
        String claimId = claim.getClaimId();
        ShelterRequest oldReq = shelterRequestRepository
                .findById(claim.getShelterId(), claim.getItemType())
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Current shelter request not found for " + claim.getShelterItemKey()));

        int qty = claim.getQty();
        int needed = oldReq.getNeeded() != null ? oldReq.getNeeded() : 0;
        int fulfilled = oldReq.getFulfilled() != null ? oldReq.getFulfilled() : 0;
        String currentReqStatus = oldReq.getStatus();
        String newReqStatus = ShelterRequestService.resolveStatus(currentReqStatus, needed, fulfilled);

        String nowIso = Instant.ofEpochSecond(nowEpoch).toString();
        String newStatusCreatedAtClaimId = Claim.buildStatusCreatedAtClaimId(
                ClaimStatus.EXPIRED, claim.getCreatedAt(), claimId
        );

        Map<String, AttributeValue> claimValues = new HashMap<>();
        claimValues.put(":needsReview", AttributeValue.fromS(ClaimStatus.NEEDS_REVIEW.name()));
        claimValues.put(":expired", AttributeValue.fromS(ClaimStatus.EXPIRED.name()));
        claimValues.put(":nowEpoch", AttributeValue.fromN(String.valueOf(nowEpoch)));
        claimValues.put(":nowIso", AttributeValue.fromS(nowIso));
        claimValues.put(":statusCreatedAtClaimId", AttributeValue.fromS(newStatusCreatedAtClaimId));

        Update claimUpdate = Update.builder()
                .tableName(properties.getDynamodb().getTables().getClaims())
                .key(Collections.singletonMap("claimId", AttributeValue.fromS(claimId)))
                .conditionExpression("#status = :needsReview AND expiresAt <= :nowEpoch")
                .updateExpression(
                        "SET #status = :expired, updatedAt = :nowIso, "
                                + "statusCreatedAtClaimId = :statusCreatedAtClaimId "
                                + "REMOVE activeExpiryPk, previousStatus, rerouteSuggestion"
                )
                .expressionAttributeNames(Collections.singletonMap("#status", "status"))
                .expressionAttributeValues(claimValues)
                .build();

        Map<String, AttributeValue> stockValues = new HashMap<>();
        stockValues.put(":qty", AttributeValue.fromN(String.valueOf(qty)));
        stockValues.put(":nowIso", AttributeValue.fromS(nowIso));

        Update stockUpdate = Update.builder()
                .tableName(properties.getDynamodb().getTables().getStock())
                .key(stockKey(claim.getCpId(), claim.getItemType()))
                .conditionExpression("reserved >= :qty")
                .updateExpression(
                        "SET reserved = reserved - :qty, available = available + :qty, updatedAt = :nowIso"
                )
                .expressionAttributeValues(stockValues)
                .build();

        Map<String, AttributeValue> reqValues = new HashMap<>();
        reqValues.put(":qty", AttributeValue.fromN(String.valueOf(qty)));
        reqValues.put(":expectedFulfilled", AttributeValue.fromN(String.valueOf(fulfilled)));
        reqValues.put(":expectedNeeded", AttributeValue.fromN(String.valueOf(needed)));
        reqValues.put(":expectedStatus", AttributeValue.fromS(currentReqStatus));
        reqValues.put(":newStatus", AttributeValue.fromS(newReqStatus));
        reqValues.put(":nowIso", AttributeValue.fromS(nowIso));

        Update reqUpdate = Update.builder()
                .tableName(properties.getDynamodb().getTables().getShelterRequests())
                .key(shelterRequestKey(claim.getShelterId(), claim.getItemType()))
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

        Put ledgerPut = buildLedgerPut(
                claim.getCpId(),
                EVENT_EXPIRE,
                claimId,
                claim.getItemType(),
                qty,
                ACTOR_SYSTEM,
                claimId,
                claim.getShelterId(),
                nowIso
        );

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
        } catch (TransactionCanceledException ex) {
            return handleTransitionCancellation(
                    claimId, claim.getCpId(), EVENT_EXPIRE, ClaimStatus.EXPIRED, ex);
        }

        claim.setStatus(ClaimStatus.EXPIRED);
        claim.setPreviousStatus(null);
        claim.setRerouteSuggestion(null);
        claim.setActiveExpiryPk(null);
        claim.setUpdatedAt(nowIso);
        claim.setStatusCreatedAtClaimId(newStatusCreatedAtClaimId);
        return claim;
    }

    public static String generateClaimId(String volunteerId, String idempotencyKey) {
        return "clm-" + sha256Hex(volunteerId + ":" + idempotencyKey).substring(0, 16);
    }

    public static String generateRequestHash(
            String cpId,
            String shelterId,
            String itemType,
            int qty) {
        return sha256Hex(cpId + "|" + shelterId + "|" + itemType + "|" + qty);
    }

    public static String buildLedgerEventKey(String eventType, String eventId) {
        return eventType + "#" + eventId;
    }

    private Claim handleCreateClaimCancellation(
            String claimId,
            String requestHash,
            TransactionCanceledException ex) {
        List<CancellationReason> reasons = ex.cancellationReasons();
        if (isConditionalFailed(reasons, 0)) {
            Claim existing = claimRepository.findById(claimId)
                    .orElseThrow(() -> new ConflictException(
                            "Duplicate claim conflict for claimId: " + claimId, ex));
            if (requestHash.equals(existing.getRequestHash())) {
                return existing;
            }
            throw new ConflictException(
                    "Idempotency key already used with different request parameters", ex);
        }
        if (isConditionalFailed(reasons, 1)) {
            throw new InsufficientStockException(
                    "Insufficient available stock at collection point", ex);
        }
        if (isConditionalFailed(reasons, 2)) {
            throw new ConflictException(
                    "Shelter request is stale, closed, or has insufficient remaining need", ex);
        }
        if (isConditionalFailed(reasons, 3)) {
            throw new ConflictException(
                    "Stock ledger reservation already exists for claimId: " + claimId, ex);
        }
        throw new ConflictException("Claim creation transaction failed", ex);
    }

    private Claim handleTransitionCancellation(
            String claimId,
            String cpId,
            String eventType,
            ClaimStatus expectedTargetStatus,
            TransactionCanceledException ex) {
        List<CancellationReason> reasons = ex.cancellationReasons();
        if (isConditionalFailed(reasons, 3)) {
            Claim latest = claimRepository.findById(claimId).orElse(null);
            if (latest != null && latest.getStatus() == expectedTargetStatus) {
                return returnIfLedgerRecorded(
                        latest, eventType, "Claim transition conflict for " + claimId);
            }
            throw new ConflictException("Duplicate ledger event for " + claimId, ex);
        }
        if (isConditionalFailed(reasons, 0)) {
            throw new InvalidClaimStateException(
                    "Claim " + claimId + " is not in a valid state for this operation", ex);
        }
        if (isConditionalFailed(reasons, 1) || isConditionalFailed(reasons, 2)) {
            throw new ConflictException(
                    "Insufficient reserved/inTransit quantity or concurrent shelter edit", ex);
        }
        throw new ConflictException("Claim transaction failed", ex);
    }

    private Claim returnIfLedgerRecorded(Claim claim, String eventType, String errorMessage) {
        String eventKey = buildLedgerEventKey(eventType, claim.getClaimId());
        StockLedgerEntry entry = stockLedgerRepository.findById(claim.getCpId(), eventKey)
                .orElseThrow(() -> new InvalidClaimStateException(errorMessage));
        if (!eventType.equals(entry.getEventType())) {
            throw new InvalidClaimStateException(errorMessage);
        }
        return claim;
    }

    private Put buildLedgerPut(
            String cpId,
            String eventType,
            String eventId,
            String itemType,
            int qty,
            String actorId,
            String claimId,
            String shelterId,
            String createdAtIso) {
        Map<String, AttributeValue> item = new HashMap<>();
        item.put("cpId", AttributeValue.fromS(cpId));
        item.put("eventKey", AttributeValue.fromS(buildLedgerEventKey(eventType, eventId)));
        item.put("eventId", AttributeValue.fromS(eventId));
        item.put("eventType", AttributeValue.fromS(eventType));
        item.put("itemType", AttributeValue.fromS(itemType));
        item.put("qty", AttributeValue.fromN(String.valueOf(qty)));
        item.put("actorId", AttributeValue.fromS(actorId));
        item.put("claimId", AttributeValue.fromS(claimId));
        item.put("shelterId", AttributeValue.fromS(shelterId));
        item.put("createdAt", AttributeValue.fromS(createdAtIso));

        return Put.builder()
                .tableName(properties.getDynamodb().getTables().getStockLedger())
                .item(item)
                .conditionExpression("attribute_not_exists(eventKey)")
                .build();
    }

    private Map<String, AttributeValue> stockKey(String cpId, String itemType) {
        Map<String, AttributeValue> key = new HashMap<>();
        key.put("cpId", AttributeValue.fromS(cpId));
        key.put("itemType", AttributeValue.fromS(itemType));
        return key;
    }

    private Map<String, AttributeValue> shelterRequestKey(String shelterId, String itemType) {
        Map<String, AttributeValue> key = new HashMap<>();
        key.put("shelterId", AttributeValue.fromS(shelterId));
        key.put("itemType", AttributeValue.fromS(itemType));
        return key;
    }

    private Claim requireClaim(String claimId) {
        return claimRepository.findById(claimId)
                .orElseThrow(() -> new ResourceNotFoundException("Claim not found: " + claimId));
    }

    private void requireOwnership(Claim claim, String volunteerId) {
        if (!volunteerId.equals(claim.getVolunteerId())) {
            throw new ClaimOwnershipException(
                    "Volunteer " + volunteerId + " does not own claim " + claim.getClaimId());
        }
    }

    private boolean isOnlyShelterRequestConflict(List<CancellationReason> reasons) {
        return isConditionalFailed(reasons, 2)
                && !isConditionalFailed(reasons, 0)
                && !isConditionalFailed(reasons, 1)
                && !isConditionalFailed(reasons, 3);
    }

    private boolean isConditionalFailed(List<CancellationReason> reasons, int index) {
        return reasons != null
                && reasons.size() > index
                && "ConditionalCheckFailed".equals(reasons.get(index).code());
    }

    private String requireNonBlank(String value, String fieldName) {
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException(fieldName + " must not be blank");
        }
        return value.trim();
    }

    private static String sha256Hex(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }
}
