package com.blanketrun.controller;

import io.swagger.v3.oas.annotations.Operation;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Map;

@RestController
public class HealthController {

    @Value("${aws.region}")
    private String region;

    @Value("${spring.profiles.active:mock}")
    private String activeProfile;

    @Operation(summary = "Health check and runtime info")
    @GetMapping({"/", "/health"})
    public Map<String, Object> health() {
        return Map.of(
                "status", "UP",
                "service", "blanket-run-api",
                "region", region,
                "profile", activeProfile,
                "timestamp", Instant.now().toString()
        );
    }
}