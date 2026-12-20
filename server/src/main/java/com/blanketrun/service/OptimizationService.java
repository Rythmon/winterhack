package com.blanketrun.service;

import com.blanketrun.client.PythonLambdaInvoker;
import com.blanketrun.exception.BadRequestException;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class OptimizationService {

    private static final Set<String> FORBIDDEN_RATE_KEYS = Set.of(
            "truckConfig",
            "smallRatePerKm",
            "bigRatePerKm",
            "smallFlatFee",
            "bigFlatFee",
            "smallCapacityUnits",
            "bigCapacityUnits"
    );

    private static final Set<String> ALLOWED_TUNABLE_KEYS = Set.of(
            "clusterIds",
            "cpIds",
            "minStopDispatchQty",
            "minBatchDispatchQty",
            "urgentBypassLevel",
            "hubBufferRatio",
            "hubBufferMinUnits",
            "depletionPenaltyPerUnit",
            "roadTortuosityFactor",
            "maxStopsPerBatch",
            "applyUrgencyPolicyCaps"
    );

    private final PythonLambdaInvoker lambdaInvoker;

    public OptimizationService(PythonLambdaInvoker lambdaInvoker) {
        this.lambdaInvoker = lambdaInvoker;
    }

    public JsonNode planDistributions(Map<String, Object> rawRequest) {
        Map<String, Object> input = rawRequest == null ? Map.of() : rawRequest;

        List<String> rejected = input.entrySet().stream()
                .filter(e -> FORBIDDEN_RATE_KEYS.contains(e.getKey()) && e.getValue() != null)
                .map(Map.Entry::getKey)
                .sorted()
                .toList();
        if (!rejected.isEmpty()) {
            throw new BadRequestException(
                    "FORBIDDEN_RATE_OVERRIDE",
                    "Truck transport rates (SMALL=15 INR/km, BIG=25 INR/km) and capacities are locked to server configuration and cannot be overridden per request.",
                    Map.of("rejectedFields", rejected));
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : input.entrySet()) {
            if (ALLOWED_TUNABLE_KEYS.contains(entry.getKey()) && entry.getValue() != null) {
                payload.put(entry.getKey(), entry.getValue());
            }
        }
        return lambdaInvoker.invokeOptimizer(payload);
    }
}
