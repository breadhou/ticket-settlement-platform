package com.ticket.order.config;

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
import java.util.regex.Pattern;

/**
 * Propagates X-Trace-Id and X-User-Id into SLF4J MDC across both initial and Servlet 3.1 async dispatches,
 * and echoes X-Trace-Id in HTTP responses.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TraceIdWebFilter extends OncePerRequestFilter {

    private static final String ATTR_TRACE_ID = TraceIdWebFilter.class.getName() + ".TRACE_ID";
    private static final Pattern VALID_TRACE_ID = Pattern.compile("^[A-Za-z0-9_-]{16,64}$");

    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        return false;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String traceId;
        Object existingAttr = request.getAttribute(ATTR_TRACE_ID);
        if (existingAttr instanceof String s && !s.isBlank()) {
            traceId = s;
        } else {
            String incomingTraceId = request.getHeader(TraceIdConstants.HEADER_TRACE_ID);
            traceId = (incomingTraceId != null && VALID_TRACE_ID.matcher(incomingTraceId).matches())
                    ? incomingTraceId
                    : TraceIdConstants.generateTraceId();
            request.setAttribute(ATTR_TRACE_ID, traceId);
        }

        String userId = request.getHeader(TraceIdConstants.HEADER_USER_ID);
        MDC.put(TraceIdConstants.MDC_TRACE_ID, traceId);
        if (userId != null && !userId.isBlank()) {
            MDC.put(TraceIdConstants.MDC_USER_ID, userId);
        }
        if (!response.containsHeader(TraceIdConstants.HEADER_TRACE_ID)) {
            response.setHeader(TraceIdConstants.HEADER_TRACE_ID, traceId);
        }

        try {
            filterChain.doFilter(request, response);
        } finally {
            MDC.remove(TraceIdConstants.MDC_TRACE_ID);
            MDC.remove(TraceIdConstants.MDC_USER_ID);
        }
    }
}
