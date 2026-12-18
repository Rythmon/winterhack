package com.blanketrun.controller;

import com.blanketrun.dto.CollectionPointResponse;
import com.blanketrun.dto.DonationRequest;
import com.blanketrun.dto.StockItemResponse;
import com.blanketrun.service.CollectionPointService;
import com.blanketrun.service.StockService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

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
    @Operation(summary = "Record a new donation at a collection point (COORDINATOR)")
    @PostMapping("/{cpId}/donations")
    public ResponseEntity<StockItemResponse> addDonation(
            @PathVariable String cpId,
            @Valid @RequestBody DonationRequest request,
            @RequestHeader(value = "X-Actor-Id", defaultValue = "local-coordinator") String actorId) {
        StockItemResponse updated = stockService.addDonation(cpId, request, actorId);
        return ResponseEntity.status(HttpStatus.CREATED).body(updated);
    }
}
