package com.ggec.iot.domain.ai.agent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * 单次工具调用在领域层收敛后的过程轨迹视图：
 * <ul>
 *   <li>以嵌套值对象封装载荷（{@link Payload}）、失败（{@link Failure}）与耗时指标（{@link Metrics}），
 *       避免跨层透传扁平大字段表或 SDK 内部状态机细节；</li>
 *   <li>供 {@link AgentToolPresentation} 统一聚合为声明式呈现契约，消除 UI 侧对多字段组合的重复猜测。</li>
 * </ul>
 */
public record AgentToolTraceView(
        @NonNull String callId,
        @NonNull String toolName,
        @NonNull String displayName,
        @NonNull AgentToolCategory category,
        @NonNull Origin origin,
        @NonNull Status status,
        @NonNull Payload payload,
        @Nullable Failure failure,
        @NonNull Metrics metrics) {

    public enum Origin {
        BUILTIN,
        DEVICE,
        MCP,
        AGENT
    }

    public enum Status {
        PREPARING,
        AWAITING_APPROVAL,
        EXECUTING,
        RETRYING,
        DISPATCHED_BACKGROUND,
        COMPLETED,
        FAILED,
        CANCELLED;

        public boolean isActive() {
            return this == PREPARING
                    || this == AWAITING_APPROVAL
                    || this == EXECUTING
                    || this == RETRYING;
        }

        public boolean isTerminal() {
            return !isActive();
        }
    }

    public record Payload(
            @NonNull String argumentsJson,
            @Nullable String resultJson,
            @Nullable String summary) {
        public Payload {
            argumentsJson = argumentsJson == null || argumentsJson.isBlank() ? "{}" : argumentsJson;
        }

        public boolean hasArguments() {
            String trimmed = argumentsJson.trim();
            return !trimmed.isEmpty() && !"{}".equals(trimmed) && !"null".equals(trimmed);
        }
    }

    public record Failure(
            @Nullable String code,
            @Nullable String message) {
        public boolean hasContent() {
            return (code != null && !code.isBlank()) || (message != null && !message.isBlank());
        }
    }

    public record Metrics(
            long startedAtMs,
            long durationMs,
            int retryCount) {
        public Metrics {
            durationMs = Math.max(0L, durationMs);
            retryCount = Math.max(0, retryCount);
        }
    }

    public AgentToolTraceView {
        Objects.requireNonNull(callId, "callId");
        Objects.requireNonNull(toolName, "toolName");
        Objects.requireNonNull(displayName, "displayName");
        Objects.requireNonNull(category, "category");
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(payload, "payload");
        Objects.requireNonNull(metrics, "metrics");
    }

    public boolean isActive() {
        return status.isActive();
    }

    public boolean isMediaPerception() {
        return category == AgentToolCategory.MEDIA_PERCEPTION;
    }

    public boolean hasArguments() {
        return payload.hasArguments();
    }
}
