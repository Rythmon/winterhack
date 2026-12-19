package com.blanketrun.dto;

import com.blanketrun.model.ItemType;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record CreateClaimRequest(
        @NotBlank(message = "cpId is required")
        String cpId,

        @NotNull(message = "itemType is required")
        ItemType itemType,

        @NotBlank(message = "shelterId is required")
        String shelterId,

        @NotNull(message = "quantity is required")
        @Min(value = 1, message = "quantity must be at least 1")
        @Max(value = 1000, message = "quantity must not exceed 1000")
        Integer quantity,

        @Min(value = 1, message = "requestVersion must be at least 1")
        Long requestVersion
) {}
