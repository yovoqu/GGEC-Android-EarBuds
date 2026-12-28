package com.yovo.biz_agent.model.mcp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.List;
import java.util.Objects;

/**
 * MCP 2025 OAuth 2.1 安全授权配置（支持 RFC 8707 Resource Indicators 与 2025-11-25 Client ID Metadata Documents）。
 *
 * @param issuerUrl           授权服务器 Issuer URL
 * @param clientIdMetadataUrl MCP 2025-11-25 Client ID Metadata Document HTTPS URL（可选）
 * @param resourceIndicator   RFC 8707 Resource Indicator 目标资源标识（可选）
 * @param scopes              申请的 OAuth 权限范围列表
 */
public record McpOAuthConfig(
        @NonNull String issuerUrl,
        @Nullable String clientIdMetadataUrl,
        @Nullable String resourceIndicator,
        @NonNull List<String> scopes) {

    public McpOAuthConfig {
        Objects.requireNonNull(issuerUrl, "issuerUrl");
        if (issuerUrl.isBlank()) {
            throw new IllegalArgumentException("issuerUrl must not be blank");
        }
        scopes = List.copyOf(Objects.requireNonNull(scopes, "scopes"));
    }
}
