package com.ggec.iot.domain.ai.agent;

import androidx.annotation.NonNull;

import java.util.Objects;

/**
 * 待人类确认的高危工具调用审批单（纯领域只读快照）。
 */
public record AgentPendingApproval(
        @NonNull String approvalId,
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
}
