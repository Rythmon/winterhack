package com.blanketrun.controller;

import com.blanketrun.dto.CollectionPointResponse;
import com.blanketrun.dto.DonationRequest;
import com.blanketrun.dto.StockItemResponse;
import com.blanketrun.service.CollectionPointService;
import com.blanketrun.service.StockService;

import com.blanketrun.exception.ApiError;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import org.springframework.http.MediaType;

@RestController
@RequestMapping("/collection-points")
@Tag(name = "Collection Points")
public class CollectionPointController {

    private final CollectionPointService collectionPointService;
    private final StockService stockService;

    public CollectionPointController(CollectionPointService collectionPointService, StockService stockService) {
        this.collectionPointService = collectionPointService;
        this.stockService = stockService;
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
            summary = "Record a new donation at a collection point (COORDINATOR)",
            description = "Requires an Idempotency-Key UUID. Mint a fresh UUID per user action and reuse the same UUID across retries of that attempt."
    )
    @ApiResponses({
            @ApiResponse(
                    responseCode = "201",
                    description = "Donation recorded",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = StockItemResponse.class))
            ),
            @ApiResponse(
                    responseCode = "200",
                    description = "Idempotent replay — stock unchanged",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = StockItemResponse.class))
            ),
            @ApiResponse(
                    responseCode = "400",
                    description = "Missing/invalid Idempotency-Key, malformed JSON, or validation error",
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
    })    @PostMapping("/{cpId}/donations")
    public ResponseEntity<StockItemResponse> addDonation(
            @PathVariable String cpId,
            @Valid @RequestBody DonationRequest request,
            @RequestHeader(value = "X-Actor-Id", defaultValue = "local-coordinator") String actorId,
            @Parameter(description = "Unique UUID per donation attempt", required = true)
            @RequestHeader("Idempotency-Key") String idempotencyKey) {

        String normalizedKey = parseIdempotencyKey(idempotencyKey);

        StockService.DonationResult result=stockService.addDonation(cpId,request,actorId,normalizedKey);

        HttpStatus status = result.replayed() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status).body(result.stock());
    }
    private String parseIdempotencyKey(String rawKey) {
        try {
            return UUID.fromString(rawKey.trim()).toString();
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Idempotency-Key must be a valid UUID");
        }
    }

}
