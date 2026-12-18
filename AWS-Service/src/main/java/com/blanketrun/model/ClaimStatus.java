package com.blanketrun.model;

/**
 * Lifecycle states of a volunteer claim.
 * {@code CANCELLED} and {@code EXPIRED} are terminal states that release reserved stock.
 * {@code NEEDS_REVIEW} indicates a shelter lowered/closed its request while the claim was active.
 */
public enum ClaimStatus {
    CLAIMED,
    PICKED_UP,
    DELIVERED,
    CANCELLED,
    EXPIRED,
    NEEDS_REVIEW
}
