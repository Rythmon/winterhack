package com.blanketrun.dto;

import com.blanketrun.model.ItemType;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record CreateVolunteerDonationRequest(
        @NotBlank(message = "locality is required")
        @Size(max = 120, message = "locality must be 120 characters or fewer")
        String locality,

        @NotNull(message = "itemType is required")
        ItemType itemType,

        @NotNull(message = "quantity is required")
        @Min(value = 1, message = "quantity must be at least 1")
        @Max(value = 10_000, message = "quantity cannot exceed 10000")
        Integer quantity,

        @Size(max = 200, message = "note must be 200 characters or fewer")
        String note,

        Double latitude,
        Double longitude
) {}
