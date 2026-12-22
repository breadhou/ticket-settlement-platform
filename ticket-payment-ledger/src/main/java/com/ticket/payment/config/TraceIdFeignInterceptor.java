package com.ticket.payment.config;

import com.ticket.common.core.trace.TraceIdConstants;
import feign.RequestInterceptor;
import feign.RequestTemplate;
import org.slf4j.MDC;
import org.springframework.util.StringUtils;

/**
 * Propagates X-Trace-Id (and X-User-Id when present) from SLF4J MDC to outbound OpenFeign requests.
 */
public class TraceIdFeignInterceptor implements RequestInterceptor {

    @Override
    public void apply(RequestTemplate template) {
        String traceId = MDC.get(TraceIdConstants.MDC_TRACE_ID);
        if (!StringUtils.hasText(traceId)) {
            traceId = TraceIdConstants.generateTraceId();
        }
        template.header(TraceIdConstants.HEADER_TRACE_ID, traceId);

        String userId = MDC.get(TraceIdConstants.MDC_USER_ID);
        if (StringUtils.hasText(userId)) {
            template.header(TraceIdConstants.HEADER_USER_ID, userId);
        }
    }
}
