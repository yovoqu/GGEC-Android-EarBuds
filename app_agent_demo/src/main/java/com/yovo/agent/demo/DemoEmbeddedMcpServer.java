package com.yovo.agent.demo;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_common.log.YoLog;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 纯 Java {@link ServerSocket} 嵌入式环回 MCP Streamable HTTP + SSE 服务端（127.0.0.1:0），
 * 专为 Android 实机 9-Engine E2E 验证设计：
 * <ul>
 *   <li>支持 {@code initialize}（签发 {@code Mcp-Session-Id} 并声明 tools/resources/prompts 能力）；</li>
 *   <li>支持一次性 HTTP 401 + {@code WWW-Authenticate: Bearer realm="demo-mcp"} 令牌静默刷新验证；</li>
 *   <li>支持 {@code GET /mcp} SSE 下行事件流（首帧 {@code retry: 80} + {@code id: demo-evt-1}），并在二次建连时记录 {@code Last-Event-ID}；</li>
 *   <li>支持 {@code tools/list} ({@code mcp_demo_calc})、{@code tools/call}、{@code resources/list}、{@code resources/read}、
 *       {@code prompts/list} ({@code demo_incident_triage})、{@code prompts/get}、{@code ping} 与 {@code DELETE /mcp}。</li>
 * </ul>
 */
public final class DemoEmbeddedMcpServer implements Closeable {

    private static final String TAG = "DemoEmbeddedMcpSrv";
    public static final String SESSION_ID = "demo-mcp-sess-01";
    public static final String PROTOCOL_VERSION = "2025-11-25";
    public static final String PRIMING_EVENT_ID = "demo-evt-1";
    public static final String TOOL_CALC = "mcp_demo_calc";
    public static final String RESOURCE_URI = "demo://diagnostics/status";
    public static final String PROMPT_RAW_NAME = "demo_incident_triage";
    public static final String PROMPT_NORMALIZED_SKILL_NAME = "demo-incident-triage";

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean requireFreshToken = new AtomicBoolean(false);
    private final AtomicBoolean closeFirstSseAfterPriming = new AtomicBoolean(false);
    private final AtomicReference<String> expectedBearerToken = new AtomicReference<>("");
    private final AtomicInteger unauthorized401Count = new AtomicInteger(0);
    private final AtomicInteger sseGetCount = new AtomicInteger(0);
    private final AtomicInteger toolCallCount = new AtomicInteger(0);
    private final AtomicInteger pingCount = new AtomicInteger(0);
    private final AtomicInteger deleteCount = new AtomicInteger(0);
    private final AtomicInteger chatCompletionCount = new AtomicInteger(0);
    private final CopyOnWriteArrayList<String> observedLastEventIds = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<Socket> activeSseSockets = new CopyOnWriteArrayList<>();

    private volatile ServerSocket serverSocket;
    private volatile ExecutorService acceptExecutor;
    private volatile ExecutorService workerExecutor;
    private volatile int boundPort;

    /** 可选的本地 Mock Chat Completions 响应钩子，供 Engine 1/2/3 离线确定性验证共用环回端口。 */
    public record LocalChatResponse(
            @Nullable String content,
            @Nullable String toolCallId,
            @Nullable String toolName,
            @Nullable String toolArgsJson,
            long delayMs) {

        @NonNull
        public static LocalChatResponse text(@NonNull String text) {
            return new LocalChatResponse(text, null, null, null, 0L);
        }

        @NonNull
        public static LocalChatResponse textDelayed(@NonNull String text, long delayMs) {
            return new LocalChatResponse(text, null, null, null, delayMs);
        }

        @NonNull
        public static LocalChatResponse toolCall(
                @NonNull String callId,
                @NonNull String toolName,
                @NonNull String argsJson,
                long delayMs) {
            return new LocalChatResponse(null, callId, toolName, argsJson, delayMs);
        }
    }

    @FunctionalInterface
    public interface ChatCompletionsHandler {
        @NonNull
        LocalChatResponse handle(@NonNull String requestBodyJson, int callIndex);
    }

    @Nullable
    private volatile ChatCompletionsHandler chatHandler;

    public void setRequiredFreshBearerToken(@Nullable String freshToken) {
        if (freshToken == null || freshToken.isBlank()) {
            this.requireFreshToken.set(false);
            this.expectedBearerToken.set("");
        } else {
            this.expectedBearerToken.set(freshToken.trim());
            this.requireFreshToken.set(true);
        }
    }

    public void setCloseFirstSseAfterPriming(boolean closeFirst) {
        this.closeFirstSseAfterPriming.set(closeFirst);
    }

    public void setChatCompletionsHandler(@Nullable ChatCompletionsHandler handler) {
        this.chatHandler = handler;
    }

    public void start() throws IOException {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        ServerSocket ss = new ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"));
        ss.setReuseAddress(true);
        this.serverSocket = ss;
        this.boundPort = ss.getLocalPort();
        this.acceptExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "demo-mcp-accept");
            t.setDaemon(true);
            return t;
        });
        this.workerExecutor = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "demo-mcp-worker");
            t.setDaemon(true);
            return t;
        });
        acceptExecutor.execute(this::acceptLoop);
        YoLog.i(TAG, "Embedded loopback MCP server started at " + mcpEndpointUrl());
    }

    public int port() {
        return boundPort;
    }

    @NonNull
    public String mcpEndpointUrl() {
        return "http://127.0.0.1:" + boundPort + "/mcp";
    }

    @NonNull
    public String openaiCompatibleBaseUrl() {
        return "http://127.0.0.1:" + boundPort + "/v1";
    }

    public int unauthorized401Count() {
        return unauthorized401Count.get();
    }

    public int sseGetCount() {
        return sseGetCount.get();
    }

    public int toolCallCount() {
        return toolCallCount.get();
    }

    public int pingCount() {
        return pingCount.get();
    }

    public int deleteCount() {
        return deleteCount.get();
    }

    public int chatCompletionCount() {
        return chatCompletionCount.get();
    }

    @NonNull
    public List<String> observedLastEventIds() {
        return List.copyOf(observedLastEventIds);
    }

    @Override
    public void close() {
        if (!running.compareAndSet(false, false)) {
            return;
        }
        for (Socket s : activeSseSockets) {
            closeQuietly(s);
        }
        activeSseSockets.clear();
        ServerSocket ss = this.serverSocket;
        this.serverSocket = null;
        if (ss != null) {
            try {
                ss.close();
            } catch (IOException ignored) {
            }
        }
        ExecutorService acc = this.acceptExecutor;
        this.acceptExecutor = null;
        if (acc != null) {
            acc.shutdownNow();
        }
        ExecutorService wrk = this.workerExecutor;
        this.workerExecutor = null;
        if (wrk != null) {
            wrk.shutdownNow();
        }
        YoLog.i(TAG, "Embedded loopback MCP server stopped (port=" + boundPort + ")");
    }

    private void acceptLoop() {
        while (running.get()) {
            ServerSocket ss = this.serverSocket;
            if (ss == null || ss.isClosed()) {
                break;
            }
            try {
                Socket client = ss.accept();
                client.setTcpNoDelay(true);
                ExecutorService pool = this.workerExecutor;
                if (pool != null && !pool.isShutdown()) {
                    pool.execute(() -> handleClient(client));
                } else {
                    closeQuietly(client);
                }
            } catch (IOException ex) {
                if (running.get()) {
                    YoLog.w(TAG, "Accept error: " + ex.getMessage());
                }
                break;
            }
        }
    }

    private void handleClient(@NonNull Socket socket) {
        boolean keepOpenForSse = false;
        try {
            socket.setSoTimeout(15_000);
            InputStream in = new BufferedInputStream(socket.getInputStream());
            OutputStream out = socket.getOutputStream();

            HttpRequest req = readHttpRequest(in);
            if (req == null) {
                return;
            }

            if (req.path.startsWith("/v1/chat/completions") && "POST".equalsIgnoreCase(req.method)) {
                handleLocalChatCompletions(req, out);
                return;
            }

            if (!req.path.startsWith("/mcp")) {
                writeJsonResponse(out, 404, "Not Found", Map.of(), "{\"error\":\"not_found\"}");
                return;
            }

            if (!checkAuth(req, out)) {
                return;
            }

            if ("DELETE".equalsIgnoreCase(req.method)) {
                deleteCount.incrementAndGet();
                writeEmptyResponse(out, 204, "No Content", Map.of("Mcp-Session-Id", SESSION_ID));
                return;
            }

            if ("GET".equalsIgnoreCase(req.method)) {
                keepOpenForSse = true;
                handleSseGet(socket, req, out);
                return;
            }

            if ("POST".equalsIgnoreCase(req.method)) {
                handleMcpPost(req, out);
                return;
            }

            writeEmptyResponse(out, 405, "Method Not Allowed", Map.of());
        } catch (IOException ex) {
            if (running.get()) {
                YoLog.d(TAG, "Connection closed: " + ex.getMessage());
            }
        } finally {
            if (!keepOpenForSse) {
                closeQuietly(socket);
            }
        }
    }

    private boolean checkAuth(@NonNull HttpRequest req, @NonNull OutputStream out) throws IOException {
        if (!requireFreshToken.get()) {
            return true;
        }
        String expected = "Bearer " + expectedBearerToken.get();
        String actual = req.header("authorization");
        if (expected.equals(actual)) {
            return true;
        }
        unauthorized401Count.incrementAndGet();
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("WWW-Authenticate", "Bearer realm=\"demo-mcp\", error=\"invalid_token\"");
        writeJsonResponse(out, 401, "Unauthorized", headers, "{\"error\":\"token_expired\"}");
        return false;
    }

    private void handleSseGet(
            @NonNull Socket socket,
            @NonNull HttpRequest req,
            @NonNull OutputStream out) throws IOException {
        activeSseSockets.add(socket);
        try {
            int attempt = sseGetCount.incrementAndGet();
            String lastEventId = req.header("last-event-id");
            if (lastEventId != null && !lastEventId.isBlank()) {
                observedLastEventIds.add(lastEventId.trim());
            }
            YoLog.i(TAG, "GET /mcp SSE attempt=" + attempt + " Last-Event-ID=" + lastEventId);

            StringBuilder head = new StringBuilder();
            head.append("HTTP/1.1 200 OK\r\n");
            head.append("Content-Type: text/event-stream; charset=utf-8\r\n");
            head.append("Cache-Control: no-cache\r\n");
            head.append("Connection: close\r\n");
            head.append("Mcp-Session-Id: ").append(SESSION_ID).append("\r\n");
            head.append("\r\n");
            out.write(head.toString().getBytes(StandardCharsets.UTF_8));

            String priming = "retry: 80\nid: " + PRIMING_EVENT_ID + "\n\n";
            out.write(priming.getBytes(StandardCharsets.UTF_8));
            out.flush();

            if (attempt == 1 && closeFirstSseAfterPriming.get()) {
                // 主动在发送首帧后干净关闭 SSE 流（EOF），触发客户端携 Last-Event-ID 进行软重连
                try {
                    Thread.sleep(60L);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                return;
            }

            // 二次及后续 SSE 连接保活至服务端 close() 或对端关闭
            socket.setSoTimeout(0);
            while (running.get() && !socket.isClosed()) {
                try {
                    Thread.sleep(250L);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                    break;
                }
                out.write(": keepalive\n\n".getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
        } catch (IOException ignored) {
            // 对端关闭连接
        } finally {
            activeSseSockets.remove(socket);
            closeQuietly(socket);
        }
    }

    private void handleMcpPost(@NonNull HttpRequest req, @NonNull OutputStream out) throws IOException {
        JSONObject rpc;
        try {
            rpc = new JSONObject(req.body);
        } catch (JSONException ex) {
            writeJsonResponse(out, 400, "Bad Request", Map.of(), "{\"error\":\"invalid_json\"}");
            return;
        }
        Object id = rpc.has("id") && !rpc.isNull("id") ? rpc.opt("id") : null;
        String method = rpc.optString("method", "");
        JSONObject params = rpc.optJSONObject("params");

        if (id == null) {
            // JSON-RPC Notification (e.g. notifications/initialized)
            writeEmptyResponse(out, 202, "Accepted", Map.of("Mcp-Session-Id", SESSION_ID));
            return;
        }

        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Mcp-Session-Id", SESSION_ID);

        try {
            JSONObject result = switch (method) {
                case "initialize" -> buildInitializeResult();
                case "tools/list" -> buildToolsListResult();
                case "tools/call" -> buildToolsCallResult(params);
                case "resources/list" -> buildResourcesListResult();
                case "resources/templates/list" -> new JSONObject().put("resourceTemplates", new JSONArray());
                case "resources/read" -> buildResourcesReadResult(params);
                case "prompts/list" -> buildPromptsListResult();
                case "prompts/get" -> buildPromptsGetResult(params);
                case "ping" -> {
                    pingCount.incrementAndGet();
                    yield new JSONObject();
                }
                default -> null;
            };

            if (result == null) {
                JSONObject errEnvelope = new JSONObject()
                        .put("jsonrpc", "2.0")
                        .put("id", id)
                        .put("error", new JSONObject()
                                .put("code", -32601)
                                .put("message", "Method not found: " + method));
                writeJsonResponse(out, 200, "OK", headers, errEnvelope.toString());
                return;
            }

            JSONObject envelope = new JSONObject()
                    .put("jsonrpc", "2.0")
                    .put("id", id)
                    .put("result", result);
            writeJsonResponse(out, 200, "OK", headers, envelope.toString());
        } catch (JSONException ex) {
            writeJsonResponse(out, 500, "Internal Server Error", headers, "{\"error\":\"json_encode_error\"}");
        }
    }

    private void handleLocalChatCompletions(@NonNull HttpRequest req, @NonNull OutputStream out) throws IOException {
        int index = chatCompletionCount.incrementAndGet();
        ChatCompletionsHandler handler = this.chatHandler;
        LocalChatResponse resp = handler != null
                ? handler.handle(req.body, index)
                : LocalChatResponse.text("Local loopback reply #" + index);

        if (resp.delayMs() > 0L) {
            try {
                Thread.sleep(resp.delayMs());
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }

        boolean isToolCall = resp.toolName() != null && !resp.toolName().isBlank();
        boolean stream = req.body.contains("\"stream\":true") || req.body.contains("\"stream\": true");
        if (stream) {
            StringBuilder head = new StringBuilder();
            head.append("HTTP/1.1 200 OK\r\n");
            head.append("Content-Type: text/event-stream; charset=utf-8\r\n");
            head.append("Cache-Control: no-cache\r\n");
            head.append("Connection: close\r\n\r\n");
            out.write(head.toString().getBytes(StandardCharsets.UTF_8));

            String chunk1;
            String chunk2;
            try {
                JSONObject delta = new JSONObject().put("role", "assistant");
                if (isToolCall) {
                    JSONObject tc = new JSONObject()
                            .put("index", 0)
                            .put("id", resp.toolCallId() != null ? resp.toolCallId() : ("call_demo_" + index))
                            .put("type", "function")
                            .put("function", new JSONObject()
                                    .put("name", resp.toolName())
                                    .put("arguments", resp.toolArgsJson() != null ? resp.toolArgsJson() : "{}"));
                    delta.put("tool_calls", new JSONArray().put(tc));
                } else {
                    delta.put("content", resp.content() != null ? resp.content() : "");
                }

                chunk1 = new JSONObject()
                        .put("id", "chatcmpl-demo-" + index)
                        .put("object", "chat.completion.chunk")
                        .put("model", "demo-local-chat")
                        .put("choices", new JSONArray().put(new JSONObject()
                                .put("index", 0)
                                .put("delta", delta)
                                .put("finish_reason", JSONObject.NULL)))
                        .toString();
                chunk2 = new JSONObject()
                        .put("id", "chatcmpl-demo-" + index)
                        .put("object", "chat.completion.chunk")
                        .put("model", "demo-local-chat")
                        .put("choices", new JSONArray().put(new JSONObject()
                                .put("index", 0)
                                .put("delta", new JSONObject())
                                .put("finish_reason", isToolCall ? "tool_calls" : "stop")))
                        .put("usage", new JSONObject()
                                .put("prompt_tokens", 16)
                                .put("completion_tokens", 8)
                                .put("total_tokens", 24))
                        .toString();
            } catch (JSONException ex) {
                throw new IOException(ex);
            }

            out.write(("data: " + chunk1 + "\n\n").getBytes(StandardCharsets.UTF_8));
            out.write(("data: " + chunk2 + "\n\n").getBytes(StandardCharsets.UTF_8));
            out.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));
            out.flush();
            return;
        }

        try {
            JSONObject message = new JSONObject().put("role", "assistant");
            if (isToolCall) {
                JSONObject tc = new JSONObject()
                        .put("id", resp.toolCallId() != null ? resp.toolCallId() : ("call_demo_" + index))
                        .put("type", "function")
                        .put("function", new JSONObject()
                                .put("name", resp.toolName())
                                .put("arguments", resp.toolArgsJson() != null ? resp.toolArgsJson() : "{}"));
                message.put("tool_calls", new JSONArray().put(tc));
            } else {
                message.put("content", resp.content() != null ? resp.content() : "");
            }
            String payload = new JSONObject()
                    .put("id", "chatcmpl-demo-" + index)
                    .put("object", "chat.completion")
                    .put("model", "demo-local-chat")
                    .put("choices", new JSONArray().put(new JSONObject()
                            .put("index", 0)
                            .put("message", message)
                            .put("finish_reason", isToolCall ? "tool_calls" : "stop")))
                    .put("usage", new JSONObject()
                            .put("prompt_tokens", 16)
                            .put("completion_tokens", 8)
                            .put("total_tokens", 24))
                    .toString();
            writeJsonResponse(out, 200, "OK", Map.of(), payload);
        } catch (JSONException ex) {
            throw new IOException(ex);
        }
    }

    @NonNull
    private static JSONObject buildInitializeResult() throws JSONException {
        return new JSONObject()
                .put("protocolVersion", PROTOCOL_VERSION)
                .put("serverInfo", new JSONObject()
                        .put("name", "DemoEmbeddedMcpServer")
                        .put("version", "1.0.0"))
                .put("capabilities", new JSONObject()
                        .put("tools", new JSONObject().put("listChanged", true))
                        .put("resources", new JSONObject().put("subscribe", false).put("listChanged", true))
                        .put("prompts", new JSONObject().put("listChanged", true)));
    }

    @NonNull
    private static JSONObject buildToolsListResult() throws JSONException {
        JSONObject schema = new JSONObject()
                .put("type", "object")
                .put("properties", new JSONObject()
                        .put("a", new JSONObject().put("type", "integer"))
                        .put("b", new JSONObject().put("type", "integer")))
                .put("required", new JSONArray().put("a").put("b"));

        JSONObject tool = new JSONObject()
                .put("name", TOOL_CALC)
                .put("description", "Compute integer sum a + b on the embedded loopback MCP server.")
                .put("inputSchema", schema)
                .put("annotations", new JSONObject()
                        .put("readOnlyHint", true)
                        .put("destructiveHint", false)
                        .put("idempotentHint", true)
                        .put("openWorldHint", false));

        return new JSONObject().put("tools", new JSONArray().put(tool));
    }

    @NonNull
    private JSONObject buildToolsCallResult(@Nullable JSONObject params) throws JSONException {
        toolCallCount.incrementAndGet();
        String name = params != null ? params.optString("name", "") : "";
        JSONObject args = params != null ? params.optJSONObject("arguments") : null;
        if (!TOOL_CALC.equals(name)) {
            return new JSONObject()
                    .put("isError", true)
                    .put("content", new JSONArray().put(new JSONObject()
                            .put("type", "text")
                            .put("text", "Unknown tool: " + name)));
        }
        int a = args != null ? args.optInt("a", 0) : 0;
        int b = args != null ? args.optInt("b", 0) : 0;
        int sum = a + b;
        JSONObject structured = new JSONObject()
                .put("a", a)
                .put("b", b)
                .put("sum", sum);
        return new JSONObject()
                .put("isError", false)
                .put("structuredContent", structured)
                .put("content", new JSONArray().put(new JSONObject()
                        .put("type", "text")
                        .put("text", "sum=" + sum)));
    }

    @NonNull
    private static JSONObject buildResourcesListResult() throws JSONException {
        JSONObject res = new JSONObject()
                .put("uri", RESOURCE_URI)
                .put("name", "Demo Diagnostics Status")
                .put("description", "Embedded MCP server diagnostic telemetry resource")
                .put("mimeType", "application/json");
        return new JSONObject().put("resources", new JSONArray().put(res));
    }

    @NonNull
    private static JSONObject buildResourcesReadResult(@Nullable JSONObject params) throws JSONException {
        String uri = params != null ? params.optString("uri", RESOURCE_URI) : RESOURCE_URI;
        JSONObject body = new JSONObject()
                .put("status", "HEALTHY")
                .put("server", "DemoEmbeddedMcpServer")
                .put("uri", uri);
        JSONObject item = new JSONObject()
                .put("uri", uri)
                .put("mimeType", "application/json")
                .put("text", body.toString());
        return new JSONObject().put("contents", new JSONArray().put(item));
    }

    @NonNull
    private static JSONObject buildPromptsListResult() throws JSONException {
        JSONObject arg = new JSONObject()
                .put("name", "severity")
                .put("description", "Incident severity level (P1/P2/P3)")
                .put("required", false);
        JSONObject prompt = new JSONObject()
                .put("name", PROMPT_RAW_NAME)
                .put("description", "Structured incident triage workflow prompt from embedded MCP server.")
                .put("arguments", new JSONArray().put(arg));
        return new JSONObject().put("prompts", new JSONArray().put(prompt));
    }

    @NonNull
    private static JSONObject buildPromptsGetResult(@Nullable JSONObject params) throws JSONException {
        JSONObject args = params != null ? params.optJSONObject("arguments") : null;
        String severity = args != null ? args.optString("severity", "P2") : "P2";
        JSONObject msg = new JSONObject()
                .put("role", "user")
                .put("content", new JSONObject()
                        .put("type", "text")
                        .put("text", "Triage incident severity=" + severity + ": collect telemetry and isolate root cause."));
        return new JSONObject()
                .put("description", "Incident triage steps")
                .put("messages", new JSONArray().put(msg));
    }

    // -----------------------------------------------------------------------
    // Minimal HTTP/1.1 Wire Reader / Writer (Pure Java, Android API 29+)
    // -----------------------------------------------------------------------

    private record HttpRequest(
            @NonNull String method,
            @NonNull String path,
            @NonNull Map<String, String> headers,
            @NonNull String body) {
        @Nullable
        String header(@NonNull String lowerName) {
            return headers.get(lowerName.toLowerCase(Locale.ROOT));
        }
    }

    @Nullable
    private static HttpRequest readHttpRequest(@NonNull InputStream in) throws IOException {
        String requestLine = readLine(in);
        if (requestLine == null || requestLine.isBlank()) {
            return null;
        }
        String[] parts = requestLine.split(" ");
        if (parts.length < 2) {
            return null;
        }
        String method = parts[0].trim();
        String rawTarget = parts[1].trim();
        int queryIdx = rawTarget.indexOf('?');
        String path = queryIdx >= 0 ? rawTarget.substring(0, queryIdx) : rawTarget;

        Map<String, String> headers = new LinkedHashMap<>();
        int contentLength = 0;
        boolean chunked = false;
        String line;
        while ((line = readLine(in)) != null && !line.isEmpty()) {
            int colon = line.indexOf(':');
            if (colon > 0) {
                String k = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                String v = line.substring(colon + 1).trim();
                headers.put(k, v);
                if ("content-length".equals(k)) {
                    try {
                        contentLength = Integer.parseInt(v);
                    } catch (NumberFormatException ignored) {
                    }
                } else if ("transfer-encoding".equals(k) && v.toLowerCase(Locale.ROOT).contains("chunked")) {
                    chunked = true;
                }
            }
        }

        String body;
        if (chunked) {
            body = readChunkedBody(in);
        } else if (contentLength > 0) {
            byte[] buf = readExactBytes(in, contentLength);
            body = new String(buf, StandardCharsets.UTF_8);
        } else {
            body = "";
        }
        return new HttpRequest(method, path, headers, body);
    }

    @Nullable
    private static String readLine(@NonNull InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(64);
        int b;
        boolean readAny = false;
        while ((b = in.read()) != -1) {
            readAny = true;
            if (b == '\n') {
                break;
            }
            if (b != '\r') {
                bos.write(b);
            }
        }
        if (!readAny) {
            return null;
        }
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    @NonNull
    private static byte[] readExactBytes(@NonNull InputStream in, int length) throws IOException {
        byte[] buf = new byte[length];
        int offset = 0;
        while (offset < length) {
            int read = in.read(buf, offset, length - offset);
            if (read == -1) {
                break;
            }
            offset += read;
        }
        if (offset == length) {
            return buf;
        }
        byte[] trimmed = new byte[offset];
        System.arraycopy(buf, 0, trimmed, 0, offset);
        return trimmed;
    }

    @NonNull
    private static String readChunkedBody(@NonNull InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while (true) {
            String sizeLine = readLine(in);
            if (sizeLine == null) {
                break;
            }
            String hex = sizeLine.trim();
            int semi = hex.indexOf(';');
            if (semi >= 0) {
                hex = hex.substring(0, semi).trim();
            }
            if (hex.isEmpty()) {
                continue;
            }
            int chunkSize;
            try {
                chunkSize = Integer.parseInt(hex, 16);
            } catch (NumberFormatException ex) {
                break;
            }
            if (chunkSize == 0) {
                readLine(in);
                break;
            }
            byte[] chunk = readExactBytes(in, chunkSize);
            out.write(chunk);
            readLine(in);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void writeJsonResponse(
            @NonNull OutputStream out,
            int status,
            @NonNull String reason,
            @NonNull Map<String, String> headers,
            @NonNull String bodyJson) throws IOException {
        byte[] bodyBytes = bodyJson.getBytes(StandardCharsets.UTF_8);
        StringBuilder sb = new StringBuilder();
        sb.append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n");
        sb.append("Content-Type: application/json; charset=utf-8\r\n");
        sb.append("Content-Length: ").append(bodyBytes.length).append("\r\n");
        sb.append("Connection: close\r\n");
        for (Map.Entry<String, String> e : headers.entrySet()) {
            sb.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
        }
        sb.append("\r\n");
        out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        out.write(bodyBytes);
        out.flush();
    }

    private static void writeEmptyResponse(
            @NonNull OutputStream out,
            int status,
            @NonNull String reason,
            @NonNull Map<String, String> headers) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n");
        sb.append("Content-Length: 0\r\n");
        sb.append("Connection: close\r\n");
        for (Map.Entry<String, String> e : headers.entrySet()) {
            sb.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
        }
        sb.append("\r\n");
        out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    private static void closeQuietly(@Nullable Socket s) {
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }
}
