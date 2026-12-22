package com.ticket.common.mq.trace;

import com.ticket.common.core.trace.TraceIdConstants;
import org.slf4j.MDC;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Helper for propagating X-Trace-Id across RocketMQ message headers/properties and consumer MDC.
 */
public final class TraceIdMqHelper {

    private TraceIdMqHelper() {
    }

    public static String currentTraceIdOrGenerate() {
        String existing = MDC.get(TraceIdConstants.MDC_TRACE_ID);
        return (existing == null || existing.isBlank()) ? TraceIdConstants.generateTraceId() : existing;
    }

    public static Map<String, Object> buildTraceHeaders(String traceId) {
        String effective = (traceId == null || traceId.isBlank()) ? currentTraceIdOrGenerate() : traceId;
        Map<String, Object> headers = new HashMap<>(2);
        headers.put(TraceIdConstants.MQ_PROP_TRACE_ID, effective);
        headers.put(TraceIdConstants.HEADER_TRACE_ID, effective);
        return headers;
    }

    public static String extractTraceId(Map<String, ?> headers, String fallbackPayloadTraceId) {
        if (headers != null) {
            Object val = headers.get(TraceIdConstants.MQ_PROP_TRACE_ID);
            if (val == null) {
                val = headers.get(TraceIdConstants.HEADER_TRACE_ID);
            }
            if (val != null && !val.toString().isBlank()) {
                return val.toString();
            }
        }
        if (fallbackPayloadTraceId != null && !fallbackPayloadTraceId.isBlank()) {
            return fallbackPayloadTraceId;
        }
        return TraceIdConstants.generateTraceId();
    }

    public static void runWithTraceId(String traceId, Runnable action) {
        supplyWithTraceId(traceId, () -> {
            action.run();
            return null;
        });
    }

    public static <T> T supplyWithTraceId(String traceId, Supplier<T> supplier) {
        String previous = MDC.get(TraceIdConstants.MDC_TRACE_ID);
        String effective = (traceId == null || traceId.isBlank()) ? TraceIdConstants.generateTraceId() : traceId;
        try {
            MDC.put(TraceIdConstants.MDC_TRACE_ID, effective);
            return supplier.get();
        } finally {
            if (previous == null) {
                MDC.remove(TraceIdConstants.MDC_TRACE_ID);
            } else {
                MDC.put(TraceIdConstants.MDC_TRACE_ID, previous);
            }
        }
    }
}
