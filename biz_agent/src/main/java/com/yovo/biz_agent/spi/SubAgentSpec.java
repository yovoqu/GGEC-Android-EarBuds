package com.yovo.biz_agent.spi;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.run.RunBudget;

import java.util.Objects;

/**
 * 声明式 Sub-Agent 隔离上下文委派规格（Agent-as-Tool / 子任务派生契约）。
 */
public record SubAgentSpec(
        @NonNull String subAgentId,
        @NonNull String targetAgentId,
        @NonNull String description,
        @Nullable RunBudget budgetOverride,
        boolean inheritSharedContextExcerpt) {

    public SubAgentSpec {
        Objects.requireNonNull(subAgentId, "subAgentId");
        Objects.requireNonNull(targetAgentId, "targetAgentId");
        Objects.requireNonNull(description, "description");
        if (subAgentId.isBlank()) {
            throw new IllegalArgumentException("subAgentId must not be blank");
        }
        if (targetAgentId.isBlank()) {
            throw new IllegalArgumentException("targetAgentId must not be blank");
        }
        if (description.isBlank()) {
            throw new IllegalArgumentException("description must not be blank");
        }
    }
}
