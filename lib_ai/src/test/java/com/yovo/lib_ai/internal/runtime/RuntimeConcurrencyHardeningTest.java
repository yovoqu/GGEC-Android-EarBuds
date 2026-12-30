package com.yovo.lib_ai.internal.runtime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.yovo.lib_ai.error.YoAiErrorKind;
import com.yovo.lib_ai.error.YoAiHttpException;
import com.yovo.lib_ai.internal.common.diagnostics.YoAiDiagnosticsBus;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public final class RuntimeConcurrencyHardeningTest {

    @Test
    public void orderedCallbacksRecoversFromRejectedExecutionException() {
        AtomicBoolean failFirst = new AtomicBoolean(true);
        Executor flakyExecutor = command -> {
            if (failFirst.compareAndSet(true, false)) {
                throw new RejectedExecutionException("pool temporarily saturated");
            }
            command.run();
        };

        OrderedCallbacks callbacks = new OrderedCallbacks(flakyExecutor);
        List<String> executed = new ArrayList<>();

        callbacks.submit(() -> executed.add("first"));
        assertTrue("first submit rejected cleanly without wedging queue", executed.isEmpty());

        callbacks.submit(() -> executed.add("second"));
        assertEquals(List.of("first", "second"), executed);
    }

    @Test
    public void orderedCallbacksResetsDrainingFlagWhenErrorEscapesTask() {
        OrderedCallbacks callbacks = new OrderedCallbacks(Runnable::run);
        List<String> executed = new ArrayList<>();

        boolean caughtError = false;
        try {
            callbacks.submit(() -> {
                executed.add("boom");
                throw new AssertionError("fatal callback error");
            });
        } catch (AssertionError expected) {
            caughtError = true;
        }
        assertTrue(caughtError);

        callbacks.submit(() -> executed.add("after"));
        assertEquals(List.of("boom", "after"), executed);
    }

    @Test
    public void cancelTokenFiresMultipleListenersExactlyOnceUnderConcurrency() throws Exception {
        CancelToken token = new CancelToken();
        AtomicInteger firstCount = new AtomicInteger();
        AtomicInteger secondCount = new AtomicInteger();
        AtomicInteger lateCount = new AtomicInteger();

        token.onCancel(() -> {
            firstCount.incrementAndGet();
            throw new RuntimeException("listener failure must not block peers");
        });
        token.onCancel(secondCount::incrementAndGet);

        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(4);
        for (int i = 0; i < 4; i++) {
            pool.execute(() -> {
                try {
                    start.await(2, TimeUnit.SECONDS);
                    token.cancel();
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            });
        }
        start.countDown();
        assertTrue(done.await(5, TimeUnit.SECONDS));
        pool.shutdownNow();

        assertTrue(token.isCancelled());
        assertEquals(1, firstCount.get());
        assertEquals(1, secondCount.get());

        // Late registration after cancellation fires immediately once
        token.onCancel(lateCount::incrementAndGet);
        token.cancel();
        assertEquals(1, lateCount.get());
    }

    @Test
    public void diagnosticsBusRedactsMessagesAndIsolatesThrowingObservers() {
        YoAiDiagnosticsBus bus = YoAiDiagnosticsBus.get();
        bus.clear();
        AtomicReference<String> observedMessage = new AtomicReference<>();
        YoAiDiagnosticsBus.FailureObserver throwingObserver = (kind, msg, ex) -> {
            throw new RuntimeException("observer bug");
        };
        YoAiDiagnosticsBus.FailureObserver healthyObserver = (kind, msg, ex) -> observedMessage.set(msg);

        bus.addFailureObserver(throwingObserver);
        bus.addFailureObserver(healthyObserver);
        try {
            bus.recordFailure(new YoAiHttpException(
                    "Auth failed with Bearer sk-secret1234567890 and ?key=AIzaSyAbCdEfGhIjKlMnOpQrStUvWxYz",
                    401, null, "authentication_error", null));
            assertTrue(observedMessage.get() != null);
            assertFalse(observedMessage.get().contains("sk-secret1234567890"));
            assertFalse(observedMessage.get().contains("AIzaSy"));
            assertTrue(observedMessage.get().contains("Bearer ***"));
            assertTrue(observedMessage.get().contains("?key=***"));

            bus.recordEvent("ws.open", "wss://host/ws?api_key=secret_token_999");
            String report = bus.dumpReport();
            assertFalse(report.contains("secret_token_999"));
            assertTrue(report.contains("api_key=***"));
            assertTrue(report.contains("failure:" + YoAiErrorKind.AUTHENTICATION));
        } finally {
            bus.removeFailureObserver(throwingObserver);
            bus.removeFailureObserver(healthyObserver);
            bus.clear();
        }
    }
}
