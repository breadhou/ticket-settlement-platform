package com.ticket.order.config;

import com.ticket.common.core.trace.MdcTaskDecorator;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * Isolated thread pools with MDC propagation (AC-4.6, AC-PERF.3, BUG-05).
 *
 * CRITICAL INVARIANT: grabExecutor MUST NEVER use CallerRunsPolicy so Tomcat I/O threads
 * are never blocked under high concurrency; saturated queues throw RejectedExecutionException
 * so OrderGrabService increments ticket_grab_requests_total{result="rejected"} and maps to HTTP 429 (42900).
 */
@Slf4j
@Configuration
public class OrderExecutorConfig {

    public static final String GRAB_EXECUTOR_BEAN = "grabExecutor";
    public static final String OUTBOX_SEND_EXECUTOR_BEAN = "outboxSendExecutor";

    @Bean(name = GRAB_EXECUTOR_BEAN)
    public ThreadPoolTaskExecutor grabExecutor(OrderProperties properties) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(properties.getGrabPoolCoreSize());
        executor.setMaxPoolSize(properties.getGrabPoolMaxSize());
        executor.setQueueCapacity(properties.getGrabPoolQueueCapacity());
        executor.setThreadNamePrefix("order-grab-");
        executor.setTaskDecorator(new MdcTaskDecorator());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(10);
        executor.setRejectedExecutionHandler((runnable, pool) -> {
            log.warn("grabExecutor overloaded: active={}, queueSize={}, poolSize={}",
                    pool.getActiveCount(), pool.getQueue().size(), pool.getPoolSize());
            throw new RejectedExecutionException("grabExecutor overloaded");
        });
        executor.initialize();
        return executor;
    }

    @Bean(name = OUTBOX_SEND_EXECUTOR_BEAN)
    public ThreadPoolTaskExecutor outboxSendExecutor(OrderProperties properties) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(properties.getOutboxPoolCoreSize());
        executor.setMaxPoolSize(properties.getOutboxPoolMaxSize());
        executor.setQueueCapacity(properties.getOutboxPoolQueueCapacity());
        executor.setThreadNamePrefix("order-outbox-");
        executor.setTaskDecorator(new MdcTaskDecorator());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(10);
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.initialize();
        return executor;
    }
}
