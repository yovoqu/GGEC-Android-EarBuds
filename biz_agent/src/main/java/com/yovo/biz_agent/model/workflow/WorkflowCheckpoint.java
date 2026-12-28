package com.yovo.biz_agent.model.workflow;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 持久化检查点全量记录（含强类型状态、节点状态表、中断票据与 Saga 补偿栈，支持崩溃恢复与时间旅行重放）。 */
public record WorkflowCheckpoint(
        @NonNull String runId,
        @NonNull String graphId,
        int superstep,
        @NonNull WorkflowRunState state,
        @NonNull Set<String> activeNodeIds,
        @NonNull Map<String, Object> typedState,
        @Nullable WorkflowInterrupt pendingInterrupt,
        @NonNull Map<String, WorkflowNodeState> nodeStates,
        @NonNull List<CompensationRecord> compensationStack,
        @Nullable String errorMessage,
        long updatedAtMs) {

    public WorkflowCheckpoint {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(graphId, "graphId");
        Objects.requireNonNull(state, "state");
        activeNodeIds = Collections.unmodifiableSet(
                new LinkedHashSet<>(Objects.requireNonNull(activeNodeIds, "activeNodeIds")));
        typedState = WorkflowStateCollections.deepUnmodifiableMap(
                Objects.requireNonNull(typedState, "typedState"));
        nodeStates = Collections.unmodifiableMap(
                new LinkedHashMap<>(Objects.requireNonNull(nodeStates, "nodeStates")));
        compensationStack = List.copyOf(
                Objects.requireNonNull(compensationStack, "compensationStack"));
    }

    @NonNull
    public WorkflowStateSnapshot toSnapshot() {
        return new WorkflowStateSnapshot(
                runId,
                graphId,
                superstep,
                state,
                activeNodeIds,
                typedState,
                pendingInterrupt,
                nodeStates,
                errorMessage,
                updatedAtMs);
    }
}
