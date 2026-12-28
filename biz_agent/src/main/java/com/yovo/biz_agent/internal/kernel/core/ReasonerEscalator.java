package com.yovo.biz_agent.internal.kernel.core;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentUsage;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * System 2 深思推理升级回调（供 {@link ReasoningLoop} 真正打通 {@code ToolOutcome.EscalateToReasoner}，
 * 零耦合对接 DualBrainCoordinator 或外部深思模型）。
 */
@FunctionalInterface
public interface ReasonerEscalator {

    record EscalationRequest(
            @NonNull String runId,
            @NonNull String sessionId,
            @NonNull String agentId,
            @NonNull String goal,
            @Nullable String extraContext,
            int urgency,
            @NonNull CancellationScope scope) {

        public EscalationRequest {
            Objects.requireNonNull(runId, "runId");
            Objects.requireNonNull(sessionId, "sessionId");
            Objects.requireNonNull(agentId, "agentId");
            Objects.requireNonNull(goal, "goal");
            Objects.requireNonNull(scope, "scope");
            urgency = Math.max(1, Math.min(10, urgency));
        }
    }

    record EscalationResult(
            boolean ok,
            @NonNull String analysisText,
            @NonNull AgentUsage usage,
            @Nullable AgentError error) {

        public EscalationResult {
            Objects.requireNonNull(analysisText, "analysisText");
            usage = usage == null ? AgentUsage.EMPTY : usage;
        }

        @NonNull
        public static EscalationResult success(@NonNull String analysisText, @NonNull AgentUsage usage) {
            return new EscalationResult(true, analysisText, usage, null);
        }

        @NonNull
        public static EscalationResult failure(@NonNull AgentError error) {
            Objects.requireNonNull(error, "error");
            String msg = error.detail() != null ? error.detail() : error.code();
            return new EscalationResult(false, msg, AgentUsage.EMPTY, error);
        }
    }

    @NonNull
    CompletableFuture<EscalationResult> escalate(@NonNull EscalationRequest request);
}
