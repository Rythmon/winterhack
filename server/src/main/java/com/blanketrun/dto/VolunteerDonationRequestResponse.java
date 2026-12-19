package com.blanketrun.dto;

import com.blanketrun.model.ItemType;

public record VolunteerDonationRequestResponse(
        String id,
        ItemType itemType,
        int quantity,
        int donated,
        String status,
        String locality,
        String note,
        String createdAt,
        VolunteerInfo volunteer,
        Double distanceKm
) {
    public record VolunteerInfo(String name) {}
}
