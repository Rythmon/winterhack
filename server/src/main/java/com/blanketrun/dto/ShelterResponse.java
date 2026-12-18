
package com.blanketrun.dto;

import com.blanketrun.model.Shelter;

import java.util.List;

public record ShelterResponse(
        String shelterId,
        String name,
        Double lat,
        Double lng,
        String address,
        String contact,
        Integer urgency,
        List<ShelterRequestResponse> requests
) {
    public static ShelterResponse from(Shelter shelter, List<ShelterRequestResponse> requests) {
        return new ShelterResponse(
                shelter.getShelterId(),
                shelter.getName(),
                shelter.getLat(),
                shelter.getLng(),
                shelter.getAddress(),
                shelter.getContact(),
                shelter.getUrgency(),
                requests == null ? List.of() : requests
        );
    }
}
