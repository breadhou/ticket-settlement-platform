package com.ticket.user.support;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Utility for masking Chinese ID card numbers (first 3 + stars + last 4)
 * and computing salted SHA-256 lowercase hex hashes aligned with deploy/sql/init.sql.
 */
public final class IdCardUtils {

    private IdCardUtils() {
    }

    public static String normalize(String idCardNo) {
        if (idCardNo == null || idCardNo.isBlank()) {
            throw new IllegalArgumentException("idCardNo must not be blank");
        }
        return idCardNo.trim().toUpperCase();
    }

    public static String mask(String idCardNo) {
        String normalized = normalize(idCardNo);
        int len = normalized.length();
        if (len <= 7) {
            return "*".repeat(len);
        }
        return normalized.substring(0, 3)
                + "*".repeat(len - 7)
                + normalized.substring(len - 4);
    }

    public static String saltedSha256Hex(String idCardNo, String salt) {
        String normalized = normalize(idCardNo);
        String effectiveSalt = salt == null ? "" : salt;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashed = digest.digest((normalized + effectiveSalt).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hashed);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm not available", ex);
        }
    }
}
