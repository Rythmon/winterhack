package com.blanketrun.service;

import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Temporary in-memory storage for workflows that do not yet have DynamoDB tables. */
@Service
public class FrontendWorkflowStore {
    private final Map<String, DonationRequest> donationRequests = new ConcurrentHashMap<>();
    private final Map<String, CommunityRequest> communityRequests = new ConcurrentHashMap<>();
    private final Map<String, CommunityRun> communityRuns = new ConcurrentHashMap<>();

    public DonationRequest createDonationRequest(String actorId, DonationRequestInput input) {
        var request = new DonationRequest(UUID.randomUUID().toString(), input.locality().trim(), input.itemType(),
                input.quantity(), 0, "PENDING", input.note() == null ? "" : input.note().trim(),
                input.latitude(), input.longitude(), actorId, Instant.now().toString());
        donationRequests.put(request.id(), request);
        return request;
    }

    public List<DonationRequest> donationRequests(String actorId, String status) {
        return donationRequests.values().stream()
                .filter(r -> actorId == null || actorId.equals(r.volunteerId()))
                .filter(r -> status == null || status.equalsIgnoreCase(r.status()))
                .sorted(Comparator.comparing(DonationRequest::createdAt).reversed()).toList();
    }

    public DonationRequest decideDonationRequest(String id, String decision) {
        return donationRequests.compute(id, (key, value) -> {
            if (value == null) throw new IllegalArgumentException("Donation request not found: " + id);
            if (!"PENDING".equals(value.status())) throw new IllegalArgumentException("Donation request is no longer pending");
            return value.withStatus("APPROVE".equalsIgnoreCase(decision) ? "APPROVED" : "DECLINED");
        });
    }

    public CommunityRequest createCommunityRequest(String actorId, CommunityRequestInput input) {
        var request = new CommunityRequest(UUID.randomUUID().toString(), input.title().trim(), input.address().trim(),
                input.itemType(), input.quantity(), input.urgency(), input.latitude(), input.longitude(), actorId,
                Instant.now().toString(), false);
        communityRequests.put(request.id(), request);
        return request;
    }

    public List<CommunityRequest> communityRequests() {
        return communityRequests.values().stream().sorted(Comparator.comparing(CommunityRequest::createdAt).reversed()).toList();
    }

    public CommunityRun createCommunityRun(String actorId, CommunityRunInput input) {
        var run = new CommunityRun("community-run-" + UUID.randomUUID(), input.itemType(), input.quantity(), input.urgency(),
                "PENDING", input.distanceKm(), Instant.now().toString(), actorId, input.collectionPoint(), input.shelter());
        communityRuns.put(run.id(), run);
        return run;
    }

    public List<CommunityRun> communityRuns(String actorId, String status) {
        return communityRuns.values().stream()
                .filter(r -> actorId == null || actorId.equals(r.volunteerId()))
                .filter(r -> status == null || status.equalsIgnoreCase(r.status()))
                .sorted(Comparator.comparing(CommunityRun::createdAt).reversed()).toList();
    }

    public CommunityRun updateCommunityRun(String id, String status, String actorId) {
        return communityRuns.compute(id, (key, value) -> {
            if (value == null) throw new IllegalArgumentException("Run not found: " + id);
            if (actorId != null && !actorId.equals(value.volunteerId())) throw new IllegalArgumentException("Only the requesting volunteer can update this run");
            boolean valid = switch (status) {
                case "APPROVED", "DECLINED" -> "PENDING".equals(value.status());
                case "IN_TRANSIT" -> "APPROVED".equals(value.status());
                case "DELIVERED" -> "IN_TRANSIT".equals(value.status());
                default -> false;
            };
            if (!valid) throw new IllegalArgumentException("Invalid run status transition");
            return value.withStatus(status);
        });
    }

    public record DonationRequestInput(String locality, String itemType, int quantity, String note, Double latitude, Double longitude) {}
    public record DonationRequest(String id, String locality, String itemType, int quantity, int donated, String status,
                                  String note, Double latitude, Double longitude, String volunteerId, String createdAt) {
        DonationRequest withStatus(String next) {
            return new DonationRequest(id, locality, itemType, quantity, donated, next, note, latitude, longitude, volunteerId, createdAt);
        }
    }
    public record CommunityRequestInput(String title, String address, String itemType, int quantity, int urgency,
                                        Double latitude, Double longitude) {}
    public record CommunityRequest(String id, String title, String address, String itemType, int quantity, int urgency,
                                   Double latitude, Double longitude, String actorId, String createdAt, boolean fulfilled) {}
    public record CommunityRunInput(String itemType, int quantity, int urgency, Double distanceKm,
                                    Object collectionPoint, Object shelter) {}
    public record CommunityRun(String id, String itemType, int quantity, int urgency, String status, Double distanceKm,
                               String createdAt, String volunteerId, Object collectionPoint, Object shelter) {
        CommunityRun withStatus(String next) {
            return new CommunityRun(id, itemType, quantity, urgency, next, distanceKm, createdAt, volunteerId, collectionPoint, shelter);
        }
    }
}
