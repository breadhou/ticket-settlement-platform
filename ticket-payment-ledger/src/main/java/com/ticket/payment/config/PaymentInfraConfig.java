package com.ticket.payment.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.common.api.codec.ResultFeignErrorDecoder;
import com.ticket.common.core.id.SnowflakeIdGenerator;
import com.ticket.common.core.trace.MdcTaskDecorator;
import feign.RequestInterceptor;
import feign.codec.ErrorDecoder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.util.concurrent.ThreadPoolExecutor;

/**
 * Core infrastructure beans: Snowflake ID generator, MDC-aware thread pools, Feign trace interceptor & error decoder.
 */
@Configuration
public class PaymentInfraConfig {

    @Bean
    public SnowflakeIdGenerator snowflakeIdGenerator(PaymentProperties properties) {
        return new SnowflakeIdGenerator(
                properties.getSnowflake().getDatacenterId(),
                properties.getSnowflake().getWorkerId());
    }

    @Bean
    public RequestInterceptor traceIdFeignInterceptor() {
        return new TraceIdFeignInterceptor();
    }

    @Bean
    public ErrorDecoder feignErrorDecoder(ObjectMapper objectMapper) {
        return new ResultFeignErrorDecoder(objectMapper);
    }

    @Bean
    public MdcTaskDecorator mdcTaskDecorator() {
        return new MdcTaskDecorator();
    }

    /**
     * Thread pool for dispatching concurrent simulated payment callbacks (with MDC propagation).
     */
    @Bean(name = "mockCallbackExecutor")
    public ThreadPoolTaskExecutor mockCallbackExecutor(MdcTaskDecorator mdcTaskDecorator) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(16);
        executor.setMaxPoolSize(64);
        executor.setQueueCapacity(512);
        executor.setThreadNamePrefix("mock-cb-exec-");
        executor.setTaskDecorator(mdcTaskDecorator);
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.initialize();
        return executor;
    }

    /**
     * Scheduler for delayed payment callback fault injection (e.g. 910s late callback after timeout close).
     */
    @Bean(name = "mockCallbackScheduler")
    public ThreadPoolTaskScheduler mockCallbackScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(8);
        scheduler.setThreadNamePrefix("mock-cb-sched-");
        scheduler.setRemoveOnCancelPolicy(true);
        scheduler.initialize();
        return scheduler;
    }

    /**
     * Dedicated thread pool for transactional outbox MQ relay.
     */
    @Bean(name = "outboxSendExecutor")
    public ThreadPoolTaskExecutor outboxSendExecutor(MdcTaskDecorator mdcTaskDecorator) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(4);
        executor.setMaxPoolSize(16);
        executor.setQueueCapacity(256);
        executor.setThreadNamePrefix("pay-outbox-");
        executor.setTaskDecorator(mdcTaskDecorator);
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.initialize();
        return executor;
    }
}
