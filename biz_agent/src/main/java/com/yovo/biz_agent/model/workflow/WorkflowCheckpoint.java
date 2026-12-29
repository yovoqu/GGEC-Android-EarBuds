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

/** 持久化检查点全量记录（含强类型状态、节点状态表、中断票据、并发扇出中断恢复状态、多中断游标与 Saga 补偿栈）。 */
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
        long updatedAtMs,
        @Nullable ParallelForkCheckpoint parallelForkState,
        @NonNull Map<String, Map<Integer, Object>> nodeResumeValues) {

    /** 并行扇出执行期间发生中断时的原子恢复快照。 */
    public record ParallelForkCheckpoint(
            @NonNull String forkId,
            @NonNull List<String> pendingBranchIds,
            @NonNull Map<String, Map<String, Object>> completedBranchPatches) {

        public ParallelForkCheckpoint {
            Objects.requireNonNull(forkId, "forkId");
            pendingBranchIds = List.copyOf(Objects.requireNonNull(pendingBranchIds, "pendingBranchIds"));
            Map<String, Map<String, Object>> copy = new LinkedHashMap<>();
            for (Map.Entry<String, Map<String, Object>> entry
                    : Objects.requireNonNull(completedBranchPatches, "completedBranchPatches").entrySet()) {
                copy.put(entry.getKey(), WorkflowStateCollections.deepUnmodifiableMap(entry.getValue()));
            }
            completedBranchPatches = Collections.unmodifiableMap(copy);
        }
    }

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
        Map<String, Map<Integer, Object>> resumeCopy = new LinkedHashMap<>();
        for (Map.Entry<String, Map<Integer, Object>> entry
                : Objects.requireNonNull(nodeResumeValues, "nodeResumeValues").entrySet()) {
            Map<Integer, Object> perIndex = new LinkedHashMap<>();
            for (Map.Entry<Integer, Object> idxEntry : entry.getValue().entrySet()) {
                perIndex.put(idxEntry.getKey(), WorkflowStateCollections.deepCopyValue(idxEntry.getValue()));
            }
            resumeCopy.put(entry.getKey(), Collections.unmodifiableMap(perIndex));
        }
        nodeResumeValues = Collections.unmodifiableMap(resumeCopy);
    }

    public WorkflowCheckpoint(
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
        this(runId, graphId, superstep, state, activeNodeIds, typedState, pendingInterrupt,
                nodeStates, compensationStack, errorMessage, updatedAtMs, null, Map.of());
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
