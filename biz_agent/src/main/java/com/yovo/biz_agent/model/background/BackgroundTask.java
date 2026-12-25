package com.yovo.biz_agent.model.background;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * 双循环架构中的异步慢任务状态记录（Async Background Loop）：
 * 耗时工具链、定时例程与后台记忆提炼均在此异步执行，绝不阻塞 Fast Realtime Loop。
 */
public record BackgroundTask(
        @NonNull String taskId,
        @Nullable String sessionId,
        @NonNull String agentId,
        @NonNull String description,
        @NonNull Status status,
        @Nullable String resultSummary,
        long createdAtMs,
        long updatedAtMs) {

    public enum Status {
        QUEUED,
        RUNNING,
        COMPLETED,
        FAILED,
        CANCELLED
    }

    public BackgroundTask {
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(agentId, "agentId");
        Objects.requireNonNull(description, "description");
        Objects.requireNonNull(status, "status");
    }

    @NonNull
    public BackgroundTask withStatus(
            @NonNull Status nextStatus,
            @Nullable String summary,
            long nowMs) {
        return new BackgroundTask(
                taskId, sessionId, agentId, description, nextStatus, summary, createdAtMs, nowMs);
    }
}
