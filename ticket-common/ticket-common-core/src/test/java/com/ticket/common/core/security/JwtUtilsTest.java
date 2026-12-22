package com.ticket.common.core.security;

import com.ticket.common.core.exception.BizException;
import com.ticket.common.core.exception.ErrorCode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class JwtUtilsTest {

    private static final String SECRET = "ticket-settlement-platform-jwt-secret-key-2026-hs256";
    private static final String OTHER_SECRET = "another-different-secret-key-for-negative-testing-2026";

    @Test
    void shouldGenerateAndVerifyValidToken() {
        String token = JwtUtils.generateToken(10001L, "13800138000", SECRET, 3600L);
        assertNotNull(token);
        assertEquals(3, token.split("\\.").length);

        JwtUtils.JwtClaims claims = JwtUtils.parseToken(token, SECRET);
        assertEquals(10001L, claims.userId());
        assertEquals("13800138000", claims.phone());
        assertNotNull(claims.issuedAt());
        assertNotNull(claims.expiresAt());
        assertTrue(claims.expiresAt().isAfter(claims.issuedAt()));
    }

    @Test
    void shouldRejectTamperedOrWrongSecretToken() {
        String token = JwtUtils.generateToken(10001L, "13800138000", SECRET, 3600L);

        BizException wrongSecretEx = assertThrows(BizException.class,
                () -> JwtUtils.parseToken(token, OTHER_SECRET));
        assertEquals(ErrorCode.UNAUTHORIZED, wrongSecretEx.getErrorCode());

        String tampered = token.substring(0, token.length() - 2) + "xx";
        BizException tamperedEx = assertThrows(BizException.class,
                () -> JwtUtils.parseToken(tampered, SECRET));
        assertEquals(ErrorCode.UNAUTHORIZED, tamperedEx.getErrorCode());
    }

    @Test
    void shouldRejectShortSecretAndExtractBearerHeader() {
        assertThrows(IllegalArgumentException.class,
                () -> JwtUtils.generateToken(1L, "13800000000", "too-short", 60L));

        assertEquals("abc.def.ghi", JwtUtils.extractBearerToken("Bearer abc.def.ghi"));
        assertNull(JwtUtils.extractBearerToken("Basic abc"));
        assertNull(JwtUtils.extractBearerToken(null));
    }
}
