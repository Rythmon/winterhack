package com.blanketrun.controller;

import com.blanketrun.dto.CreateVolunteerDonationRequest;
import com.blanketrun.dto.DecideDonationRequest;
import com.blanketrun.dto.VolunteerDonationRequestResponse;
import com.blanketrun.security.CurrentActor;
import com.blanketrun.service.VolunteerDonationRequestService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/donation-requests")
@Tag(name = "Volunteer Donation Requests")
public class VolunteerDonationRequestController {

    private final VolunteerDonationRequestService service;

    public VolunteerDonationRequestController(VolunteerDonationRequestService service) {
        this.service = service;
    }

    @PreAuthorize("hasRole('VOLUNTEER')")
    @Operation(summary = "Volunteer raises a donation request")
    @PostMapping
    public ResponseEntity<VolunteerDonationRequestResponse> create(
            @Valid @RequestBody CreateVolunteerDonationRequest request,
            Authentication authentication
    ) {
        return ResponseEntity.status(HttpStatus.CREATED).body(
                service.create(request, CurrentActor.id(authentication), CurrentActor.displayName(authentication)));
    }

    @PreAuthorize("hasRole('VOLUNTEER')")
    @Operation(summary = "List donation requests raised by the current volunteer")
    @GetMapping("/mine")
    public List<VolunteerDonationRequestResponse> mine(Authentication authentication) {
        return service.getMine(CurrentActor.id(authentication));
    }

    @PreAuthorize("hasAnyRole('DONOR', 'VOLUNTEER', 'INVENTORY_MANAGER')")
    @Operation(summary = "List approved volunteer donation requests near a location")
    @GetMapping("/nearby")
    public List<VolunteerDonationRequestResponse> nearby(
            @RequestParam(required = false) Double lat,
            @RequestParam(required = false) Double lng,
            @RequestParam(required = false) Double radiusKm
    ) {
        return service.getNearbyApproved(lat, lng, radiusKm);
    }

    @PreAuthorize("hasRole('INVENTORY_MANAGER')")
    @Operation(summary = "List pending volunteer donation requests for inventory manager review")
    @GetMapping("/inbox")
    public List<VolunteerDonationRequestResponse> inbox() {
        return service.getInbox();
    }

    @PreAuthorize("hasRole('INVENTORY_MANAGER')")
    @Operation(summary = "Approve or decline a volunteer donation request (INVENTORY_MANAGER)")
    @PostMapping("/{id}/decision")
    public VolunteerDonationRequestResponse decide(
            @PathVariable String id,
            @Valid @RequestBody DecideDonationRequest request,
            Authentication authentication
    ) {
        return service.decide(
                id,
                request.decision(),
                CurrentActor.id(authentication),
                CurrentActor.primaryRole(authentication));
    }
}
