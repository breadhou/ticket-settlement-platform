package com.ticket.gateway.filter;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.common.core.exception.ErrorCode;
import com.ticket.common.core.security.JwtUtils;
import com.ticket.common.core.trace.TraceIdConstants;
import com.ticket.gateway.config.GatewayProperties;
import com.ticket.gateway.support.GatewayResponseWriter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class JwtAuthGlobalFilterTest {

    private static final String SECRET = "ticket-settlement-platform-jwt-secret-key-2026-hs256";
    private final ObjectMapper objectMapper = new ObjectMapper();
    private JwtAuthGlobalFilter filter;

    @BeforeEach
    void setUp() {
        GatewayProperties props = new GatewayProperties();
        props.getJwt().setSecret(SECRET);
        filter = new JwtAuthGlobalFilter(props, new GatewayResponseWriter(objectMapper));
    }

    @ParameterizedTest
    @CsvSource({
            "POST, /api/v1/auth/login",
            "POST, /api/v1/auth/register",
            "GET, /api/v1/events/1001",
            "GET, /api/v1/events/1001/stock-snapshot",
            "POST, /api/v1/payments/callback",
            "POST, /api/v1/mock-channel/pay",
            "POST, /api/v1/admin/events/1001/warmup",
            "PUT, /api/v1/admin/events/1001",
            "POST, /api/v1/admin/reconcile/trigger",
            "GET, /actuator/prometheus",
            "GET, /actuator/health"
    })
    void whitelistedPathsPassWithoutJwtAndStripSpoofedUserId(String method, String path) {
        MockServerHttpRequest req = MockServerHttpRequest.method(HttpMethod.valueOf(method), path)
                .header(TraceIdConstants.HEADER_USER_ID, "99999")
                .build();
        MockServerWebExchange exchange = MockServerWebExchange.from(req);

        AtomicReference<ServerWebExchange> captured = new AtomicReference<>();
        GatewayFilterChain chain = ex -> {
            captured.set(ex);
            return Mono.empty();
        };

        StepVerifier.create(filter.filter(exchange, chain)).verifyComplete();

        assertNotNull(captured.get(), "Whitelisted path should pass through filter chain");
        assertNull(captured.get().getRequest().getHeaders().getFirst(TraceIdConstants.HEADER_USER_ID),
                "Client-supplied X-User-Id must be stripped even on whitelisted paths");
    }

    @Test
    void missingJwtReturns401WithCode40100() throws Exception {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post("/api/v1/orders/grab")
                        .header(TraceIdConstants.HEADER_USER_ID, "99999")
                        .build());
        exchange.getAttributes().put(TraceIdConstants.MDC_TRACE_ID, "trace0123456789abcdef01234567890");

        AtomicBoolean invoked = new AtomicBoolean(false);
        StepVerifier.create(filter.filter(exchange, ex -> {
            invoked.set(true);
            return Mono.empty();
        })).verifyComplete();

        assertFalse(invoked.get());
        assertEquals(HttpStatus.UNAUTHORIZED, exchange.getResponse().getStatusCode());

        JsonNode body = readJsonBody(exchange);
        assertEquals(ErrorCode.UNAUTHORIZED.getCode(), body.get("code").asInt());
        assertEquals("trace0123456789abcdef01234567890", body.get("traceId").asText());
    }

    @Test
    void invalidJwtReturns401WithCode40100() throws Exception {
        String badToken = JwtUtils.generateToken(10001L, "13800000001",
                "another-completely-different-secret-key-at-least-32-bytes", 3600);
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post("/api/v1/holders")
                        .header(TraceIdConstants.HEADER_AUTHORIZATION, "Bearer " + badToken)
                        .build());

        AtomicBoolean invoked = new AtomicBoolean(false);
        StepVerifier.create(filter.filter(exchange, ex -> {
            invoked.set(true);
            return Mono.empty();
        })).verifyComplete();

        assertFalse(invoked.get());
        assertEquals(HttpStatus.UNAUTHORIZED, exchange.getResponse().getStatusCode());
        JsonNode body = readJsonBody(exchange);
        assertEquals(40100, body.get("code").asInt());
    }

    @Test
    void validJwtOverwritesForgedUserIdHeader() {
        String token = JwtUtils.generateToken(10001L, "13800000001", SECRET, 3600);
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post("/api/v1/orders/grab")
                        .header(TraceIdConstants.HEADER_AUTHORIZATION, "Bearer " + token)
                        .header(TraceIdConstants.HEADER_USER_ID, "99999")
                        .build());

        AtomicReference<ServerWebExchange> captured = new AtomicReference<>();
        StepVerifier.create(filter.filter(exchange, ex -> {
            captured.set(ex);
            return Mono.empty();
        })).verifyComplete();

        assertNotNull(captured.get());
        List<String> userIds = captured.get().getRequest().getHeaders().get(TraceIdConstants.HEADER_USER_ID);
        assertNotNull(userIds);
        assertEquals(List.of("10001"), userIds,
                "Forged X-User-Id: 99999 MUST be completely overwritten with JWT userId 10001");
    }

    @Test
    void nonWhitelistedMethodOnEventPathRequiresJwt() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post("/api/v1/events/1001").build());

        AtomicBoolean invoked = new AtomicBoolean(false);
        StepVerifier.create(filter.filter(exchange, ex -> {
            invoked.set(true);
            return Mono.empty();
        })).verifyComplete();

        assertFalse(invoked.get());
        assertEquals(HttpStatus.UNAUTHORIZED, exchange.getResponse().getStatusCode());
    }

    private JsonNode readJsonBody(MockServerWebExchange exchange) throws Exception {
        String json = exchange.getResponse().getBodyAsString().block();
        assertNotNull(json);
        return objectMapper.readTree(json.getBytes(StandardCharsets.UTF_8));
    }
}
