package com.yovo.biz_agent.api;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.background.BackgroundTask;
import com.yovo.biz_agent.model.background.RoutineSpec;

import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

/**
 * 确定性工作流、人工审批恢复、Async Background Loop 慢任务与 Heartbeat 例程控制面。
 */
public interface WorkflowApi {

    @NonNull
    String launch(@NonNull String agentId, @NonNull Map<String, Object> inputs);

    void resume(@NonNull String runId, @NonNull Map<String, Object> approvalDelta);

    void resolveToolApproval(@NonNull String approvalId, boolean approved, @Nullable String modifiedArgsJson);

    @NonNull
    default String submitBackgroundTask(
            @Nullable String sessionId,
            @NonNull String agentId,
            @NonNull String description,
            int urgency,
            @NonNull Callable<String> work) {
        return "";
    }

    @NonNull
    default List<BackgroundTask> listBackgroundTasks() {
        return List.of();
    }

    default void registerRoutine(@NonNull RoutineSpec routine) {
    }

    default void unregisterRoutine(@NonNull String routineId) {
    }

    default void triggerHeartbeatNow() {
    }
}
