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
        String note

) {

        @Override
        public ItemType itemType() {
                return itemType;
        }

        @Override
        public String note() {
                return note;
        }

        @Override
        public Integer qty() {
                return qty;
        }
}
