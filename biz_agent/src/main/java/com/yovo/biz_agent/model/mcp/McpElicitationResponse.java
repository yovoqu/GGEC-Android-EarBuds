package com.yovo.biz_agent.model.mcp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * MCP {@code elicitation/create} 的用户响应结果。
 */
public record McpElicitationResponse(
        @NonNull Action action,
        @Nullable String contentJson) {

    public enum Action {
        ACCEPT,
        DECLINE,
        CANCEL
    }

    public McpElicitationResponse {
        Objects.requireNonNull(action, "action");
    }

    @NonNull
    public static McpElicitationResponse accept(@NonNull String contentJson) {
        return new McpElicitationResponse(Action.ACCEPT, Objects.requireNonNull(contentJson, "contentJson"));
    }

    @NonNull
    public static McpElicitationResponse acceptUrlCompleted() {
        return new McpElicitationResponse(Action.ACCEPT, null);
    }

    @NonNull
    public static McpElicitationResponse decline() {
        return new McpElicitationResponse(Action.DECLINE, null);
    }

    @NonNull
    public static McpElicitationResponse cancel() {
        return new McpElicitationResponse(Action.CANCEL, null);
    }
}
