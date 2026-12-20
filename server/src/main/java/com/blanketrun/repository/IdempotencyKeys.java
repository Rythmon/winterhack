package com.blanketrun.repository;

import com.blanketrun.exception.BadRequestException;
import com.blanketrun.model.ItemType;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

public final class IdempotencyKeys {
    private IdempotencyKeys() {}

    public static UUID parseOrThrow(String header) {
        if (header == null || header.isBlank()) {
            throw new BadRequestException(
                    "IDEMPOTENCY_KEY_REQUIRED",
                    "Idempotency-Key header is required",
                    Map.of("header", "Idempotency-Key"));
        }
        try {
            return UUID.fromString(header.trim());
        } catch (IllegalArgumentException ex) {
            throw new BadRequestException(
                    "INVALID_IDEMPOTENCY_KEY",
                    "Idempotency-Key must be a valid UUID",
                    Map.of("header", "Idempotency-Key"));
        }
    }

    public static String donateScopedKey(String actorId, String idempotencyKey) {
        return "DONATE#" + Objects.requireNonNull(actorId) + "#" + Objects.requireNonNull(idempotencyKey);
    }

    public static String donationRequestHash(String cpId, ItemType itemType, int qty) {
        String canonical = Objects.requireNonNull(cpId) + "|" + Objects.requireNonNull(itemType) + "|" + qty;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
    public static String donationRequestHash(String cpId, ItemType itemType, int qty, String requestId) {
        String normReqId = (requestId == null || requestId.isBlank()) ? "" : requestId.trim();
        String canonical = Objects.requireNonNull(cpId)
                + "|" + Objects.requireNonNull(itemType)
                + "|" + qty
                + "|" + normReqId;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    public static String donationRequestHash(String cpId, ItemType itemType, int qty,
                                             String requestId, String shortageId) {
        if (shortageId == null || shortageId.isBlank()) return donationRequestHash(cpId, itemType, qty, requestId);
        String canonical = donationRequestHash(cpId, itemType, qty, requestId) + "|" + shortageId.trim();
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
