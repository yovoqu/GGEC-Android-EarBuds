package com.yovo.biz_agent.model.workflow;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 工作流运行实例在某一 Superstep 的不可变强类型状态快照。 */
public record WorkflowStateSnapshot(
        @NonNull String runId,
        @NonNull String graphId,
        int superstep,
        @NonNull WorkflowRunState state,
        @NonNull Set<String> activeNodeIds,
        @NonNull Map<String, Object> typedState,
        @Nullable WorkflowInterrupt pendingInterrupt,
        @NonNull Map<String, WorkflowNodeState> nodeStates,
        @Nullable String errorMessage,
        long updatedAtMs) {

    public WorkflowStateSnapshot {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(graphId, "graphId");
        Objects.requireNonNull(state, "state");
        activeNodeIds = Collections.unmodifiableSet(
                new LinkedHashSet<>(Objects.requireNonNull(activeNodeIds, "activeNodeIds")));
        typedState = WorkflowStateCollections.deepUnmodifiableMap(
                Objects.requireNonNull(typedState, "typedState"));
        nodeStates = Collections.unmodifiableMap(
                new LinkedHashMap<>(Objects.requireNonNull(nodeStates, "nodeStates")));
    }
}
