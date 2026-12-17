package com.blanketrun.dto;

import com.blanketrun.model.ItemType;
import com.blanketrun.model.RequestStatus;
import com.blanketrun.model.ShelterRequest;

public record ShelterRequestResponse(
        String shelterId,
        ItemType itemType,
        Integer needed,
        Integer fulfilled,
        Integer inTransit,
        Integer remainingNeed,
        Integer unfulfilled,
        RequestStatus status,
        Long version,
        String updatedAt
) {
    public static ShelterRequestResponse from(ShelterRequest req) {
        return new ShelterRequestResponse(
                req.getShelterId(),
                req.getItemType(),
                req.getNeeded(),
                req.getFulfilled(),
                req.getInTransit(),
                req.getRemainingNeed(),
                req.getUnfulfilled(),
                req.getStatus(),
                req.getVersion(),
                req.getUpdatedAt()
        );
    }
}
