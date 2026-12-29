package com.ggec.iot.domain.ai.agent;

import androidx.annotation.NonNull;

import java.util.Objects;

/**
 * 已发现技能诊断视图（纯领域模型）。
 */
public record AgentSkillInfo(
        @NonNull String name,
        @NonNull String description,
        @NonNull String sourceId,
        @NonNull String status,
        boolean enabled) {

    public AgentSkillInfo {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(description, "description");
        Objects.requireNonNull(sourceId, "sourceId");
        Objects.requireNonNull(status, "status");
    }
}
