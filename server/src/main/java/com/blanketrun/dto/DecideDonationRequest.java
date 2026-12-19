package com.blanketrun.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record DecideDonationRequest(
        @NotBlank(message = "decision is required")
        @Pattern(regexp = "APPROVE|DECLINE", message = "decision must be APPROVE or DECLINE")
        String decision
) {}
