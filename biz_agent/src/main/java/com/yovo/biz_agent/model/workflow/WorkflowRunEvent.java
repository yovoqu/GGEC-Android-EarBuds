package com.yovo.biz_agent.model.workflow;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** 工作流生命周期与节点推进的强类型实时事件流。 */
public sealed interface WorkflowRunEvent {

    @NonNull
    String runId();

    @NonNull
    String graphId();

    long timestampMs();

    record RunStarted(
            @NonNull String runId,
            @NonNull String graphId,
            long timestampMs) implements WorkflowRunEvent {
        public RunStarted {
            Objects.requireNonNull(runId, "runId");
            Objects.requireNonNull(graphId, "graphId");
        }
    }

    record SuperstepCompleted(
            @NonNull String runId,
            @NonNull String graphId,
            int superstep,
            @NonNull Set<String> completedNodeIds,
            @NonNull Set<String> nextNodeIds,
            long timestampMs) implements WorkflowRunEvent {
        public SuperstepCompleted {
            Objects.requireNonNull(runId, "runId");
            Objects.requireNonNull(graphId, "graphId");
            completedNodeIds = Collections.unmodifiableSet(
                    new LinkedHashSet<>(Objects.requireNonNull(completedNodeIds, "completedNodeIds")));
            nextNodeIds = Collections.unmodifiableSet(
                    new LinkedHashSet<>(Objects.requireNonNull(nextNodeIds, "nextNodeIds")));
        }
    }

    record NodeStateChanged(
            @NonNull String runId,
            @NonNull String graphId,
            int superstep,
            @NonNull String nodeId,
            @NonNull WorkflowNodeState previousState,
            @NonNull WorkflowNodeState newState,
            int attempt,
            @Nullable String detail,
            long timestampMs) implements WorkflowRunEvent {
        public NodeStateChanged {
            Objects.requireNonNull(runId, "runId");
            Objects.requireNonNull(graphId, "graphId");
            Objects.requireNonNull(nodeId, "nodeId");
            Objects.requireNonNull(previousState, "previousState");
            Objects.requireNonNull(newState, "newState");
        }
    }

    record RunSuspended(
            @NonNull String runId,
            @NonNull String graphId,
            int superstep,
            @NonNull WorkflowInterrupt interrupt,
            long timestampMs) implements WorkflowRunEvent {
        public RunSuspended {
            Objects.requireNonNull(runId, "runId");
            Objects.requireNonNull(graphId, "graphId");
            Objects.requireNonNull(interrupt, "interrupt");
        }
    }

    record RunResumed(
            @NonNull String runId,
            @NonNull String graphId,
            int superstep,
            @NonNull String interruptId,
            @NonNull String nodeId,
            long timestampMs) implements WorkflowRunEvent {
        public RunResumed {
            Objects.requireNonNull(runId, "runId");
            Objects.requireNonNull(graphId, "graphId");
            Objects.requireNonNull(interruptId, "interruptId");
            Objects.requireNonNull(nodeId, "nodeId");
        }
    }

    record CompensationTriggered(
            @NonNull String runId,
            @NonNull String graphId,
            int superstep,
            @NonNull String failedNodeId,
            @NonNull List<String> compensationNodeOrder,
            @Nullable String reason,
            long timestampMs) implements WorkflowRunEvent {
        public CompensationTriggered {
            Objects.requireNonNull(runId, "runId");
            Objects.requireNonNull(graphId, "graphId");
            Objects.requireNonNull(failedNodeId, "failedNodeId");
            compensationNodeOrder = List.copyOf(
                    Objects.requireNonNull(compensationNodeOrder, "compensationNodeOrder"));
        }
    }

    record RunFinished(
            @NonNull String runId,
            @NonNull String graphId,
            int superstep,
            @NonNull WorkflowRunState finalState,
            @Nullable String errorMessage,
            long timestampMs) implements WorkflowRunEvent {
        public RunFinished {
            Objects.requireNonNull(runId, "runId");
            Objects.requireNonNull(graphId, "graphId");
            Objects.requireNonNull(finalState, "finalState");
        }
    }
}
