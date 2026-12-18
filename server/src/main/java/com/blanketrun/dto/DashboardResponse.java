package com.blanketrun.dto;

public record DashboardResponse(
        int totalDonated,
        int totalAvailable,
        int totalInTransit,
        int totalDelivered,
        int openNeeds
) {}
