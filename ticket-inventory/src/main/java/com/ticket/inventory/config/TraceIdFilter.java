package com.ticket.inventory.config;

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

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TraceIdFilter extends OncePerRequestFilter {

    private static final Pattern VALID_TRACE_ID = Pattern.compile("^[a-zA-Z0-9]{16,64}$");

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        String incomingTraceId = request.getHeader(TraceIdConstants.HEADER_TRACE_ID);
        String traceId = (incomingTraceId != null && VALID_TRACE_ID.matcher(incomingTraceId).matches())
                ? incomingTraceId
                : TraceIdConstants.generateTraceId();
        MDC.put(TraceIdConstants.MDC_TRACE_ID, traceId);
        response.setHeader(TraceIdConstants.HEADER_TRACE_ID, traceId);
        try {
            filterChain.doFilter(request, response);
        } finally {
            MDC.remove(TraceIdConstants.MDC_TRACE_ID);
        }
    }
}
