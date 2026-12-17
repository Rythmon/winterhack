package com.blanketrun.dto;

import com.blanketrun.model.ItemType;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

public record UpdateShelterRequest(
        @NotNull(message = "itemType is required")
        ItemType itemType,

        @NotNull(message = "needed is required")
        @Min(value = 0, message = "needed cannot be negative")
        Integer needed,

        Long expectedVersion
) {}
