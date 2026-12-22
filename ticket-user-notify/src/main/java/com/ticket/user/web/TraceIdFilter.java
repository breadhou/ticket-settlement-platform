package com.ticket.user.web;

import com.ticket.common.core.trace.TraceIdConstants;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Servlet filter extracting X-Trace-Id (or generating a new one) and X-User-Id into SLF4J MDC.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TraceIdFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        String incomingTraceId = request.getHeader(TraceIdConstants.HEADER_TRACE_ID);
        String traceId = (incomingTraceId == null || incomingTraceId.isBlank())
                ? TraceIdConstants.generateTraceId()
                : incomingTraceId.trim();
        String userId = request.getHeader(TraceIdConstants.HEADER_USER_ID);

        response.setHeader(TraceIdConstants.HEADER_TRACE_ID, traceId);

        String prevTraceId = MDC.get(TraceIdConstants.MDC_TRACE_ID);
        String prevUserId = MDC.get(TraceIdConstants.MDC_USER_ID);
        MDC.put(TraceIdConstants.MDC_TRACE_ID, traceId);
        if (userId != null && !userId.isBlank()) {
            MDC.put(TraceIdConstants.MDC_USER_ID, userId.trim());
        } else {
            MDC.remove(TraceIdConstants.MDC_USER_ID);
        }

        try {
            filterChain.doFilter(request, response);
        } finally {
            if (prevTraceId == null) {
                MDC.remove(TraceIdConstants.MDC_TRACE_ID);
            } else {
                MDC.put(TraceIdConstants.MDC_TRACE_ID, prevTraceId);
            }
            if (prevUserId == null) {
                MDC.remove(TraceIdConstants.MDC_USER_ID);
            } else {
                MDC.put(TraceIdConstants.MDC_USER_ID, prevUserId);
            }
        }
    }
}
