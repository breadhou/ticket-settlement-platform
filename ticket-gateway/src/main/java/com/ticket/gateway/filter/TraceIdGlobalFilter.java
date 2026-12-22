package com.ticket.gateway.filter;

import com.ticket.common.core.trace.TraceIdConstants;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.regex.Pattern;

/**
 * Highest-precedence global filter ensuring every request/response carries a valid 32-char X-Trace-Id.
 * Reuses client-supplied trace IDs matching 16~64 alphanumeric characters (per specs/02).
 */
@Slf4j
@Component
public class TraceIdGlobalFilter implements GlobalFilter, Ordered {

    public static final int FILTER_ORDER = Ordered.HIGHEST_PRECEDENCE;

    private static final Pattern VALID_TRACE_ID = Pattern.compile("^[A-Za-z0-9]{16,64}$");

    @Override
    public int getOrder() {
        return FILTER_ORDER;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String incoming = exchange.getRequest().getHeaders().getFirst(TraceIdConstants.HEADER_TRACE_ID);
        String traceId = isValidTraceId(incoming) ? incoming.trim() : TraceIdConstants.generateTraceId();

        exchange.getAttributes().put(TraceIdConstants.MDC_TRACE_ID, traceId);
        exchange.getResponse().getHeaders().set(TraceIdConstants.HEADER_TRACE_ID, traceId);

        ServerHttpRequest mutatedRequest = exchange.getRequest().mutate()
                .headers(headers -> headers.set(TraceIdConstants.HEADER_TRACE_ID, traceId))
                .build();
        ServerWebExchange mutatedExchange = exchange.mutate().request(mutatedRequest).build();

        String previousMdc = MDC.get(TraceIdConstants.MDC_TRACE_ID);
        MDC.put(TraceIdConstants.MDC_TRACE_ID, traceId);
        log.debug("Gateway incoming {} {}", mutatedRequest.getMethod(), mutatedRequest.getURI().getRawPath());

        return chain.filter(mutatedExchange)
                .doFinally(signalType -> {
                    if (previousMdc == null) {
                        MDC.remove(TraceIdConstants.MDC_TRACE_ID);
                    } else {
                        MDC.put(TraceIdConstants.MDC_TRACE_ID, previousMdc);
                    }
                });
    }

    private boolean isValidTraceId(String value) {
        if (value == null) {
            return false;
        }
        return VALID_TRACE_ID.matcher(value.trim()).matches();
    }
}
