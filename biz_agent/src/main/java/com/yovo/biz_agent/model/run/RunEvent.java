package com.yovo.biz_agent.model.run;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.tool.ToolCallOutput;
import com.yovo.biz_agent.model.tool.ToolCallRequest;

import java.util.List;
import java.util.Objects;

/**
 * 统一 Agent Run 实时事件流（供 UI 订阅、链路审计与遥测消费）。
 */
public sealed interface RunEvent {

    @NonNull
    String runId();

    @NonNull
    String sessionId();

    long timestampMs();

    record StateChanged(
            @NonNull String runId,
            @NonNull String sessionId,
            @NonNull AgentRunState previousState,
            @NonNull AgentRunState currentState,
            @Nullable String reason,
            long timestampMs) implements RunEvent {
        public StateChanged {
            Objects.requireNonNull(runId, "runId");
            Objects.requireNonNull(sessionId, "sessionId");
            Objects.requireNonNull(previousState, "previousState");
            Objects.requireNonNull(currentState, "currentState");
        }
    }

    record TextDelta(
            @NonNull String runId,
            @NonNull String sessionId,
            @NonNull String agentId,
            @NonNull String delta,
            long timestampMs) implements RunEvent {
        public TextDelta {
            Objects.requireNonNull(runId, "runId");
            Objects.requireNonNull(sessionId, "sessionId");
            Objects.requireNonNull(agentId, "agentId");
            Objects.requireNonNull(delta, "delta");
        }
    }

    record ReasoningDelta(
            @NonNull String runId,
            @NonNull String sessionId,
            @NonNull String agentId,
            @NonNull String delta,
            long timestampMs) implements RunEvent {
        public ReasoningDelta {
            Objects.requireNonNull(runId, "runId");
            Objects.requireNonNull(sessionId, "sessionId");
            Objects.requireNonNull(agentId, "agentId");
            Objects.requireNonNull(delta, "delta");
        }
    }

    record ToolBatchStarted(
            @NonNull String runId,
            @NonNull String sessionId,
            @NonNull String agentId,
            int stepIndex,
            @NonNull List<ToolCallRequest> calls,
            long timestampMs) implements RunEvent {
        public ToolBatchStarted {
            Objects.requireNonNull(runId, "runId");
            Objects.requireNonNull(sessionId, "sessionId");
            Objects.requireNonNull(agentId, "agentId");
            calls = List.copyOf(Objects.requireNonNull(calls, "calls"));
        }
    }

    record ToolCallFinished(
            @NonNull String runId,
            @NonNull String sessionId,
            @NonNull String agentId,
            @NonNull ToolCallOutput output,
            long timestampMs) implements RunEvent {
        public ToolCallFinished {
            Objects.requireNonNull(runId, "runId");
            Objects.requireNonNull(sessionId, "sessionId");
            Objects.requireNonNull(agentId, "agentId");
            Objects.requireNonNull(output, "output");
        }
    }

    record ApprovalRequested(
            @NonNull String runId,
            @NonNull String sessionId,
            @NonNull List<PendingApproval> approvals,
            long timestampMs) implements RunEvent {
        public ApprovalRequested {
            Objects.requireNonNull(runId, "runId");
            Objects.requireNonNull(sessionId, "sessionId");
            approvals = List.copyOf(Objects.requireNonNull(approvals, "approvals"));
        }
    }

    record DelegationStarted(
            @NonNull String runId,
            @NonNull String sessionId,
            @NonNull String delegationType,
            @NonNull String targetId,
            @NonNull String brief,
            long timestampMs) implements RunEvent {
        public DelegationStarted {
            Objects.requireNonNull(runId, "runId");
            Objects.requireNonNull(sessionId, "sessionId");
            Objects.requireNonNull(delegationType, "delegationType");
            Objects.requireNonNull(targetId, "targetId");
            Objects.requireNonNull(brief, "brief");
        }
    }

    record HandoffOccurred(
            @NonNull String runId,
            @NonNull String sessionId,
            @NonNull String fromAgentId,
            @NonNull String toAgentId,
            @NonNull String summary,
            int handoffDepth,
            long timestampMs) implements RunEvent {
        public HandoffOccurred {
            Objects.requireNonNull(runId, "runId");
            Objects.requireNonNull(sessionId, "sessionId");
            Objects.requireNonNull(fromAgentId, "fromAgentId");
            Objects.requireNonNull(toAgentId, "toAgentId");
            Objects.requireNonNull(summary, "summary");
        }
    }

    record RunCompleted(
            @NonNull String runId,
            @NonNull String sessionId,
            @NonNull RunResult result,
            long timestampMs) implements RunEvent {
        public RunCompleted {
            Objects.requireNonNull(runId, "runId");
            Objects.requireNonNull(sessionId, "sessionId");
            Objects.requireNonNull(result, "result");
        }
    }
}
