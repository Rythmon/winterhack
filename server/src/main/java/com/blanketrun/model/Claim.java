package com.blanketrun.model;

public record Claim(
        String claimId,
        String volunteerId,
        String cpId,
        String shelterId,
        ItemType itemType,
        int qty,
        ClaimStatus status,
        ClaimStatus previousStatus,
        long expiresAt,
        long requestVersion,
        String idempotencyKey,
        String shelterItemKey,
        RerouteSuggestion rerouteSuggestion,
        String createdAt,
        String updatedAt,
        String pickedUpAt,
        String deliveredAt
) {}