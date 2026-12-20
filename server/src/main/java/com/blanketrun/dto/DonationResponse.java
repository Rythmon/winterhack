package com.blanketrun.dto;

import com.blanketrun.model.Donation;

public record DonationResponse(
        String donationId,
        String cpId,
        String itemType,
        int qty,
        String status,
        String donorId,
        String requestId,
        String shortageId,
        String note,
        String createdAt,
        String confirmedAt,
        String confirmedBy,
        Double latitude,
        Double longitude,
        boolean autoCaptureHolds,
        Integer capturedQty,
        Integer routedToAvailable
) {
    public static DonationResponse from(Donation d) {
        return new DonationResponse(
                d.getDonationId(),
                d.getCpId(),
                d.getItemType(),
                d.getQty(),
                d.getStatus(),
                d.getDonorId(),
                d.getRequestId(),
                d.getShortageId(),
                d.getNote(),
                d.getCreatedAt(),
                d.getConfirmedAt(),
                d.getConfirmedBy(),
                d.getLatitude(),
                d.getLongitude(),
                Boolean.TRUE.equals(d.getAutoCaptureHolds()),
                d.getCapturedQty(),
                d.getRoutedToAvailable()
        );
    }
}
