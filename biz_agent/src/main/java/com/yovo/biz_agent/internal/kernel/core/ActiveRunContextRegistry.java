package com.yovo.biz_agent.internal.kernel.core;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 活跃 Run 跨线程上下文索引表（按 {@code runId} 生命周期严格注册与回收）：
 * 用于当工具经由异步线程池（如 {@code toolExecutor}）执行时，使 {@link SubAgentToolFactory}
 * 能够跨线程精确解析父 Run 的嵌套深度、剩余预算、取消树与事件汇聚槽。
 */
final class ActiveRunContextRegistry {

    record Entry(
            @NonNull String runId,
            @NonNull String sessionId,
            int depth,
            @NonNull BudgetGovernor budgetGovernor,
            @NonNull CancellationScope scope,
            @NonNull ReasoningLoop.RunSink sink) {
        Entry {
            Objects.requireNonNull(runId, "runId");
            Objects.requireNonNull(sessionId, "sessionId");
            depth = Math.max(0, depth);
            Objects.requireNonNull(budgetGovernor, "budgetGovernor");
            Objects.requireNonNull(scope, "scope");
            Objects.requireNonNull(sink, "sink");
        }
    }

    private static final Map<String, Entry> ACTIVE = new ConcurrentHashMap<>();

    private ActiveRunContextRegistry() {
    }

    static void register(@NonNull Entry entry) {
        Objects.requireNonNull(entry, "entry");
        ACTIVE.put(entry.runId(), entry);
    }

    static void unregister(@NonNull String runId) {
        ACTIVE.remove(Objects.requireNonNull(runId, "runId"));
    }

    @Nullable
    static Entry lookup(@Nullable String runId) {
        if (runId == null || runId.isBlank()) {
            return null;
        }
        return ACTIVE.get(runId);
    }
}
