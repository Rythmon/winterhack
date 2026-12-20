package com.blanketrun.controller;

import com.blanketrun.service.OptimizationService;
import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/optimizer")
@Tag(name = "Optimizer")
public class OptimizerController {

    private final OptimizationService optimizationService;

    public OptimizerController(OptimizationService optimizationService) {
        this.optimizationService = optimizationService;
    }

    @PreAuthorize("hasRole('INVENTORY_MANAGER')")
    @Operation(
            summary = "Generate advisory batch & truck dispatch plans (read-only)",
            description = "Synchronously invokes optimizer_lambda. Rejects any attempt to override locked truck rates (SMALL=15 INR/km, BIG=25 INR/km) or capacities."
    )
    @PostMapping("/plan")
    public JsonNode plan(@RequestBody(required = false) Map<String, Object> request) {
        return optimizationService.planDistributions(request);
    }
}
