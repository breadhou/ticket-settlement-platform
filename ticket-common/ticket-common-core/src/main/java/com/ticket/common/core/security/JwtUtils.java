package com.ticket.common.core.security;

import com.ticket.common.core.exception.BizException;
import com.ticket.common.core.exception.ErrorCode;
import com.ticket.common.core.trace.TraceIdConstants;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;

/**
 * HMAC-SHA256 (HS256) JWT issuer and verifier shared by ticket-user-notify and ticket-gateway.
 */
public final class JwtUtils {

    private static final String CLAIM_PHONE = "phone";
    private static final int MIN_SECRET_BYTES = 32;

    private JwtUtils() {
    }

    public record JwtClaims(long userId, String phone, Instant issuedAt, Instant expiresAt) {
    }

    public static String generateToken(long userId, String phone, String secret, long expireSeconds) {
        if (expireSeconds <= 0) {
            throw new IllegalArgumentException("expireSeconds must be positive");
        }
        SecretKey key = toSecretKey(secret);
        Instant now = Instant.now();
        Instant exp = now.plusSeconds(expireSeconds);

        return Jwts.builder()
                .subject(Long.toString(userId))
                .claim(CLAIM_PHONE, phone == null ? "" : phone)
                .issuedAt(Date.from(now))
                .expiration(Date.from(exp))
                .signWith(key, Jwts.SIG.HS256)
                .compact();
    }

    public static JwtClaims parseToken(String token, String secret) {
        if (token == null || token.isBlank()) {
            throw new BizException(ErrorCode.UNAUTHORIZED, "缺少 JWT 令牌");
        }
        SecretKey key = toSecretKey(secret);
        try {
            Claims claims = Jwts.parser()
                    .verifyWith(key)
                    .build()
                    .parseSignedClaims(token.trim())
                    .getPayload();

            long userId = Long.parseLong(claims.getSubject());
            String phone = claims.get(CLAIM_PHONE, String.class);
            Instant issuedAt = claims.getIssuedAt() != null ? claims.getIssuedAt().toInstant() : null;
            Instant expiresAt = claims.getExpiration() != null ? claims.getExpiration().toInstant() : null;
            return new JwtClaims(userId, phone == null ? "" : phone, issuedAt, expiresAt);
        } catch (JwtException | IllegalArgumentException ex) {
            throw new BizException(ErrorCode.UNAUTHORIZED, "JWT 无效或已过期", ex);
        }
    }

    public static String extractBearerToken(String authorizationHeader) {
        if (authorizationHeader == null || !authorizationHeader.startsWith(TraceIdConstants.BEARER_PREFIX)) {
            return null;
        }
        String raw = authorizationHeader.substring(TraceIdConstants.BEARER_PREFIX.length()).trim();
        return raw.isEmpty() ? null : raw;
    }

    private static SecretKey toSecretKey(String secret) {
        if (secret == null) {
            throw new IllegalArgumentException("JWT secret must not be null");
        }
        byte[] keyBytes = secret.getBytes(StandardCharsets.UTF_8);
        if (keyBytes.length < MIN_SECRET_BYTES) {
            throw new IllegalArgumentException("JWT HS256 secret must be at least 32 bytes");
        }
        return Keys.hmacShaKeyFor(keyBytes);
    }
}
