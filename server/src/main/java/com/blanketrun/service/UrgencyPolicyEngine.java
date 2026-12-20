package com.blanketrun.service;

import com.blanketrun.model.Claim;
import com.blanketrun.model.ClaimStatus;
import com.blanketrun.model.ShelterRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Single source of truth on the Spring Boot side mirroring python-lambdas/shared/policy.py.
 *
 * <pre>
 * Urgency | Rule 1: Max Hub Draw | Rule 2: Max Hold % of Demand | Rule 3: Volunteer Cap M & Cooldown | Hold TTL
 * --------+----------------------+------------------------------+------------------------------------+---------
 * Level 1 | 70%                  | 60%                          | Enforced                           | 24h
 * Level 2 | 80%                  | 70%                          | Enforced                           | 24h
 * Level 3 | 90%                  | 80%                          | Bypassed                           | 24h
 * </pre>
 */
@Component
public class UrgencyPolicyEngine {

    public static final Duration HOLD_TTL = Duration.ofHours(24);
    public static final long HOLD_TTL_SECONDS = HOLD_TTL.toSeconds();
    public static final int SMALL_STOCK_FLOOR_THRESHOLD = 3;

    public static final Set<ClaimStatus> RESERVATION_HOLD_STATUSES =
            EnumSet.of(ClaimStatus.HOLD, ClaimStatus.CLAIMED);
    public static final Set<ClaimStatus> ACTIVE_VOLUNTEER_WORK_STATUSES =
            EnumSet.of(ClaimStatus.PICKED_UP, ClaimStatus.NEEDS_REVIEW);
    public static final Set<ClaimStatus> ACTIVE_QUOTA_STATUSES =
            EnumSet.of(ClaimStatus.HOLD, ClaimStatus.CLAIMED, ClaimStatus.PICKED_UP, ClaimStatus.NEEDS_REVIEW);
    public static final Set<ClaimStatus> FULFILLED_WORK_STATUSES =
            EnumSet.of(ClaimStatus.DELIVERED);
    public static final Set<ClaimStatus> INACTIVE_CLAIM_STATUSES =
            EnumSet.of(ClaimStatus.EXPIRED, ClaimStatus.CANCELLED, ClaimStatus.DECLINED);

    public record UrgencyPolicy(
            int level,
            double maxHubDrawPct,
            double maxHoldDemandPct,
            boolean enforceVolunteerCapAndCooldown,
            long holdTtlSeconds
    ) {}

    public record VolunteerEligibility(
            boolean eligible,
            int urgencyLevel,
            boolean bypassed,
            int activeOrdersCount,
            int maxActiveOrdersM,
            boolean inCooldown,
            Long cooldownEndsAtEpoch,
            String reason
    ) {}

    public record AutoCaptureCandidate(
            ShelterRequest request,
            int urgency
    ) {}

    public record PlannedCapture(
            String shelterId,
            String itemType,
            int urgency,
            int captureQty,
            long holdExpiresAtEpoch,
            int rule1HubCapQty,
            int rule2DemandCapQty
    ) {}

    public record AutoCapturePlan(
            boolean autoCaptureHolds,
            int capturedTotal,
            int routedToAvailable,
            List<PlannedCapture> captures
    ) {}

    private static final Map<Integer, UrgencyPolicy> POLICIES = Map.of(
            1, new UrgencyPolicy(1, 0.70, 0.60, true, HOLD_TTL_SECONDS),
            2, new UrgencyPolicy(2, 0.80, 0.70, true, HOLD_TTL_SECONDS),
            3, new UrgencyPolicy(3, 0.90, 0.80, false, HOLD_TTL_SECONDS)
    );

    private final boolean enforceCaps;
    private final int maxActiveOrdersM;
    private final int cooldownHours;

    public UrgencyPolicyEngine(
            @Value("${blanketrun.policy.enforce-caps:true}") boolean enforceCaps,
            @Value("${blanketrun.policy.volunteer-max-active-orders:3}") int maxActiveOrdersM,
            @Value("${blanketrun.policy.volunteer-cooldown-hours:48}") int cooldownHours) {
        this.enforceCaps = enforceCaps;
        this.maxActiveOrdersM = maxActiveOrdersM;
        this.cooldownHours = cooldownHours;
    }

    public static UrgencyPolicyEngine defaultEngine() {
        return new UrgencyPolicyEngine(true, 3, 48);
    }

    public boolean isEnforceCaps() {
        return enforceCaps;
    }

    public static int normalizeUrgency(Integer rawUrgency) {
        if (rawUrgency == null) {
            return 2;
        }
        if (rawUrgency <= 1) {
            return 1;
        }
        if (rawUrgency == 2) {
            return 2;
        }
        return 3;
    }

    public static UrgencyPolicy getPolicy(Integer urgency) {
        return POLICIES.get(normalizeUrgency(urgency));
    }

    static int applyPctWithSmallFloor(int count, double pct) {
        if (count <= 0) {
            return 0;
        }
        int floored = (int) Math.floor(count * pct);
        if (count <= SMALL_STOCK_FLOOR_THRESHOLD) {
            return Math.max(1, floored);
        }
        return floored;
    }

    public static int maxHubDrawQty(int available, Integer urgency) {
        return applyPctWithSmallFloor(available, getPolicy(urgency).maxHubDrawPct());
    }

    public static int maxHoldDemandQty(int demand, Integer urgency) {
        return applyPctWithSmallFloor(demand, getPolicy(urgency).maxHoldDemandPct());
    }

    public static int computeCappedAllocation(
            int available,
            int demand,
            Integer urgency,
            int alreadyDrawnFromHub,
            Integer hubInitialAvailable) {
        if (available <= 0 || demand <= 0) {
            return 0;
        }
        int initAvail = hubInitialAvailable == null ? available : Math.max(available, hubInitialAvailable);
        int rule1TotalHubCap = maxHubDrawQty(initAvail, urgency);
        int rule1RemainingCap = Math.max(0, Math.min(available, rule1TotalHubCap - alreadyDrawnFromHub));
        int rule2DemandCap = maxHoldDemandQty(demand, urgency);
        return Math.min(rule1RemainingCap, rule2DemandCap);
    }

    public VolunteerEligibility evaluateVolunteerEligibility(
            Integer urgency,
            Iterable<Claim> claims,
            long nowEpoch) {
        int tier = normalizeUrgency(urgency);
        UrgencyPolicy policy = POLICIES.get(tier);

        int activeCount = 0;
        Long latestDeliveredEpoch = null;

        for (Claim claim : claims) {
            ClaimStatus status = claim.getStatus();
            if (status == null || INACTIVE_CLAIM_STATUSES.contains(status)) {
                continue;
            }
            if (ACTIVE_QUOTA_STATUSES.contains(status)) {
                activeCount++;
            } else if (FULFILLED_WORK_STATUSES.contains(status)) {
                Long deliveredEpoch = claim.getDeliveredAtEpoch();
                if (deliveredEpoch != null && (latestDeliveredEpoch == null || deliveredEpoch > latestDeliveredEpoch)) {
                    latestDeliveredEpoch = deliveredEpoch;
                }
            }
        }

        long cooldownSec = cooldownHours * 3600L;
        Long cooldownEnds = latestDeliveredEpoch != null ? latestDeliveredEpoch + cooldownSec : null;
        boolean inCooldown = cooldownEnds != null && nowEpoch < cooldownEnds;

        if (!policy.enforceVolunteerCapAndCooldown()) {
            return new VolunteerEligibility(true, tier, true, activeCount, maxActiveOrdersM, inCooldown, cooldownEnds, "LEVEL_3_BYPASS");
        }
        if (activeCount >= maxActiveOrdersM) {
            return new VolunteerEligibility(false, tier, false, activeCount, maxActiveOrdersM, inCooldown, cooldownEnds, "VOLUNTEER_CAP_REACHED");
        }
        if (inCooldown) {
            return new VolunteerEligibility(false, tier, false, activeCount, maxActiveOrdersM, true, cooldownEnds, "VOLUNTEER_IN_COOLDOWN");
        }
        return new VolunteerEligibility(true, tier, false, activeCount, maxActiveOrdersM, false, cooldownEnds, "ELIGIBLE");
    }

    public AutoCapturePlan planDonationAutoCapture(
            int donatedQty,
            String itemType,
            List<AutoCaptureCandidate> candidates,
            long nowEpoch,
            boolean autoCaptureHolds,
            int existingHubAvailable) {
        if (donatedQty <= 0) {
            return new AutoCapturePlan(autoCaptureHolds, 0, 0, List.of());
        }
        if (!autoCaptureHolds || candidates == null || candidates.isEmpty()) {
            return new AutoCapturePlan(autoCaptureHolds, 0, donatedQty, List.of());
        }

        List<AutoCaptureCandidate> ordered = candidates.stream()
                .filter(c -> c.request() != null
                        && c.request().getItemType() != null
                        && itemType.equals(c.request().getItemType().name())
                        && c.request().getStatus() != null
                        && "OPEN".equals(c.request().getStatus().name()))
                .sorted(Comparator
                        .comparingInt((AutoCaptureCandidate c) -> -normalizeUrgency(c.urgency()))
                        .thenComparing(c -> c.request().getUpdatedAt() == null ? "" : c.request().getUpdatedAt())
                        .thenComparing(c -> c.request().getShelterId() == null ? "" : c.request().getShelterId()))
                .toList();

        int hubPool = Math.max(0, existingHubAvailable) + donatedQty;
        int donatedLeft = donatedQty;
        int hubDrawnSoFar = 0;
        long expiresAt = nowEpoch + HOLD_TTL_SECONDS;
        List<PlannedCapture> captures = new ArrayList<>();

        for (AutoCaptureCandidate candidate : ordered) {
            if (donatedLeft <= 0) {
                break;
            }
            ShelterRequest req = candidate.request();
            int tier = normalizeUrgency(candidate.urgency());
            int totalNeed = req.getNeeded() == null ? 0 : req.getNeeded();
            int inTransit = req.getInTransit() == null ? 0 : req.getInTransit();
            int fulfilled = req.getFulfilled() == null ? 0 : req.getFulfilled();
            int alreadyHeld = inTransit + fulfilled;
            int openNeed = Math.max(0, req.getRemainingNeed() != null ? req.getRemainingNeed() : totalNeed - alreadyHeld);

            int rule1HubCap = maxHubDrawQty(hubPool, tier);
            int rule1Left = Math.max(0, rule1HubCap - hubDrawnSoFar);
            int rule2DemandCap = maxHoldDemandQty(totalNeed, tier);
            int rule2Left = Math.max(0, rule2DemandCap - alreadyHeld);

            int captureQty = Math.min(Math.min(donatedLeft, openNeed), Math.min(rule1Left, rule2Left));
            if (captureQty <= 0) {
                continue;
            }

            donatedLeft -= captureQty;
            hubDrawnSoFar += captureQty;
            captures.add(new PlannedCapture(
                    req.getShelterId(),
                    itemType,
                    tier,
                    captureQty,
                    expiresAt,
                    rule1HubCap,
                    rule2DemandCap
            ));
        }

        return new AutoCapturePlan(true, donatedQty - donatedLeft, donatedLeft, captures);
    }
}
