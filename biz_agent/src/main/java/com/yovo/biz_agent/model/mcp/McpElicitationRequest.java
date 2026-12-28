package com.yovo.biz_agent.model.mcp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * MCP 2025-11-25 服务端反向交互请求（{@code elicitation/create}），支持 FORM 与 URL 两种模式。
 *
 * @param requestId           JSON-RPC 请求标识
 * @param serverId            发起请求的 MCP Server ID
 * @param mode                交互模式（{@link Mode#FORM} 结构化表单 / {@link Mode#URL} 带外 HTTPS 跳转）
 * @param message             向用户展示的清晰说明文案
 * @param requestedSchemaJson {@link Mode#FORM} 模式下的 JSON Schema 字符串
 * @param url                 {@link Mode#URL} 模式下的目标 URL（须经严格 https 白名单校验）
 * @param elicitationId       {@link Mode#URL} 模式下的关联标识（可选）
 */
public record McpElicitationRequest(
        @NonNull String requestId,
        @NonNull String serverId,
        @NonNull Mode mode,
        @NonNull String message,
        @Nullable String requestedSchemaJson,
        @Nullable String url,
        @Nullable String elicitationId) {

    public enum Mode {
        FORM,
        URL
    }

    public McpElicitationRequest {
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(serverId, "serverId");
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(message, "message");
        if (mode == Mode.FORM && (requestedSchemaJson == null || requestedSchemaJson.isBlank())) {
            throw new IllegalArgumentException("FORM elicitation requires requestedSchemaJson");
        }
        if (mode == Mode.URL && (url == null || url.isBlank())) {
            throw new IllegalArgumentException("URL elicitation requires url");
        }
    }

    @NonNull
    public static McpElicitationRequest form(
            @NonNull String requestId,
            @NonNull String serverId,
            @NonNull String message,
            @NonNull String requestedSchemaJson) {
        return new McpElicitationRequest(
                requestId, serverId, Mode.FORM, message, requestedSchemaJson, null, null);
    }

    @NonNull
    public static McpElicitationRequest url(
            @NonNull String requestId,
            @NonNull String serverId,
            @NonNull String message,
            @NonNull String url,
            @Nullable String elicitationId) {
        return new McpElicitationRequest(
                requestId, serverId, Mode.URL, message, null, url, elicitationId);
    }
}
