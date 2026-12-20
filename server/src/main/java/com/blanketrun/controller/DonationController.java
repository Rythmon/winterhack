package com.blanketrun.controller;

import com.blanketrun.dto.DonationResponse;
import com.blanketrun.exception.ApiError;
import com.blanketrun.security.CurrentActor;
import com.blanketrun.service.StockService;
import com.blanketrun.service.WorkflowService;
import com.blanketrun.service.WorkflowExtrasService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import com.blanketrun.security.CurrentActor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/donations")
@Tag(name = "Donations")
public class DonationController {
    private static final Logger log = LoggerFactory.getLogger(DonationController.class);

    private final StockService stockService;
    private final ObjectProvider<WorkflowService> workflowService;
    private final ObjectProvider<WorkflowExtrasService> workflowExtrasService;

    public DonationController(StockService stockService, ObjectProvider<WorkflowService> workflowService,
                              ObjectProvider<WorkflowExtrasService> workflowExtrasService) {
        this.stockService = stockService;
        this.workflowService = workflowService;
        this.workflowExtrasService = workflowExtrasService;
    }

    @Operation(
            summary = "Confirm receipt of a submitted donation (COORDINATOR)",
            description = "Transitions SUBMITTED -> RECEIVED and atomically credits stock (available, totalDonated) and StockLedger. Idempotent if already RECEIVED."
    )
    @ApiResponses({
            @ApiResponse(
                    responseCode = "200",
                    description = "Donation confirmed (or already RECEIVED)",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = DonationResponse.class))
            ),
            @ApiResponse(
                    responseCode = "400",
                    description = "Missing or blank X-Actor-Id header",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ApiError.class))
            ),
            @ApiResponse(
                    responseCode = "404",
                    description = "Donation not found",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ApiError.class))
            )
    })
    @PreAuthorize("hasRole('INVENTORY_MANAGER')")
    @PostMapping("/{donationId}/confirm")
    public ResponseEntity<DonationResponse> confirmDonation(
            @PathVariable String donationId,
            Authentication authentication) {
        WorkflowExtrasService extras = workflowExtrasService.getIfAvailable();
        if (extras != null) extras.confirmDonorDropoff(donationId, CurrentActor.id(authentication));
        DonationResponse confirmed = stockService.confirmDonation(donationId, CurrentActor.id(authentication));
        try {
            WorkflowService workflow = workflowService.getIfAvailable();
            if (workflow != null) workflow.replanOpenNeeds();
        } catch (RuntimeException e) {
            log.error("Donation was confirmed, but community need replanning must be retried", e);
        }
        return ResponseEntity.ok(confirmed);
    }

    @PreAuthorize("hasRole('INVENTORY_MANAGER')")
    @Operation(summary = "List donations (optionally filtered by status and/or cpId)")
    @GetMapping
    public List<DonationResponse> listDonations(
            @Parameter(description = "Optional status filter: SUBMITTED or RECEIVED")
            @RequestParam(required = false) String status,
            @Parameter(description = "Optional collection point ID filter")
            @RequestParam(required = false) String cpId) {
        return stockService.listDonations(status, cpId);
    }

    @PreAuthorize("hasRole('INVENTORY_MANAGER')")
    @GetMapping("/pickup-states")
    public java.util.Map<String, String> pickupStates() {
        List<String> ids = stockService.listDonations("SUBMITTED", null).stream()
                .map(DonationResponse::donationId).toList();
        WorkflowService workflow = workflowService.getIfAvailable();
        return workflow == null ? java.util.Map.of() : workflow.donorPickupStates(ids);
    }

    @PreAuthorize("hasAnyRole('DONOR', 'INVENTORY_MANAGER')")
    @Operation(summary = "List donations submitted by the current donor")
    @GetMapping("/mine")
    public List<DonationResponse> listMyDonations(Authentication authentication) {
        return stockService.getMyDonations(CurrentActor.id(authentication));
    }
}
