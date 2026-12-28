package com.yovo.biz_agent.api;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.background.BackgroundTask;
import com.yovo.biz_agent.model.background.RoutineSpec;
import com.yovo.biz_agent.model.workflow.WorkflowCommand;
import com.yovo.biz_agent.model.workflow.WorkflowStateSnapshot;
import com.yovo.biz_agent.spi.WorkflowDefinition;

import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

/**
 * 确定性工作流（含 Superstep 状态图）、人工审批恢复、Async Background Loop 慢任务与 Heartbeat 例程控制面。
 */
public interface WorkflowApi {

    @NonNull
    String launch(@NonNull String agentId, @NonNull Map<String, Object> inputs);

    void resume(@NonNull String runId, @NonNull Map<String, Object> approvalDelta);

    void resolveToolApproval(@NonNull String approvalId, boolean approved, @Nullable String modifiedArgsJson);

    /** 注册一个声明式 Superstep 状态图工作流定义（编译期静态校验）。 */
    default void registerGraph(@NonNull WorkflowDefinition graph) {
    }

    /** 启动指定状态图工作流实例并返回 runId。 */
    @NonNull
    default String startGraph(@NonNull String graphId, @NonNull Map<String, Object> inputs) {
        throw new UnsupportedOperationException("Superstep workflow graph not available");
    }

    /** 恢复因 {@code interrupt()} 挂起的状态图工作流实例。 */
    default void resumeGraph(@NonNull String runId, @NonNull WorkflowCommand.Resume command) {
    }

    /** 级联取消运行中的状态图工作流实例。 */
    default void cancelGraph(@NonNull String runId, @NonNull String reason) {
    }

    /** 查询状态图工作流最新持久化快照。 */
    @Nullable
    default WorkflowStateSnapshot getGraphSnapshot(@NonNull String runId) {
        return null;
    }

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
