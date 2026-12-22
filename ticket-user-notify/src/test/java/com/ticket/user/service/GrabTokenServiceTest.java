package com.ticket.user.service;

import com.ticket.common.redis.key.RedisKeyBuilder;
import com.ticket.user.config.UserBeansConfig;
import com.ticket.user.config.UserProperties;
import com.ticket.user.dto.GrabTokenResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.time.Duration;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class GrabTokenServiceTest {

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    private DefaultRedisScript<Long> verifyScript;
    private GrabTokenService grabTokenService;

    @BeforeEach
    void setUp() {
        UserProperties props = new UserProperties();
        props.getGrabToken().setTtlSeconds(30L);
        verifyScript = new UserBeansConfig().grabTokenVerifyScript();
        grabTokenService = new GrabTokenService(stringRedisTemplate, verifyScript, props);
    }

    @Test
    void luaScriptLoadsCleanlyFromClasspath() {
        String scriptText = verifyScript.getScriptAsString();
        assertNotNull(scriptText);
        assertTrue(scriptText.contains("GET"));
        assertTrue(scriptText.contains("DEL"));
        assertEquals(Long.class, verifyScript.getResultType());
    }

    @Test
    void issueGrabTokenStoresGtPrefixedTokenWith30sTtl() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);

        GrabTokenResponse resp = grabTokenService.issueGrabToken(1001L, 10001L);

        assertEquals(1001L, resp.getEventId());
        assertEquals(30L, resp.getExpireSeconds());
        assertTrue(resp.getGrabToken().startsWith("gt_"));
        verify(valueOperations).set(
                RedisKeyBuilder.grabTokenKey(1001L, 10001L),
                resp.getGrabToken(),
                Duration.ofSeconds(30));
    }

    @Test
    void verifyAndConsumeGrabTokenIsOneTimeAtomic() {
        String key = RedisKeyBuilder.grabTokenKey(1001L, 10001L);
        String token = "gt_testtoken123";

        // First call: Lua matched & deleted -> returns 1L
        // Second replay call: key already deleted -> returns 0L
        when(stringRedisTemplate.execute(verifyScript, Collections.singletonList(key), token))
                .thenReturn(1L, 0L);

        assertTrue(grabTokenService.verifyAndConsumeGrabToken(1001L, 10001L, token));
        assertFalse(grabTokenService.verifyAndConsumeGrabToken(1001L, 10001L, token));
    }

    @Test
    void verifyRejectsBlankOrNullParametersWithoutRedisCall() {
        assertFalse(grabTokenService.verifyAndConsumeGrabToken(1001L, 10001L, ""));
        assertFalse(grabTokenService.verifyAndConsumeGrabToken(null, 10001L, "gt_abc"));
        verifyNoInteractions(stringRedisTemplate);
    }
}
