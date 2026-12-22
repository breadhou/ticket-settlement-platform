package com.ticket.payment;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.common.api.codec.ResultFeignErrorDecoder;
import com.ticket.common.core.exception.BizException;
import com.ticket.common.core.exception.ErrorCode;
import com.ticket.common.core.result.Result;
import com.ticket.common.core.trace.TraceIdConstants;
import com.ticket.payment.config.PaymentInfraConfig;
import com.ticket.payment.config.TraceIdFeignInterceptor;
import com.ticket.payment.web.GlobalExceptionHandler;
import feign.FeignException;
import feign.Request;
import feign.RequestTemplate;
import feign.Response;
import feign.RetryableException;
import feign.codec.ErrorDecoder;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.http.ResponseEntity;

import java.nio.charset.StandardCharsets;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for V2 OpenFeign governance: ResultFeignErrorDecoder bean registration (BUG-04),
 * GlobalExceptionHandler mapping for BizException & network FeignException, and TraceId propagation.
 */
class PaymentGovernanceAndErrorHandlingTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final PaymentInfraConfig infraConfig = new PaymentInfraConfig();
    private final GlobalExceptionHandler exceptionHandler = new GlobalExceptionHandler();

    @Test
    void feignErrorDecoderBeanShouldPropagateDownstreamOrderNotFoundWithoutLeaking500() throws Exception {
        ErrorDecoder decoder = infraConfig.feignErrorDecoder(objectMapper);
        assertInstanceOf(ResultFeignErrorDecoder.class, decoder);

        Request feignRequest = Request.create(
                Request.HttpMethod.GET,
                "http://ticket-order/internal/v1/orders/ORD_MISSING_404",
                Collections.emptyMap(),
                null,
                StandardCharsets.UTF_8,
                null);
        String bodyJson = objectMapper.writeValueAsString(
                Result.fail(ErrorCode.ORDER_NOT_FOUND, "订单不存在: ORD_MISSING_404"));
        Response feignResponse = Response.builder()
                .status(404)
                .reason("Not Found")
                .request(feignRequest)
                .headers(Collections.emptyMap())
                .body(bodyJson, StandardCharsets.UTF_8)
                .build();

        Exception decoded = decoder.decode("OrderQueryFeignClient#getOrderSnapshot(String)", feignResponse);
        assertInstanceOf(BizException.class, decoded);
        BizException bizEx = (BizException) decoded;
        assertEquals(ErrorCode.ORDER_NOT_FOUND, bizEx.getErrorCode());
        assertEquals(30003, bizEx.getCode());

        ResponseEntity<Result<Void>> httpResp = exceptionHandler.handleBizException(bizEx);
        assertEquals(404, httpResp.getStatusCode().value());
        assertNotNull(httpResp.getBody());
        assertEquals(30003, httpResp.getBody().getCode());
        assertEquals("订单不存在: ORD_MISSING_404", httpResp.getBody().getMessage());
    }

    @Test
    void globalExceptionHandlerShouldMapNetworkFeignExceptionTo503ServiceUnavailable() {
        Request feignRequest = Request.create(
                Request.HttpMethod.GET,
                "http://ticket-order/internal/v1/orders/ORD_TIMEOUT",
                Collections.emptyMap(),
                null,
                StandardCharsets.UTF_8,
                null);
        FeignException networkEx = new RetryableException(
                -1,
                "Connect timed out",
                Request.HttpMethod.GET,
                (Long) null,
                feignRequest);

        ResponseEntity<Result<Void>> httpResp = exceptionHandler.handleFeignException(networkEx);
        assertEquals(503, httpResp.getStatusCode().value());
        assertNotNull(httpResp.getBody());
        assertEquals(ErrorCode.SERVICE_UNAVAILABLE.getCode(), httpResp.getBody().getCode());
    }

    @Test
    void traceIdFeignInterceptorShouldPropagateMdcHeaders() {
        TraceIdFeignInterceptor interceptor = new TraceIdFeignInterceptor();
        RequestTemplate template = new RequestTemplate();
        try {
            MDC.put(TraceIdConstants.MDC_TRACE_ID, "trace1234567890abcdef");
            MDC.put(TraceIdConstants.MDC_USER_ID, "10001");
            interceptor.apply(template);

            assertTrue(template.headers().get(TraceIdConstants.HEADER_TRACE_ID).contains("trace1234567890abcdef"));
            assertTrue(template.headers().get(TraceIdConstants.HEADER_USER_ID).contains("10001"));
        } finally {
            MDC.remove(TraceIdConstants.MDC_TRACE_ID);
            MDC.remove(TraceIdConstants.MDC_USER_ID);
        }
    }
}
