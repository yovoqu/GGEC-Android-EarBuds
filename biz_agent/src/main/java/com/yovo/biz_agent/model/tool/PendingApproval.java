package com.yovo.biz_agent.model.tool;

import androidx.annotation.NonNull;

import java.util.Objects;

/** HITL 高危工具人工审批挂起载荷。 */
public record PendingApproval(
        @NonNull String approvalId,
        @NonNull String sessionId,
        @NonNull String agentId,
        @NonNull String callId,
        @NonNull String toolName,
        @NonNull String argumentsJson,
        @NonNull ToolRiskTier riskTier,
        long createdAtMs) {

    public PendingApproval {
        Objects.requireNonNull(approvalId, "approvalId");
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(agentId, "agentId");
        Objects.requireNonNull(callId, "callId");
        Objects.requireNonNull(toolName, "toolName");
        Objects.requireNonNull(argumentsJson, "argumentsJson");
        Objects.requireNonNull(riskTier, "riskTier");
    }
}
