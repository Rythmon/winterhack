package com.blanketrun.model;

import com.blanketrun.exception.ConflictException;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

public final class ClaimStateMachine {

    private static final Map<ClaimStatus, Set<ClaimStatus>> ALLOWED = new EnumMap<>(ClaimStatus.class);

    static {
        ALLOWED.put(ClaimStatus.CLAIMED, EnumSet.of(
                ClaimStatus.PICKED_UP,
                ClaimStatus.CANCELLED,
                ClaimStatus.EXPIRED));
        ALLOWED.put(ClaimStatus.PICKED_UP, EnumSet.of(
                ClaimStatus.DELIVERED));
        ALLOWED.put(ClaimStatus.PICKED_UP, EnumSet.of(
                ClaimStatus.DELIVERED,
                ClaimStatus.CANCELLED));
    }

    private ClaimStateMachine() {
    }

    public static boolean canTransition(ClaimStatus from, ClaimStatus to) {
        if (from == null || to == null) {
            return false;
        }
        return ALLOWED.getOrDefault(from, Set.of()).contains(to);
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
