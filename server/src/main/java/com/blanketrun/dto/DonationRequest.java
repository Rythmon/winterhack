package com.blanketrun.dto;

import com.blanketrun.model.ItemType;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record DonationRequest(
        @NotNull(message = "itemType is required")
        ItemType itemType,

        @NotNull(message = "qty is required")
        @Min(value = 1, message = "qty must be at least 1")
        @Max(value = 10_000, message = "qty cannot exceed 10000 per donation")
        Integer qty,

        @Size(max = 200, message = "note must be 200 characters or fewer")
        String note,

        @Size(max = 100, message = "requestId must be 100 characters or fewer")
        String requestId,
        Double latitude,
        Double longitude,
        @Size(max = 150, message = "shortageId must be 150 characters or fewer")
        String shortageId,
        Boolean autoCaptureHolds
) {
        public DonationRequest(ItemType itemType, Integer qty, String note) {
                this(itemType, qty, note, null, null, null, null, Boolean.FALSE);
        }

        public DonationRequest(ItemType itemType, Integer qty, String note, String requestId) {
                this(itemType, qty, note, requestId, null, null, null, Boolean.FALSE);
        }

        public DonationRequest(ItemType itemType, Integer qty, String note, String requestId,
                               Double latitude, Double longitude) {
                this(itemType, qty, note, requestId, latitude, longitude, null, Boolean.FALSE);
        }

        public DonationRequest(ItemType itemType, Integer qty, String note, String requestId,
                               Double latitude, Double longitude, String shortageId) {
                this(itemType, qty, note, requestId, latitude, longitude, shortageId, Boolean.FALSE);
        }

        /** Backwards-compatible overload for callers that provide a shortage ID without the hold flag. */
        public DonationRequest(ItemType itemType, Integer qty, String note, String requestId,
                               Double latitude, Double longitude, String shortageId) {
                this(itemType, qty, note, requestId, latitude, longitude, Boolean.FALSE, shortageId);
        }

        public boolean shouldAutoCaptureHolds() {
                return Boolean.TRUE.equals(autoCaptureHolds);
        }

        public String normalizedRequestId() {
                return (requestId == null || requestId.isBlank()) ? null : requestId.trim();
        }
}

