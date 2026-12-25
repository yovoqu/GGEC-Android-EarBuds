package com.yovo.biz_agent.model.session;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/** 结构化运行时错误（零原始异常文本外泄，支持确定性恢复策略）。 */
public record AgentError(
        @NonNull Kind kind,
        @NonNull String code,
        @Nullable String detail,
        boolean retryable) {

    public enum Kind {
        NETWORK_OFFLINE,
        TRANSPORT_DROPPED,
        RATE_LIMITED,
        UPSTREAM_UNAVAILABLE,
        AUTH_INVALID,
        MODEL_NOT_CONFIGURED,
        MODEL_INCOMPATIBLE,
        AUDIO_FOCUS_LOST,
        TURN_REJECTED,
        TOOL_FAILED,
        TOOL_TIMEOUT,
        GUARDRAIL_BLOCKED,
        STORAGE_CORRUPT,
        INTERNAL
    }

    public AgentError {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(code, "code");
    }

    @NonNull
    public static AgentError of(@NonNull Kind kind, @Nullable String detail) {
        boolean retryable = kind == Kind.TRANSPORT_DROPPED
                || kind == Kind.RATE_LIMITED
                || kind == Kind.UPSTREAM_UNAVAILABLE;
        return new AgentError(kind, kind.name(), detail, retryable);
    }
}
