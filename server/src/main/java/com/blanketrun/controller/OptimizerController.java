package com.blanketrun.controller;

import com.blanketrun.service.OptimizerService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.Set;

@RestController
@RequestMapping("/optimizer")
@Tag(name = "Optimizer")
public class OptimizerController {

    private static final Set<String> FORBIDDEN_RATE_KEYS = Set.of(
            "truckConfig",
            "smallRatePerKm",
            "bigRatePerKm",
            "smallFlatFee",
            "bigFlatFee",
            "smallCapacityUnits",
            "bigCapacityUnits"
    );

    private final OptimizerService optimizerService;

    public OptimizerController(OptimizerService optimizerService) {
        this.optimizerService = optimizerService;
    }

    @PreAuthorize("hasRole('INVENTORY_MANAGER')")
    @Operation(summary = "Generate an advisory distribution plan via OptimizerLambda")
    @PostMapping("/plan")
    public Map<String, Object> plan(@RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> safeBody = body == null ? Map.of() : body;
        List<String> rejected = safeBody.keySet().stream()
                .filter(k -> FORBIDDEN_RATE_KEYS.contains(k) && safeBody.get(k) != null)
                .sorted()
                .toList();
        if (!rejected.isEmpty()) {
            throw new IllegalArgumentException(
                    "Transport rates (SMALL=15 INR/km, BIG=25 INR/km) and capacities are server-locked and cannot be overridden: "
                            + String.join(", ", rejected));
        }
        return optimizerService.invokeOptimizer(safeBody);
    }
}
