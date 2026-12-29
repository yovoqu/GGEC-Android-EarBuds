package com.yovo.biz_agent.model.policy;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.tool.ToolRiskTier;

import java.util.Objects;

/**
 * 结构化策略治理审计记录（记录每次策略阻断、审批要求、审批裁决与敏感信息脱敏）。
 */
public record PolicyAuditRecord(
        @NonNull String auditId,
        @Nullable String traceId,
        @Nullable String runId,
        @Nullable String sessionId,
        @NonNull String agentId,
        @NonNull PolicyPhase phase,
        @NonNull String subject,
        @NonNull String verdictKind,
        @Nullable String ruleId,
        @Nullable ToolRiskTier riskTier,
        @Nullable String detail,
        long timestampMs) {

    public PolicyAuditRecord {
        Objects.requireNonNull(auditId, "auditId");
        Objects.requireNonNull(agentId, "agentId");
        Objects.requireNonNull(phase, "phase");
        Objects.requireNonNull(subject, "subject");
        Objects.requireNonNull(verdictKind, "verdictKind");
        timestampMs = Math.max(0L, timestampMs);
    }
}
