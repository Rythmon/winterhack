package com.blanketrun.dto;

import com.blanketrun.model.CollectionPoint;

import java.util.Map;

public record CollectionPointResponse(
        String cpId,
        String name,
        Double lat,
        Double lng,
        String address,
        Boolean active,
        Map<String, Integer> stockSummary
){
    public static CollectionPointResponse from(CollectionPoint cp, Map<String, Integer> stockSummary) {
        return new CollectionPointResponse(
                cp.getCpId(),
                cp.getName(),
                cp.getLat(),
                cp.getLng(),
                cp.getAddress(),
                cp.getActive(),
                stockSummary == null ? Map.of() : stockSummary
        );
    }
}
