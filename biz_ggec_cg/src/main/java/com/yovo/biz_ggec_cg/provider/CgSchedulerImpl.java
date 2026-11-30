package com.yovo.biz_ggec_cg.provider;

import com.yovo.biz_ggec_cg.internal.center.port.CgScheduler;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** Default scheduler backed by a single daemon thread; framework-free. */
public final class CgSchedulerImpl implements CgScheduler {

    private final ScheduledExecutorService executor;

    public CgSchedulerImpl() {
        this.executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "cg-scheduler");
            t.setDaemon(true);
            return t;
        });
    }

    @Override
    public Cancellable postDelayed(Runnable task, long delayMs) {
        ScheduledFuture<?> future = executor.schedule(task, Math.max(0L, delayMs), TimeUnit.MILLISECONDS);
        return () -> future.cancel(false);
    }

    public void shutdown() {
        executor.shutdownNow();
    }
}
