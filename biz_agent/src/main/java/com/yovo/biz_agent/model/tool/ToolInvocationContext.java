package com.yovo.biz_agent.model.tool;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/** 工具执行上下文（只含只读标识，绝不传递模型凭据）。 */
public record ToolInvocationContext(
        @NonNull String traceId,
        @NonNull String sessionId,
        @NonNull String agentId,
        @NonNull String callId,
        @Nullable String activeModelRef) {

    public ToolInvocationContext {
        Objects.requireNonNull(traceId, "traceId");
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(agentId, "agentId");
        Objects.requireNonNull(callId, "callId");
    }
}
