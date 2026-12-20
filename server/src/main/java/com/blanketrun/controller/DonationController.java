package com.blanketrun.controller;

import com.blanketrun.dto.DonationResponse;
import com.blanketrun.exception.ApiError;
import com.blanketrun.security.CurrentActor;
import com.blanketrun.service.StockService;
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
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/donations")
@Tag(name = "Donations")
public class DonationController {

    private final StockService stockService;

    public DonationController(StockService stockService) {
        this.stockService = stockService;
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
        return ResponseEntity.ok(stockService.confirmDonation(donationId, CurrentActor.id(authentication)));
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

    @PreAuthorize("hasAnyRole('DONOR', 'INVENTORY_MANAGER')")
    @Operation(summary = "List donations submitted by the current donor")
    @GetMapping("/mine")
    public List<DonationResponse> listMyDonations(Authentication authentication) {
        return stockService.getMyDonations(CurrentActor.id(authentication));
    }
}
