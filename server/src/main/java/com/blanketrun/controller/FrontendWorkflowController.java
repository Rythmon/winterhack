package com.blanketrun.controller;

import com.blanketrun.security.CurrentActor;
import com.blanketrun.service.FrontendWorkflowStore;
import com.blanketrun.service.FrontendWorkflowService;
import com.blanketrun.exception.ConflictException;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
public class FrontendWorkflowController {
    private final FrontendWorkflowService store;

    @Value("${workflow.canonical-enabled:false}")
    private boolean canonicalWorkflowEnabled;

    private void requireLegacyWorkflow() {
        if (canonicalWorkflowEnabled) throw new ConflictException("LEGACY_FLOW_DISABLED",
                "Use the current needs and runs workflow", Map.of());
    }

    public FrontendWorkflowController(FrontendWorkflowService store) {
        this.store = store;
    }

    @PreAuthorize("hasAnyRole('VOLUNTEER', 'INVENTORY_MANAGER', 'SHELTER')")
    @PostMapping("/community-requests")
    public FrontendWorkflowStore.CommunityRequest createCommunityRequest(
            Authentication authentication,
            @Valid @RequestBody FrontendWorkflowStore.CommunityRequestInput input) {
        String actorId = CurrentActor.id(authentication);
        requireLegacyWorkflow();
        if (input.title() == null || input.title().isBlank() || input.address() == null || input.address().isBlank()
                || input.quantity() < 1 || input.itemType() == null
                || !List.of("BLANKET", "JACKET_ADULT", "SWEATER_KID", "SHAWL").contains(input.itemType())) {
            throw new IllegalArgumentException("Invalid community request details");
        }
        return store.createCommunity(actorId, input);
    }

    @GetMapping("/community-requests")
    public List<FrontendWorkflowStore.CommunityRequest> communityRequests() {
        return store.communities();
    }

    @PreAuthorize("hasRole('VOLUNTEER')")
    @PostMapping("/community-runs")
    public FrontendWorkflowStore.CommunityRun createCommunityRun(
            Authentication authentication,
            @Valid @RequestBody FrontendWorkflowStore.CommunityRunInput input) {
        requireLegacyWorkflow();
        String actorId = CurrentActor.id(authentication);
        if (input.quantity() < 1 || input.itemType() == null || input.collectionPoint() == null || input.shelter() == null) {
            throw new IllegalArgumentException("Invalid run request details");
        }
        return store.createRun(actorId, input);
    }

    @PreAuthorize("hasRole('VOLUNTEER')")
    @GetMapping("/community-runs/mine")
    public List<FrontendWorkflowStore.CommunityRun> myCommunityRuns(Authentication authentication) {
        String actorId = CurrentActor.id(authentication);
        return store.runs(actorId, null);
    }

    @PreAuthorize("hasRole('INVENTORY_MANAGER')")
    @GetMapping("/community-runs")
    public List<FrontendWorkflowStore.CommunityRun> communityRunInbox(@RequestParam(required = false) String status) {
        return store.runs(null, status);
    }

    @PreAuthorize("hasRole('INVENTORY_MANAGER')")
    @PostMapping("/community-runs/{id}/decision")
    public FrontendWorkflowStore.CommunityRun decideCommunityRun(@PathVariable String id, @RequestParam String decision) {
        requireLegacyWorkflow();
        if (!List.of("APPROVE", "DECLINE").contains(decision.toUpperCase())) throw new IllegalArgumentException("Invalid run decision");
        return store.updateRun(id, "APPROVE".equalsIgnoreCase(decision) ? "APPROVED" : "DECLINED", null);
    }

    @PreAuthorize("hasRole('VOLUNTEER')")
    @PostMapping("/community-runs/{id}/status")
    public FrontendWorkflowStore.CommunityRun updateCommunityRun(
            @PathVariable String id, @RequestParam String status, Authentication authentication) {
        requireLegacyWorkflow();
        String actorId = CurrentActor.id(authentication);
        if (!List.of("IN_TRANSIT", "DELIVERED", "DECLINED").contains(status.toUpperCase())) throw new IllegalArgumentException("Invalid run status");
        return store.updateRun(id, status.toUpperCase(), actorId);
    }
}
