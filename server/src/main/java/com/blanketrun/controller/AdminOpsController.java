package com.blanketrun.controller;

import com.blanketrun.service.ClusterService;
import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/admin")
@PreAuthorize("hasRole('INVENTORY_MANAGER')")
@Tag(name = "Admin Operations")
public class AdminOpsController {

    private final ClusterService clusterService;

    public AdminOpsController(ClusterService clusterService) {
        this.clusterService = clusterService;
    }

    @Operation(summary = "Trigger full shelter re-clustering via cluster_assigner_lambda")
    @PostMapping("/clusters/recluster")
    public JsonNode reclusterAll(
            @RequestParam(defaultValue = "true") boolean dryRun,
            @RequestBody(required = false) Map<String, Object> options) {
        return clusterService.reclusterAll(dryRun, options);
    }

    @Operation(summary = "Refresh cached hub-to-cluster road distances in BlanketRun_RouteCache")
    @PostMapping("/route-cache/refresh")
    public JsonNode refreshRouteCache(@RequestBody(required = false) RouteCacheRefreshRequest body) {
        List<String> clusterIds = body == null ? null : body.clusterIds();
        return clusterService.refreshRouteCache(clusterIds);
    }

    @Operation(summary = "Manually invoke backorder_sweeper_lambda (production runs every 5 min via EventBridge)")
    @PostMapping("/sweeper/run")
    public JsonNode runSweeper(
            @RequestParam(defaultValue = "true") boolean dryRun,
            @RequestParam(required = false) Long nowEpoch) {
        return clusterService.runSweeper(dryRun, nowEpoch);
    }

    public record RouteCacheRefreshRequest(List<String> clusterIds) {}
}
