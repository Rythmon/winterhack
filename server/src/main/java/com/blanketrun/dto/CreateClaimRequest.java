package com.blanketrun.dto;

public record CreateClaimRequest(
        String cpId,
        String itemType,
        String shelterId,
        int quantity,
        long requestVersion
) {}
