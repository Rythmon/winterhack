package com.blanketrun.service;

import com.blanketrun.config.DynamoDbProperties;
import com.blanketrun.exception.ConflictException;
import com.blanketrun.model.Claim;
import com.blanketrun.model.ClaimStatus;
import com.blanketrun.model.RerouteSuggestion;
import com.blanketrun.model.ShelterRequest;
import com.blanketrun.repository.ClaimRepository;
import com.blanketrun.repository.ShelterRequestRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.enhanced.dynamodb.model.Page;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;

/**
 * Identifies the exact excess active claims when a {@link ShelterRequest} is closed or
 * {@code remainingNeed} becomes negative, and conditionally transitions them to
 * {@link ClaimStatus#NEEDS_REVIEW} without releasing reserved stock.
 *
 * <p>Concurrency safety:
 * <ol>
 *   <li>Acquires a short-lived conditional lease ({@code reconcilingUntil} / {@code reconcileOwner})
 *       on the {@code BlanketRun_ShelterRequests} item so two workers cannot reconcile the same
 *       {@code (shelterId, itemType)} simultaneously.</li>
 *   <li>On {@link ConditionalCheckFailedException} for a candidate claim, performs a strongly
 *       consistent base-table {@code GetItem} ({@code claimRepository.findById}) so stale GSI
 *       reads of an already-{@code NEEDS_REVIEW} claim still count toward {@code remainingExcess}.</li>
 * </ol>
 */
@Service
public class ClaimReviewService {

    private static final Logger log = LoggerFactory.getLogger(ClaimReviewService.class);
    private static final int DEFAULT_PAGE_SIZE = 25;
    private static final long RECONCILE_LEASE_MILLIS = 15_000L;

    private final DynamoDbClient dynamoDbClient;
    private final DynamoDbProperties properties;
    private final ClaimRepository claimRepository;
    private final ShelterRequestRepository shelterRequestRepository;

    public ClaimReviewService(
            DynamoDbClient dynamoDbClient,
            DynamoDbProperties properties,
            ClaimRepository claimRepository,
            ShelterRequestRepository shelterRequestRepository) {
        this.dynamoDbClient = dynamoDbClient;
        this.properties = properties;
        this.claimRepository = claimRepository;
        this.shelterRequestRepository = shelterRequestRepository;
    }

    /**
     * Acquires the per-request reconciliation lease, strongly consistently re-reads the
     * authoritative {@link ShelterRequest} inside the lease, and flags only the excess claims.
     */
    public List<Claim> reconcileRequest(
            String shelterId,
            String itemType,
            RerouteSuggestion suggestion) {
        String shelterItemKey = Claim.buildShelterItemKey(shelterId, itemType);
        String leaseOwner = UUID.randomUUID().toString();
        acquireReconcileLease(shelterId, itemType, leaseOwner);
        try {
            Optional<ShelterRequest> latestOpt =
                    shelterRequestRepository.findByIdConsistent(shelterId, itemType);
            if (!latestOpt.isPresent()) {
                log.warn("Skipping reconciliation for {}: ShelterRequest not found", shelterItemKey);
                return new ArrayList<>();
            }
            ShelterRequest latest = latestOpt.get();
            String authStatus = latest.getStatus();
            int authRemainingNeed = latest.getRemainingNeed() != null ? latest.getRemainingNeed() : 0;
            long authVersion = latest.getVersion() != null ? latest.getVersion() : 1L;
            return flagExcessWithLockHeld(
                    shelterItemKey, authStatus, authRemainingNeed, authVersion, suggestion
            );
        } finally {
            releaseReconcileLease(shelterId, itemType, leaseOwner);
        }
    }

    /**
     * Evaluates a changed {@link ShelterRequest} and marks only the necessary active claims as
     * {@code NEEDS_REVIEW} (preserving {@code previousStatus} and removing {@code activeExpiryPk}).
     */
    public List<Claim> flagExcessClaimsForReview(
            String shelterId,
            String itemType,
            String requestStatus,
            int remainingNeed,
            long triggerVersion,
            RerouteSuggestion suggestion) {
        String shelterItemKey = Claim.buildShelterItemKey(shelterId, itemType);
        boolean isClosed = ShelterRequest.STATUS_CLOSED.equals(requestStatus);
        if (!isClosed && remainingNeed >= 0) {
            return new ArrayList<>();
        }

        String leaseOwner = UUID.randomUUID().toString();
        acquireReconcileLease(shelterId, itemType, leaseOwner);
        try {
            return flagExcessWithLockHeld(
                    shelterItemKey, requestStatus, remainingNeed, triggerVersion, suggestion
            );
        } finally {
            releaseReconcileLease(shelterId, itemType, leaseOwner);
        }
    }

    private List<Claim> flagExcessWithLockHeld(
            String shelterItemKey,
            String requestStatus,
            int remainingNeed,
            long triggerVersion,
            RerouteSuggestion suggestion) {
        boolean isClosed = ShelterRequest.STATUS_CLOSED.equals(requestStatus);
        if (!isClosed && remainingNeed >= 0) {
            return new ArrayList<>();
        }

        int remainingExcess;
        if (isClosed) {
            remainingExcess = Integer.MAX_VALUE;
        } else {
            int alreadyFlaggedQty = sumExistingNeedsReviewQty(shelterItemKey);
            remainingExcess = Math.abs(remainingNeed) - alreadyFlaggedQty;
            if (remainingExcess <= 0) {
                return new ArrayList<>();
            }
        }

        List<Claim> flagged = new ArrayList<>();

        // 1. Oldest CLAIMED claims first
        remainingExcess = processStatusPrefix(
                shelterItemKey,
                ClaimStatus.CLAIMED,
                remainingExcess,
                isClosed,
                triggerVersion,
                suggestion,
                flagged
        );

        // 2. Only if closed or excess still remains, process oldest PICKED_UP claims
        if (isClosed || remainingExcess > 0) {
            processStatusPrefix(
                    shelterItemKey,
                    ClaimStatus.PICKED_UP,
                    remainingExcess,
                    isClosed,
                    triggerVersion,
                    suggestion,
                    flagged
            );
        }

        return flagged;
    }

    private void acquireReconcileLease(String shelterId, String itemType, String leaseOwner) {
        long nowMs = Instant.now().toEpochMilli();
        long expiresAtMs = nowMs + RECONCILE_LEASE_MILLIS;

        Map<String, AttributeValue> key = new HashMap<>();
        key.put("shelterId", AttributeValue.fromS(shelterId));
        key.put("itemType", AttributeValue.fromS(itemType));

        Map<String, AttributeValue> values = new HashMap<>();
        values.put(":nowMs", AttributeValue.fromN(String.valueOf(nowMs)));
        values.put(":expiresAtMs", AttributeValue.fromN(String.valueOf(expiresAtMs)));
        values.put(":owner", AttributeValue.fromS(leaseOwner));

        UpdateItemRequest leaseReq = UpdateItemRequest.builder()
                .tableName(properties.getDynamodb().getTables().getShelterRequests())
                .key(key)
                .conditionExpression(
                        "attribute_not_exists(reconcilingUntil) OR reconcilingUntil < :nowMs"
                )
                .updateExpression("SET reconcilingUntil = :expiresAtMs, reconcileOwner = :owner")
                .expressionAttributeValues(values)
                .build();

        try {
            dynamoDbClient.updateItem(leaseReq);
        } catch (ConditionalCheckFailedException ex) {
            throw new ConflictException(
                    "Concurrent reconciliation already in progress for " + shelterId + "#" + itemType,
                    ex);
        }
    }

    private void releaseReconcileLease(String shelterId, String itemType, String leaseOwner) {
        Map<String, AttributeValue> key = new HashMap<>();
        key.put("shelterId", AttributeValue.fromS(shelterId));
        key.put("itemType", AttributeValue.fromS(itemType));

        UpdateItemRequest releaseReq = UpdateItemRequest.builder()
                .tableName(properties.getDynamodb().getTables().getShelterRequests())
                .key(key)
                .conditionExpression("reconcileOwner = :owner")
                .updateExpression("REMOVE reconcilingUntil, reconcileOwner")
                .expressionAttributeValues(
                        Collections.singletonMap(":owner", AttributeValue.fromS(leaseOwner))
                )
                .build();

        try {
            dynamoDbClient.updateItem(releaseReq);
        } catch (Exception ex) {
            log.debug("Reconcile lease already released/expired for {}#{}: {}",
                    shelterId, itemType, ex.getMessage());
        }
    }

    private int sumExistingNeedsReviewQty(String shelterItemKey) {
        int total = 0;
        String prefix = ClaimStatus.NEEDS_REVIEW.name() + "#";
        Map<String, AttributeValue> exclusiveStartKey = null;

        do {
            Page<Claim> page = claimRepository.findByShelterItemKeyAndStatusPrefixPage(
                    shelterItemKey, prefix, exclusiveStartKey, DEFAULT_PAGE_SIZE
            );
            for (Claim claim : page.items()) {
                if (claim != null
                        && claim.getStatus() == ClaimStatus.NEEDS_REVIEW
                        && claim.getQty() != null) {
                    total += claim.getQty();
                }
            }
            exclusiveStartKey = page.lastEvaluatedKey();
        } while (exclusiveStartKey != null && !exclusiveStartKey.isEmpty());

        return total;
    }

    private int processStatusPrefix(
            String shelterItemKey,
            ClaimStatus targetFromStatus,
            int remainingExcess,
            boolean isClosed,
            long triggerVersion,
            RerouteSuggestion suggestion,
            List<Claim> flagged) {
        String prefix = targetFromStatus.name() + "#";
        Map<String, AttributeValue> exclusiveStartKey = null;

        do {
            Page<Claim> page = claimRepository.findByShelterItemKeyAndStatusPrefixPage(
                    shelterItemKey, prefix, exclusiveStartKey, DEFAULT_PAGE_SIZE
            );

            for (Claim candidate : page.items()) {
                if (!isClosed && remainingExcess <= 0) {
                    return remainingExcess;
                }
                if (candidate == null || candidate.getStatus() != targetFromStatus) {
                    continue;
                }
                TransitionOutcome outcome = transitionToNeedsReview(
                        candidate, targetFromStatus, triggerVersion, suggestion
                );
                if (outcome == TransitionOutcome.FLAGGED_NOW) {
                    flagged.add(candidate);
                    if (!isClosed && candidate.getQty() != null) {
                        remainingExcess -= candidate.getQty();
                    }
                } else if (outcome == TransitionOutcome.ALREADY_NEEDS_REVIEW_STALE_GSI) {
                    if (!isClosed && candidate.getQty() != null) {
                        remainingExcess -= candidate.getQty();
                    }
                }
            }

            exclusiveStartKey = page.lastEvaluatedKey();
        } while (exclusiveStartKey != null && !exclusiveStartKey.isEmpty()
                && (isClosed || remainingExcess > 0));

        return remainingExcess;
    }

    private TransitionOutcome transitionToNeedsReview(
            Claim claim,
            ClaimStatus expectedStatus,
            long triggerVersion,
            RerouteSuggestion suggestion) {
        String claimId = claim.getClaimId();
        String nowIso = Instant.now().toString();
        String newStatusCreatedAtClaimId = Claim.buildStatusCreatedAtClaimId(
                ClaimStatus.NEEDS_REVIEW, claim.getCreatedAt(), claimId
        );

        Map<String, AttributeValue> values = new HashMap<>();
        values.put(":expectedStatus", AttributeValue.fromS(expectedStatus.name()));
        values.put(":needsReview", AttributeValue.fromS(ClaimStatus.NEEDS_REVIEW.name()));
        values.put(":triggerVersion", AttributeValue.fromN(String.valueOf(triggerVersion)));
        values.put(":now", AttributeValue.fromS(nowIso));
        values.put(":statusCreatedAtClaimId", AttributeValue.fromS(newStatusCreatedAtClaimId));

        StringBuilder updateExpr = new StringBuilder(
                "SET #status = :needsReview, previousStatus = :expectedStatus, "
                        + "updatedAt = :now, statusCreatedAtClaimId = :statusCreatedAtClaimId"
        );

        if (suggestion != null) {
            Map<String, AttributeValue> suggestionMap = new HashMap<>();
            if (suggestion.getShelterId() != null) {
                suggestionMap.put("shelterId", AttributeValue.fromS(suggestion.getShelterId()));
            }
            if (suggestion.getShelterName() != null) {
                suggestionMap.put("shelterName", AttributeValue.fromS(suggestion.getShelterName()));
            }
            if (suggestion.getDistanceKm() != null) {
                suggestionMap.put("distanceKm", AttributeValue.fromN(String.valueOf(suggestion.getDistanceKm())));
            }
            if (suggestion.getUpdatedAt() != null) {
                suggestionMap.put("updatedAt", AttributeValue.fromS(suggestion.getUpdatedAt()));
            }
            values.put(":suggestion", AttributeValue.fromM(suggestionMap));
            updateExpr.append(", rerouteSuggestion = :suggestion");
        }
        updateExpr.append(" REMOVE activeExpiryPk");

        UpdateItemRequest request = UpdateItemRequest.builder()
                .tableName(properties.getDynamodb().getTables().getClaims())
                .key(Collections.singletonMap("claimId", AttributeValue.fromS(claimId)))
                .conditionExpression("#status = :expectedStatus AND requestVersion <= :triggerVersion")
                .updateExpression(updateExpr.toString())
                .expressionAttributeNames(Collections.singletonMap("#status", "status"))
                .expressionAttributeValues(values)
                .build();

        try {
            dynamoDbClient.updateItem(request);
            claim.setPreviousStatus(expectedStatus);
            claim.setStatus(ClaimStatus.NEEDS_REVIEW);
            claim.setUpdatedAt(nowIso);
            claim.setStatusCreatedAtClaimId(newStatusCreatedAtClaimId);
            claim.setActiveExpiryPk(null);
            if (suggestion != null) {
                claim.setRerouteSuggestion(suggestion);
            }
            return TransitionOutcome.FLAGGED_NOW;
        } catch (ConditionalCheckFailedException ex) {
            // Strongly consistent base-table lookup handles GSI eventual consistency lag
            Optional<Claim> latest = claimRepository.findById(claimId);
            if (latest.isPresent() && latest.get().getStatus() == ClaimStatus.NEEDS_REVIEW) {
                log.info("Claim {} already NEEDS_REVIEW in base table (stale GSI read)", claimId);
                return TransitionOutcome.ALREADY_NEEDS_REVIEW_STALE_GSI;
            }
            log.info("Skipping NEEDS_REVIEW for claimId={}: state or requestVersion changed concurrently",
                    claimId);
            return TransitionOutcome.SKIPPED_OTHER_STATE;
        }
    }

    private enum TransitionOutcome {
        FLAGGED_NOW,
        ALREADY_NEEDS_REVIEW_STALE_GSI,
        SKIPPED_OTHER_STATE
    }
}
