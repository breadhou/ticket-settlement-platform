package com.ticket.payment.util;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;

/**
 * HMAC-SHA256 signing & constant-time verification utility for third-party payment channel callbacks.
 * Canonical string frozen in specs/02-api-and-feign-contracts.md:
 * payNo=&lt;payNo&gt;&amp;orderNo=&lt;orderNo&gt;&amp;channelTradeNo=&lt;channelTradeNo&gt;&amp;amountFen=&lt;amountFen&gt;&amp;timestamp=&lt;timestamp&gt;
 */
public final class HmacSignatureUtils {

    private static final String HMAC_SHA256 = "HmacSHA256";
    private static final char[] HEX_CHARS = "0123456789abcdef".toCharArray();

    private HmacSignatureUtils() {
    }

    public static String buildCanonicalString(
            String payNo,
            String orderNo,
            String channelTradeNo,
            Long amountFen,
            Long timestamp) {
        return "payNo=" + safe(payNo)
                + "&orderNo=" + safe(orderNo)
                + "&channelTradeNo=" + safe(channelTradeNo)
                + "&amountFen=" + (amountFen == null ? "" : amountFen)
                + "&timestamp=" + (timestamp == null ? "" : timestamp);
    }

    public static String sign(
            String payNo,
            String orderNo,
            String channelTradeNo,
            Long amountFen,
            Long timestamp,
            String secret) {
        String canonical = buildCanonicalString(payNo, orderNo, channelTradeNo, amountFen, timestamp);
        return hmacSha256Hex(canonical, secret);
    }

    public static boolean verify(
            String payNo,
            String orderNo,
            String channelTradeNo,
            Long amountFen,
            Long timestamp,
            String providedSignature,
            String secret) {
        if (providedSignature == null || providedSignature.isBlank() || secret == null || secret.isBlank()) {
            return false;
        }
        String expected = sign(payNo, orderNo, channelTradeNo, amountFen, timestamp, secret);
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                providedSignature.trim().toLowerCase().getBytes(StandardCharsets.UTF_8));
    }

    public static String hmacSha256Hex(String data, String secret) {
        if (secret == null || secret.isBlank()) {
            throw new IllegalArgumentException("HMAC secret must not be blank");
        }
        try {
            Mac mac = Mac.getInstance(HMAC_SHA256);
            SecretKeySpec keySpec = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_SHA256);
            mac.init(keySpec);
            byte[] digest = mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
            return bytesToLowerHex(digest);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Failed to compute HMAC-SHA256 signature", e);
        }
    }

    private static String bytesToLowerHex(byte[] bytes) {
        char[] chars = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            chars[i * 2] = HEX_CHARS[v >>> 4];
            chars[i * 2 + 1] = HEX_CHARS[v & 0x0F];
        }
        return new String(chars);
    }

    private static String safe(String val) {
        return val == null ? "" : val;
    }
}
