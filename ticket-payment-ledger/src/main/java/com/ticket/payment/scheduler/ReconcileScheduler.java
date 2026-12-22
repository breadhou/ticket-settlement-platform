package com.ticket.payment.scheduler;

import com.ticket.common.core.trace.TraceIdConstants;
import com.ticket.common.mq.trace.TraceIdMqHelper;
import com.ticket.payment.service.ReconcileService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;

/**
 * Dual-mode reconciliation scheduler:
 * 1) Near-real-time reconciliation every 15 minutes for today's bills,
 * 2) T+1 offline reconciliation daily at 02:00 for yesterday's settled bills.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReconcileScheduler {

    private final ReconcileService reconcileService;

    @Scheduled(cron = "${ticket.payment.reconcile.realtime-cron:0 */15 * * * ?}")
    public void runNearRealtimeReconcile() {
        TraceIdMqHelper.runWithTraceId(TraceIdConstants.generateTraceId(), () -> {
            LocalDate today = LocalDate.now();
            log.info("Starting near-real-time reconciliation for billDate={}", today);
            reconcileService.reconcile(today);
        });
    }

    @Scheduled(cron = "${ticket.payment.reconcile.t1-cron:0 0 2 * * ?}")
    public void runT1OfflineReconcile() {
        TraceIdMqHelper.runWithTraceId(TraceIdConstants.generateTraceId(), () -> {
            LocalDate yesterday = LocalDate.now().minusDays(1);
            log.info("Starting T+1 offline reconciliation for billDate={}", yesterday);
            reconcileService.reconcile(yesterday);
        });
    }
}
