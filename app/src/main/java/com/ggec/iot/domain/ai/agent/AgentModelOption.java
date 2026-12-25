package com.ggec.iot.domain.ai.agent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/** 由 ModelRouter 动态产出的某 Agent 兼容模型候选项（UI 不再硬编码模型列表）。 */
public record AgentModelOption(
        @NonNull String providerId,
        @NonNull String modelId,
        @NonNull String displayName,
        @Nullable String subtitle,
        boolean configured,
        boolean selected,
        boolean supportsVision,
        boolean supportsTools) {

    public AgentModelOption {
        Objects.requireNonNull(providerId, "providerId");
        Objects.requireNonNull(modelId, "modelId");
        Objects.requireNonNull(displayName, "displayName");
    }
}
