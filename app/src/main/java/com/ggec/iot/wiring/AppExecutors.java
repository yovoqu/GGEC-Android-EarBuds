package com.ggec.iot.wiring;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.diagnostics.AppFault;
import com.ggec.iot.domain.diagnostics.AppLog;

import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 进程级线程语义。每条串行队列只承担一类工作，避免设置写盘、拉取模型与设备台账落盘互相排队。
 */
public final class AppExecutors {

    private final Executor settingsPersistence;
    private final Executor settingsOperation;
    private final Executor realtimeFetch;
    private final Executor deviceStore;

    public AppExecutors() {
        settingsPersistence = serial("ai-settings-persist");
        settingsOperation = fixed("ai-settings-operation", 2);
        realtimeFetch = serial("ai-chatgpt-realtime");
        deviceStore = serial("device-store");
    }

    @NonNull public Executor settingsPersistence() {
        return settingsPersistence;
    }

    @NonNull public Executor settingsOperation() {
        return settingsOperation;
    }

    @NonNull public Executor realtimeFetch() {
        return realtimeFetch;
    }

    /** 设备台账落盘：单写者，合并写入。 */
    @NonNull public Executor deviceStore() {
        return deviceStore;
    }

    @NonNull
    private static Executor serial(String name) {
        return fixed(name, 1);
    }

    @NonNull
    private static Executor fixed(String name, int threads) {
        ThreadPoolExecutor executor = new ThreadPoolExecutor(
                threads, threads, 30, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(), threadFactory(name)) {
            @Override
            protected void afterExecute(Runnable r, Throwable t) {
                super.afterExecute(r, t);
                reportIfFailed(name, r, t);
            }
        };
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }

    private static void reportIfFailed(String poolName, Runnable runnable, Throwable thrown) {
        if (thrown != null) {
            return;
        }
        if (runnable instanceof Future<?> future && future.isDone()) {
            try {
                future.get();
            } catch (CancellationException ignored) {
                return;
            } catch (ExecutionException ex) {
                Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                AppFault.report(AppFault.Domain.SYSTEM, "APP_WORKER_FAILURE", poolName,
                        cause.getClass().getSimpleName() + ": " + cause.getMessage(), false, cause);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @NonNull
    private static ThreadFactory threadFactory(String name) {
        AtomicInteger counter = new AtomicInteger();
        return task -> {
            Thread thread = new Thread(task, name + "-" + counter.incrementAndGet());
            thread.setDaemon(true);
            thread.setUncaughtExceptionHandler((t, ex) -> {
                if (ex != null) {
                    AppLog.e("AppExecutors", "Uncaught on " + t.getName(), ex);
                    AppFault.report(AppFault.Domain.SYSTEM, "APP_WORKER_UNCAUGHT",
                            t.getName() != null ? t.getName() : name,
                            ex.getClass().getSimpleName() + ": " + ex.getMessage(), false, ex);
                }
            });
            return thread;
        };
    }
}
