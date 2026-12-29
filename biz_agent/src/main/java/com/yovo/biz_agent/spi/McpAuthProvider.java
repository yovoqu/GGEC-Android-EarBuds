package com.yovo.biz_agent.spi;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.mcp.McpServerConfig;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * MCP OAuth 2.1 / 令牌鉴权扩展点 SPI：
 * <ul>
 *   <li>支持静默取 Token（缓存复用或 Refresh Token 无感续签）；</li>
 *   <li>支持 HTTP 401 强制刷新；</li>
 *   <li>支持交互式授权（PKCE 浏览器跳转后由回调 URI 恢复会话）。</li>
 * </ul>
 */
public interface McpAuthProvider {

    McpAuthProvider NO_OP = (config, forceRefresh) ->
            CompletableFuture.completedFuture(new AuthResult.Failed(
                    "AUTH_NOT_CONFIGURED",
                    "No McpAuthProvider configured for server: " + config.serverId(),
                    false));

    /**
     * 获取或刷新目标 MCP Server 的访问令牌。
     *
     * @param config       MCP Server 配置（含 {@code oauthConfig}）
     * @param forceRefresh 为 true 时忽略本地缓存强制刷新（典型场景：收到 HTTP 401）
     */
    @NonNull
    CompletableFuture<AuthResult> acquireToken(@NonNull McpServerConfig config, boolean forceRefresh);

    /**
     * 带 HTTP {@code WWW-Authenticate} 挑战头的鉴权解析入口（RFC 6750 / MCP OAuth 2.1）。
     * 默认回退至 {@link #acquireToken(McpServerConfig, boolean)}。
     */
    @NonNull
    default CompletableFuture<AuthResult> resolveAuth(
            @NonNull McpServerConfig config,
            boolean forceRefresh,
            @Nullable String wwwAuthenticateHeader) {
        return acquireToken(config, forceRefresh);
    }

    /**
     * 在用户完成交互式 OAuth 授权后，凭回调 URI 换取 AccessToken。
     */
    @NonNull
    default CompletableFuture<AuthResult> completeInteractiveAuth(
            @NonNull McpServerConfig config,
            @NonNull String callbackUri) {
        return CompletableFuture.completedFuture(new AuthResult.Failed(
                "INTERACTIVE_AUTH_UNSUPPORTED",
                "Interactive OAuth completion not supported by current McpAuthProvider",
                false));
    }

    /** 使指定 Server 的本地缓存令牌失效。 */
    default void invalidateToken(@NonNull String serverId) {
    }

    record AuthToken(
            @NonNull String accessToken,
            @NonNull String tokenType,
            long expiresAtMs) {

        public AuthToken {
            Objects.requireNonNull(accessToken, "accessToken");
            if (accessToken.isBlank()) {
                throw new IllegalArgumentException("accessToken must not be blank");
            }
            tokenType = (tokenType == null || tokenType.isBlank()) ? "Bearer" : tokenType;
        }

        @NonNull
        public String authorizationHeaderValue() {
            return tokenType + " " + accessToken;
        }

        public boolean isExpired(long nowMs) {
            return expiresAtMs > 0L && nowMs >= expiresAtMs;
        }
    }

    sealed interface AuthResult {

        record Authenticated(@NonNull AuthToken token) implements AuthResult {
            public Authenticated {
                Objects.requireNonNull(token, "token");
            }
        }

        record UserInteractionRequired(
                @NonNull String authorizationUrl,
                @Nullable String state,
                @NonNull String reason) implements AuthResult {
            public UserInteractionRequired {
                Objects.requireNonNull(authorizationUrl, "authorizationUrl");
                Objects.requireNonNull(reason, "reason");
            }
        }

        record Failed(
                @NonNull String errorCode,
                @NonNull String message,
                boolean retryable) implements AuthResult {
            public Failed {
                Objects.requireNonNull(errorCode, "errorCode");
                Objects.requireNonNull(message, "message");
            }
        }
    }
}
