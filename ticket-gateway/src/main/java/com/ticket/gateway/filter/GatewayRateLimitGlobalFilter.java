package com.ticket.gateway.filter;

import com.ticket.common.core.exception.ErrorCode;
import com.ticket.gateway.config.GatewayProperties;
import com.ticket.gateway.support.GatewayResponseWriter;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * High-performance token bucket rate limiter filter.
 * Applies a strict independent bucket for POST /api/v1/orders/grab and a global bucket for other APIs.
 * Bypassed for /actuator/** to protect Prometheus scraping.
 */
@Slf4j
@Component
public class GatewayRateLimitGlobalFilter implements GlobalFilter, Ordered {

    public static final int FILTER_ORDER = Ordered.HIGHEST_PRECEDENCE + 500;
    private static final String GRAB_PATH = "/api/v1/orders/grab";
    private static final String ACTUATOR_PREFIX = "/actuator/";

    private final GatewayProperties properties;
    private final GatewayResponseWriter responseWriter;
    private final TokenBucketRateLimiter globalLimiter;
    private final TokenBucketRateLimiter grabLimiter;
    private final Counter grabRateLimitedCounter;

    @Autowired
    public GatewayRateLimitGlobalFilter(
            GatewayProperties properties,
            GatewayResponseWriter responseWriter,
            ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this(
                properties,
                responseWriter,
                new TokenBucketRateLimiter(
                        properties.getRateLimit().getGlobalQps(),
                        properties.getRateLimit().getGlobalBurst()),
                new TokenBucketRateLimiter(
                        properties.getRateLimit().getGrabQps(),
                        properties.getRateLimit().getGrabBurst()),
                meterRegistryProvider.getIfAvailable());
    }

    GatewayRateLimitGlobalFilter(
            GatewayProperties properties,
            GatewayResponseWriter responseWriter,
            TokenBucketRateLimiter globalLimiter,
            TokenBucketRateLimiter grabLimiter,
            MeterRegistry meterRegistry) {
        this.properties = properties;
        this.responseWriter = responseWriter;
        this.globalLimiter = globalLimiter;
        this.grabLimiter = grabLimiter;
        this.grabRateLimitedCounter = meterRegistry == null ? null : Counter.builder("ticket_grab_requests_total")
                .description("Total grab requests handled by gateway")
                .tag("result", "rate_limited")
                .register(meterRegistry);
    }

    @Override
    public int getOrder() {
        return FILTER_ORDER;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        if (!properties.getRateLimit().isEnabled()) {
            return chain.filter(exchange);
        }

        String path = exchange.getRequest().getURI().getRawPath();
        if (path != null && (path.equals("/actuator") || path.startsWith(ACTUATOR_PREFIX))) {
            return chain.filter(exchange);
        }

        HttpMethod method = exchange.getRequest().getMethod();
        boolean isGrab = HttpMethod.POST.equals(method) && GRAB_PATH.equals(path);

        if (isGrab) {
            if (!grabLimiter.tryAcquire()) {
                if (grabRateLimitedCounter != null) {
                    grabRateLimitedCounter.increment();
                }
                log.warn("Grab endpoint rate limit triggered: path={}", path);
                return responseWriter.writeError(exchange, ErrorCode.TOO_MANY_REQUESTS);
            }
            return chain.filter(exchange);
        }

        if (!globalLimiter.tryAcquire()) {
            log.warn("Global gateway rate limit triggered: method={}, path={}", method, path);
            return responseWriter.writeError(exchange, ErrorCode.TOO_MANY_REQUESTS);
        }
        return chain.filter(exchange);
    }
}
