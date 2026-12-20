package com.blanketrun.controller;

import com.blanketrun.dto.CollectionPointResponse;
import com.blanketrun.dto.DonationRequest;
import com.blanketrun.dto.DonationResponse;
import com.blanketrun.dto.StockItemResponse;
import com.blanketrun.exception.ApiError;
import com.blanketrun.repository.IdempotencyKeys;
import com.blanketrun.security.CurrentActor;
import com.blanketrun.service.CollectionPointService;
import com.blanketrun.service.StockService;
import com.blanketrun.service.WorkflowService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import com.blanketrun.security.CurrentActor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/collection-points")
@Tag(name = "Collection Points")
public class CollectionPointController {

    private static final Logger log = LoggerFactory.getLogger(CollectionPointController.class);

    private final CollectionPointService collectionPointService;
    private final StockService stockService;
    private final ObjectProvider<WorkflowService> workflowService;

    public CollectionPointController(CollectionPointService collectionPointService, StockService stockService,
                                     ObjectProvider<WorkflowService> workflowService) {
        this.collectionPointService = collectionPointService;
        this.stockService = stockService;
        this.workflowService = workflowService;
    }

    @Operation(summary = "List all collection points with stock summary")
    @GetMapping
    public List<CollectionPointResponse> listCollectionPoints() {
        return collectionPointService.getAll();
    }

    @Operation(summary = "Get a single collection point by ID")
    @GetMapping("/{cpId}")
    public CollectionPointResponse getCollectionPoint(@PathVariable String cpId) {
        return collectionPointService.getById(cpId);
    }

    @Operation(summary = "Get itemized stock at a collection point")
    @GetMapping("/{cpId}/stock")
    public List<StockItemResponse> getStock(@PathVariable String cpId) {
        return stockService.getStockForCollectionPoint(cpId);
    }


    @Operation(
            summary = "Submit a new donation at a collection point (DONOR)",
            description = "Creates a SUBMITTED donation record without modifying stock. Requires X-Actor-Id and an Idempotency-Key UUID."
    )
    @ApiResponses({
            @ApiResponse(
                    responseCode = "201",
                    description = "Donation submitted (pending coordinator confirmation)",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = DonationResponse.class))
            ),
            @ApiResponse(
                    responseCode = "200",
                    description = "Idempotent replay — existing donation returned",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = DonationResponse.class))
            ),
            @ApiResponse(
                    responseCode = "400",
                    description = "Missing/invalid X-Actor-Id or Idempotency-Key, malformed JSON, or validation error",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ApiError.class))
            ),
            @ApiResponse(
                    responseCode = "404",
                    description = "Collection point not found",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ApiError.class))
            ),
            @ApiResponse(
                    responseCode = "409",
                    description = "COLLECTION_POINT_INACTIVE or IDEMPOTENCY_KEY_REUSED (same key, different payload)",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ApiError.class))
            )
    })
    @PreAuthorize("hasAnyRole('DONOR', 'INVENTORY_MANAGER')")
    @PostMapping("/{cpId}/donations")
    public ResponseEntity<DonationResponse> addDonation(
            @PathVariable String cpId,
            @Valid @RequestBody DonationRequest request,
            Authentication authentication,
            @Parameter(description = "Unique UUID per donation attempt", required = true)
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {

        String actorId = CurrentActor.id(authentication);
        String normalizedKey = IdempotencyKeys.parseOrThrow(idempotencyKey).toString();

        WorkflowService workflow = workflowService.getIfAvailable();
        if (workflow != null) workflow.validateShortage(request.shortageId(), request.itemType().name());

        StockService.DonationResult result = stockService.addDonation(cpId, request, actorId, normalizedKey);
        try {
            if (workflow != null) workflow.createDonorPickupRun(result.donation().donationId());
        } catch (RuntimeException e) {
            log.error("Donation {} saved, but donor pickup run creation needs retry", result.donation().donationId(), e);
        }

        HttpStatus status = result.replayed() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status).body(result.donation());
    }
}
