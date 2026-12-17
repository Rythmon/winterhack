package com.blanketrun.model;

public record StockLedger(
        String cpId,
        String eventKey,
        String eventId,
        LedgerEventType eventType,
        ItemType itemType,
        int qty,
        String actorId,
        String claimId,
        String shelterId,
        String note,
        String createdAt
) {}