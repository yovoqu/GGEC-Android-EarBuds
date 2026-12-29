package com.yovo.biz_agent.internal.port;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.mcp.McpServerConfig;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * 纯 Java 21 MCP 传输层抽象端口（隔离 Android HttpURLConnection / OkHttp 与 JVM In-Process 实现）。
 * <p>完整覆盖 MCP 2025 Streamable HTTP 语义：POST JSON/SSE 双模态响应、{@code Mcp-Session-Id} 透传、
 * GET SSE 长连与 {@code Last-Event-ID} 断点续传、HTTP DELETE 释放会话及 401/404/5xx 状态码信号。</p>
 */
public interface McpTransportPort extends AutoCloseable {

    /**
     * 建立底层传输通道并绑定入站消息监听器。
     */
    @NonNull
    CompletableFuture<Void> connect(
            @NonNull McpServerConfig config,
            @NonNull Map<String, String> headers,
            @NonNull InboundMessageListener listener);

    /**
     * 发送一条 JSON-RPC 请求。
     * <p>服务端可返回同步 {@code application/json} 响应（填在 {@link TransportResponse#jsonBody()}），
     * 也可返回 {@code text/event-stream} 流式响应（通过 {@link InboundMessageListener#onJsonRpcMessage} 逐帧交付）。</p>
     */
    @NonNull
    CompletableFuture<TransportResponse> sendRequest(
            @NonNull String jsonRpcRequest,
            @NonNull Map<String, String> extraHeaders);

    /**
     * 发送一条 JSON-RPC 单向通知或反向请求的响应消息（通常返回 HTTP 202 Accepted）。
     */
    @NonNull
    CompletableFuture<Void> sendNotification(
            @NonNull String jsonRpcPayload,
            @NonNull Map<String, String> extraHeaders);

    /**
     * 打开服务端主动推送下行事件流（HTTP GET SSE），支持携带 {@code Last-Event-ID} 断点续传。
     */
    @NonNull
    CompletableFuture<Void> openServerEventStream(
            @Nullable String lastEventId,
            @NonNull Map<String, String> extraHeaders);

    /**
     * 显式终止远端会话（HTTP DELETE，携带 {@code Mcp-Session-Id}）。
     */
    @NonNull
    CompletableFuture<Void> terminateSession(@NonNull Map<String, String> extraHeaders);

    /** 更新动态请求头（例如 401 静默刷新后的新 Authorization 头）。 */
    default void updateAuthHeaders(@NonNull Map<String, String> headers) {
    }

    /** 当前绑定的 {@code Mcp-Session-Id}（若服务端尚未分配则为 null）。 */
    @Nullable
    String sessionId();

    /** 手动设置 {@code Mcp-Session-Id}。 */
    void setSessionId(@Nullable String sessionId);

    /** 清空当前 {@code Mcp-Session-Id}（例如收到 HTTP 404 Session Expired 时调用）。 */
    void clearSessionId();

    @Override
    void close();

    /** 传输层工厂端口（按 {@link McpServerConfig#transportType()} 创建具体传输实例）。 */
    @FunctionalInterface
    interface Factory {
        @NonNull
        McpTransportPort create(@NonNull McpServerConfig config);
    }

    /** 入站消息与传输生命周期回调。 */
    interface InboundMessageListener {
        void onJsonRpcMessage(@NonNull String jsonPayload);

        default void onEventId(@NonNull String eventId) {
        }

        default void onRetryDelayMs(long retryMs) {
        }

        default void onSessionIdAssigned(@NonNull String sessionId) {
        }

        void onTransportClosed(boolean normal, @Nullable String reason, int httpStatus);

        void onTransportError(@NonNull Throwable error);
    }

    /** 单次 POST 请求的传输层响应结果。 */
    record TransportResponse(
            int httpStatus,
            @Nullable String sessionId,
            @Nullable String jsonBody,
            boolean streamedOverSse) {
    }

    /** 携带 HTTP 状态码与可恢复语义的结构化传输异常。 */
    final class McpTransportException extends RuntimeException {
        private final int httpStatus;
        private final boolean retryable;
        @Nullable
        private final String wwwAuthenticate;

        public McpTransportException(
                int httpStatus,
                boolean retryable,
                @Nullable String wwwAuthenticate,
                @NonNull String message,
                @Nullable Throwable cause) {
            super(Objects.requireNonNull(message, "message"), cause);
            this.httpStatus = httpStatus;
            this.retryable = retryable;
            this.wwwAuthenticate = wwwAuthenticate;
        }

        public int httpStatus() {
            return httpStatus;
        }

        public boolean isUnauthorized() {
            return httpStatus == 401;
        }

        public boolean isSessionExpired() {
            return httpStatus == 404;
        }

        public boolean isBadRequest() {
            return httpStatus == 400;
        }

        public boolean isServerError() {
            return httpStatus >= 500 && httpStatus < 600;
        }

        public boolean retryable() {
            return retryable;
        }

        @Nullable
        public String wwwAuthenticate() {
            return wwwAuthenticate;
        }

        @NonNull
        public static McpTransportException unauthorized(
                @Nullable String wwwAuthenticate,
                @NonNull String message) {
            return new McpTransportException(401, true, wwwAuthenticate, message, null);
        }

        @NonNull
        public static McpTransportException sessionExpired(@NonNull String message) {
            return new McpTransportException(404, true, null, message, null);
        }

        @NonNull
        public static McpTransportException clientError(int status, @NonNull String message) {
            return new McpTransportException(status, false, null, message, null);
        }

        @NonNull
        public static McpTransportException serverError(int status, @NonNull String message) {
            return new McpTransportException(status, true, null, message, null);
        }

        @NonNull
        public static McpTransportException networkError(@NonNull String message, @Nullable Throwable cause) {
            return new McpTransportException(0, true, null, message, cause);
        }
    }
}
