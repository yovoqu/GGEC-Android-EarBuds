package com.yovo.biz_agent.internal.kernel.mcp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.model.mcp.McpElicitationRequest;
import com.yovo.biz_agent.model.mcp.McpElicitationResponse;
import com.yovo.biz_agent.model.mcp.McpServerConfig;

import org.json.JSONException;
import org.json.JSONObject;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * MCP 2025-11-25 反向交互桥接器（{@code elicitation/create}，支持 FORM 与 URL 双模式）：
 * <ul>
 *   <li>严格校验 {@link McpServerConfig#allowElicitation()} 开关；</li>
 *   <li>URL 模式强制校验目标地址必须为合法 {@code https://} 且命中允许主机策略，
 *       严禁 {@code http://}、{@code javascript:}、{@code file:}、{@code data:} 或内嵌凭据跳转；</li>
 *   <li>FORM 模式校验 {@code requestedSchemaJson} 合法性后再转交宿主 UI 收集用户输入。</li>
 * </ul>
 */
public final class McpElicitationBridge {

    private static final String TAG = "McpElicitationBridge";

    /** 宿主 UI 交互处理回调。 */
    @FunctionalInterface
    public interface ElicitationUiHandler {
        @NonNull
        CompletableFuture<McpElicitationResponse> handle(@NonNull McpElicitationRequest request);
    }

    /** URL 模式安全校验策略（默认仅放行无凭据的标准 {@code https://} 地址）。 */
    @FunctionalInterface
    public interface UrlPolicy {
        boolean isAllowed(@NonNull String serverId, @NonNull URI uri);

        /** 默认安全基线：必须为 {@code https://}、非空 host、禁止 userInfo 凭据。 */
        @NonNull
        static UrlPolicy httpsOnly() {
            return (serverId, uri) -> isSafeHttpsUri(uri);
        }

        /** 在 {@code https://} 基础上进一步限制允许的主机白名单（支持精确匹配或子域后缀匹配）。 */
        @NonNull
        static UrlPolicy httpsHostAllowlist(@NonNull Set<String> allowedHosts) {
            Set<String> normalized = Set.copyOf(Objects.requireNonNull(allowedHosts, "allowedHosts"));
            return (serverId, uri) -> {
                if (!isSafeHttpsUri(uri)) {
                    return false;
                }
                String host = uri.getHost();
                if (host == null) {
                    return false;
                }
                String lowerHost = host.toLowerCase(Locale.ROOT);
                for (String allowed : normalized) {
                    String lowerAllowed = allowed.toLowerCase(Locale.ROOT);
                    if (lowerHost.equals(lowerAllowed) || lowerHost.endsWith("." + lowerAllowed)) {
                        return true;
                    }
                }
                return false;
            };
        }

        private static boolean isSafeHttpsUri(@NonNull URI uri) {
            if (!"https".equalsIgnoreCase(uri.getScheme())) {
                return false;
            }
            if (uri.getHost() == null || uri.getHost().isBlank()) {
                return false;
            }
            return uri.getUserInfo() == null;
        }
    }

    private final UrlPolicy urlPolicy;
    @Nullable
    private volatile ElicitationUiHandler uiHandler;
    private final AgentLogger logger;

    public McpElicitationBridge(
            @Nullable ElicitationUiHandler uiHandler,
            @NonNull UrlPolicy urlPolicy,
            @NonNull AgentLogger logger) {
        this.uiHandler = uiHandler;
        this.urlPolicy = Objects.requireNonNull(urlPolicy, "urlPolicy");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    public McpElicitationBridge(
            @Nullable ElicitationUiHandler uiHandler,
            @NonNull AgentLogger logger) {
        this(uiHandler, UrlPolicy.httpsOnly(), logger);
    }

    public void setUiHandler(@Nullable ElicitationUiHandler uiHandler) {
        this.uiHandler = uiHandler;
    }

    /** 是否已配置宿主 UI 交互回调（用于 initialize 能力声明真实性校验）。 */
    public boolean isConfigured() {
        return uiHandler != null;
    }

    /** 等价于 {@link #isConfigured()}。 */
    public boolean isEnabled() {
        return isConfigured();
    }

    @NonNull
    public CompletableFuture<McpElicitationResponse> handleElicitation(
            @NonNull McpServerConfig config,
            @NonNull McpElicitationRequest request) {
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(request, "request");

        if (!config.allowElicitation()) {
            logger.w(TAG, "Rejected elicitation from server=" + config.serverId() + " (allowElicitation=false)");
            return CompletableFuture.completedFuture(McpElicitationResponse.decline());
        }

        if (request.mode() == McpElicitationRequest.Mode.URL) {
            String rawUrl = request.url();
            if (!isValidAndAllowedUrl(config.serverId(), rawUrl)) {
                logger.w(TAG, "Blocked unsafe URL elicitation from server=" + config.serverId()
                        + " url=" + rawUrl);
                return CompletableFuture.completedFuture(McpElicitationResponse.decline());
            }
        } else {
            String schema = request.requestedSchemaJson();
            if (schema == null || !isValidJsonObject(schema)) {
                logger.w(TAG, "Rejected malformed FORM elicitation schema from server=" + config.serverId());
                return McpFutures.failed(
                        new JsonRpc20Exception(JsonRpc20Exception.INVALID_PARAMS, "Invalid FORM requestedSchema"));
            }
        }

        ElicitationUiHandler handler = uiHandler;
        if (handler == null) {
            logger.w(TAG, "No ElicitationUiHandler registered; declining requestId=" + request.requestId());
            return CompletableFuture.completedFuture(McpElicitationResponse.decline());
        }

        try {
            return handler.handle(request).thenApply(resp -> resp != null ? resp : McpElicitationResponse.decline());
        } catch (RuntimeException ex) {
            logger.e(TAG, "ElicitationUiHandler threw exception for server=" + config.serverId(), ex);
            return CompletableFuture.completedFuture(McpElicitationResponse.cancel());
        }
    }

    public boolean isValidAndAllowedUrl(@NonNull String serverId, @Nullable String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return false;
        }
        String trimmed = rawUrl.trim();
        // 严防控制字符或非 https 协议混淆
        for (int i = 0; i < trimmed.length(); i++) {
            if (trimmed.charAt(i) <= 0x1F) {
                return false;
            }
        }
        URI uri;
        try {
            uri = new URI(trimmed);
        } catch (URISyntaxException ex) {
            return false;
        }
        if (!"https".equalsIgnoreCase(uri.getScheme())) {
            return false;
        }
        if (uri.getHost() == null || uri.getHost().isBlank() || uri.getUserInfo() != null) {
            return false;
        }
        return urlPolicy.isAllowed(serverId, uri);
    }

    private static boolean isValidJsonObject(@NonNull String rawJson) {
        try {
            new JSONObject(rawJson);
            return true;
        } catch (JSONException ex) {
            return false;
        }
    }
}
