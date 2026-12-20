package com.blanketrun.controller;

import com.blanketrun.dto.ShelterRequestResponse;
import com.blanketrun.dto.ShelterResponse;
import com.blanketrun.dto.UpdateShelterRequest;
import com.blanketrun.exception.ForbiddenException;
import com.blanketrun.security.CurrentActor;
import com.blanketrun.service.ClusterService;
import com.blanketrun.service.ShelterService;
import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/shelters")
@Tag(name = "Shelters")
public class ShelterController {

    private final ShelterService shelterService;
    private final ClusterService clusterService;

    public ShelterController(ShelterService shelterService, ClusterService clusterService) {
        this.shelterService = shelterService;
        this.clusterService = clusterService;
    }

    @PreAuthorize("hasAnyRole('DONOR', 'VOLUNTEER', 'SHELTER', 'INVENTORY_MANAGER')")
    @Operation(summary = "List shelters with their open needs (SHELTER sees only its own shelter)")
    @GetMapping
    public List<ShelterResponse> listShelters(Authentication authentication) {
        if (isIsolatedShelter(authentication)) {
            return List.of(shelterService.getById(CurrentActor.shelterId(authentication)));
        }
        return shelterService.getAllWithOpenRequests();
    }

    @PreAuthorize("hasAnyRole('DONOR', 'VOLUNTEER', 'SHELTER', 'INVENTORY_MANAGER')")
    @Operation(summary = "Get a single shelter with all its requests")
    @GetMapping("/{shelterId}")
    public ShelterResponse getShelter(@PathVariable String shelterId, Authentication authentication) {
        enforceShelterOwnership(shelterId, authentication);
        return shelterService.getById(shelterId);
    }

    @PreAuthorize("hasAnyRole('SHELTER', 'INVENTORY_MANAGER')")
    @Operation(summary = "Create or update a shelter's need for an item type (SHELTER / INVENTORY_MANAGER)")
    @PutMapping("/{shelterId}/requests")
    public ShelterRequestResponse upsertShelterRequest(
            @PathVariable String shelterId,
            @Valid @RequestBody UpdateShelterRequest request,
            Authentication authentication) {
        enforceShelterOwnership(shelterId, authentication);
        return shelterService.upsertRequest(shelterId, request);
    }

    @PreAuthorize("hasRole('INVENTORY_MANAGER')")
    @Operation(summary = "Assign a shelter to a spatial cluster and refresh RouteCache via cluster_assigner_lambda")
    @PostMapping("/{shelterId}/assign-cluster")
    public JsonNode assignCluster(
            @PathVariable String shelterId,
            @RequestBody(required = false) Map<String, Object> options) {
        return clusterService.assignShelterCluster(shelterId, options);
    }

    private boolean isIsolatedShelter(Authentication auth) {
        return CurrentActor.hasRole(auth, "SHELTER") && !CurrentActor.hasRole(auth, "INVENTORY_MANAGER");
    }

    private void enforceShelterOwnership(String shelterId, Authentication auth) {
        if (isIsolatedShelter(auth) && !shelterId.equals(CurrentActor.shelterId(auth))) {
            throw new ForbiddenException("Shelters cannot access or modify another shelter's data");
        }
    }
}
