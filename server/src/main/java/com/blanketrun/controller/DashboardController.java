package com.blanketrun.controller;

import com.blanketrun.dto.DashboardResponse;
import com.blanketrun.service.DashboardService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/dashboard")
@Tag(name = "Dashboard")
public class DashboardController {

    private final DashboardService dashboardService;

    public DashboardController(DashboardService dashboardService) {
        this.dashboardService = dashboardService;
    }

    @PreAuthorize("hasRole('INVENTORY_MANAGER')")
    @Operation(summary = "Get aggregate stock and open need metrics")
    @GetMapping
    public DashboardResponse getDashboard() {
        return dashboardService.getSummary();
    }
}
