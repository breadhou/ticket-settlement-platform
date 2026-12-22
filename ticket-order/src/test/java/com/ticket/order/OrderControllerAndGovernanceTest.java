package com.ticket.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.common.api.codec.ResultFeignErrorDecoder;
import com.ticket.common.core.enums.OrderStatus;
import com.ticket.common.core.exception.BizException;
import com.ticket.common.core.exception.ErrorCode;
import com.ticket.common.core.id.SnowflakeIdGenerator;
import com.ticket.common.core.trace.TraceIdConstants;
import com.ticket.common.mq.constants.MqTopicConstants;
import com.ticket.order.config.FeignGovernanceConfig;
import com.ticket.order.config.GlobalExceptionHandler;
import com.ticket.order.config.OrderExecutorConfig;
import com.ticket.order.config.OrderProperties;
import com.ticket.order.config.TraceIdWebFilter;
import com.ticket.order.controller.OrderController;
import com.ticket.order.dto.GrabOrderRequest;
import com.ticket.order.dto.GrabOrderResponse;
import com.ticket.order.entity.OutboxMessageEntity;
import com.ticket.order.mapper.OutboxMessageMapper;
import com.ticket.order.metrics.OrderMetrics;
import com.ticket.order.service.OrderGrabService;
import com.ticket.order.service.OrderOutboxService;
import com.ticket.order.service.OrderStateMachineService;
import feign.FeignException;
import feign.Request;
import feign.RequestTemplate;
import feign.Response;
import feign.Retryer;
import feign.codec.ErrorDecoder;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.MDC;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.cloud.openfeign.support.FeignHttpClientProperties;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.messaging.Message;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class OrderControllerAndGovernanceTest {

    @Mock
    private OrderGrabService orderGrabService;
    @Mock
    private OrderStateMachineService orderStateMachineService;
    @Mock
    private OutboxMessageMapper outboxMessageMapper;
    @Mock
    private RocketMQTemplate rocketMQTemplate;

    private MockMvc mockMvc;
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        mockMvc = MockMvcBuilders
                .standaloneSetup(new OrderController(orderGrabService, orderStateMachineService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .addFilters(new TraceIdWebFilter())
                .build();
    }

    @AfterEach
    void tearDown() {
        MDC.clear();
    }

    @Test
    void grabEndpoint_asyncAccepted_returnsHttp202AndTraceIdHeader() throws Exception {
        when(orderGrabService.grabOrderAsync(eq(10001L), eq("idem-202"), eq("gt_202"), any(GrabOrderRequest.class)))
                .thenReturn(CompletableFuture.completedFuture(GrabOrderResponse.builder()
                        .orderNo("ORD_202")
                        .hitBucket(7)
                        .status("QUEUING")
                        .build()));

        GrabOrderRequest body = GrabOrderRequest.builder()
                .eventId(1001L).tierId(2001L).ticketCount(1).holderIds(List.of(50001L)).build();

        MvcResult mvcResult = mockMvc.perform(post("/api/v1/orders/grab")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(TraceIdConstants.HEADER_USER_ID, "10001")
                        .header(TraceIdConstants.HEADER_IDEMPOTENCY_KEY, "idem-202")
                        .header(TraceIdConstants.HEADER_GRAB_TOKEN, "gt_202")
                        .header(TraceIdConstants.HEADER_TRACE_ID, "trace0123456789abcdef")
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(mvcResult))
                .andExpect(status().isAccepted())
                .andExpect(header().string(TraceIdConstants.HEADER_TRACE_ID, "trace0123456789abcdef"))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.orderNo").value("ORD_202"))
                .andExpect(jsonPath("$.data.hitBucket").value(7))
                .andExpect(jsonPath("$.data.status").value("QUEUING"));
    }

    @Test
    void grabEndpoint_asyncSoldOut_returnsHttp200WithCode20005AndPreservesTraceId() throws Exception {
        when(orderGrabService.grabOrderAsync(any(), any(), any(), any()))
                .thenReturn(CompletableFuture.failedFuture(new BizException(ErrorCode.STOCK_SOLD_OUT)));

        GrabOrderRequest body = GrabOrderRequest.builder()
                .eventId(1001L).tierId(2001L).ticketCount(1).holderIds(List.of(50001L)).build();

        MvcResult mvcResult = mockMvc.perform(post("/api/v1/orders/grab")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(TraceIdConstants.HEADER_USER_ID, "10001")
                        .header(TraceIdConstants.HEADER_IDEMPOTENCY_KEY, "idem-so")
                        .header(TraceIdConstants.HEADER_GRAB_TOKEN, "gt_so")
                        .header(TraceIdConstants.HEADER_TRACE_ID, "traceSoldOut0123456789")
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(mvcResult))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(20005))
                .andExpect(jsonPath("$.traceId").value("traceSoldOut0123456789"));
    }

    @Test
    void grabEndpoint_bug04_downstream400HolderInvalidDecodedToHttp400Code10005Never500() throws Exception {
        FeignGovernanceConfig config = new FeignGovernanceConfig();
        ErrorDecoder decoder = config.feignErrorDecoder(objectMapper);
        assertThat(decoder).isInstanceOf(ResultFeignErrorDecoder.class);

        Request feignReq = Request.create(Request.HttpMethod.POST, "/internal/v1/users/grab/precheck",
                Collections.emptyMap(), null, StandardCharsets.UTF_8, null);
        Response downstream400 = Response.builder()
                .status(400)
                .reason("Bad Request")
                .request(feignReq)
                .headers(Collections.emptyMap())
                .body("{\"code\":10005,\"message\":\"观演人不存在或不属于当前用户\"}", StandardCharsets.UTF_8)
                .build();

        Exception decoded = decoder.decode("UserHolderFeignClient#verifyGrabTokenAndHolders(GrabPrecheckRequest)", downstream400);
        assertThat(decoded).isInstanceOf(BizException.class);
        assertThat(((BizException) decoded).getErrorCode()).isEqualTo(ErrorCode.HOLDER_INVALID);

        when(orderGrabService.grabOrderAsync(any(), any(), any(), any()))
                .thenReturn(CompletableFuture.failedFuture(decoded));

        GrabOrderRequest body = GrabOrderRequest.builder()
                .eventId(1001L).tierId(2001L).ticketCount(1).holderIds(List.of(99999L)).build();

        MvcResult mvcResult = mockMvc.perform(post("/api/v1/orders/grab")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(TraceIdConstants.HEADER_USER_ID, "10001")
                        .header(TraceIdConstants.HEADER_IDEMPOTENCY_KEY, "idem-bug04")
                        .header(TraceIdConstants.HEADER_GRAB_TOKEN, "gt_bug04")
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(mvcResult))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10005))
                .andExpect(jsonPath("$.message").value("观演人不存在或不属于当前用户"));
    }

    @Test
    void grabEndpoint_bug04_rawFeignNetworkExceptionMappedToHttp503Never500() throws Exception {
        Request feignReq = Request.create(Request.HttpMethod.POST, "/internal/v1/users/grab/precheck",
                Collections.emptyMap(), null, StandardCharsets.UTF_8, null);
        FeignException networkErr = new FeignException.ServiceUnavailable("connect timed out", feignReq, null, null);

        when(orderGrabService.grabOrderAsync(any(), any(), any(), any()))
                .thenReturn(CompletableFuture.failedFuture(networkErr));

        GrabOrderRequest body = GrabOrderRequest.builder()
                .eventId(1001L).tierId(2001L).ticketCount(1).holderIds(List.of(50001L)).build();

        MvcResult mvcResult = mockMvc.perform(post("/api/v1/orders/grab")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(TraceIdConstants.HEADER_USER_ID, "10001")
                        .header(TraceIdConstants.HEADER_IDEMPOTENCY_KEY, "idem-net")
                        .header(TraceIdConstants.HEADER_GRAB_TOKEN, "gt_net")
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(mvcResult))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(50300));
    }

    @Test
    void grabEndpoint_bug05_executorOverloadedReturnsHttp429Code42900() throws Exception {
        when(orderGrabService.grabOrderAsync(any(), any(), any(), any()))
                .thenThrow(new BizException(ErrorCode.TOO_MANY_REQUESTS));

        GrabOrderRequest body = GrabOrderRequest.builder()
                .eventId(1001L).tierId(2001L).ticketCount(1).holderIds(List.of(50001L)).build();

        mockMvc.perform(post("/api/v1/orders/grab")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(TraceIdConstants.HEADER_USER_ID, "10001")
                        .header(TraceIdConstants.HEADER_IDEMPOTENCY_KEY, "idem-429")
                        .header(TraceIdConstants.HEADER_GRAB_TOKEN, "gt_429")
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value(42900));
    }

    @Test
    void cancelEndpoint_returnsStatus40() throws Exception {
        when(orderStateMachineService.closeOrCancelOrder(
                "ORD_CAN_1", OrderStatus.CANCELLED, OrderStateMachineService.CLOSE_REASON_USER_CANCEL, 10001L))
                .thenReturn(true);

        mockMvc.perform(post("/api/v1/orders/ORD_CAN_1/cancel")
                        .header(TraceIdConstants.HEADER_USER_ID, "10001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.orderNo").value("ORD_CAN_1"))
                .andExpect(jsonPath("$.data.status").value(40));
    }

    @Test
    void feignGovernance_neverRetriesAndPropagatesTraceIdAndRegistersResultErrorDecoder() {
        FeignGovernanceConfig config = new FeignGovernanceConfig();
        assertThat(config.feignRetryer()).isSameAs(Retryer.NEVER_RETRY);
        assertThat(config.feignErrorDecoder(objectMapper)).isInstanceOf(ResultFeignErrorDecoder.class);

        MDC.put(TraceIdConstants.MDC_TRACE_ID, "feignTrace0123456789");
        RequestTemplate template = new RequestTemplate();
        config.traceIdFeignInterceptor().apply(template);

        assertThat(template.headers().get(TraceIdConstants.HEADER_TRACE_ID))
                .containsExactly("feignTrace0123456789");
    }

    @Test
    void applicationYaml_bindsFeignHc5PoolPropertiesCorrectly() throws Exception {
        YamlPropertySourceLoader loader = new YamlPropertySourceLoader();
        List<PropertySource<?>> sources = loader.load("application", new ClassPathResource("application.yml"));
        StandardEnvironment env = new StandardEnvironment();
        sources.forEach(env.getPropertySources()::addFirst);

        FeignHttpClientProperties props = Binder.get(env)
                .bind("spring.cloud.openfeign.httpclient", FeignHttpClientProperties.class)
                .get();

        assertThat(env.getProperty("spring.cloud.openfeign.httpclient.hc5.enabled", Boolean.class)).isTrue();
        assertThat(props.getMaxConnections()).isEqualTo(500);
        assertThat(props.getMaxConnectionsPerRoute()).isEqualTo(200);
        assertThat(props.getConnectionTimerRepeat()).isEqualTo(3000);
    }

    @Test
    void outboxService_exponentialBackoffAndDeadLetterAndPendingGauge() {
        OrderProperties props = new OrderProperties();
        props.setOutboxMaxRetry(3);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        OrderMetrics metrics = new OrderMetrics(registry);
        ThreadPoolTaskExecutor pool = new OrderExecutorConfig().outboxSendExecutor(props);
        try {
            OrderOutboxService outboxService = new OrderOutboxService(
                    outboxMessageMapper, rocketMQTemplate, objectMapper,
                    new SnowflakeIdGenerator(1, 3), pool, props, metrics
            );

            OutboxMessageEntity retryable = OutboxMessageEntity.builder()
                    .msgId("OBX_1").bizKey("ORD_1").topic(MqTopicConstants.TOPIC_ORDER_CLOSED)
                    .payload("{}").traceId("t1").retryCount(0).build();
            OutboxMessageEntity finalRetry = OutboxMessageEntity.builder()
                    .msgId("OBX_2").bizKey("ORD_2").topic(MqTopicConstants.TOPIC_AUTO_REFUND)
                    .payload("{}").traceId("t2").retryCount(2).build();

            when(outboxMessageMapper.selectPendingBatch(any(LocalDateTime.class), eq(100)))
                    .thenReturn(List.of(retryable, finalRetry));
            doThrow(new RuntimeException("broker down")).when(rocketMQTemplate).syncSend(anyString(), any(Message.class));
            when(outboxMessageMapper.countPending()).thenReturn(2L);

            outboxService.dispatchPendingOutbox();

            verify(outboxMessageMapper).markRetryFailed(eq("OBX_1"), eq(1), any(LocalDateTime.class));
            verify(outboxMessageMapper).markDead("OBX_2", 3);
            assertThat(metrics.getOutboxPendingCount()).isEqualTo(2L);
        } finally {
            pool.shutdown();
        }
    }
}
