package com.ticket.order.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.common.api.codec.ResultFeignErrorDecoder;
import com.ticket.common.core.trace.TraceIdConstants;
import feign.RequestInterceptor;
import feign.RequestTemplate;
import feign.Retryer;
import feign.codec.ErrorDecoder;
import org.slf4j.MDC;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * OpenFeign governance configuration (specs/02 section 4.1 V2):
 * 1. Explicit Retryer.NEVER_RETRY to strictly prevent write/token-consume retries.
 * 2. TraceIdFeignInterceptor propagating X-Trace-Id from SLF4J MDC to outbound Feign calls.
 * 3. ResultFeignErrorDecoder propagating downstream Result JSON error codes as BizException (BUG-04).
 */
@Configuration
public class FeignGovernanceConfig {

    @Bean
    public Retryer feignRetryer() {
        return Retryer.NEVER_RETRY;
    }

    @Bean
    public ErrorDecoder feignErrorDecoder(ObjectMapper objectMapper) {
        return new ResultFeignErrorDecoder(objectMapper);
    }

    @Bean
    public TraceIdFeignInterceptor traceIdFeignInterceptor() {
        return new TraceIdFeignInterceptor();
    }

    public static class TraceIdFeignInterceptor implements RequestInterceptor {
        @Override
        public void apply(RequestTemplate template) {
            String traceId = MDC.get(TraceIdConstants.MDC_TRACE_ID);
            if (traceId == null || traceId.isBlank()) {
                traceId = TraceIdConstants.generateTraceId();
            }
            template.header(TraceIdConstants.HEADER_TRACE_ID, traceId);

            String userId = MDC.get(TraceIdConstants.MDC_USER_ID);
            if (userId != null && !userId.isBlank()) {
                template.header(TraceIdConstants.HEADER_USER_ID, userId);
            }
        }
    }
}
