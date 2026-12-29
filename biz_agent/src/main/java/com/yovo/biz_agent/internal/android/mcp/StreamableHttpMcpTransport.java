package com.yovo.biz_agent.internal.android.mcp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.kernel.mcp.McpFutures;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.McpTransportPort;
import com.yovo.biz_agent.model.mcp.McpServerConfig;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * 零额外依赖的 MCP 2025 Streamable HTTP 传输实现（基于 {@link HttpURLConnection}）：
 * <ul>
 *   <li>{@code POST} 发送 JSON-RPC 请求：自动兼容 {@code application/json} 短回包与 {@code text/event-stream} 流式回包；</li>
 *   <li>自动捕获并透传 {@code Mcp-Session-Id} 请求/响应头；</li>
 *   <li>{@code GET} 建立服务端下行 SSE 推送流，完整解析 {@code id:} / {@code event:} / {@code data:} 并支持 {@code Last-Event-ID} 断点续传；</li>
 *   <li>{@code DELETE} 显式释放服务端会话；</li>
 *   <li>精准区分并上报 HTTP {@code 401}（鉴权过期）、{@code 404}（Session Expired）、{@code 4xx} 与 {@code 5xx}。</li>
 * </ul>
 */
public final class StreamableHttpMcpTransport implements McpTransportPort {

    private static final String TAG = "StreamableHttpMcpTransport";
    public static final String HEADER_MCP_SESSION_ID = "Mcp-Session-Id";
    public static final String HEADER_LAST_EVENT_ID = "Last-Event-ID";

    private static final int DEFAULT_CONNECT_TIMEOUT_MS = 10_000;
    private static final int DEFAULT_READ_TIMEOUT_MS = 30_000;

    /** 可替换的连接工厂，便于单测或定制 TLS/Proxy 配置。 */
    @FunctionalInterface
    public interface ConnectionOpener {
        @NonNull
        HttpURLConnection open(@NonNull URL url) throws IOException;
    }

    private final Executor ioExecutor;
    private final Executor sseExecutor;
    private final ConnectionOpener connectionOpener;
    private final AgentLogger logger;
    private final int connectTimeoutMs;
    private final int readTimeoutMs;

    private final Map<String, String> baseHeaders = new ConcurrentHashMap<>();
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicReference<HttpURLConnection> activeSseConnection = new AtomicReference<>();

    @Nullable
    private volatile URL endpointUrl;
    @Nullable
    private volatile InboundMessageListener listener;
    @Nullable
    private volatile String sessionId;
    private volatile long serverRetryDelayMs;

    public StreamableHttpMcpTransport(@NonNull AgentLogger logger) {
        this(
                Executors.newCachedThreadPool(r -> {
                    Thread t = new Thread(r, "mcp-http-io");
                    t.setDaemon(true);
                    return t;
                }),
                defaultSseExecutor(),
                url -> (HttpURLConnection) url.openConnection(),
                logger,
                DEFAULT_CONNECT_TIMEOUT_MS,
                DEFAULT_READ_TIMEOUT_MS);
    }

    public StreamableHttpMcpTransport(
            @NonNull Executor ioExecutor,
            @NonNull AgentLogger logger) {
        this(
                ioExecutor,
                defaultSseExecutor(),
                url -> (HttpURLConnection) url.openConnection(),
                logger,
                DEFAULT_CONNECT_TIMEOUT_MS,
                DEFAULT_READ_TIMEOUT_MS);
    }

    /** 生产推荐构造函数：将长连 GET SSE 循环隔离到专用 {@code sseExecutor}，防止饥饿通用 HTTP 线程池。 */
    public StreamableHttpMcpTransport(
            @NonNull Executor ioExecutor,
            @NonNull Executor sseExecutor,
            @NonNull AgentLogger logger) {
        this(
                ioExecutor,
                sseExecutor,
                url -> (HttpURLConnection) url.openConnection(),
                logger,
                DEFAULT_CONNECT_TIMEOUT_MS,
                DEFAULT_READ_TIMEOUT_MS);
    }

    public StreamableHttpMcpTransport(
            @NonNull Executor ioExecutor,
            @NonNull ConnectionOpener connectionOpener,
            @NonNull AgentLogger logger,
            int connectTimeoutMs,
            int readTimeoutMs) {
        this(ioExecutor, defaultSseExecutor(), connectionOpener, logger, connectTimeoutMs, readTimeoutMs);
    }

    public StreamableHttpMcpTransport(
            @NonNull Executor ioExecutor,
            @NonNull Executor sseExecutor,
            @NonNull ConnectionOpener connectionOpener,
            @NonNull AgentLogger logger,
            int connectTimeoutMs,
            int readTimeoutMs) {
        this.ioExecutor = Objects.requireNonNull(ioExecutor, "ioExecutor");
        this.sseExecutor = Objects.requireNonNull(sseExecutor, "sseExecutor");
        this.connectionOpener = Objects.requireNonNull(connectionOpener, "connectionOpener");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.connectTimeoutMs = Math.max(500, connectTimeoutMs);
        this.readTimeoutMs = Math.max(1_000, readTimeoutMs);
    }

    /** 返回最近一次服务端通过 SSE {@code retry:} 字段下发的重连退避毫秒数（0 表示未指定）。 */
    public long serverRetryDelayMs() {
        return serverRetryDelayMs;
    }

    @NonNull
    private static Executor defaultSseExecutor() {
        return Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "mcp-sse-loop");
            t.setDaemon(true);
            return t;
        });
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

        try {
            URI uri = URI.create(config.endpointUrl().trim());
            String scheme = uri.getScheme();
            if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
                return McpFutures.failed(McpTransportException.clientError(
                        400, "Unsupported MCP HTTP endpoint scheme: " + config.endpointUrl()));
            }
            this.endpointUrl = uri.toURL();
            return CompletableFuture.completedFuture(null);
        } catch (IllegalArgumentException | IOException ex) {
            return McpFutures.failed(McpTransportException.clientError(
                    400, "Invalid MCP endpoint URL: " + config.endpointUrl()));
        }
    }

    @NonNull
    @Override
    public CompletableFuture<TransportResponse> sendRequest(
            @NonNull String jsonRpcRequest,
            @NonNull Map<String, String> extraHeaders) {
        Objects.requireNonNull(jsonRpcRequest, "jsonRpcRequest");
        Objects.requireNonNull(extraHeaders, "extraHeaders");
        return executeAsync(() -> doPost(jsonRpcRequest, extraHeaders, true));
    }

    @NonNull
    @Override
    public CompletableFuture<Void> sendNotification(
            @NonNull String jsonRpcPayload,
            @NonNull Map<String, String> extraHeaders) {
        Objects.requireNonNull(jsonRpcPayload, "jsonRpcPayload");
        Objects.requireNonNull(extraHeaders, "extraHeaders");
        return executeAsync(() -> {
            doPost(jsonRpcPayload, extraHeaders, false);
            return null;
        });
    }

    @NonNull
    @Override
    public CompletableFuture<Void> openServerEventStream(
            @Nullable String lastEventId,
            @NonNull Map<String, String> extraHeaders) {
        Objects.requireNonNull(extraHeaders, "extraHeaders");
        CompletableFuture<Void> opened = new CompletableFuture<>();
        sseExecutor.execute(() -> runGetEventStream(lastEventId, extraHeaders, opened));
        return opened;
    }

    @NonNull
    @Override
    public CompletableFuture<Void> terminateSession(@NonNull Map<String, String> extraHeaders) {
        Objects.requireNonNull(extraHeaders, "extraHeaders");
        String currentSession = sessionId;
        URL target = endpointUrl;
        if (currentSession == null || currentSession.isBlank() || target == null) {
            sessionId = null;
            return CompletableFuture.completedFuture(null);
        }
        return executeAsync(() -> {
            HttpURLConnection conn = null;
            try {
                conn = connectionOpener.open(target);
                conn.setRequestMethod("DELETE");
                conn.setConnectTimeout(connectTimeoutMs);
                conn.setReadTimeout(Math.min(readTimeoutMs, 5_000));
                applyHeaders(conn, extraHeaders);
                int status = conn.getResponseCode();
                logger.d(TAG, "DELETE MCP session status=" + status);
            } catch (IOException ex) {
                logger.d(TAG, "DELETE MCP session failed: " + ex.getMessage());
            } finally {
                sessionId = null;
                if (conn != null) {
                    conn.disconnect();
                }
            }
            return null;
        });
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
        HttpURLConnection sseConn = activeSseConnection.getAndSet(null);
        if (sseConn != null) {
            try {
                sseConn.disconnect();
            } catch (RuntimeException ignored) {
            }
        }
    }

    // -----------------------------------------------------------------------
    // HTTP POST / GET SSE Implementation
    // -----------------------------------------------------------------------

    @NonNull
    private TransportResponse doPost(
            @NonNull String bodyJson,
            @NonNull Map<String, String> extraHeaders,
            boolean expectResponse) throws IOException {
        if (closed.get()) {
            throw McpTransportException.networkError("Transport is closed", null);
        }
        URL target = endpointUrl;
        if (target == null) {
            throw McpTransportException.networkError("Transport not connected", null);
        }

        HttpURLConnection conn = connectionOpener.open(target);
        try {
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Accept", "application/json, text/event-stream");
            applyHeaders(conn, extraHeaders);

            byte[] payloadBytes = bodyJson.getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(payloadBytes.length);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(payloadBytes);
                os.flush();
            }

            int status = conn.getResponseCode();
            String assignedSession = captureSessionId(conn);

            if (status == 401) {
                String wwwAuth = findHeaderIgnoreCase(conn, "WWW-Authenticate");
                String errBody = readResponseTextQuietly(conn.getErrorStream());
                throw McpTransportException.unauthorized(
                        wwwAuth, "MCP HTTP 401 Unauthorized" + formatErrorSuffix(errBody));
            }
            if (status == 404) {
                String errBody = readResponseTextQuietly(conn.getErrorStream());
                throw McpTransportException.sessionExpired(
                        "MCP HTTP 404 Session Expired" + formatErrorSuffix(errBody));
            }
            if (status >= 400 && status < 500) {
                String errBody = readResponseTextQuietly(conn.getErrorStream());
                throw McpTransportException.clientError(
                        status, "MCP HTTP " + status + formatErrorSuffix(errBody));
            }
            if (status >= 500) {
                String errBody = readResponseTextQuietly(conn.getErrorStream());
                throw McpTransportException.serverError(
                        status, "MCP HTTP " + status + formatErrorSuffix(errBody));
            }

            if (status == 202 || status == 204 || !expectResponse) {
                drainQuietly(conn.getInputStream());
                return new TransportResponse(status, assignedSession, null, false);
            }

            String contentType = conn.getContentType();
            if (contentType != null && contentType.toLowerCase(Locale.ROOT).contains("text/event-stream")) {
                String expectedRequestId = expectResponse ? extractJsonRpcRequestId(bodyJson) : null;
                boolean[] responseObserved = {false};
                try (InputStream is = conn.getInputStream()) {
                    consumeSseStream(is, data -> {
                        if (expectedRequestId != null && !responseObserved[0]
                                && containsJsonRpcResponseForId(data, expectedRequestId)) {
                            responseObserved[0] = true;
                        }
                    });
                }
                if (expectResponse && expectedRequestId != null && !responseObserved[0] && !closed.get()) {
                    throw McpTransportException.networkError(
                            "MCP POST text/event-stream reached EOF before emitting JSON-RPC response for id="
                                    + expectedRequestId,
                            null);
                }
                return new TransportResponse(status, assignedSession, null, true);
            }

            String body = readResponseTextQuietly(conn.getInputStream());
            return new TransportResponse(status, assignedSession, body, false);
        } catch (McpTransportException ex) {
            throw ex;
        } catch (IOException ex) {
            throw McpTransportException.networkError("MCP HTTP POST failed: " + ex.getMessage(), ex);
        } finally {
            conn.disconnect();
        }
    }

    private void runGetEventStream(
            @Nullable String lastEventId,
            @NonNull Map<String, String> extraHeaders,
            @NonNull CompletableFuture<Void> opened) {
        if (closed.get()) {
            opened.complete(null);
            return;
        }
        URL target = endpointUrl;
        if (target == null) {
            opened.completeExceptionally(McpTransportException.networkError("Transport not connected", null));
            return;
        }

        HttpURLConnection conn = null;
        try {
            conn = connectionOpener.open(target);
            HttpURLConnection previous = activeSseConnection.getAndSet(conn);
            if (previous != null) {
                try {
                    previous.disconnect();
                } catch (RuntimeException ignored) {
                }
            }
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(connectTimeoutMs);
            // SSE 长连不设短读超时，依靠业务层 ping 心跳探活与 close() 显式断开
            conn.setReadTimeout(0);
            conn.setRequestProperty("Accept", "text/event-stream");
            conn.setRequestProperty("Cache-Control", "no-cache");
            applyHeaders(conn, extraHeaders);
            if (lastEventId != null && !lastEventId.isBlank()) {
                conn.setRequestProperty(HEADER_LAST_EVENT_ID, lastEventId);
            }

            int status = conn.getResponseCode();
            captureSessionId(conn);

            if (status == 405) {
                // MCP 2025 Streamable HTTP 允许服务端不开放独立 GET SSE 端点
                opened.complete(null);
                return;
            }
            if (status == 401) {
                String wwwAuth = findHeaderIgnoreCase(conn, "WWW-Authenticate");
                McpTransportException ex = McpTransportException.unauthorized(wwwAuth, "GET SSE HTTP 401");
                if (!opened.isDone()) {
                    opened.completeExceptionally(ex);
                } else if (!opened.isCompletedExceptionally() && !closed.get()) {
                    notifyClosed(false, ex.getMessage(), 401);
                }
                return;
            }
            if (status == 404) {
                McpTransportException ex = McpTransportException.sessionExpired("GET SSE HTTP 404");
                if (!opened.isDone()) {
                    opened.completeExceptionally(ex);
                } else if (!opened.isCompletedExceptionally() && !closed.get()) {
                    notifyClosed(false, ex.getMessage(), 404);
                }
                return;
            }
            if (status >= 400) {
                McpTransportException ex = status >= 500
                        ? McpTransportException.serverError(status, "GET SSE HTTP " + status)
                        : McpTransportException.clientError(status, "GET SSE HTTP " + status);
                opened.completeExceptionally(ex);
                return;
            }

            opened.complete(null);
            try (InputStream is = conn.getInputStream()) {
                consumeSseStream(is, null);
            }
            if (!closed.get() && opened.isDone() && !opened.isCompletedExceptionally()) {
                notifyClosed(false, "Server closed SSE stream", 0);
            }
        } catch (IOException ex) {
            if (!opened.isDone()) {
                opened.completeExceptionally(McpTransportException.networkError(
                        "GET SSE failed: " + ex.getMessage(), ex));
            } else if (!opened.isCompletedExceptionally() && !closed.get()) {
                notifyClosed(false, "SSE stream interrupted: " + ex.getMessage(), 0);
            }
        } finally {
            if (conn != null) {
                activeSseConnection.compareAndSet(conn, null);
                conn.disconnect();
            }
        }
    }

    private void consumeSseStream(
            @NonNull InputStream inputStream,
            @Nullable Consumer<String> dataObserver) throws IOException {
        SseFrameParser parser = new SseFrameParser(
                (eventId, eventType, data) -> {
                    InboundMessageListener l = listener;
                    if (closed.get() || l == null) {
                        return;
                    }
                    if (eventId != null) {
                        l.onEventId(eventId);
                    }
                    if (data != null && !data.isBlank()) {
                        if (dataObserver != null) {
                            dataObserver.accept(data);
                        }
                        l.onJsonRpcMessage(data);
                    }
                },
                retryMs -> {
                    this.serverRetryDelayMs = retryMs;
                    InboundMessageListener l = listener;
                    if (!closed.get() && l != null) {
                        l.onRetryDelayMs(retryMs);
                    }
                },
                eventId -> {
                    InboundMessageListener l = listener;
                    if (!closed.get() && l != null) {
                        l.onEventId(eventId);
                    }
                });

        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(inputStream, StandardCharsets.UTF_8))) {
            String line;
            while (!closed.get() && (line = reader.readLine()) != null) {
                parser.onLine(line);
            }
            if (!closed.get()) {
                parser.finish();
            }
        }
    }

    @Nullable
    private static String extractJsonRpcRequestId(@NonNull String bodyJson) {
        try {
            JSONObject obj = new JSONObject(bodyJson);
            if (obj.has("id") && !obj.isNull("id")) {
                return String.valueOf(obj.get("id"));
            }
        } catch (JSONException ignored) {
        }
        return null;
    }

    private static boolean containsJsonRpcResponseForId(@NonNull String data, @NonNull String expectedId) {
        String trimmed = data.trim();
        if (trimmed.isEmpty()) {
            return false;
        }
        try {
            if (trimmed.startsWith("[")) {
                JSONArray batch = new JSONArray(trimmed);
                for (int i = 0; i < batch.length(); i++) {
                    JSONObject item = batch.optJSONObject(i);
                    if (item != null && isMatchingJsonRpcResponse(item, expectedId)) {
                        return true;
                    }
                }
                return false;
            }
            if (trimmed.startsWith("{")) {
                return isMatchingJsonRpcResponse(new JSONObject(trimmed), expectedId);
            }
        } catch (JSONException ignored) {
        }
        return false;
    }

    private static boolean isMatchingJsonRpcResponse(@NonNull JSONObject msg, @NonNull String expectedId) {
        boolean hasMethod = msg.has("method") && !msg.isNull("method");
        if (hasMethod) {
            return false;
        }
        if (!msg.has("id") || msg.isNull("id")) {
            return false;
        }
        return expectedId.equals(String.valueOf(msg.opt("id")));
    }

    private void applyHeaders(
            @NonNull HttpURLConnection conn,
            @NonNull Map<String, String> extraHeaders) {
        Map<String, String> merged = new LinkedHashMap<>(baseHeaders);
        merged.putAll(extraHeaders);
        String sid = sessionId;
        if (sid != null && !sid.isBlank()) {
            merged.put(HEADER_MCP_SESSION_ID, sid);
        }
        for (Map.Entry<String, String> entry : merged.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                conn.setRequestProperty(entry.getKey(), entry.getValue());
            }
        }
    }

    @Nullable
    private String captureSessionId(@NonNull HttpURLConnection conn) {
        String headerSid = findHeaderIgnoreCase(conn, HEADER_MCP_SESSION_ID);
        if (headerSid != null && !headerSid.isBlank()) {
            sessionId = headerSid;
            InboundMessageListener l = listener;
            if (l != null) {
                l.onSessionIdAssigned(headerSid);
            }
            return headerSid;
        }
        return sessionId;
    }

    private void notifyClosed(boolean normal, @Nullable String reason, int httpStatus) {
        InboundMessageListener l = listener;
        if (l != null) {
            l.onTransportClosed(normal, reason, httpStatus);
        }
    }

    @NonNull
    private <T> CompletableFuture<T> executeAsync(@NonNull CheckedSupplier<T> task) {
        CompletableFuture<T> future = new CompletableFuture<>();
        ioExecutor.execute(() -> {
            try {
                future.complete(task.get());
            } catch (Throwable ex) {
                future.completeExceptionally(ex);
            }
        });
        return future;
    }

    @FunctionalInterface
    private interface CheckedSupplier<T> {
        T get() throws IOException;
    }

    @Nullable
    private static String findHeaderIgnoreCase(@NonNull HttpURLConnection conn, @NonNull String targetName) {
        Map<String, List<String>> headers = conn.getHeaderFields();
        if (headers == null) {
            return null;
        }
        for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(targetName)) {
                List<String> values = entry.getValue();
                if (values != null && !values.isEmpty()) {
                    return values.get(0);
                }
            }
        }
        return null;
    }

    @NonNull
    private static String readResponseTextQuietly(@Nullable InputStream is) {
        if (is == null) {
            return "";
        }
        try (InputStream stream = is;
             BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[2048];
            int n;
            while ((n = reader.read(buf)) != -1) {
                sb.append(buf, 0, n);
            }
            return sb.toString();
        } catch (IOException ex) {
            return "";
        }
    }

    private static void drainQuietly(@Nullable InputStream is) {
        if (is == null) {
            return;
        }
        try (InputStream stream = is) {
            byte[] buf = new byte[512];
            while (stream.read(buf) != -1) {
                // drain
            }
        } catch (IOException ignored) {
        }
    }

    @NonNull
    private static String formatErrorSuffix(@NonNull String body) {
        if (body.isBlank()) {
            return "";
        }
        String trimmed = body.trim();
        if (trimmed.length() > 256) {
            trimmed = trimmed.substring(0, 256);
        }
        return ": " + trimmed;
    }

    /**
     * 符合 WHATWG Server-Sent Events 规范的逐行帧解析器（支持多行 {@code data:}、{@code id:}（含空值清空）、
     * {@code event:}、{@code retry:} 与注释行）。
     */
    public static final class SseFrameParser {

        @FunctionalInterface
        public interface EventCallback {
            void onEvent(@Nullable String eventId, @NonNull String eventType, @NonNull String data);
        }

        @FunctionalInterface
        public interface RetryCallback {
            void onRetry(long retryDelayMs);
        }

        @FunctionalInterface
        public interface EventIdCallback {
            void onEventId(@NonNull String eventId);
        }

        private final EventCallback callback;
        @Nullable
        private final RetryCallback retryCallback;
        @Nullable
        private final EventIdCallback eventIdCallback;
        private final StringBuilder dataBuffer = new StringBuilder();
        @Nullable
        private String lastEventId;
        private String eventType = "message";
        private boolean hasData;
        private boolean hasEventIdInFrame;
        private boolean firstLine = true;

        public SseFrameParser(@NonNull EventCallback callback) {
            this(callback, null, null);
        }

        public SseFrameParser(@NonNull EventCallback callback, @Nullable RetryCallback retryCallback) {
            this(callback, retryCallback, null);
        }

        public SseFrameParser(
                @NonNull EventCallback callback,
                @Nullable RetryCallback retryCallback,
                @Nullable EventIdCallback eventIdCallback) {
            this.callback = Objects.requireNonNull(callback, "callback");
            this.retryCallback = retryCallback;
            this.eventIdCallback = eventIdCallback;
        }

        public void onLine(@NonNull String rawLine) {
            String line = rawLine;
            if (firstLine) {
                firstLine = false;
                if (!line.isEmpty() && line.charAt(0) == '\uFEFF') {
                    line = line.substring(1);
                }
            }
            if (line.isEmpty()) {
                dispatchIfPending();
                return;
            }
            if (line.charAt(0) == ':') {
                return;
            }
            int colon = line.indexOf(':');
            String field;
            String value;
            if (colon < 0) {
                field = line;
                value = "";
            } else {
                field = line.substring(0, colon);
                value = line.substring(colon + 1);
                if (!value.isEmpty() && value.charAt(0) == ' ') {
                    value = value.substring(1);
                }
            }
            switch (field) {
                case "data" -> {
                    if (hasData) {
                        dataBuffer.append('\n');
                    }
                    dataBuffer.append(value);
                    hasData = true;
                }
                case "id" -> {
                    // WHATWG SSE: 允许空 id: 值显式清空 lastEventId（拒绝含 NUL 字符的非法值）
                    if (value.indexOf('\0') < 0) {
                        lastEventId = value;
                        hasEventIdInFrame = true;
                    }
                }
                case "event" -> eventType = value.isEmpty() ? "message" : value;
                case "retry" -> {
                    if (isAllAsciiDigits(value) && retryCallback != null) {
                        try {
                            long retryMs = Long.parseLong(value);
                            if (retryMs >= 0L) {
                                retryCallback.onRetry(retryMs);
                            }
                        } catch (NumberFormatException ignored) {
                        }
                    }
                }
                default -> {
                    // ignore unknown fields
                }
            }
        }

        private static boolean isAllAsciiDigits(@NonNull String s) {
            if (s.isEmpty()) {
                return false;
            }
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c < '0' || c > '9') {
                    return false;
                }
            }
            return true;
        }

        public void finish() {
            dispatchIfPending();
        }

        private void dispatchIfPending() {
            if (!hasData) {
                if (hasEventIdInFrame && lastEventId != null) {
                    String id = lastEventId;
                    String type = eventType;
                    hasEventIdInFrame = false;
                    eventType = "message";
                    if (eventIdCallback != null) {
                        eventIdCallback.onEventId(id);
                    } else {
                        callback.onEvent(id, type, "");
                    }
                    return;
                }
                eventType = "message";
                return;
            }
            String payload = dataBuffer.toString();
            String type = eventType;
            String id = lastEventId;
            dataBuffer.setLength(0);
            hasData = false;
            hasEventIdInFrame = false;
            eventType = "message";
            callback.onEvent(id, type, payload);
        }
    }
}
