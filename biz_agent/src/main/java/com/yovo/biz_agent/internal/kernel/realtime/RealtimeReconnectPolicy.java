package com.yovo.biz_agent.internal.kernel.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * 实时通道建连超时、指数退避重连（1s -> 2s -> 4s -> 8s）与代数令牌围栏控制器。
 */
final class RealtimeReconnectPolicy {

    private static final long CONNECT_TIMEOUT_MS = 25_000L;
    private static final long[] RECONNECT_BACKOFF_MS = {1_000L, 2_000L, 4_000L, 8_000L};

    private final Executor actorExecutor;
    private final ScheduledExecutorService timerExecutor;

    private long activeGeneration;
    private int reconnectAttempts;
    @Nullable
    private ScheduledFuture<?> connectTimeoutTask;
    @Nullable
    private ScheduledFuture<?> reconnectTask;

    RealtimeReconnectPolicy(
            @NonNull Executor actorExecutor,
            @NonNull ScheduledExecutorService timerExecutor) {
        this.actorExecutor = actorExecutor;
        this.timerExecutor = timerExecutor;
    }

    long nextGeneration() {
        return ++activeGeneration;
    }

    long currentGeneration() {
        return activeGeneration;
    }

    boolean isCurrent(long generation) {
        return generation == activeGeneration;
    }

    void resetAttempts() {
        reconnectAttempts = 0;
    }

    boolean canRetry() {
        return reconnectAttempts < RECONNECT_BACKOFF_MS.length;
    }

    void armConnectTimeout(long generation, @NonNull Runnable onTimeout) {
        cancelConnectTimeout();
        connectTimeoutTask = timerExecutor.schedule(() -> actorExecutor.execute(() -> {
            if (isCurrent(generation)) {
                onTimeout.run();
            }
        }), CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
    }

    void scheduleReconnect(long generation, @NonNull Runnable onReconnect) {
        long delayMs = RECONNECT_BACKOFF_MS[Math.min(reconnectAttempts, RECONNECT_BACKOFF_MS.length - 1)];
        reconnectAttempts++;
        cancelReconnect();
        reconnectTask = timerExecutor.schedule(() -> actorExecutor.execute(() -> {
            if (isCurrent(generation)) {
                onReconnect.run();
            }
        }), delayMs, TimeUnit.MILLISECONDS);
    }

    void cancelConnectTimeout() {
        if (connectTimeoutTask != null) {
            connectTimeoutTask.cancel(false);
            connectTimeoutTask = null;
        }
    }

    void cancelReconnect() {
        if (reconnectTask != null) {
            reconnectTask.cancel(false);
            reconnectTask = null;
        }
    }

    void cancelAll() {
        cancelConnectTimeout();
        cancelReconnect();
    }
}
