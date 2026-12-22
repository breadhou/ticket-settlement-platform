package com.ticket.order.scheduler;

import com.ticket.common.core.enums.OrderStatus;
import com.ticket.common.core.trace.TraceIdConstants;
import com.ticket.common.mq.trace.TraceIdMqHelper;
import com.ticket.order.config.OrderProperties;
import com.ticket.order.entity.OrderEntity;
import com.ticket.order.mapper.OrderMapper;
import com.ticket.order.service.OrderStateMachineService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Fallback 30-second timeout scanner hitting idx_status_expire (status=10 AND expire_time <= NOW())
 * to guarantee unpaid orders close even if RocketMQ delayed messages are lost (AC-4.4).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderTimeoutScanScheduler {

    private final OrderMapper orderMapper;
    private final OrderStateMachineService orderStateMachineService;
    private final OrderProperties orderProperties;

    @Scheduled(fixedDelayString = "${ticket.order.timeout-scan-interval-ms:30000}")
    public void scanAndCloseExpiredOrders() {
        List<OrderEntity> expiredOrders = orderMapper.selectExpiredUnpaidOrders(
                LocalDateTime.now(), orderProperties.getTimeoutScanBatchSize());
        if (expiredOrders == null || expiredOrders.isEmpty()) {
            return;
        }

        int closedCount = 0;
        for (OrderEntity order : expiredOrders) {
            String traceId = TraceIdConstants.generateTraceId();
            try {
                boolean closed = TraceIdMqHelper.supplyWithTraceId(traceId, () ->
                        orderStateMachineService.closeOrCancelOrder(
                                order.getOrderNo(),
                                OrderStatus.CLOSED,
                                OrderStateMachineService.CLOSE_REASON_TIMEOUT,
                                null
                        )
                );
                if (closed) {
                    closedCount++;
                }
            } catch (Exception ex) {
                log.error("Fallback timeout close failed for orderNo={}", order.getOrderNo(), ex);
            }
        }
        if (closedCount > 0) {
            log.info("Fallback timeout scanner closed {} expired unpaid order(s)", closedCount);
        }
    }
}
