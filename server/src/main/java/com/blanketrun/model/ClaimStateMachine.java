package com.blanketrun.model;

import com.blanketrun.exception.ConflictException;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

public final class ClaimStateMachine {

    private static final Map<ClaimStatus, Set<ClaimStatus>> ALLOWED = new EnumMap<>(ClaimStatus.class);

    static {
        ALLOWED.put(ClaimStatus.REQUESTED, EnumSet.of(
                ClaimStatus.HOLD,
                ClaimStatus.CLAIMED,
                ClaimStatus.DECLINED,
                ClaimStatus.CANCELLED));
        ALLOWED.put(ClaimStatus.HOLD, EnumSet.of(
                ClaimStatus.CLAIMED,
                ClaimStatus.PICKED_UP,
                ClaimStatus.CANCELLED,
                ClaimStatus.EXPIRED));
        ALLOWED.put(ClaimStatus.CLAIMED, EnumSet.of(
                ClaimStatus.PICKED_UP,
                ClaimStatus.CANCELLED,
                ClaimStatus.EXPIRED));
        ALLOWED.put(ClaimStatus.PICKED_UP, EnumSet.of(
                ClaimStatus.NEEDS_REVIEW,
                ClaimStatus.DELIVERED,
                ClaimStatus.CANCELLED));
        ALLOWED.put(ClaimStatus.NEEDS_REVIEW, EnumSet.of(
                ClaimStatus.DELIVERED,
                ClaimStatus.CANCELLED));
        ALLOWED.put(ClaimStatus.DELIVERED, EnumSet.noneOf(ClaimStatus.class));
        ALLOWED.put(ClaimStatus.CANCELLED, EnumSet.noneOf(ClaimStatus.class));
        ALLOWED.put(ClaimStatus.DECLINED, EnumSet.noneOf(ClaimStatus.class));
        ALLOWED.put(ClaimStatus.EXPIRED, EnumSet.noneOf(ClaimStatus.class));
    }

    private ClaimStateMachine() {
    }

    public static boolean canTransition(ClaimStatus from, ClaimStatus to) {
        if (from == null || to == null) {
            return false;
        }
        return ALLOWED.getOrDefault(from, Set.of()).contains(to);
    }
    public static boolean isTerminal(ClaimStatus status) {
        return status != null && ALLOWED.getOrDefault(status, EnumSet.noneOf(ClaimStatus.class)).isEmpty();
    }

    public static void assertCanTransition(ClaimStatus from, ClaimStatus to) {
        if (!canTransition(from, to)) {
            throw new ConflictException(
                    "INVALID_TRANSITION",
                    "Cannot transition claim from " + from + " to " + to,
                    Map.of("from", String.valueOf(from), "to", String.valueOf(to)));
        }
    }
}
