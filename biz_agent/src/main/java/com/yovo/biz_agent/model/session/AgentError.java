package com.yovo.biz_agent.model.session;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/** 结构化运行时错误（零原始异常文本外泄，支持确定性恢复与 HTTP 429 冷却策略）。 */
public record AgentError(
        @NonNull Kind kind,
        @NonNull String code,
        @Nullable String detail,
        boolean retryable,
        long retryAfterMs) {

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
        CONTEXT_LENGTH,
        TOOL_FAILED,
        TOOL_TIMEOUT,
        GUARDRAIL_BLOCKED,
        STORAGE_CORRUPT,
        BUDGET_EXCEEDED,
        LOOP_DETECTED,
        INTERNAL
    }

    public AgentError(
            @NonNull Kind kind,
            @NonNull String code,
            @Nullable String detail,
            boolean retryable) {
        this(kind, code, detail, retryable, -1L);
    }

    public AgentError {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(code, "code");
        if (retryAfterMs < -1L) {
            retryAfterMs = -1L;
        }
    }

    @NonNull
    public static AgentError of(@NonNull Kind kind, @Nullable String detail) {
        boolean retryable = kind == Kind.TRANSPORT_DROPPED
                || kind == Kind.RATE_LIMITED
                || kind == Kind.UPSTREAM_UNAVAILABLE;
        return new AgentError(kind, kind.name(), detail, retryable, -1L);
    }

    @NonNull
    public static AgentError rateLimited(@Nullable String detail, long retryAfterMs) {
        return new AgentError(Kind.RATE_LIMITED, Kind.RATE_LIMITED.name(), detail, true, retryAfterMs);
    }
}
