package com.blanketrun.controller;

import com.blanketrun.dto.DonationResponse;
import com.blanketrun.exception.ApiError;
import com.blanketrun.service.StockService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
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
    @PostMapping("/{donationId}/confirm")
    public ResponseEntity<DonationResponse> confirmDonation(
            @PathVariable String donationId,
            @Parameter(description = "Coordinator actor ID", required = true)
            @RequestHeader("X-Actor-Id") String actorId) {

        if (actorId == null || actorId.isBlank()) {
            throw new IllegalArgumentException("X-Actor-Id header is required");
        }
        return ResponseEntity.ok(stockService.confirmDonation(donationId, actorId.trim()));
    }

    @Operation(summary = "List donations (optionally filtered by status and/or cpId)")
    @GetMapping
    public List<DonationResponse> listDonations(
            @Parameter(description = "Optional status filter: SUBMITTED or RECEIVED")
            @RequestParam(required = false) String status,
            @Parameter(description = "Optional collection point ID filter")
            @RequestParam(required = false) String cpId) {
        return stockService.listDonations(status, cpId);
    }

    @Operation(summary = "List donations submitted by the current donor")
    @GetMapping("/mine")
    public List<DonationResponse> listMyDonations(
            @Parameter(description = "Donor actor ID", required = true)
            @RequestHeader("X-Actor-Id") String actorId) {
        if (actorId == null || actorId.isBlank()) {
            throw new IllegalArgumentException("X-Actor-Id header is required");
        }
        return stockService.getMyDonations(actorId.trim());
    }
}
