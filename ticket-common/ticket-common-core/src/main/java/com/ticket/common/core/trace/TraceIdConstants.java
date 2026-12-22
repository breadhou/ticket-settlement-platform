package com.ticket.common.core.trace;

import java.util.UUID;

/**
 * Standard HTTP header, MDC key, and MQ property constants for distributed tracing and auth propagation.
 */
public final class TraceIdConstants {

    private TraceIdConstants() {
    }

    public static final String HEADER_TRACE_ID = "X-Trace-Id";
    public static final String HEADER_USER_ID = "X-User-Id";
    public static final String HEADER_IDEMPOTENCY_KEY = "X-Idempotency-Key";
    public static final String HEADER_GRAB_TOKEN = "X-Grab-Token";
    public static final String HEADER_AUTHORIZATION = "Authorization";
    public static final String BEARER_PREFIX = "Bearer ";

    public static final String MDC_TRACE_ID = "traceId";
    public static final String MDC_USER_ID = "userId";

    public static final String MQ_PROP_TRACE_ID = "X_TRACE_ID";

    public static String generateTraceId() {
        return UUID.randomUUID().toString().replace("-", "");
    }
}
