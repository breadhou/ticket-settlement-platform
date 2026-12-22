package com.ticket.common.core.result;

import com.ticket.common.core.exception.ErrorCode;
import com.ticket.common.core.trace.TraceIdConstants;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.slf4j.MDC;

import java.io.Serializable;

/**
 * Unified API response envelope.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Result<T> implements Serializable {

    private int code;
    private String message;
    private T data;
    private String traceId;
    private long timestamp;

    public boolean isSuccess() {
        return this.code == ErrorCode.SUCCESS.getCode();
    }

    public static <T> Result<T> ok() {
        return ok(null);
    }

    public static <T> Result<T> ok(T data) {
        return ok(ErrorCode.SUCCESS.getMessage(), data);
    }

    public static <T> Result<T> ok(String message, T data) {
        return Result.<T>builder()
                .code(ErrorCode.SUCCESS.getCode())
                .message(message)
                .data(data)
                .traceId(currentTraceId())
                .timestamp(System.currentTimeMillis())
                .build();
    }

    public static <T> Result<T> fail(ErrorCode errorCode) {
        return fail(errorCode.getCode(), errorCode.getMessage());
    }

    public static <T> Result<T> fail(ErrorCode errorCode, String detailMessage) {
        return fail(errorCode.getCode(), detailMessage);
    }

    public static <T> Result<T> fail(int code, String message) {
        return Result.<T>builder()
                .code(code)
                .message(message)
                .data(null)
                .traceId(currentTraceId())
                .timestamp(System.currentTimeMillis())
                .build();
    }

    private static String currentTraceId() {
        String traceId = MDC.get(TraceIdConstants.MDC_TRACE_ID);
        return traceId == null ? "" : traceId;
    }
}
