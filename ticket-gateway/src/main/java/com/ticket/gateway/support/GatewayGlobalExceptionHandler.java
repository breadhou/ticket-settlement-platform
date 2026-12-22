package com.ticket.gateway.support;

import com.ticket.common.core.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.web.reactive.error.ErrorWebExceptionHandler;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.concurrent.TimeoutException;

/**
 * Reactive global exception handler returning unified JSON Result payloads instead of HTML error pages.
 */
@Slf4j
@Order(-1)
@Component
@RequiredArgsConstructor
public class GatewayGlobalExceptionHandler implements ErrorWebExceptionHandler {

    private final GatewayResponseWriter responseWriter;

    @Override
    public Mono<Void> handle(ServerWebExchange exchange, Throwable ex) {
        if (ex instanceof TimeoutException || (ex.getCause() instanceof TimeoutException)) {
            log.warn("Gateway downstream timeout: {} {}", exchange.getRequest().getMethod(),
                    exchange.getRequest().getURI().getRawPath());
            return responseWriter.writeError(exchange, ErrorCode.SERVICE_UNAVAILABLE, "下游服务响应超时");
        }

        if (ex instanceof ResponseStatusException rse) {
            HttpStatus status = HttpStatus.resolve(rse.getStatusCode().value());
            if (status == null) {
                status = HttpStatus.INTERNAL_SERVER_ERROR;
            }
            ErrorCode mapped = switch (status) {
                case NOT_FOUND -> ErrorCode.NOT_FOUND;
                case BAD_REQUEST -> ErrorCode.BAD_REQUEST;
                case UNAUTHORIZED -> ErrorCode.UNAUTHORIZED;
                case FORBIDDEN -> ErrorCode.FORBIDDEN;
                case TOO_MANY_REQUESTS -> ErrorCode.TOO_MANY_REQUESTS;
                case SERVICE_UNAVAILABLE, GATEWAY_TIMEOUT -> ErrorCode.SERVICE_UNAVAILABLE;
                default -> ErrorCode.INTERNAL_ERROR;
            };
            return responseWriter.writeError(exchange, status, mapped.getCode(),
                    rse.getReason() != null ? rse.getReason() : mapped.getMessage());
        }

        log.error("Unhandled gateway exception: {} {}", exchange.getRequest().getMethod(),
                exchange.getRequest().getURI().getRawPath(), ex);
        return responseWriter.writeError(exchange, ErrorCode.INTERNAL_ERROR);
    }
}
