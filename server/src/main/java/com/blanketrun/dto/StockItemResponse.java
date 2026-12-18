package com.blanketrun.dto;

import com.blanketrun.model.Stock;

public record StockItemResponse(
        String cpId,
        String itemType,
        Integer available,
        Integer reserved,
        Integer delivered,
        Integer totalDonated,
        Integer version,
        String updatedAt
) {
    public static StockItemResponse from(Stock s) {
        return new StockItemResponse(
                s.getCpId(),
                s.getItemType(),
                s.getAvailable(),
                s.getReserved(),
                s.getDelivered(),
                s.getTotalDonated(),
                s.getVersion(),
                s.getUpdatedAt()
        );
    }
}
