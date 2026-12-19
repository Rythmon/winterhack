package com.blanketrun.controller;

import com.blanketrun.service.FrontendWorkflowStore;
import com.blanketrun.service.FrontendWorkflowService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
public class FrontendWorkflowController {
    private final FrontendWorkflowService store;

    public FrontendWorkflowController(FrontendWorkflowService store) {
        this.store = store;
    }

    @PostMapping("/donation-requests")
    public FrontendWorkflowStore.DonationRequest createDonationRequest(
            @RequestHeader("X-Actor-Id") String actorId,
            @Valid @RequestBody FrontendWorkflowStore.DonationRequestInput input) {
        require(actorId);
        if (input.locality() == null || input.locality().isBlank() || input.quantity() < 1 || input.quantity() > 10000
                || input.itemType() == null || !List.of("BLANKET", "JACKET_ADULT", "SWEATER_KID", "SHAWL").contains(input.itemType())
                || (input.note() != null && input.note().length() > 200)) {
            throw new IllegalArgumentException("Invalid donation request details");
        }
        return store.createDonation(actorId.trim(), input);
    }

    @GetMapping("/donation-requests/mine")
    public List<FrontendWorkflowStore.DonationRequest> myDonationRequests(@RequestHeader("X-Actor-Id") String actorId) {
        require(actorId);
        return store.donations(actorId.trim(), null);
    }

    @GetMapping("/donation-requests")
    public List<FrontendWorkflowStore.DonationRequest> donationRequestInbox(@RequestParam(required = false) String status) {
        return store.donations(null, status);
    }

    @PostMapping("/donation-requests/{id}/{decision}")
    public FrontendWorkflowStore.DonationRequest decideDonationRequest(@PathVariable String id, @PathVariable String decision) {
        if (!List.of("approve", "decline").contains(decision.toLowerCase())) throw new IllegalArgumentException("Decision must be approve or decline");
        return store.decideDonation(id, decision);
    }

    @PostMapping("/community-requests")
    public FrontendWorkflowStore.CommunityRequest createCommunityRequest(
            @RequestHeader("X-Actor-Id") String actorId,
            @Valid @RequestBody FrontendWorkflowStore.CommunityRequestInput input) {
        require(actorId);
        if (input.title() == null || input.title().isBlank() || input.address() == null || input.address().isBlank()
                || input.quantity() < 1 || input.itemType() == null
                || !List.of("BLANKET", "JACKET_ADULT", "SWEATER_KID", "SHAWL").contains(input.itemType())) {
            throw new IllegalArgumentException("Invalid community request details");
        }
        return store.createCommunity(actorId.trim(), input);
    }

    @GetMapping("/community-requests")
    public List<FrontendWorkflowStore.CommunityRequest> communityRequests() {
        return store.communities();
    }

    @PostMapping("/community-runs")
    public FrontendWorkflowStore.CommunityRun createCommunityRun(
            @RequestHeader("X-Actor-Id") String actorId,
            @Valid @RequestBody FrontendWorkflowStore.CommunityRunInput input) {
        require(actorId);
        if (input.quantity() < 1 || input.itemType() == null || input.collectionPoint() == null || input.shelter() == null) {
            throw new IllegalArgumentException("Invalid run request details");
        }
        return store.createRun(actorId.trim(), input);
    }

    @GetMapping("/community-runs/mine")
    public List<FrontendWorkflowStore.CommunityRun> myCommunityRuns(@RequestHeader("X-Actor-Id") String actorId) {
        require(actorId);
        return store.runs(actorId.trim(), null);
    }

    @GetMapping("/community-runs")
    public List<FrontendWorkflowStore.CommunityRun> communityRunInbox(@RequestParam(required = false) String status) {
        return store.runs(null, status);
    }

    @PostMapping("/community-runs/{id}/decision")
    public FrontendWorkflowStore.CommunityRun decideCommunityRun(@PathVariable String id, @RequestParam String decision) {
        if (!List.of("APPROVE", "DECLINE").contains(decision.toUpperCase())) throw new IllegalArgumentException("Invalid run decision");
        return store.updateRun(id, "APPROVE".equalsIgnoreCase(decision) ? "APPROVED" : "DECLINED", null);
    }

    @PostMapping("/community-runs/{id}/status")
    public FrontendWorkflowStore.CommunityRun updateCommunityRun(
            @PathVariable String id, @RequestParam String status, @RequestHeader("X-Actor-Id") String actorId) {
        require(actorId);
        if (!List.of("IN_TRANSIT", "DELIVERED", "DECLINED").contains(status.toUpperCase())) throw new IllegalArgumentException("Invalid run status");
        return store.updateRun(id, status.toUpperCase(), actorId.trim());
    }

    private static void require(String actorId) {
        if (actorId == null || actorId.isBlank()) throw new IllegalArgumentException("X-Actor-Id header is required");
    }
}
