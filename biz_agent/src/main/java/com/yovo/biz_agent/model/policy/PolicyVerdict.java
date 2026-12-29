package com.yovo.biz_agent.model.policy;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.tool.ToolRiskTier;

import java.util.Objects;

/**
 * 统一策略治理引擎评估裁决：放行（可附带脱敏改写载荷）、需人工审批（HITL）或阻断拒绝。
 */
public sealed interface PolicyVerdict {

    record Allow(@Nullable String sanitizedPayload) implements PolicyVerdict {
        public static final Allow PASS = new Allow(null);
    }

    record RequireApproval(
            @NonNull ToolRiskTier effectiveRiskTier,
            @NonNull String reason) implements PolicyVerdict {
        public RequireApproval {
            Objects.requireNonNull(effectiveRiskTier, "effectiveRiskTier");
            Objects.requireNonNull(reason, "reason");
        }
    }

    record Deny(
            @NonNull String ruleId,
            @NonNull String reason) implements PolicyVerdict {
        public Deny {
            Objects.requireNonNull(ruleId, "ruleId");
            Objects.requireNonNull(reason, "reason");
        }
    }
}
