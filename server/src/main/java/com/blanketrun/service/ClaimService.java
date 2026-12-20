package com.blanketrun.service;

import com.blanketrun.dto.ClaimResponse;
import com.blanketrun.exception.ConflictException;
import com.blanketrun.exception.ForbiddenException;
import com.blanketrun.exception.NotFoundException;
import com.blanketrun.model.Claim;
import com.blanketrun.model.ClaimStateMachine;
import com.blanketrun.model.ClaimStatus;
import com.blanketrun.model.Shelter;
import com.blanketrun.model.ShelterRequest;
import com.blanketrun.model.Stock;
import com.blanketrun.repository.ClaimRepository;
import com.blanketrun.repository.IdempotencyRepository;
import com.blanketrun.repository.IdempotencyRepository.IdempotencyRecord;
import com.blanketrun.repository.ShelterRepository;
import com.blanketrun.repository.ShelterRequestRepository;
import com.blanketrun.repository.StockRepository;
import com.blanketrun.util.Timestamps;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class ClaimService {

    private static final String CONDITIONAL_CHECK_FAILED = "ConditionalCheckFailed";
    private static final Duration CLAIM_TTL = UrgencyPolicyEngine.HOLD_TTL; // 24h
    private static final Duration REQUEST_QUEUE_TTL = Duration.ofDays(30);

    private final ClaimRepository claimRepository;
    private final IdempotencyRepository idempotencyRepository;
    private final ShelterRequestRepository shelterRequestRepository;
    private final ShelterRepository shelterRepository;
    private final StockRepository stockRepository;
    private final UrgencyPolicyEngine urgencyPolicyEngine;
    private final boolean sweeperDeployed;

    public ClaimService(
            ClaimRepository claimRepository,
            IdempotencyRepository idempotencyRepository,
            ShelterRequestRepository shelterRequestRepository,
            ShelterRepository shelterRepository,
            StockRepository stockRepository,
            UrgencyPolicyEngine urgencyPolicyEngine,
            @Value("${blanketrun.claims.sweeper-deployed:false}") boolean sweeperDeployed) {
        this.claimRepository = claimRepository;
        this.idempotencyRepository = idempotencyRepository;
        this.shelterRequestRepository = shelterRequestRepository;
        this.shelterRepository = shelterRepository;
        this.stockRepository = stockRepository;
        this.urgencyPolicyEngine = urgencyPolicyEngine;
        this.sweeperDeployed = sweeperDeployed;
    }

    public record CreateClaimCommand(
            String cpId,
            String itemType,
            String shelterId,
            int quantity,
            long requestVersion
    ) {}

    public record CreateClaimResult(Claim claim, boolean created) {}

    public CreateClaimResult createClaim(String actorId, UUID idempotencyKey, CreateClaimCommand cmd) {
        validate(actorId, idempotencyKey, cmd);

        String scopedKey = "CLAIM#" + actorId + "#" + idempotencyKey.toString().toLowerCase();
        String claimId = deterministicClaimId(scopedKey);
        String requestHash = hashRequest(cmd);
        Instant now = Instant.now();
        String nowIso = Timestamps.format(now);
        long queueExpiresAtEpoch = now.plus(REQUEST_QUEUE_TTL).getEpochSecond();

        Claim claim = new Claim(
                claimId,
                cmd.cpId(),
                cmd.itemType(),
                cmd.shelterId(),
                cmd.shelterId() + "#" + cmd.itemType(),
                cmd.quantity(),
                ClaimStatus.REQUESTED,
                cmd.requestVersion(),
                1L,
                actorId,
                nowIso,
                nowIso,
                queueExpiresAtEpoch
        );

        try {
            claimRepository.createClaim(scopedKey, requestHash, actorId, claim, now);
            return new CreateClaimResult(claim, true);
        } catch (TransactionCanceledException ex) {
            return handleTxCancellation(ex, idempotencyKey, scopedKey, claimId, requestHash, cmd);
        }
    }

    public Claim approve(String claimId, String actorId) {
        requireActor(actorId);
        Claim claim = claimRepository.findByIdConsistent(claimId)
                .orElseThrow(() -> new NotFoundException(
                        "Claim not found: " + claimId,
                        Map.of("claimId", claimId)));

        if (claim.getStatus() == ClaimStatus.CLAIMED) {
            return claim;
        }
        ClaimStateMachine.assertCanTransition(claim.getStatus(), ClaimStatus.CLAIMED);

        Instant now = Instant.now();
        enforcePolicyOnApprove(claim, now.getEpochSecond());

        Instant expiresAt = now.plus(CLAIM_TTL);
        try {
            claimRepository.approveClaim(claim, actorId, now, expiresAt);
            return claimRepository.findByIdConsistent(claimId).orElse(claim);
        } catch (TransactionCanceledException ex) {
            Claim fresh = claimRepository.findByIdConsistent(claimId).orElseThrow(() -> ex);
            if (fresh.getStatus() == ClaimStatus.CLAIMED) {
                return fresh;
            }
            List<CancellationReason> reasons = ex.cancellationReasons();
            if (isConditionFailed(reasons, ClaimRepository.TX_IDX_CLAIM)) {
                ClaimStateMachine.assertCanTransition(fresh.getStatus(), ClaimStatus.CLAIMED);
            }
            if (isConditionFailed(reasons, ClaimRepository.TX_IDX_STOCK)) {
                throw new ConflictException(
                        "OUT_OF_STOCK",
                        "Insufficient available stock at collection point to approve claim",
                        Map.of(
                                "claimId", claimId,
                                "cpId", fresh.getCpId(),
                                "itemType", fresh.getItemType(),
                                "requestedQuantity", fresh.getQty()));
            }
            if (isConditionFailed(reasons, ClaimRepository.TX_IDX_REQUEST)) {
                ShelterRequest current = shelterRequestRepository
                        .findByKey(fresh.getShelterId(), fresh.getItemType())
                        .orElse(null);
                if (current == null || !"OPEN".equals(current.getStatus().name())) {
                    throw new ConflictException(
                            "NEED_CLOSED",
                            "Shelter request is closed or does not exist",
                            Map.of(
                                    "shelterId", fresh.getShelterId(),
                                    "itemType", fresh.getItemType(),
                                    "status", current == null ? "NOT_FOUND" : current.getStatus().name()));
                }
                throw new ConflictException(
                        "INSUFFICIENT_NEED",
                        "Requested quantity exceeds shelter's remaining need",
                        Map.of(
                                "shelterId", fresh.getShelterId(),
                                "itemType", fresh.getItemType(),
                                "remainingNeed", current.getRemainingNeed(),
                                "requestedQuantity", fresh.getQty()));
            }
            throw ex;
        }
    }

    public Claim decline(String claimId, String actorId) {
        requireActor(actorId);
        Claim claim = claimRepository.findByIdConsistent(claimId)
                .orElseThrow(() -> new NotFoundException(
                        "Claim not found: " + claimId,
                        Map.of("claimId", claimId)));

        if (claim.getStatus() == ClaimStatus.DECLINED) {
            return claim;
        }
        ClaimStateMachine.assertCanTransition(claim.getStatus(), ClaimStatus.DECLINED);

        Instant now = Instant.now();
        try {
            claimRepository.declineClaim(claim, actorId, now);
            return claimRepository.findByIdConsistent(claimId).orElse(claim);
        } catch (TransactionCanceledException ex) {
            Claim fresh = claimRepository.findByIdConsistent(claimId).orElseThrow(() -> ex);
            if (fresh.getStatus() == ClaimStatus.DECLINED) {
                return fresh;
            }
            ClaimStateMachine.assertCanTransition(fresh.getStatus(), ClaimStatus.DECLINED);
            throw ex;
        }
    }

    public Claim getById(String claimId) {
        return claimRepository.findById(claimId)
                .orElseThrow(() -> new NotFoundException(
                        "Claim not found: " + claimId,
                        Map.of("claimId", claimId)));
    }

    public List<Claim> listByVolunteer(String volunteerId) {
        Instant now = Instant.now();
        return claimRepository.findByVolunteerId(volunteerId).stream()
                .map(c -> expireIfNeeded(c, now))
                .toList();
    }

    public List<Claim> listByShelterItem(String shelterId, String itemType) {
        return claimRepository.findByShelterItemKey(shelterId + "#" + itemType);
    }

    public Claim pickup(String claimId, String actorId) {
        Claim claim = loadAndCheckOwner(claimId, actorId);
        if (claim.getStatus() == ClaimStatus.PICKED_UP) {
            return claim;
        }
        ClaimStateMachine.assertCanTransition(claim.getStatus(), ClaimStatus.PICKED_UP);

        Instant now = Instant.now();
        long nowEpoch = now.getEpochSecond();
        if ((claim.getStatus() == ClaimStatus.CLAIMED || claim.getStatus() == ClaimStatus.HOLD) && nowEpoch > claim.getExpiresAt()) {
            expireIfNeeded(claim, now);
            throw new ConflictException(
                    "CLAIM_EXPIRED",
                    "Claim has expired and can no longer be picked up",
                    Map.of("claimId", claimId, "expiresAt", claim.getExpiresAt()));
        }

        try {
            claimRepository.pickupClaim(claim, actorId, now);
            return claimRepository.findByIdConsistent(claimId).orElse(claim);
        } catch (TransactionCanceledException ex) {
            return handleTransitionFailure(ex, claimId, actorId, ClaimStatus.PICKED_UP, nowEpoch);
        }
    }

    public Claim deliver(String claimId, String actorId) {
        Claim claim = loadAndCheckOwner(claimId, actorId);
        if (claim.getStatus() == ClaimStatus.DELIVERED) {
            return claim;
        }
        ClaimStateMachine.assertCanTransition(claim.getStatus(), ClaimStatus.DELIVERED);

        Instant now = Instant.now();
        try {
            claimRepository.deliverClaim(claim, actorId, now);
            claimRepository.tryMarkRequestFulfilled(claim.getShelterId(), claim.getItemType());
            return claimRepository.findByIdConsistent(claimId).orElse(claim);
        } catch (TransactionCanceledException ex) {
            return handleTransitionFailure(ex, claimId, actorId, ClaimStatus.DELIVERED, now.getEpochSecond());
        }
    }

    public Claim cancel(String claimId, String actorId) {
        Claim claim = loadAndCheckOwner(claimId, actorId);
        if (claim.getStatus() == ClaimStatus.CANCELLED) {
            return claim;
        }
        ClaimStateMachine.assertCanTransition(claim.getStatus(), ClaimStatus.CANCELLED);

        Instant now = Instant.now();
        try {
            if (claim.getStatus() == ClaimStatus.REQUESTED) {
                claimRepository.cancelRequestedClaim(claim, actorId, now);
            } else {
                claimRepository.cancelClaim(claim, actorId, now);
            }
            return claimRepository.findByIdConsistent(claimId).orElse(claim);
        } catch (TransactionCanceledException ex) {
            return handleTransitionFailure(ex, claimId, actorId, ClaimStatus.CANCELLED, now.getEpochSecond());
        }
    }

    private Claim expireIfNeeded(Claim claim, Instant now) {
        if (claim.getStatus() == ClaimStatus.EXPIRED
                && sweeperDeployed
                && !Boolean.TRUE.equals(claim.getShelterRequestReconciled())) {
            claimRepository.reconcileShelterRequestOnExpiry(claim);
            return claimRepository.findByIdConsistent(claim.getClaimId()).orElse(claim);
        }
        if ((claim.getStatus() != ClaimStatus.CLAIMED && claim.getStatus() != ClaimStatus.HOLD)
                || now.getEpochSecond() <= claim.getExpiresAt()) {
            return claim;
        }
        try {
            claimRepository.expireClaim(claim, "system-expiry", now);
            return claimRepository.findByIdConsistent(claim.getClaimId()).orElse(claim);
        } catch (TransactionCanceledException ex) {
            Claim fresh = claimRepository.findByIdConsistent(claim.getClaimId()).orElse(claim);
            if (fresh.getStatus() == ClaimStatus.EXPIRED
                    && sweeperDeployed
                    && !Boolean.TRUE.equals(fresh.getShelterRequestReconciled())) {
                claimRepository.reconcileShelterRequestOnExpiry(fresh);
            }
            return fresh;
        }
    }

    private void enforcePolicyOnApprove(Claim claim, long nowEpoch) {
        if (!urgencyPolicyEngine.isEnforceCaps()) {
            return;
        }
        int urgency = shelterRepository.findById(claim.getShelterId())
                .map(Shelter::getUrgency)
                .map(UrgencyPolicyEngine::normalizeUrgency)
                .orElse(2);

        // Rule 3: Volunteer active cap M & 48h cooldown (bypassed for Level 3)
        if (claim.getVolunteerId() != null && !claim.getVolunteerId().isBlank()) {
            List<Claim> volunteerClaims = claimRepository.findByVolunteerId(claim.getVolunteerId());
            UrgencyPolicyEngine.VolunteerEligibility eligibility =
                    urgencyPolicyEngine.evaluateVolunteerEligibility(urgency, volunteerClaims, nowEpoch);
            if (!eligibility.eligible()) {
                Map<String, Object> details = new java.util.LinkedHashMap<>();
                details.put("volunteerId", claim.getVolunteerId());
                details.put("urgencyLevel", eligibility.urgencyLevel());
                details.put("activeOrdersCount", eligibility.activeOrdersCount());
                details.put("maxActiveOrdersM", eligibility.maxActiveOrdersM());
                details.put("inCooldown", eligibility.inCooldown());
                if (eligibility.cooldownEndsAtEpoch() != null) {
                    details.put("cooldownEndsAtEpoch", eligibility.cooldownEndsAtEpoch());
                }
                throw new ConflictException(
                        eligibility.reason(),
                        "Volunteer is not eligible to take this claim under urgency policy Rule 3",
                        details);
            }
        }

        // Rule 1 (max hub draw %) & Rule 2 (max hold % of shelter demand), combined via min()
        Stock stock = stockRepository.findByKey(claim.getCpId(), claim.getItemType()).orElse(null);
        ShelterRequest request = shelterRequestRepository.findByKey(claim.getShelterId(), claim.getItemType()).orElse(null);
        if (stock != null && request != null && request.getNeeded() != null) {
            int available = stock.getAvailable() == null ? 0 : stock.getAvailable();
            int reserved = stock.getReserved() == null ? 0 : stock.getReserved();
            int hubInitialAvailable = available + reserved;
            int totalNeed = request.getNeeded();
            int alreadyHeld = (request.getInTransit() == null ? 0 : request.getInTransit())
                    + (request.getFulfilled() == null ? 0 : request.getFulfilled());

            int rule1TotalCap = UrgencyPolicyEngine.maxHubDrawQty(hubInitialAvailable, urgency);
            int rule1Remaining = Math.max(0, Math.min(available, rule1TotalCap - reserved));
            int rule2TotalCap = UrgencyPolicyEngine.maxHoldDemandQty(totalNeed, urgency);
            int rule2Remaining = Math.max(0, rule2TotalCap - alreadyHeld);
            int allowedQty = Math.min(rule1Remaining, rule2Remaining);

            if (claim.getQty() > allowedQty) {
                throw new ConflictException(
                        "POLICY_CAP_EXCEEDED",
                        "Claim quantity exceeds urgency policy allocation cap",
                        Map.of(
                                "urgencyLevel", urgency,
                                "requestedQty", claim.getQty(),
                                "allowedQty", allowedQty,
                                "rule1HubDrawCap", rule1TotalCap,
                                "rule2DemandHoldCap", rule2TotalCap));
            }
        }
    }

    private Claim loadAndCheckOwner(String claimId, String actorId) {
        requireActor(actorId);
        Claim claim = claimRepository.findByIdConsistent(claimId)
                .orElseThrow(() -> new NotFoundException(
                        "Claim not found: " + claimId,
                        Map.of("claimId", claimId)));
        if (!actorId.equals(claim.getVolunteerId())) {
            throw new ForbiddenException("Only the volunteer who created this claim can modify it");
        }
        return claim;
    }

    private Claim handleTransitionFailure(
            TransactionCanceledException ex,
            String claimId,
            String actorId,
            ClaimStatus targetStatus,
            long nowEpoch) {

        Claim fresh = claimRepository.findByIdConsistent(claimId)
                .orElseThrow(() -> new NotFoundException(
                        "Claim not found: " + claimId,
                        Map.of("claimId", claimId)));

        if (!actorId.equals(fresh.getVolunteerId())) {
            throw new ForbiddenException("Only the volunteer who created this claim can modify it");
        }
        if (fresh.getStatus() == targetStatus) {
            return fresh;
        }

        List<CancellationReason> reasons = ex.cancellationReasons();

        if (isConditionFailed(reasons, ClaimRepository.TX_IDX_CLAIM)) {
            if (targetStatus == ClaimStatus.PICKED_UP && nowEpoch > fresh.getExpiresAt()) {
                throw new ConflictException(
                        "CLAIM_EXPIRED",
                        "Claim has expired and can no longer be picked up",
                        Map.of("claimId", claimId, "expiresAt", fresh.getExpiresAt()));
            }
            ClaimStateMachine.assertCanTransition(fresh.getStatus(), targetStatus);
        }

        if (targetStatus == ClaimStatus.DELIVERED
                && isConditionFailed(reasons, ClaimRepository.TX_IDX_REQUEST)) {
            throw new ConflictException(
                    "NEED_CHANGED",
                    "Shelter request unfulfilled quantity changed before delivery",
                    Map.of(
                            "claimId", claimId,
                            "shelterId", fresh.getShelterId(),
                            "itemType", fresh.getItemType()));
        }

        throw ex;
    }

    private CreateClaimResult handleTxCancellation(
            TransactionCanceledException ex,
            UUID idempotencyKey,
            String scopedKey,
            String claimId,
            String requestHash,
            CreateClaimCommand cmd) {

        List<CancellationReason> reasons = ex.cancellationReasons();

        if (isConditionFailed(reasons, ClaimRepository.IDX_IDEMPOTENCY)) {
            IdempotencyRecord existing = idempotencyRepository.findByScopedKey(scopedKey)
                    .orElseThrow(() -> new ConflictException(
                            "IDEMPOTENCY_CONFLICT",
                            "Idempotency key conflict; please retry",
                            Map.of("idempotencyKey", idempotencyKey.toString())));

            if (!requestHash.equals(existing.requestHash())) {
                throw new ConflictException(
                        "IDEMPOTENCY_KEY_REUSED",
                        "Idempotency-Key was already used with a different request payload",
                        Map.of("idempotencyKey", idempotencyKey.toString()));
            }

            Claim replayed = claimRepository.findByIdConsistent(claimId)
                    .orElseThrow(() -> new NotFoundException(
                            "Claim not found for idempotency key",
                            Map.of("claimId", claimId)));
            return new CreateClaimResult(replayed, false);
        }

        if (isConditionFailed(reasons, ClaimRepository.IDX_STOCK)) {
            throw new ConflictException(
                    "OUT_OF_STOCK",
                    "Insufficient available stock at collection point",
                    Map.of(
                            "cpId", cmd.cpId(),
                            "itemType", cmd.itemType(),
                            "requestedQuantity", cmd.quantity()));
        }

        if (isConditionFailed(reasons, ClaimRepository.IDX_SHELTER_REQUEST)) {
            ShelterRequest current = shelterRequestRepository
                    .findByKey(cmd.shelterId(), cmd.itemType())
                    .orElse(null);

            if (current == null || !"OPEN".equals(current.getStatus().name())) {
                throw new ConflictException(
                        "NEED_CLOSED",
                        "Shelter request is closed or does not exist",
                        Map.of(
                                "shelterId", cmd.shelterId(),
                                "itemType", cmd.itemType(),
                                "status", current == null ? "NOT_FOUND" : current.getStatus().name()));
            }

            throw new ConflictException(
                    "INSUFFICIENT_NEED",
                    "Requested quantity exceeds shelter's remaining need",
                    Map.of(
                            "shelterId", cmd.shelterId(),
                            "itemType", cmd.itemType(),
                            "remainingNeed", current.getRemainingNeed(),
                            "requestedQuantity", cmd.quantity()));
        }

        throw ex;
    }

    private static void requireActor(String actorId) {
        if (actorId == null || actorId.isBlank()) {
            throw new IllegalArgumentException("X-Actor-Id is required");
        }
    }

    private static String deterministicClaimId(String scopedKey) {
        return UUID.nameUUIDFromBytes(scopedKey.getBytes(StandardCharsets.UTF_8)).toString();
    }

    private static boolean isConditionFailed(List<CancellationReason> reasons, int index) {
        return reasons != null
                && index < reasons.size()
                && CONDITIONAL_CHECK_FAILED.equals(reasons.get(index).code());
    }

    private static void validate(String actorId, UUID idempotencyKey, CreateClaimCommand cmd) {
        requireActor(actorId);
        if (idempotencyKey == null) {
            throw new IllegalArgumentException("Idempotency-Key is required");
        }
        if (cmd.quantity() <= 0) {
            throw new IllegalArgumentException("quantity must be greater than 0");
        }
        if (cmd.cpId() == null || cmd.cpId().isBlank()
                || cmd.itemType() == null || cmd.itemType().isBlank()
                || cmd.shelterId() == null || cmd.shelterId().isBlank()) {
            throw new IllegalArgumentException("cpId, itemType, and shelterId are required");
        }
    }

    private static String hashRequest(CreateClaimCommand cmd) {
        String canonical = String.join("|",
                cmd.cpId(),
                cmd.itemType(),
                cmd.shelterId(),
                Integer.toString(cmd.quantity()),
                Long.toString(cmd.requestVersion()));
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public List<ClaimResponse> listClaims(String statusParam) {
        if (statusParam == null || statusParam.isBlank()) {
            return claimRepository.findAll().stream()
                    .map(ClaimResponse::from)
                    .toList();
        }
        ClaimStatus status;
        try {
            status = ClaimStatus.valueOf(statusParam.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Invalid claim status: " + statusParam);
        }
        return claimRepository.findByStatus(status).stream()
                .map(ClaimResponse::from)
                .toList();
    }
}