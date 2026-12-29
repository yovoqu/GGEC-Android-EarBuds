package com.yovo.lib_common.fault;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_common.fault.model.FaultDomain;
import com.yovo.lib_common.fault.model.FaultHandling;
import com.yovo.lib_common.fault.model.FaultSeverity;

import java.util.Objects;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 统一异常感知线程池工厂：
 * <ul>
 *   <li>通过 {@link Thread.UncaughtExceptionHandler} 捕获裸线程未处理异常；</li>
 *   <li>通过覆写 {@code afterExecute} 解包 {@link Future} 异常，杜绝 {@code submit/schedule} 静默吞异常；</li>
 *   <li>全部异常统一上报 {@link YoFaultBus}。</li>
 * </ul>
 */
public final class SafeExecutors {

    private SafeExecutors() {
    }

    @NonNull
    public static ThreadFactory newThreadFactory(
            @NonNull FaultDomain domain,
            @NonNull String namePrefix,
            boolean daemon) {
        Objects.requireNonNull(domain, "domain");
        Objects.requireNonNull(namePrefix, "namePrefix");
        AtomicInteger counter = new AtomicInteger(1);
        return runnable -> {
            String threadName = namePrefix + "-" + counter.getAndIncrement();
            Thread thread = new Thread(runnable, threadName);
            thread.setDaemon(daemon);
            thread.setUncaughtExceptionHandler((t, ex) -> {
                if (ex != null) {
                    reportTaskFailure(domain, t.getName(), ex);
                }
            });
            return thread;
        };
    }

    @NonNull
    public static ExecutorService newSingleThreadExecutor(
            @NonNull FaultDomain domain,
            @NonNull String name) {
        return new ReportingThreadPoolExecutor(
                domain, name, 1, 1, 0L, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>(),
                newThreadFactory(domain, name, true),
                new ThreadPoolExecutor.AbortPolicy());
    }

    @NonNull
    public static ExecutorService newFixedThreadPool(
            @NonNull FaultDomain domain,
            int threads,
            @NonNull String namePrefix) {
        int n = Math.max(1, threads);
        return new ReportingThreadPoolExecutor(
                domain, namePrefix, n, n, 0L, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>(),
                newThreadFactory(domain, namePrefix, true),
                new ThreadPoolExecutor.AbortPolicy());
    }

    @NonNull
    public static ThreadPoolExecutor newBoundedExecutor(
            @NonNull FaultDomain domain,
            int coreThreads,
            int maxThreads,
            long keepAliveMs,
            @NonNull BlockingQueue<Runnable> queue,
            @NonNull String namePrefix,
            @NonNull RejectedExecutionHandler rejectedHandler) {
        return new ReportingThreadPoolExecutor(
                domain, namePrefix, coreThreads, maxThreads, keepAliveMs, TimeUnit.MILLISECONDS,
                queue, newThreadFactory(domain, namePrefix, true), rejectedHandler);
    }

    @NonNull
    public static ScheduledExecutorService newScheduledThreadPool(
            @NonNull FaultDomain domain,
            int coreThreads,
            @NonNull String namePrefix) {
        return new ReportingScheduledThreadPoolExecutor(
                domain, namePrefix, Math.max(1, coreThreads),
                newThreadFactory(domain, namePrefix, true));
    }

    @NonNull
    public static Runnable wrap(
            @NonNull FaultDomain domain,
            @NonNull String source,
            @NonNull Runnable action) {
        Objects.requireNonNull(domain, "domain");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(action, "action");
        return () -> {
            try {
                action.run();
            } catch (Throwable ex) {
                reportTaskFailure(domain, source, ex);
                throw ex;
            }
        };
    }

    private static void reportTaskFailure(
            @NonNull FaultDomain domain,
            @NonNull String source,
            @NonNull Throwable throwable) {
        String detail = throwable.getMessage();
        String message = (detail == null || detail.isEmpty())
                ? throwable.getClass().getSimpleName()
                : throwable.getClass().getSimpleName() + ": " + detail;
        YoFaultBus.publish(
                FaultSeverity.ERROR,
                domain,
                FaultHandling.DIAGNOSTIC_ONLY,
                "WORKER_UNCAUGHT",
                source,
                message,
                false,
                null,
                null,
                null,
                null,
                throwable);
    }

    private static void inspectAfterExecute(
            @NonNull FaultDomain domain,
            @NonNull String poolName,
            @Nullable Runnable runnable,
            @Nullable Throwable thrown) {
        Throwable failure = thrown;
        if (failure == null && runnable instanceof Future<?> future && future.isDone()) {
            try {
                future.get();
            } catch (CancellationException ignored) {
                return;
            } catch (ExecutionException ex) {
                failure = ex.getCause() != null ? ex.getCause() : ex;
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        if (failure != null) {
            reportTaskFailure(domain, poolName, failure);
        }
    }

    private static final class ReportingThreadPoolExecutor extends ThreadPoolExecutor {
        private final FaultDomain domain;
        private final String poolName;

        ReportingThreadPoolExecutor(
                FaultDomain domain,
                String poolName,
                int corePoolSize,
                int maximumPoolSize,
                long keepAliveTime,
                TimeUnit unit,
                BlockingQueue<Runnable> workQueue,
                ThreadFactory threadFactory,
                RejectedExecutionHandler handler) {
            super(corePoolSize, maximumPoolSize, keepAliveTime, unit, workQueue, threadFactory, handler);
            this.domain = domain;
            this.poolName = poolName;
        }

        @Override
        protected void afterExecute(Runnable r, Throwable t) {
            super.afterExecute(r, t);
            if (t == null) {
                inspectAfterExecute(domain, poolName, r, null);
            }
        }
    }

    private static final class ReportingScheduledThreadPoolExecutor extends ScheduledThreadPoolExecutor {
        private final FaultDomain domain;
        private final String poolName;

        ReportingScheduledThreadPoolExecutor(
                FaultDomain domain,
                String poolName,
                int corePoolSize,
                ThreadFactory threadFactory) {
            super(corePoolSize, threadFactory);
            this.domain = domain;
            this.poolName = poolName;
        }

        @Override
        protected void afterExecute(Runnable r, Throwable t) {
            super.afterExecute(r, t);
            if (t == null) {
                inspectAfterExecute(domain, poolName, r, null);
            }
        }
    }
}
