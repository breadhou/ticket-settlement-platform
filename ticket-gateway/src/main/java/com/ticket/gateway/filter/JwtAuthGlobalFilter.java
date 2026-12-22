package com.ticket.gateway.filter;

import com.ticket.common.core.exception.BizException;
import com.ticket.common.core.exception.ErrorCode;
import com.ticket.common.core.security.JwtUtils;
import com.ticket.common.core.trace.TraceIdConstants;
import com.ticket.gateway.config.GatewayProperties;
import com.ticket.gateway.support.GatewayResponseWriter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpMethod;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * JWT authentication and anti-spoofing global filter.
 *
 * Security invariant (AC-1.2):
 * Unconditionally removes any client-supplied X-User-Id header BEFORE whitelist check or JWT parsing.
 * For protected routes, injects the authentic userId extracted from the verified HS256 JWT.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class JwtAuthGlobalFilter implements GlobalFilter, Ordered {

    public static final int FILTER_ORDER = Ordered.HIGHEST_PRECEDENCE + 1000;

    private static final AntPathMatcher PATH_MATCHER = new AntPathMatcher();

    private final GatewayProperties properties;
    private final GatewayResponseWriter responseWriter;

    @Override
    public int getOrder() {
        return FILTER_ORDER;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        // Anti-spoofing rule: ALWAYS strip client-supplied X-User-Id first.
        ServerHttpRequest sanitizedRequest = exchange.getRequest().mutate()
                .headers(headers -> headers.remove(TraceIdConstants.HEADER_USER_ID))
                .build();
        ServerWebExchange sanitizedExchange = exchange.mutate().request(sanitizedRequest).build();

        HttpMethod method = sanitizedRequest.getMethod();
        String path = sanitizedRequest.getURI().getRawPath();

        if (isWhitelisted(method, path)) {
            return chain.filter(sanitizedExchange);
        }

        String authHeader = sanitizedRequest.getHeaders().getFirst(TraceIdConstants.HEADER_AUTHORIZATION);
        String token = JwtUtils.extractBearerToken(authHeader);
        if (token == null) {
            log.debug("Missing Bearer token for protected path: {} {}", method, path);
            return responseWriter.writeError(sanitizedExchange, ErrorCode.UNAUTHORIZED);
        }

        try {
            JwtUtils.JwtClaims claims = JwtUtils.parseToken(token, properties.getJwt().getSecret());
            String userIdStr = Long.toString(claims.userId());

            ServerHttpRequest authedRequest = sanitizedRequest.mutate()
                    .headers(headers -> headers.set(TraceIdConstants.HEADER_USER_ID, userIdStr))
                    .build();
            ServerWebExchange authedExchange = sanitizedExchange.mutate().request(authedRequest).build();
            authedExchange.getAttributes().put(TraceIdConstants.MDC_USER_ID, userIdStr);

            return chain.filter(authedExchange);
        } catch (BizException ex) {
            log.debug("JWT verification failed for {} {}: {}", method, path, ex.getMessage());
            return responseWriter.writeError(sanitizedExchange, ErrorCode.UNAUTHORIZED, ex.getMessage());
        }
    }

    boolean isWhitelisted(HttpMethod method, String path) {
        if (path == null) {
            return false;
        }
        if (PATH_MATCHER.match("/actuator/**", path) || path.equals("/actuator")) {
            return true;
        }
        if (HttpMethod.POST.equals(method)) {
            return path.equals("/api/v1/auth/login")
                    || path.equals("/api/v1/auth/register")
                    || path.equals("/api/v1/payments/callback")
                    || PATH_MATCHER.match("/api/v1/mock-channel/**", path)
                    || PATH_MATCHER.match("/api/v1/admin/**", path);
        }
        if (HttpMethod.PUT.equals(method)) {
            return PATH_MATCHER.match("/api/v1/admin/**", path);
        }
        if (HttpMethod.GET.equals(method)) {
            return PATH_MATCHER.match("/api/v1/events/**", path);
        }
        return false;
    }
}
