package com.ggec.iot.domain.ai.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * 设备或宿主向 Agent 平台声明的四维标准工具契约（与具体硬件协议解耦，零自由字符串标签）。
 *
 * @param name                 工具唯一名称（如 {@code take_photo}）
 * @param description          给模型阅读的用途说明
 * @param parametersJson       输入 JSON Schema 字符串（空参数传 {@link #EMPTY_OBJECT_SCHEMA}）
 * @param category             工具功能域分类
 * @param executionClass       实时调度执行级别（极速反射 / 回合阻塞 / 后台异步）
 * @param riskTier             安全风险等级（只读 / 状态变更 / 高危需人工审批）
 * @param idempotent           重复调用是否幂等
 * @param destructive          是否为破坏性写操作
 * @param openWorld            是否触达外部网络/第三方开放世界
 * @param timeoutMs            单次执行超时时间（毫秒）
 * @param requiresVision       返回结果是否包含图像载荷并要求当前模型具备视觉理解能力
 * @param displayName          面向用户展示的可读操作标题（如「拍摄照片」）
 * @param outputSchemaJson     可选的输出 JSON Schema 字符串
 * @param retryableOnTransient 遇到瞬态传输或超时故障时是否允许自动重试
 */
public record AiToolSpec(
        @NonNull String name,
        @NonNull String description,
        @NonNull String parametersJson,
        @NonNull Category category,
        @NonNull ExecutionClass executionClass,
        @NonNull RiskTier riskTier,
        boolean idempotent,
        boolean destructive,
        boolean openWorld,
        long timeoutMs,
        boolean requiresVision,
        @Nullable String displayName,
        @Nullable String outputSchemaJson,
        boolean retryableOnTransient) {

    public enum Category {
        MEDIA_PERCEPTION,
        ENDPOINT_TELEMETRY,
        ENDPOINT_CONTROL,
        PERSONAL_DATA,
        EXTERNAL_SERVICE
    }

    public enum ExecutionClass {
        REFLEX_INLINE,
        INTERACTIVE_TURN,
        ASYNC_BACKGROUND
    }

    public enum RiskTier {
        READ_ONLY,
        STATE_MUTATING,
        HIGH_RISK
    }

    public static final String EMPTY_OBJECT_SCHEMA =
            "{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}";
    public static final long DEFAULT_TIMEOUT_MS = 10_000L;

    public AiToolSpec(
            @NonNull String name,
            @NonNull String description,
            @NonNull String parametersJson,
            @NonNull Category category,
            @NonNull ExecutionClass executionClass,
            @NonNull RiskTier riskTier,
            boolean idempotent,
            boolean destructive,
            boolean openWorld,
            long timeoutMs,
            boolean requiresVision) {
        this(
                name,
                description,
                parametersJson,
                category,
                executionClass,
                riskTier,
                idempotent,
                destructive,
                openWorld,
                timeoutMs,
                requiresVision,
                null,
                null,
                idempotent);
    }

    public AiToolSpec {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(description, "description");
        Objects.requireNonNull(parametersJson, "parametersJson");
        Objects.requireNonNull(category, "category");
        Objects.requireNonNull(executionClass, "executionClass");
        Objects.requireNonNull(riskTier, "riskTier");
        if (name.isBlank()) {
            throw new IllegalArgumentException("tool name must not be blank");
        }
        name = name.trim();
        parametersJson = parametersJson.isBlank() ? EMPTY_OBJECT_SCHEMA : parametersJson;
        if (timeoutMs <= 0L) {
            timeoutMs = DEFAULT_TIMEOUT_MS;
        }
        displayName = (displayName != null && !displayName.isBlank()) ? displayName.trim() : null;
        outputSchemaJson = (outputSchemaJson != null && !outputSchemaJson.isBlank())
                ? outputSchemaJson.trim()
                : null;
    }
}
