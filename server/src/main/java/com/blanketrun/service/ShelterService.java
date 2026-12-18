package com.blanketrun.service;

import com.blanketrun.dto.ShelterRequestResponse;
import com.blanketrun.dto.ShelterResponse;
import com.blanketrun.dto.UpdateShelterRequest;
import com.blanketrun.exception.ConflictException;
import com.blanketrun.exception.NotFoundException;
import com.blanketrun.model.ItemType;
import com.blanketrun.model.RequestStatus;
import com.blanketrun.model.Shelter;
import com.blanketrun.model.ShelterRequest;
import com.blanketrun.repository.ShelterRepository;
import com.blanketrun.repository.ShelterRequestRepository;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

@Service
public class ShelterService {

    private final ShelterRepository shelterRepository;
    private final ShelterRequestRepository shelterRequestRepository;

    public ShelterService(ShelterRepository shelterRepository,
                          ShelterRequestRepository shelterRequestRepository) {
        this.shelterRepository = shelterRepository;
        this.shelterRequestRepository = shelterRequestRepository;
    }

    public List<ShelterResponse> getAllWithOpenRequests() {
        List<Shelter> shelters = shelterRepository.findAll();

        Map<String, List<ShelterRequestResponse>> openRequestsByShelter =
                shelterRequestRepository.findByStatus("OPEN").stream()
                        .map(ShelterRequestResponse::from)
                        .collect(Collectors.groupingBy(ShelterRequestResponse::shelterId));

        return shelters.stream()
                .map(s -> ShelterResponse.from(s, openRequestsByShelter.getOrDefault(s.getShelterId(), List.of())))
                .toList();
    }

    public ShelterResponse getById(String shelterId) {
        Shelter shelter = shelterRepository.findById(shelterId)
                .orElseThrow(() -> new NotFoundException(
                        "Shelter not found: " + shelterId,
                        Map.of("shelterId", shelterId)
                ));

        List<ShelterRequestResponse> requests = shelterRequestRepository.findByShelterId(shelterId).stream()
                .map(ShelterRequestResponse::from)
                .toList();

        return ShelterResponse.from(shelter, requests);
    }

    public ShelterRequestResponse upsertRequest(String shelterId, UpdateShelterRequest dto) {
        shelterRepository.findById(shelterId)
                .orElseThrow(() -> new NotFoundException(
                        "Shelter not found: " + shelterId,
                        Map.of("shelterId", shelterId)
                ));

        ItemType itemType = dto.itemType();
        int newNeeded = dto.needed();

        ShelterRequest existing = shelterRequestRepository
                .findByKey(shelterId, itemType.name())
                .orElse(null);

        if (existing == null) {
            if (dto.expectedVersion() != null && dto.expectedVersion() > 0) {
                throw new ConflictException(
                        "VERSION_CONFLICT",
                        "Request does not exist yet; omit expectedVersion to create it",
                        Map.of("shelterId", shelterId, "itemType", itemType.name())
                );
            }
            try {
                shelterRequestRepository.createRequest(shelterId, itemType, newNeeded);
            } catch (ConditionalCheckFailedException e) {
                throw new ConflictException(
                        "VERSION_CONFLICT",
                        "Request was created concurrently; refresh and retry",
                        Map.of("shelterId", shelterId, "itemType", itemType.name())
                );
            }
        } else {
            Long currentVersion = existing.getVersion();
            if (dto.expectedVersion() == null || !Objects.equals(dto.expectedVersion(), currentVersion)) {
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("shelterId", shelterId);
                details.put("itemType", itemType.name());
                details.put("currentVersion", currentVersion);
                throw new ConflictException(
                        "VERSION_CONFLICT",
                        "Shelter request version mismatch; refresh and retry",
                        details
                );
            }

            validateExistingCounters(existing, shelterId, itemType);

            int fulfilled = existing.getFulfilled();
            if (newNeeded < fulfilled) {
                throw new ConflictException(
                        "NEED_BELOW_FULFILLED",
                        "Needed quantity cannot be less than already fulfilled quantity (" + fulfilled + ")",
                        Map.of("fulfilled", fulfilled, "requestedNeeded", newNeeded)
                );
            }

            int currentNeeded = existing.getNeeded();
            int delta = newNeeded - currentNeeded;
            RequestStatus newStatus = (newNeeded == fulfilled) ? RequestStatus.FULFILLED : RequestStatus.OPEN;

            try {
                shelterRequestRepository.updateRequest(
                        shelterId, itemType, newNeeded, delta, newStatus, dto.expectedVersion()
                );
            } catch (ConditionalCheckFailedException e) {
                throw new ConflictException(
                        "VERSION_CONFLICT",
                        "Shelter request was modified concurrently; refresh and retry",
                        Map.of("shelterId", shelterId, "itemType", itemType.name())
                );
            }
        }

        ShelterRequest updated = shelterRequestRepository.findByKey(shelterId, itemType.name())
                .orElseThrow(() -> new NotFoundException(
                        "Shelter request not found after save",
                        Map.of("shelterId", shelterId, "itemType", itemType.name())
                ));

        return ShelterRequestResponse.from(updated);
    }

    private void validateExistingCounters(ShelterRequest existing, String shelterId, ItemType itemType) {
        List<String> missing = new ArrayList<>();
        if (existing.getNeeded() == null) {
            missing.add("needed");
        }
        if (existing.getFulfilled() == null) {
            missing.add("fulfilled");
        }
         if (existing.getInTransit() == null) missing.add("inTransit");
         if (existing.getRemainingNeed() == null) missing.add("remainingNeed");
         if (existing.getUnfulfilled() == null) missing.add("unfulfilled");
        if (!missing.isEmpty()) {
            throw new IllegalStateException(
                    "Shelter request (" + shelterId + ", " + itemType.name()
                            + ") is missing required counter attribute(s): " + String.join(", ", missing)
            );
        }
    }
}