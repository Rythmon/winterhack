package com.blanketrun.dto;

import com.blanketrun.model.Claim;
import com.blanketrun.model.ClaimStatus;
import com.blanketrun.model.ItemType;
import com.blanketrun.util.Timestamps;

import java.time.Instant;

public record ClaimResponse(
        String claimId,
        String cpId,
        ItemType itemType,
        String shelterId,
        int quantity,
        ClaimStatus status,
        long requestVersion,
        String volunteerId,
        String createdAt,
        String updatedAt,
        String expiresAt
) {
    public static ClaimResponse from(Claim c) {
        return new ClaimResponse(
                c.getClaimId(),
                c.getCpId(),
                ItemType.valueOf(c.getItemType()),
                c.getShelterId(),
                c.getQty(),
                c.getStatus(),
                c.getRequestVersion(),
                c.getVolunteerId(),
                c.getCreatedAt(),
                c.getUpdatedAt(),
                Timestamps.format(Instant.ofEpochSecond(c.getExpiresAt()))
        );
    }
}