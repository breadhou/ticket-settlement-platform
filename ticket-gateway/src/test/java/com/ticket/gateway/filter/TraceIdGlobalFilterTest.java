package com.ticket.gateway.filter;

import com.ticket.common.core.trace.TraceIdConstants;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class TraceIdGlobalFilterTest {

    private final TraceIdGlobalFilter filter = new TraceIdGlobalFilter();

    @Test
    void generatesTraceIdWhenMissing() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/v1/events/1001").build());

        AtomicReference<ServerWebExchange> captured = new AtomicReference<>();
        GatewayFilterChain chain = ex -> {
            captured.set(ex);
            assertNotNull(MDC.get(TraceIdConstants.MDC_TRACE_ID));
            return Mono.empty();
        };

        StepVerifier.create(filter.filter(exchange, chain)).verifyComplete();

        String downstream = captured.get().getRequest().getHeaders().getFirst(TraceIdConstants.HEADER_TRACE_ID);
        String response = exchange.getResponse().getHeaders().getFirst(TraceIdConstants.HEADER_TRACE_ID);
        String attr = captured.get().getAttribute(TraceIdConstants.MDC_TRACE_ID);

        assertNotNull(downstream);
        assertEquals(32, downstream.length());
        assertEquals(downstream, response);
        assertEquals(downstream, attr);
        assertNull(MDC.get(TraceIdConstants.MDC_TRACE_ID), "MDC should be cleaned up in doFinally");
    }

    @Test
    void preservesValidIncomingTraceId() {
        String validTraceId = "abcdef0123456789abcdef0123456789";
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/v1/events/1001")
                        .header(TraceIdConstants.HEADER_TRACE_ID, validTraceId)
                        .build());

        AtomicReference<ServerWebExchange> captured = new AtomicReference<>();
        GatewayFilterChain chain = ex -> {
            captured.set(ex);
            assertEquals(validTraceId, MDC.get(TraceIdConstants.MDC_TRACE_ID));
            return Mono.empty();
        };

        StepVerifier.create(filter.filter(exchange, chain)).verifyComplete();

        assertEquals(validTraceId, captured.get().getRequest().getHeaders().getFirst(TraceIdConstants.HEADER_TRACE_ID));
        assertEquals(validTraceId, exchange.getResponse().getHeaders().getFirst(TraceIdConstants.HEADER_TRACE_ID));
    }

    @Test
    void replacesInvalidIncomingTraceId() {
        String invalid = "bad-id!";
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/v1/events/1001")
                        .header(TraceIdConstants.HEADER_TRACE_ID, invalid)
                        .build());

        AtomicReference<ServerWebExchange> captured = new AtomicReference<>();
        GatewayFilterChain chain = ex -> {
            captured.set(ex);
            return Mono.empty();
        };

        StepVerifier.create(filter.filter(exchange, chain)).verifyComplete();

        String downstream = captured.get().getRequest().getHeaders().getFirst(TraceIdConstants.HEADER_TRACE_ID);
        assertNotNull(downstream);
        assertNotEquals(invalid, downstream);
        assertEquals(32, downstream.length());
        assertEquals(downstream, exchange.getResponse().getHeaders().getFirst(TraceIdConstants.HEADER_TRACE_ID));
    }
}
