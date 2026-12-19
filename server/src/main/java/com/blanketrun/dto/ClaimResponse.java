package com.blanketrun.dto; // adjust to your package

import com.blanketrun.model.Claim;
import com.blanketrun.model.ClaimStatus;

public record ClaimResponse(
        String claimId,
        String cpId,
        String itemType,
        String shelterId,
        String shelterItemKey,
        int quantity,
        ClaimStatus status,
        long requestVersion,
        long version,
        String volunteerId,
        String createdAt,
        String updatedAt,
        long expiresAt
) {
    public static ClaimResponse from(Claim c) {
        return new ClaimResponse(
                c.getClaimId(),
                c.getCpId(),
                c.getItemType(),
                c.getShelterId(),
                c.getShelterItemKey(),
                c.getQuantity(),
                c.getStatus(),
                c.getRequestVersion(),
                c.getVersion(),
                c.getVolunteerId(),
                c.getCreatedAt(),
                c.getUpdatedAt(),
                c.getExpiresAt()
        );
    }
}