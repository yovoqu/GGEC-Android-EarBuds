package com.yovo.biz_agent.model.tool;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.model.ModelCapability;

import java.util.Objects;
import java.util.Set;

/**
 * 四维正交标准工具规格（严格设备无关，全面对齐 MCP 语义与大小脑实时调度模型）：
 * <ol>
 *   <li>{@link #category}：7 大功能域分类；</li>
 *   <li>{@link #executionClass}：3 级实时调度语义（反射 / 回合内 / 后台异步）；</li>
 *   <li>{@link #annotations}：MCP 行为注解（只读 / 破坏性 / 幂等 / 开放世界）；</li>
 *   <li>{@link #riskTier} 与 {@link #origin}：安全风险分级与来源隔离。</li>
 * </ol>
 */
public record ToolSpec(
        @NonNull String name,
        @NonNull String description,
        @NonNull String parametersJsonSchema,
        @NonNull ToolCategory category,
        @NonNull ToolExecutionClass executionClass,
        @NonNull ToolAnnotations annotations,
        @NonNull ToolOrigin origin,
        @NonNull ToolRiskTier riskTier,
        long timeoutMs,
        @NonNull Set<ModelCapability> requiredModelCapabilities) {

    public static final String EMPTY_OBJECT_SCHEMA = "{\"type\":\"object\",\"properties\":{}}";

    public ToolSpec {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(description, "description");
        Objects.requireNonNull(parametersJsonSchema, "parametersJsonSchema");
        Objects.requireNonNull(category, "category");
        Objects.requireNonNull(executionClass, "executionClass");
        Objects.requireNonNull(annotations, "annotations");
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(riskTier, "riskTier");
        if (name.isBlank()) {
            throw new IllegalArgumentException("tool name must not be blank");
        }
        timeoutMs = timeoutMs <= 0L ? 15_000L : timeoutMs;
        requiredModelCapabilities = Set.copyOf(
                Objects.requireNonNull(requiredModelCapabilities, "requiredModelCapabilities"));
    }

    public boolean asyncBackground() {
        return executionClass == ToolExecutionClass.ASYNC_BACKGROUND;
    }

    public boolean requiresHumanApproval() {
        return riskTier == ToolRiskTier.TIER_2_CONSEQUENTIAL_HITL;
    }
}
