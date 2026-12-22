package com.ticket.payment.web;

import com.ticket.common.core.trace.TraceIdConstants;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Populates SLF4J MDC with X-Trace-Id and X-User-Id per HTTP request and echoes X-Trace-Id in response.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TraceIdFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        String traceId = request.getHeader(TraceIdConstants.HEADER_TRACE_ID);
        if (!StringUtils.hasText(traceId)) {
            traceId = TraceIdConstants.generateTraceId();
        }
        String userId = request.getHeader(TraceIdConstants.HEADER_USER_ID);

        try {
            MDC.put(TraceIdConstants.MDC_TRACE_ID, traceId);
            if (StringUtils.hasText(userId)) {
                MDC.put(TraceIdConstants.MDC_USER_ID, userId);
            }
            response.setHeader(TraceIdConstants.HEADER_TRACE_ID, traceId);
            filterChain.doFilter(request, response);
        } finally {
            MDC.remove(TraceIdConstants.MDC_TRACE_ID);
            MDC.remove(TraceIdConstants.MDC_USER_ID);
        }
    }
}
