package com.yovo.biz_agent.model.mcp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.tool.ToolRiskTier;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 单个外部或本地 MCP Server 的连接与安全策略配置。
 *
 * @param serverId          全局唯一 Server 标识（用于命名空间隔离 {@code mcp__<serverId>__<tool>}）
 * @param displayName       可读展示名称
 * @param transportType     传输协议类型
 * @param endpointUrl       服务端点 URL（或 In-Process 通道标识）
 * @param staticHeaders     静态附加请求头（如自定义租户头或静态令牌）
 * @param oauthConfig       可选 OAuth 2.1 动态授权配置
 * @param defaultRiskFloor  零信任强制风险底线（默认 {@link ToolRiskTier#TIER_1_STATE_MUTATING}）
 * @param allowSampling     是否允许该 Server 发起反向 {@code sampling/createMessage}（默认 false）
 * @param allowElicitation  是否允许该 Server 发起反向 {@code elicitation/create}（默认 true，需经安全校验与 UI 确认）
 * @param requestTimeoutMs  单次 JSON-RPC 请求默认超时毫秒数（默认 30,000ms）
 */
public record McpServerConfig(
        @NonNull String serverId,
        @NonNull String displayName,
        @NonNull McpTransportType transportType,
        @NonNull String endpointUrl,
        @NonNull Map<String, String> staticHeaders,
        @Nullable McpOAuthConfig oauthConfig,
        @NonNull ToolRiskTier defaultRiskFloor,
        boolean allowSampling,
        boolean allowElicitation,
        long requestTimeoutMs) {

    public static final long DEFAULT_REQUEST_TIMEOUT_MS = 30_000L;

    public McpServerConfig {
        Objects.requireNonNull(serverId, "serverId");
        if (serverId.isBlank()) {
            throw new IllegalArgumentException("serverId must not be blank");
        }
        Objects.requireNonNull(displayName, "displayName");
        Objects.requireNonNull(transportType, "transportType");
        Objects.requireNonNull(endpointUrl, "endpointUrl");
        if (endpointUrl.isBlank()) {
            throw new IllegalArgumentException("endpointUrl must not be blank");
        }
        Objects.requireNonNull(staticHeaders, "staticHeaders");
        staticHeaders = Collections.unmodifiableMap(new LinkedHashMap<>(staticHeaders));
        defaultRiskFloor = defaultRiskFloor == null
                ? ToolRiskTier.TIER_1_STATE_MUTATING
                : defaultRiskFloor;
        requestTimeoutMs = requestTimeoutMs <= 0L ? DEFAULT_REQUEST_TIMEOUT_MS : requestTimeoutMs;
    }

    @NonNull
    public static Builder builder(
            @NonNull String serverId,
            @NonNull McpTransportType transportType,
            @NonNull String endpointUrl) {
        return new Builder(serverId, transportType, endpointUrl);
    }

    public static final class Builder {
        private final String serverId;
        private final McpTransportType transportType;
        private final String endpointUrl;
        private String displayName;
        private Map<String, String> staticHeaders = Map.of();
        @Nullable
        private McpOAuthConfig oauthConfig;
        private ToolRiskTier defaultRiskFloor = ToolRiskTier.TIER_1_STATE_MUTATING;
        private boolean allowSampling = false;
        private boolean allowElicitation = true;
        private long requestTimeoutMs = DEFAULT_REQUEST_TIMEOUT_MS;

        private Builder(
                @NonNull String serverId,
                @NonNull McpTransportType transportType,
                @NonNull String endpointUrl) {
            this.serverId = Objects.requireNonNull(serverId, "serverId");
            this.displayName = serverId;
            this.transportType = Objects.requireNonNull(transportType, "transportType");
            this.endpointUrl = Objects.requireNonNull(endpointUrl, "endpointUrl");
        }

        @NonNull
        public Builder displayName(@NonNull String displayName) {
            this.displayName = Objects.requireNonNull(displayName, "displayName");
            return this;
        }

        @NonNull
        public Builder staticHeaders(@NonNull Map<String, String> staticHeaders) {
            this.staticHeaders = Objects.requireNonNull(staticHeaders, "staticHeaders");
            return this;
        }

        @NonNull
        public Builder oauthConfig(@Nullable McpOAuthConfig oauthConfig) {
            this.oauthConfig = oauthConfig;
            return this;
        }

        @NonNull
        public Builder defaultRiskFloor(@NonNull ToolRiskTier defaultRiskFloor) {
            this.defaultRiskFloor = Objects.requireNonNull(defaultRiskFloor, "defaultRiskFloor");
            return this;
        }

        @NonNull
        public Builder allowSampling(boolean allowSampling) {
            this.allowSampling = allowSampling;
            return this;
        }

        @NonNull
        public Builder allowElicitation(boolean allowElicitation) {
            this.allowElicitation = allowElicitation;
            return this;
        }

        @NonNull
        public Builder requestTimeoutMs(long requestTimeoutMs) {
            this.requestTimeoutMs = requestTimeoutMs;
            return this;
        }

        @NonNull
        public McpServerConfig build() {
            return new McpServerConfig(
                    serverId,
                    displayName,
                    transportType,
                    endpointUrl,
                    staticHeaders,
                    oauthConfig,
                    defaultRiskFloor,
                    allowSampling,
                    allowElicitation,
                    requestTimeoutMs);
        }
    }
}
