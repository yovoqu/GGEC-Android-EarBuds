package com.yovo.biz_agent.model.tool;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/** 工具执行上下文（只含只读标识、嵌套深度与取消令牌，绝不传递模型凭据）。 */
public record ToolInvocationContext(
        @NonNull String traceId,
        @NonNull String sessionId,
        @NonNull String agentId,
        @NonNull String callId,
        @Nullable String activeModelRef,
        int callDepth,
        @Nullable CancellationToken cancellationToken) {

    /** 轻量级线程安全取消令牌：支持无锁轮询 {@link #isCancelled()} 与一次性回调订阅 {@link #onCancel(Runnable)}。 */
    public static final class CancellationToken {

        private final AtomicBoolean cancelled = new AtomicBoolean(false);
        private final List<Runnable> listeners = new ArrayList<>();

        public boolean isCancelled() {
            return cancelled.get();
        }

        /** 触发取消并通知所有已注册回调（幂等，仅首次触发执行）。 */
        public boolean cancel() {
            List<Runnable> toRun;
            synchronized (this) {
                if (!cancelled.compareAndSet(false, true)) {
                    return false;
                }
                toRun = listeners.isEmpty() ? List.of() : List.copyOf(listeners);
                listeners.clear();
            }
            for (Runnable listener : toRun) {
                try {
                    listener.run();
                } catch (RuntimeException ignored) {
                    // 单个清理回调异常不得阻断其余取消动作
                }
            }
            return true;
        }

        /** 注册取消回调；若令牌已取消则立即同步执行一次。 */
        public void onCancel(@NonNull Runnable listener) {
            Objects.requireNonNull(listener, "listener");
            boolean runImmediately;
            synchronized (this) {
                if (cancelled.get()) {
                    runImmediately = true;
                } else {
                    listeners.add(listener);
                    runImmediately = false;
                }
            }
            if (runImmediately) {
                listener.run();
            }
        }
    }

    public ToolInvocationContext {
        Objects.requireNonNull(traceId, "traceId");
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(agentId, "agentId");
        Objects.requireNonNull(callId, "callId");
        callDepth = Math.max(0, callDepth);
    }

    public ToolInvocationContext(
            @NonNull String traceId,
            @NonNull String sessionId,
            @NonNull String agentId,
            @NonNull String callId,
            @Nullable String activeModelRef) {
        this(traceId, sessionId, agentId, callId, activeModelRef, 0, null);
    }

    public boolean isCancelled() {
        return cancellationToken != null && cancellationToken.isCancelled();
    }

    public void onCancel(@NonNull Runnable listener) {
        Objects.requireNonNull(listener, "listener");
        if (cancellationToken != null) {
            cancellationToken.onCancel(listener);
        }
    }
}
