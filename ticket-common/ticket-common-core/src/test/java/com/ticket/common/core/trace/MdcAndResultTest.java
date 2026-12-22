package com.ticket.common.core.trace;

import com.ticket.common.core.exception.ErrorCode;
import com.ticket.common.core.result.Result;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class MdcAndResultTest {

    @AfterEach
    void tearDown() {
        MDC.clear();
    }

    @Test
    void shouldPropagateAndRestoreMdcAcrossThreads() throws Exception {
        String traceId = TraceIdConstants.generateTraceId();
        MDC.put(TraceIdConstants.MDC_TRACE_ID, traceId);

        Result<String> ok = Result.ok("payload");
        assertTrue(ok.isSuccess());
        assertEquals(traceId, ok.getTraceId());
        assertEquals("payload", ok.getData());

        Result<Void> fail = Result.fail(ErrorCode.STOCK_SOLD_OUT);
        assertFalse(fail.isSuccess());
        assertEquals(ErrorCode.STOCK_SOLD_OUT.getCode(), fail.getCode());
        assertEquals(traceId, fail.getTraceId());

        MdcTaskDecorator decorator = new MdcTaskDecorator();
        AtomicReference<String> workerTraceId = new AtomicReference<>();
        AtomicReference<String> afterWorkerTraceId = new AtomicReference<>();

        Runnable decorated = decorator.decorate(() -> workerTraceId.set(MDC.get(TraceIdConstants.MDC_TRACE_ID)));
        Thread worker = new Thread(() -> {
            MDC.put(TraceIdConstants.MDC_TRACE_ID, "pre-existing-worker-trace");
            decorated.run();
            afterWorkerTraceId.set(MDC.get(TraceIdConstants.MDC_TRACE_ID));
            MDC.clear();
        });
        worker.start();
        worker.join(3_000L);

        assertEquals(traceId, workerTraceId.get());
        assertEquals("pre-existing-worker-trace", afterWorkerTraceId.get());
    }
}
