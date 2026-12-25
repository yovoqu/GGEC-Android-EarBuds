package com.yovo.biz_agent.model.tool;

import androidx.annotation.NonNull;

import java.util.Objects;
import java.util.Set;

/** MCP 风格标准工具规格。 */
public record ToolSpec(
        @NonNull String name,
        @NonNull String description,
        @NonNull String parametersJsonSchema,
        @NonNull Set<String> tags,
        @NonNull ToolRiskTier riskTier,
        long timeoutMs) {

    public static final String EMPTY_OBJECT_SCHEMA = "{\"type\":\"object\",\"properties\":{}}";

    public ToolSpec {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(description, "description");
        Objects.requireNonNull(parametersJsonSchema, "parametersJsonSchema");
        tags = Set.copyOf(Objects.requireNonNull(tags, "tags"));
        Objects.requireNonNull(riskTier, "riskTier");
        timeoutMs = timeoutMs <= 0 ? 15_000L : timeoutMs;
    }

    public boolean requiresHumanApproval() {
        return riskTier == ToolRiskTier.TIER_2_CONSEQUENTIAL_HITL;
    }
}
