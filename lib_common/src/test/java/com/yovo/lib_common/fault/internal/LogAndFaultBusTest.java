package com.yovo.lib_common.fault.internal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.yovo.lib_common.fault.SafeExecutors;
import com.yovo.lib_common.fault.YoFaultBus;
import com.yovo.lib_common.fault.model.FaultDomain;
import com.yovo.lib_common.fault.model.FaultEvent;
import com.yovo.lib_common.fault.model.FaultHandling;
import com.yovo.lib_common.fault.model.FaultMetrics;
import com.yovo.lib_common.fault.model.FaultSeverity;
import com.yovo.lib_common.fault.model.FaultSubscriber;
import com.yovo.lib_common.log.internal.async.AsyncLogWriter;
import com.yovo.lib_common.log.internal.intercept.RedactingInterceptor;
import com.yovo.lib_common.log.internal.sink.RingBufferSink;
import com.yovo.lib_common.log.model.LogLevel;
import com.yovo.lib_common.log.model.LogRecord;
import com.yovo.lib_common.log.model.LogSink;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

public final class LogAndFaultBusTest {

    @Test
    public void faultBusDeduplicatesBurstsIsolatesSubscribersAndExportsReport() {
        AtomicLong clock = new AtomicLong(1_000L);
        FaultBusCore bus = new FaultBusCore(16, 8, 1_000L, clock::get, false);

        List<FaultEvent> received = new ArrayList<>();
        FaultSubscriber broken = event -> {
            throw new IllegalStateException("subscriber boom");
        };
        FaultSubscriber healthy = received::add;
        bus.subscribe(broken);
        bus.subscribe(healthy);

        bus.breadcrumb(FaultDomain.BLE, "fsm", "IDLE -> CONNECTING");
        bus.publish(FaultSeverity.WARN, FaultDomain.PROTOCOL, FaultHandling.DIAGNOSTIC_ONLY,
                "ERR_BUSY", "Client", "device busy", true, "t1", "s1", "d1", null, null);
        clock.addAndGet(200L);
        bus.publish(FaultSeverity.WARN, FaultDomain.PROTOCOL, FaultHandling.DIAGNOSTIC_ONLY,
                "ERR_BUSY", "Client", "device busy", true, "t1", "s1", "d1", null, null);
        clock.addAndGet(200L);
        bus.publish(FaultSeverity.WARN, FaultDomain.PROTOCOL, FaultHandling.DIAGNOSTIC_ONLY,
                "ERR_BUSY", "Client", "device busy", true, "t1", "s1", "d1", null, null);

        // Within window: only 1 emitted, 2 suppressed
        assertEquals(1, received.size());
        assertEquals(2L, bus.metrics().totalSuppressed());

        // FATAL and USER_NOTIFY are never suppressed
        bus.publish(FaultSeverity.FATAL, FaultDomain.SYSTEM, FaultHandling.FATAL_CRASH,
                "CRASH", "Main", "fatal", false, null, null, null, null, new RuntimeException("boom"));
        bus.publish(FaultSeverity.ERROR, FaultDomain.NETWORK, FaultHandling.USER_NOTIFY,
                "OFFLINE", "Net", "offline", true, null, null, null, null, null);
        assertEquals(3, received.size());

        // Next WARN after window carries suppressedCount == 2
        clock.addAndGet(1_000L);
        bus.publish(FaultSeverity.WARN, FaultDomain.PROTOCOL, FaultHandling.DIAGNOSTIC_ONLY,
                "ERR_BUSY", "Client", "device busy again", true, "t1", "s1", "d1", null, null);
        assertEquals(4, received.size());
        assertEquals(2, received.get(3).suppressedCount());

        FaultMetrics metrics = bus.metrics();
        assertEquals(6L, metrics.totalPublished());
        assertEquals(Long.valueOf(4L), metrics.countsByDomain().get(FaultDomain.PROTOCOL));
        String report = bus.exportDiagnosticReport(10, 10, 10);
        assertTrue(report.contains("ERR_BUSY"));
        assertTrue(report.contains("IDLE -> CONNECTING"));
    }

    @Test
    public void redactingInterceptorMasksSecretsInMessageAndContext() {
        RedactingInterceptor interceptor = new RedactingInterceptor();
        Map<String, String> ctx = new LinkedHashMap<>();
        ctx.put("password", "my-wifi-pass");
        ctx.put("note", "Bearer abcdef123456 user@example.com sk-1234567890abcdef");
        ctx.put("endpoint", "pendant");
        LogRecord input = new LogRecord(
                1L,
                LogLevel.INFO,
                "Test",
                "{\"api_key\":\"AIza1234567890123456789012345\",\"psk\":\"topsecret\"}",
                "main",
                1L,
                null,
                ctx);

        LogRecord out = interceptor.intercept(input);
        assertFalse(out.message().contains("AIza1234567890123456789012345"));
        assertFalse(out.message().contains("topsecret"));
        assertEquals("[REDACTED]", out.context().get("password"));
        assertFalse(out.context().get("note").contains("user@example.com"));
        assertFalse(out.context().get("note").contains("sk-1234567890abcdef"));
        assertEquals("pendant", out.context().get("endpoint"));
    }

    @Test
    public void asyncLogWriterFlushBarrierDrainsMultipleBatchesAndIsolatesSinkFailure() {
        AtomicInteger written = new AtomicInteger();
        LogSink failingSink = new LogSink() {
            @Override
            public void write(LogRecord record) {
                throw new RuntimeException("sink fail");
            }

            @Override
            public void flush() {
                throw new RuntimeException("flush fail");
            }

            @Override
            public void close() {
            }
        };
        LogSink countingSink = new LogSink() {
            @Override
            public void write(LogRecord record) {
                written.incrementAndGet();
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        AsyncLogWriter writer = new AsyncLogWriter(
                1024,
                List.of(failingSink, countingSink),
                EnumSet.of(LogLevel.ERROR));
        try {
            int total = 600;
            for (int i = 0; i < total; i++) {
                writer.enqueue(new LogRecord(
                        i, LogLevel.INFO, "T", "msg-" + i, "main", 1L, null, Collections.emptyMap()));
            }
            assertTrue("flush barrier must finish", writer.flush(5_000L));
            assertEquals("all queued records across multiple 256-batches must be drained",
                    total, written.get());
        } finally {
            writer.shutdown();
        }
    }

    @Test
    public void ringBufferRetainsLatestEntriesOnly() {
        RingBufferSink ring = new RingBufferSink(3);
        for (int i = 0; i < 5; i++) {
            ring.write(new LogRecord(i, LogLevel.INFO, "R", "m" + i, "t", 1L, null, Collections.emptyMap()));
        }
        List<LogRecord> snap = ring.snapshot(10);
        assertEquals(3, snap.size());
        assertEquals("m2", snap.get(0).message());
        assertEquals("m4", snap.get(2).message());
    }

    @Test
    public void safeExecutorsCaptureExecuteAndScheduledExceptions() throws Exception {
        CountDownLatch latch = new CountDownLatch(3);
        AtomicReference<FaultEvent> seenExec = new AtomicReference<>();
        AtomicReference<FaultEvent> seenSubmit = new AtomicReference<>();
        AtomicReference<FaultEvent> seenSched = new AtomicReference<>();
        FaultSubscriber sub = event -> {
            if (event.message().contains("exec-boom")) {
                if (seenExec.compareAndSet(null, event)) {
                    latch.countDown();
                }
            } else if (event.message().contains("submit-boom")) {
                if (seenSubmit.compareAndSet(null, event)) {
                    latch.countDown();
                }
            } else if (event.message().contains("sched-boom")) {
                if (seenSched.compareAndSet(null, event)) {
                    latch.countDown();
                }
            }
        };
        YoFaultBus.subscribe(sub);
        ExecutorService exec = SafeExecutors.newSingleThreadExecutor(FaultDomain.MEDIA, "safe-exec-test");
        ScheduledExecutorService sched = SafeExecutors.newScheduledThreadPool(FaultDomain.RTSP, 1, "safe-sched-test");
        try {
            exec.execute(() -> {
                throw new IllegalStateException("exec-boom");
            });
            exec.submit(() -> {
                throw new IllegalStateException("submit-boom");
            });
            sched.schedule(() -> {
                throw new IllegalArgumentException("sched-boom");
            }, 10L, TimeUnit.MILLISECONDS);
            assertTrue("SafeExecutors must route uncaught failures to YoFaultBus",
                    latch.await(3, TimeUnit.SECONDS));
            assertNotNull("exec event seen", seenExec.get());
            assertEquals(FaultDomain.MEDIA, seenExec.get().domain());
            assertNotNull("submit event seen", seenSubmit.get());
            assertEquals(FaultDomain.MEDIA, seenSubmit.get().domain());
            assertNotNull("sched event seen", seenSched.get());
            assertEquals(FaultDomain.RTSP, seenSched.get().domain());
        } finally {
            YoFaultBus.unsubscribe(sub);
            exec.shutdownNow();
            sched.shutdownNow();
        }
    }
}
