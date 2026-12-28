package com.yovo.biz_agent.internal.kernel.mcp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.McpTransportPort;
import com.yovo.biz_agent.model.mcp.McpServerConfig;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 纯 Java 21 同进程双向 MCP 传输实现（用于宿主本地模块桥接与全链路确定性单测）。
 * <p>完整模拟 MCP 2025 Streamable HTTP 语义：支持同步 JSON 响应、SSE 异步推送、
 * {@code Mcp-Session-Id} 分配与校验、{@code Last-Event-ID} 恢复、HTTP DELETE 会话终止以及反向请求推送。</p>
 */
public final class InProcessMcpTransport implements McpTransportPort {

    /** 服务端同进程处理契约。 */
    public interface ServerEndpoint {

        /** 客户端建立连接时触发，返回失败 Future 可模拟网络不可达或 HTTP 错误。 */
        @NonNull
        default CompletableFuture<Void> onConnect(
                @NonNull McpServerConfig config,
                @NonNull Map<String, String> headers,
                @NonNull ServerPushChannel pushChannel) {
            return CompletableFuture.completedFuture(null);
        }

        /** 处理客户端发来的 JSON-RPC 请求（可返回同步 JSON 或通过 pushChannel 走 SSE 异步交付）。 */
        @NonNull
        CompletableFuture<TransportResponse> onRequest(
                @NonNull String jsonRpcRequest,
                @NonNull Map<String, String> headers,
                @Nullable String sessionId);

        /** 处理客户端发来的 JSON-RPC 通知或反向请求响应。 */
        @NonNull
        default CompletableFuture<Void> onNotification(
                @NonNull String jsonRpcPayload,
                @NonNull Map<String, String> headers,
                @Nullable String sessionId) {
            return CompletableFuture.completedFuture(null);
        }

        /** 客户端打开 GET SSE 事件流时回调（携带 {@code Last-Event-ID}）。 */
        @NonNull
        default CompletableFuture<Void> onOpenEventStream(
                @Nullable String lastEventId,
                @NonNull Map<String, String> headers,
                @Nullable String sessionId) {
            return CompletableFuture.completedFuture(null);
        }

        /** 客户端发起 HTTP DELETE 释放会话时回调。 */
        @NonNull
        default CompletableFuture<Void> onTerminateSession(
                @NonNull Map<String, String> headers,
                @Nullable String sessionId) {
            return CompletableFuture.completedFuture(null);
        }
    }

    /** 服务端向客户端主动推送通知、反向请求或模拟断链的双向通道。 */
    public interface ServerPushChannel {
        void pushJsonRpcMessage(@NonNull String jsonPayload);

        void pushEventId(@NonNull String eventId);

        void assignSessionId(@NonNull String sessionId);

        void simulateClose(boolean normal, @Nullable String reason, int httpStatus);

        void simulateError(@NonNull Throwable error);
    }

    /** 按 endpointUrl 注册同进程 MCP Server 的轻量路由工厂。 */
    public static final class Registry implements McpTransportPort.Factory {
        private final ConcurrentHashMap<String, ServerEndpoint> endpoints = new ConcurrentHashMap<>();

        public void register(@NonNull String endpointUrl, @NonNull ServerEndpoint endpoint) {
            endpoints.put(Objects.requireNonNull(endpointUrl, "endpointUrl"),
                    Objects.requireNonNull(endpoint, "endpoint"));
        }

        public void unregister(@NonNull String endpointUrl) {
            endpoints.remove(Objects.requireNonNull(endpointUrl, "endpointUrl"));
        }

        @NonNull
        @Override
        public McpTransportPort create(@NonNull McpServerConfig config) {
            ServerEndpoint endpoint = endpoints.get(config.endpointUrl());
            if (endpoint == null) {
                throw new IllegalArgumentException("No in-process MCP endpoint registered for: "
                        + config.endpointUrl());
            }
            return new InProcessMcpTransport(endpoint);
        }
    }

    private final ServerEndpoint endpoint;
    private final Map<String, String> baseHeaders = new ConcurrentHashMap<>();
    private final AtomicBoolean closed = new AtomicBoolean(false);

    @Nullable
    private volatile InboundMessageListener listener;
    @Nullable
    private volatile String sessionId;

    public InProcessMcpTransport(@NonNull ServerEndpoint endpoint) {
        this.endpoint = Objects.requireNonNull(endpoint, "endpoint");
    }

    @NonNull
    @Override
    public CompletableFuture<Void> connect(
            @NonNull McpServerConfig config,
            @NonNull Map<String, String> headers,
            @NonNull InboundMessageListener listener) {
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(headers, "headers");
        this.listener = Objects.requireNonNull(listener, "listener");
        this.closed.set(false);
        this.baseHeaders.clear();
        this.baseHeaders.putAll(headers);

        ServerPushChannel pushChannel = new ServerPushChannel() {
            @Override
            public void pushJsonRpcMessage(@NonNull String jsonPayload) {
                InboundMessageListener l = InProcessMcpTransport.this.listener;
                if (!closed.get() && l != null) {
                    l.onJsonRpcMessage(jsonPayload);
                }
            }

            @Override
            public void pushEventId(@NonNull String eventId) {
                InboundMessageListener l = InProcessMcpTransport.this.listener;
                if (!closed.get() && l != null) {
                    l.onEventId(eventId);
                }
            }

            @Override
            public void assignSessionId(@NonNull String assigned) {
                sessionId = assigned;
                InboundMessageListener l = InProcessMcpTransport.this.listener;
                if (!closed.get() && l != null) {
                    l.onSessionIdAssigned(assigned);
                }
            }

            @Override
            public void simulateClose(boolean normal, @Nullable String reason, int httpStatus) {
                InboundMessageListener l = InProcessMcpTransport.this.listener;
                if (!closed.get() && l != null) {
                    l.onTransportClosed(normal, reason, httpStatus);
                }
            }

            @Override
            public void simulateError(@NonNull Throwable error) {
                InboundMessageListener l = InProcessMcpTransport.this.listener;
                if (!closed.get() && l != null) {
                    l.onTransportError(error);
                }
            }
        };

        return endpoint.onConnect(config, mergeHeaders(Map.of()), pushChannel);
    }

    @NonNull
    @Override
    public CompletableFuture<TransportResponse> sendRequest(
            @NonNull String jsonRpcRequest,
            @NonNull Map<String, String> extraHeaders) {
        if (closed.get()) {
            return McpFutures.failed(
                    McpTransportException.networkError("In-process transport is closed", null));
        }
        return endpoint.onRequest(jsonRpcRequest, mergeHeaders(extraHeaders), sessionId)
                .thenApply(response -> {
                    if (response != null && response.sessionId() != null && !response.sessionId().isBlank()) {
                        sessionId = response.sessionId();
                        InboundMessageListener l = listener;
                        if (l != null) {
                            l.onSessionIdAssigned(response.sessionId());
                        }
                    }
                    return response;
                });
    }

    @NonNull
    @Override
    public CompletableFuture<Void> sendNotification(
            @NonNull String jsonRpcPayload,
            @NonNull Map<String, String> extraHeaders) {
        if (closed.get()) {
            return McpFutures.failed(
                    McpTransportException.networkError("In-process transport is closed", null));
        }
        return endpoint.onNotification(jsonRpcPayload, mergeHeaders(extraHeaders), sessionId);
    }

    @NonNull
    @Override
    public CompletableFuture<Void> openServerEventStream(
            @Nullable String lastEventId,
            @NonNull Map<String, String> extraHeaders) {
        if (closed.get()) {
            return McpFutures.failed(
                    McpTransportException.networkError("In-process transport is closed", null));
        }
        return endpoint.onOpenEventStream(lastEventId, mergeHeaders(extraHeaders), sessionId);
    }

    @NonNull
    @Override
    public CompletableFuture<Void> terminateSession(@NonNull Map<String, String> extraHeaders) {
        return endpoint.onTerminateSession(mergeHeaders(extraHeaders), sessionId);
    }

    @Override
    public void updateAuthHeaders(@NonNull Map<String, String> headers) {
        baseHeaders.putAll(Objects.requireNonNull(headers, "headers"));
    }

    @Nullable
    @Override
    public String sessionId() {
        return sessionId;
    }

    @Override
    public void setSessionId(@Nullable String sessionId) {
        this.sessionId = sessionId;
    }

    @Override
    public void clearSessionId() {
        this.sessionId = null;
    }

    @Override
    public void close() {
        closed.set(true);
    }

    @NonNull
    private Map<String, String> mergeHeaders(@NonNull Map<String, String> extra) {
        Map<String, String> merged = new LinkedHashMap<>(baseHeaders);
        merged.putAll(extra);
        String sid = sessionId;
        if (sid != null && !sid.isBlank()) {
            merged.put("Mcp-Session-Id", sid);
        }
        return merged;
    }
}
