package com.blanketrun.service;

import com.blanketrun.dto.CreateVolunteerDonationRequest;
import com.blanketrun.dto.VolunteerDonationRequestResponse;
import com.blanketrun.exception.ForbiddenException;
import com.blanketrun.exception.NotFoundException;
import com.blanketrun.model.ItemType;
import com.blanketrun.model.VolunteerDonationRequest;
import com.blanketrun.repository.VolunteerDonationRequestRepository;
import com.blanketrun.util.Timestamps;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class VolunteerDonationRequestService {

    private final VolunteerDonationRequestRepository repository;

    public VolunteerDonationRequestService(VolunteerDonationRequestRepository repository) {
        this.repository = repository;
    }

    public VolunteerDonationRequestResponse create(
            CreateVolunteerDonationRequest req,
            String actorId,
            String actorName
    ) {
        String id = "vdr-" + UUID.randomUUID();
        String nowIso = Timestamps.format(Instant.now());
        VolunteerDonationRequest entity = new VolunteerDonationRequest();
        entity.setRequestId(id);
        entity.setItemType(req.itemType().name());
        entity.setQuantity(req.quantity());
        entity.setDonated(0);
        entity.setStatus("PENDING");
        entity.setLocality(req.locality().trim());
        entity.setNote(req.note() == null ? "" : req.note().trim());
        entity.setCreatedAt(nowIso);
        entity.setUpdatedAt(nowIso);
        entity.setVolunteerId(actorId);
        entity.setVolunteerName((actorName == null || actorName.isBlank()) ? "Volunteer" : actorName.trim());
        entity.setLatitude(req.latitude());
        entity.setLongitude(req.longitude());
        entity.setVersion(1L);

        repository.create(entity);
        return toResponse(entity, null);
    }

    public VolunteerDonationRequestResponse getById(String id) {
        VolunteerDonationRequest entity = repository.findById(id)
                .orElseThrow(() -> new NotFoundException("Donation request not found: " + id, Map.of("id", id)));
        return toResponse(entity, null);
    }

    public List<VolunteerDonationRequestResponse> getMine(String actorId) {
        return repository.findByVolunteerId(actorId).stream()
                .map(e -> toResponse(e, null))
                .toList();
    }

    public List<VolunteerDonationRequestResponse> getNearbyApproved(Double lat, Double lng, Double radiusKm) {
        return repository.findByStatus("APPROVED").stream()
                .map(e -> {
                    Double km = computeDistanceKm(lat, lng, e.getLatitude(), e.getLongitude());
                    return new Object[]{e, km};
                })
                .filter(pair -> {
                    Double km = (Double) pair[1];
                    return radiusKm == null || km == null || km <= radiusKm;
                })
                .sorted(Comparator
                        .comparing((Object[] p) -> (Double) p[1], Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(p -> ((VolunteerDonationRequest) p[0]).getCreatedAt(), Comparator.reverseOrder()))
                .map(pair -> toResponse((VolunteerDonationRequest) pair[0], (Double) pair[1]))
                .toList();
    }

    public List<VolunteerDonationRequestResponse> getInbox() {
        return repository.findByStatus("PENDING").stream()
                .map(e -> toResponse(e, null))
                .toList();
    }

    public VolunteerDonationRequestResponse decide(String id, String decision, String actorId, String actorRole) {
        if (!"INVENTORY_MANAGER".equalsIgnoreCase(actorRole == null ? "" : actorRole.trim())) {
            throw new ForbiddenException("Only inventory managers can approve or decline donation requests");
        }
        String nextStatus = "APPROVE".equals(decision) ? "APPROVED" : "DECLINED";
        VolunteerDonationRequest updated = repository.decide(id, nextStatus, actorId, Timestamps.format(Instant.now()));
        return toResponse(updated, null);
    }

    public void recordDonation(String requestId, int qty) {
        repository.recordDonation(requestId, qty, Timestamps.format(Instant.now()));
    }

    private static VolunteerDonationRequestResponse toResponse(VolunteerDonationRequest e, Double distanceKm) {
        return new VolunteerDonationRequestResponse(
                e.getRequestId(),
                ItemType.valueOf(e.getItemType()),
                e.getQuantity(),
                e.getDonated(),
                e.getStatus(),
                e.getLocality(),
                e.getNote(),
                e.getCreatedAt(),
                new VolunteerDonationRequestResponse.VolunteerInfo(e.getVolunteerName()),
                distanceKm
        );
    }

    private static Double computeDistanceKm(Double lat1, Double lng1, Double lat2, Double lng2) {
        if (lat1 == null || lng1 == null || lat2 == null || lng2 == null) return null;
        double r = 6371.0;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        double c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
        return Math.round(r * c * 10.0) / 10.0;
    }
}
