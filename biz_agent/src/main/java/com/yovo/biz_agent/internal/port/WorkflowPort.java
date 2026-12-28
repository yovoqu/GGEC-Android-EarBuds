package com.yovo.biz_agent.internal.port;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.workflow.WorkflowCommand;
import com.yovo.biz_agent.model.workflow.WorkflowRunEvent;
import com.yovo.biz_agent.model.workflow.WorkflowStateSnapshot;
import com.yovo.biz_agent.spi.WorkflowDefinition;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 纯 Java 21 Superstep 工作流引擎内部端口（由 {@code SuperstepWorkflowEngine} 实现）。
 */
public interface WorkflowPort {

    /** 将工作流一等 {@code interrupt()} 桥接为治理面 {@link PendingApproval} 的回调端口。 */
    @FunctionalInterface
    interface ApprovalPublisher {
        void publish(@NonNull PendingApproval approval);
    }

    void registerGraph(@NonNull WorkflowDefinition graph);

    @Nullable
    WorkflowDefinition findGraph(@NonNull String graphId);

    @NonNull
    String start(@NonNull String graphId, @NonNull Map<String, Object> initialInput);

    @NonNull
    String start(@NonNull WorkflowDefinition graph, @NonNull Map<String, Object> initialInput);

    void dispatch(@NonNull String runId, @NonNull WorkflowCommand command);

    void resume(@NonNull String runId, @NonNull WorkflowCommand.Resume command);

    void cancel(@NonNull String runId, @NonNull String reason);

    default void cancel(@NonNull String runId) {
        cancel(runId, "cancelled");
    }

    /** 时间旅行重放：从指定历史 Superstep 分叉出独立运行实例并可选注入状态覆盖。 */
    @NonNull
    String forkFromSuperstep(
            @NonNull String sourceRunId,
            int superstep,
            @Nullable Map<String, Object> stateOverrides);

    @NonNull
    default String forkFromSuperstep(@NonNull String sourceRunId, int superstep) {
        return forkFromSuperstep(sourceRunId, superstep, null);
    }

    @Nullable
    WorkflowStateSnapshot getRunSnapshot(@NonNull String runId);

    @Nullable
    WorkflowStateSnapshot getRunSnapshotAtSuperstep(@NonNull String runId, int superstep);

    @NonNull
    List<WorkflowStateSnapshot> listRuns();

    @NonNull
    AgentSubscription subscribeRunEvents(
            @Nullable String runId,
            @NonNull Consumer<WorkflowRunEvent> listener);

    /** 等待运行进入静默态（SUSPENDED_FOR_INPUT 或任意终态），返回最新快照。 */
    @NonNull
    WorkflowStateSnapshot awaitRun(@NonNull String runId, long timeoutMs) throws InterruptedException;

    void shutdown();
}
