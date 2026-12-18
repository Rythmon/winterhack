package com.blanketrun.repository;

import com.blanketrun.model.ItemType;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

public class IdempotencyKeys {
    private IdempotencyKeys(){}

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

}
