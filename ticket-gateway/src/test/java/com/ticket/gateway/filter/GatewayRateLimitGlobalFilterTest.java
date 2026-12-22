package com.ticket.gateway.filter;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.common.core.exception.ErrorCode;
import com.ticket.gateway.config.GatewayProperties;
import com.ticket.gateway.support.GatewayResponseWriter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class GatewayRateLimitGlobalFilterTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void grabEndpointUsesStrictBucketAndReturns429WithCode42900() throws Exception {
        AtomicLong clockNanos = new AtomicLong(1_000_000_000L);
        GatewayProperties props = new GatewayProperties();
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();

        TokenBucketRateLimiter globalLimiter = new TokenBucketRateLimiter(10, 10, clockNanos::get);
        TokenBucketRateLimiter grabLimiter = new TokenBucketRateLimiter(2, 2, clockNanos::get);
        GatewayRateLimitGlobalFilter filter = new GatewayRateLimitGlobalFilter(
                props, new GatewayResponseWriter(objectMapper), globalLimiter, grabLimiter, meterRegistry);

        AtomicInteger passed = new AtomicInteger();

        // First 2 grab requests succeed
        for (int i = 0; i < 2; i++) {
            MockServerWebExchange ex = MockServerWebExchange.from(
                    MockServerHttpRequest.post("/api/v1/orders/grab").build());
            StepVerifier.create(filter.filter(ex, e -> {
                passed.incrementAndGet();
                return Mono.empty();
            })).verifyComplete();
            assertNull(ex.getResponse().getStatusCode());
        }
        assertEquals(2, passed.get());

        // 3rd grab request is rate limited -> 429 code=42900
        MockServerWebExchange limited = MockServerWebExchange.from(
                MockServerHttpRequest.post("/api/v1/orders/grab").build());
        StepVerifier.create(filter.filter(limited, e -> {
            passed.incrementAndGet();
            return Mono.empty();
        })).verifyComplete();
        assertEquals(2, passed.get());
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, limited.getResponse().getStatusCode());
        String body = limited.getResponse().getBodyAsString().block();
        JsonNode json = objectMapper.readTree(body.getBytes(StandardCharsets.UTF_8));
        assertEquals(ErrorCode.TOO_MANY_REQUESTS.getCode(), json.get("code").asInt());
        assertEquals(1.0, meterRegistry.counter("ticket_grab_requests_total", "result", "rate_limited").count());

        // Meanwhile non-grab path still passes under global bucket
        MockServerWebExchange normal = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/v1/events/1001").build());
        StepVerifier.create(filter.filter(normal, e -> {
            passed.incrementAndGet();
            return Mono.empty();
        })).verifyComplete();
        assertEquals(3, passed.get());

        // Advance clock by 1 second -> grab bucket refills 2 tokens
        clockNanos.addAndGet(1_000_000_000L);
        MockServerWebExchange refilled = MockServerWebExchange.from(
                MockServerHttpRequest.post("/api/v1/orders/grab").build());
        StepVerifier.create(filter.filter(refilled, e -> {
            passed.incrementAndGet();
            return Mono.empty();
        })).verifyComplete();
        assertEquals(4, passed.get());
    }

    @Test
    void globalLimitBlocksExcessRequestsAndBypassesActuator() {
        AtomicLong clockNanos = new AtomicLong(1_000_000_000L);
        GatewayProperties props = new GatewayProperties();
        TokenBucketRateLimiter globalLimiter = new TokenBucketRateLimiter(1, 1, clockNanos::get);
        TokenBucketRateLimiter grabLimiter = new TokenBucketRateLimiter(1, 1, clockNanos::get);
        GatewayRateLimitGlobalFilter filter = new GatewayRateLimitGlobalFilter(
                props, new GatewayResponseWriter(objectMapper), globalLimiter, grabLimiter, null);

        MockServerWebExchange first = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/v1/events/1001").build());
        StepVerifier.create(filter.filter(first, e -> Mono.empty())).verifyComplete();
        assertNull(first.getResponse().getStatusCode());

        MockServerWebExchange second = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/v1/events/1001").build());
        StepVerifier.create(filter.filter(second, e -> Mono.empty())).verifyComplete();
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, second.getResponse().getStatusCode());

        // Actuator always bypasses rate limit
        MockServerWebExchange actuator = MockServerWebExchange.from(
                MockServerHttpRequest.get("/actuator/prometheus").build());
        StepVerifier.create(filter.filter(actuator, e -> Mono.empty())).verifyComplete();
        assertNull(actuator.getResponse().getStatusCode());
    }
}
