package com.ggec.iot.domain.ai.agent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * 待人类确认的高危工具调用审批单（纯领域只读快照，携带完整 {@code runId} 用于精确裁决回执）。
 */
public record AgentPendingApproval(
        @NonNull String approvalId,
        @Nullable String runId,
        @NonNull String sessionId,
        @NonNull String agentId,
        @NonNull String callId,
        @NonNull String toolName,
        @NonNull String argumentsJson,
        @NonNull String riskTier,
        long createdAtMs) {

    public AgentPendingApproval {
        Objects.requireNonNull(approvalId, "approvalId");
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(agentId, "agentId");
        Objects.requireNonNull(callId, "callId");
        Objects.requireNonNull(toolName, "toolName");
        Objects.requireNonNull(argumentsJson, "argumentsJson");
        Objects.requireNonNull(riskTier, "riskTier");
    }

    public AgentPendingApproval(
            @NonNull String approvalId,
            @NonNull String sessionId,
            @NonNull String agentId,
            @NonNull String callId,
            @NonNull String toolName,
            @NonNull String argumentsJson,
            @NonNull String riskTier,
            long createdAtMs) {
        this(approvalId, null, sessionId, agentId, callId, toolName, argumentsJson, riskTier, createdAtMs);
    }
}
