package com.blanketrun.service;

import com.blanketrun.dto.StockItemResponse;

public record DonationOutcome(
        StockItemResponse item,
        boolean replayed
) {}
