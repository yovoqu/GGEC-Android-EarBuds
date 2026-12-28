package com.yovo.biz_agent.model.tool;

import androidx.annotation.NonNull;

import java.util.Objects;

/**
 * 模型发起的单次工具调用请求。
 */
public record ToolCallRequest(
        @NonNull String callId,
        @NonNull String toolName,
        @NonNull String rawArgumentsJson) {

    public ToolCallRequest {
        Objects.requireNonNull(callId, "callId");
        Objects.requireNonNull(toolName, "toolName");
        Objects.requireNonNull(rawArgumentsJson, "rawArgumentsJson");
        if (callId.isBlank()) {
            throw new IllegalArgumentException("callId must not be blank");
        }
        if (toolName.isBlank()) {
            throw new IllegalArgumentException("toolName must not be blank");
        }
    }
}
