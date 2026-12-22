package com.ticket.gateway.support;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.common.core.exception.ErrorCode;
import com.ticket.common.core.result.Result;
import com.ticket.common.core.trace.TraceIdConstants;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;

/**
 * Utility for writing unified JSON Result error envelopes from reactive gateway filters and error handlers.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class GatewayResponseWriter {

    private final ObjectMapper objectMapper;

    public Mono<Void> writeError(ServerWebExchange exchange, ErrorCode errorCode) {
        return writeError(exchange, errorCode, errorCode.getMessage());
    }

    public Mono<Void> writeError(ServerWebExchange exchange, ErrorCode errorCode, String detailMessage) {
        HttpStatus status = HttpStatus.resolve(errorCode.getHttpStatus());
        if (status == null) {
            status = HttpStatus.INTERNAL_SERVER_ERROR;
        }
        return writeError(exchange, status, errorCode.getCode(), detailMessage);
    }

    public Mono<Void> writeError(ServerWebExchange exchange, HttpStatus status, int code, String message) {
        ServerHttpResponse response = exchange.getResponse();
        if (response.isCommitted()) {
            return Mono.empty();
        }

        String traceId = resolveTraceId(exchange);
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        if (!traceId.isEmpty()) {
            response.getHeaders().set(TraceIdConstants.HEADER_TRACE_ID, traceId);
        }

        Result<Void> body = Result.<Void>builder()
                .code(code)
                .message(message)
                .data(null)
                .traceId(traceId)
                .timestamp(System.currentTimeMillis())
                .build();

        byte[] bytes;
        try {
            bytes = objectMapper.writeValueAsBytes(body);
        } catch (JsonProcessingException ex) {
            log.error("Failed to serialize gateway error response", ex);
            String fallback = String.format(
                    "{\"code\":%d,\"message\":\"%s\",\"data\":null,\"traceId\":\"%s\",\"timestamp\":%d}",
                    code, "系统异常", traceId, System.currentTimeMillis());
            bytes = fallback.getBytes(StandardCharsets.UTF_8);
        }

        DataBuffer buffer = response.bufferFactory().wrap(bytes);
        return response.writeWith(Mono.just(buffer));
    }

    public static String resolveTraceId(ServerWebExchange exchange) {
        Object attr = exchange.getAttribute(TraceIdConstants.MDC_TRACE_ID);
        if (attr instanceof String str && !str.isBlank()) {
            return str;
        }
        String respHeader = exchange.getResponse().getHeaders().getFirst(TraceIdConstants.HEADER_TRACE_ID);
        if (respHeader != null && !respHeader.isBlank()) {
            return respHeader;
        }
        String reqHeader = exchange.getRequest().getHeaders().getFirst(TraceIdConstants.HEADER_TRACE_ID);
        return reqHeader == null ? "" : reqHeader;
    }
}
