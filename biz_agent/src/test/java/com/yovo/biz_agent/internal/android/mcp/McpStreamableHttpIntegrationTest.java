package com.yovo.biz_agent.internal.android.mcp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.kernel.mcp.McpClientManager;
import com.yovo.biz_agent.internal.kernel.mcp.McpElicitationBridge;
import com.yovo.biz_agent.internal.kernel.mcp.McpProtocolCodec;
import com.yovo.biz_agent.internal.kernel.mcp.McpProtocolVersion;
import com.yovo.biz_agent.internal.kernel.mcp.McpSamplingBridge;
import com.yovo.biz_agent.internal.kernel.mcp.McpServerSessionFsm;
import com.yovo.biz_agent.internal.kernel.mcp.McpToolBridge;
import com.yovo.biz_agent.internal.kernel.runtime.DefaultResourceRegistry;
import com.yovo.biz_agent.internal.kernel.runtime.DefaultToolRegistry;
import com.yovo.biz_agent.internal.kernel.skill.SkillEngineImpl;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.McpTransportPort;
import com.yovo.biz_agent.model.mcp.McpServerConfig;
import com.yovo.biz_agent.model.mcp.McpServerSnapshot;
import com.yovo.biz_agent.model.mcp.McpServerState;
import com.yovo.biz_agent.model.mcp.McpTransportType;
import com.yovo.biz_agent.model.skill.ActivatedSkillPayload;
import com.yovo.biz_agent.model.skill.SkillManifest;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.spi.McpAuthProvider;
import com.yovo.biz_agent.spi.ToolExecutor;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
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
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * 真实回环 HTTP/1.1 ({@link ServerSocket}) 集成测试：联合验证 {@link StreamableHttpMcpTransport}、
 * {@link McpServerSessionFsm}、{@link McpClientManager}、{@link McpToolBridge} 与 {@link SkillEngineImpl}。
 */
public final class McpStreamableHttpIntegrationTest {

    private ServerSocket serverSocket;
    private final AtomicBoolean serverRunning = new AtomicBoolean(false);
    private ExecutorService httpExecutor;
    private ExecutorService ioExecutor;
    private ExecutorService sseExecutor;
    private ScheduledExecutorService scheduler;
    private AtomicLong nowMs;
    private AgentClock clock;
    private DefaultToolRegistry toolRegistry;
    private DefaultResourceRegistry resourceRegistry;
    private SkillEngineImpl skillEngine;
    private String endpointUrl;

    private final AtomicReference<String> requiredAuthHeader = new AtomicReference<>(null);
    private final AtomicBoolean failGetSseWith401Once = new AtomicBoolean(false);
    private final AtomicBoolean failPings = new AtomicBoolean(false);
    private final AtomicBoolean postReturnsTruncatedSse = new AtomicBoolean(false);
    private final AtomicReference<String> lastSeenSseLastEventId = new AtomicReference<>(null);
    private final AtomicReference<String> lastPromptGetRawName = new AtomicReference<>(null);
    private final AtomicReference<JSONObject> lastInitializeParams = new AtomicReference<>(null);
    private final AtomicInteger getSseAttempts = new AtomicInteger(0);
    private final AtomicInteger sessionCounter = new AtomicInteger(0);
    private final List<String> observedTools = new CopyOnWriteArrayList<>(List.of("echo_tool"));
    private final List<String> observedPrompts = new CopyOnWriteArrayList<>(List.of("code_review"));

    @Before
    public void setUp() throws Exception {
        httpExecutor = Executors.newCachedThreadPool();
        ioExecutor = Executors.newCachedThreadPool();
        sseExecutor = Executors.newCachedThreadPool();
        scheduler = Executors.newScheduledThreadPool(4);
        nowMs = new AtomicLong(5_000_000L);
        clock = nowMs::get;
        toolRegistry = new DefaultToolRegistry();
        resourceRegistry = new DefaultResourceRegistry();
        skillEngine = new SkillEngineImpl(clock, AgentLogger.SILENT);

        serverSocket = new ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"));
        serverRunning.set(true);
        endpointUrl = "http://127.0.0.1:" + serverSocket.getLocalPort() + "/mcp";
        httpExecutor.execute(() -> {
            while (serverRunning.get() && !serverSocket.isClosed()) {
                try {
                    Socket socket = serverSocket.accept();
                    httpExecutor.execute(() -> handleSocket(socket));
                } catch (IOException ignored) {
                    break;
                }
            }
        });
    }

    @After
    public void tearDown() {
        serverRunning.set(false);
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
        }
        scheduler.shutdownNow();
        sseExecutor.shutdownNow();
        ioExecutor.shutdownNow();
        httpExecutor.shutdownNow();
    }

    @Test
    public void fullLifecycleToolsCallDegradedOperationalSseRetryPrimingAndPromptHotReload() throws Exception {
        McpClientManager manager = createManager(McpAuthProvider.NO_OP);
        McpServerConfig config = McpServerConfig.builder(
                        "real-http", McpTransportType.STREAMABLE_HTTP, endpointUrl)
                .displayName("Real HTTP MCP")
                .build();
        manager.addServer(config);

        McpServerSnapshot ready = manager.connect("real-http").get(5, TimeUnit.SECONDS);
        assertEquals(McpServerState.READY, ready.state());
        assertEquals(McpProtocolVersion.V_2025_11_25, ready.negotiatedProtocolVersion());
        assertEquals(1, ready.toolCount());
        assertEquals(1, ready.promptCount());

        // 1. initialize MUST NOT advertise elicitation/sampling when bridges have no handler/invoker wired
        JSONObject initParams = lastInitializeParams.get();
        assertNotNull(initParams);
        JSONObject caps = initParams.getJSONObject("capabilities");
        assertFalse("Unwired elicitation bridge must not be advertised", caps.has("elicitation"));
        assertFalse("Unwired sampling bridge must not be advertised", caps.has("sampling"));

        // 2. tools/call over real StreamableHttpMcpTransport succeeds
        ToolExecutor echoTool = toolRegistry.find("mcp__real-http__echo_tool");
        assertNotNull(echoTool);
        CompletableFuture<ToolOutcome> callOutcome = new CompletableFuture<>();
        echoTool.execute(
                new ToolInvocationContext("tr-1", "sess-1", "agent-1", "call-1", null),
                "{\"msg\":\"hello\"}",
                callOutcome::complete);
        ToolOutcome out = callOutcome.get(5, TimeUnit.SECONDS);
        assertTrue(out instanceof ToolOutcome.Respond);
        assertTrue(((ToolOutcome.Respond) out).resultJson().contains("echo_tool:hello"));

        // 3. Verify GET SSE priming event id: + retry: were observed and forwarded on soft reconnect
        long deadline = System.currentTimeMillis() + 3_000L;
        while (System.currentTimeMillis() < deadline && lastSeenSseLastEventId.get() == null) {
            Thread.sleep(20L);
        }
        assertEquals("prime-evt-1", lastSeenSseLastEventId.get());

        // 4. Single ping failure -> DEGRADED, yet operational tool call STILL succeeds!
        McpServerSessionFsm fsm = manager.sessionOf("real-http");
        assertNotNull(fsm);
        failPings.set(true);
        assertFalse(fsm.sendPingProbe().get(5, TimeUnit.SECONDS));
        assertEquals(McpServerState.DEGRADED, fsm.snapshot().state());

        CompletableFuture<ToolOutcome> degradedOutcome = new CompletableFuture<>();
        echoTool.execute(
                new ToolInvocationContext("tr-2", "sess-1", "agent-1", "call-2", null),
                "{\"msg\":\"while-degraded\"}",
                degradedOutcome::complete);
        ToolOutcome degradedOut = degradedOutcome.get(5, TimeUnit.SECONDS);
        assertTrue("DEGRADED state must still allow tool execution", degradedOut instanceof ToolOutcome.Respond);
        assertTrue(((ToolOutcome.Respond) degradedOut).resultJson().contains("echo_tool:while-degraded"));

        failPings.set(false);
        assertTrue(fsm.sendPingProbe().get(5, TimeUnit.SECONDS));
        assertEquals(McpServerState.READY, fsm.snapshot().state());

        // 5. McpPromptBridge registered into SkillEngineImpl auto-reloaded underscore prompt as kebab-case!
        List<SkillManifest> availableSkills = skillEngine.listAvailable();
        assertTrue(availableSkills.stream().anyMatch(m -> "code-review".equals(m.name())));
        ActivatedSkillPayload activated = skillEngine.activate("sess-skill", "code-review");
        assertEquals("code-review", activated.skillName());
        assertEquals("code_review", lastPromptGetRawName.get());
        assertTrue("Loaded body should include remote prompts/get content",
                activated.bodyMarkdown().contains("Remote prompt content for code_review"));

        manager.disconnect("real-http").get(5, TimeUnit.SECONDS);
        assertTrue("Prompt skills must disappear from SkillEngine after disconnect",
                skillEngine.listAvailable().stream().noneMatch(m -> "code-review".equals(m.name())));
    }

    @Test
    public void getSse401TriggersSilentTokenRefreshWithoutRacingIntoAuthFailed() throws Exception {
        // First token works for initial POST initialize, then GET SSE rejects with 401 -> silent refresh -> READY!
        failGetSseWith401Once.set(true);
        AtomicInteger refreshCount = new AtomicInteger(0);
        AtomicReference<String> observedWwwAuth = new AtomicReference<>();
        CountDownLatch refreshedLatch = new CountDownLatch(1);

        McpAuthProvider rotatingProvider = new McpAuthProvider() {
            @NonNull
            @Override
            public CompletableFuture<AuthResult> acquireToken(@NonNull McpServerConfig config, boolean forceRefresh) {
                int n = refreshCount.incrementAndGet();
                if (forceRefresh) {
                    requiredAuthHeader.set("Bearer rotated-token-" + n);
                    refreshedLatch.countDown();
                    return CompletableFuture.completedFuture(new AuthResult.Authenticated(
                            new AuthToken("rotated-token-" + n, "Bearer", nowMs.get() + 60_000L)));
                }
                return CompletableFuture.completedFuture(new AuthResult.Authenticated(
                        new AuthToken("initial-token", "Bearer", nowMs.get() + 60_000L)));
            }

            @NonNull
            @Override
            public CompletableFuture<AuthResult> resolveAuth(
                    @NonNull McpServerConfig config,
                    boolean forceRefresh,
                    @Nullable String wwwAuthenticateHeader) {
                if (wwwAuthenticateHeader != null) {
                    observedWwwAuth.set(wwwAuthenticateHeader);
                }
                return acquireToken(config, forceRefresh);
            }
        };

        // Note: NO oauthConfig set — verifies non-OAuth rotating token provider also refreshes on 401!
        McpClientManager manager = createManager(rotatingProvider);
        List<McpServerState> states = new CopyOnWriteArrayList<>();
        manager.subscribeSnapshots(snap -> states.add(snap.state()));

        McpServerConfig config = McpServerConfig.builder(
                        "auth-http", McpTransportType.STREAMABLE_HTTP, endpointUrl)
                .build();
        manager.addServer(config);

        manager.connect("auth-http").get(5, TimeUnit.SECONDS);
        assertTrue("GET SSE 401 should trigger silent refresh", refreshedLatch.await(5, TimeUnit.SECONDS));

        // Wait until FSM returns to READY after refresh reconnect
        McpServerSessionFsm fsm = manager.sessionOf("auth-http");
        assertNotNull(fsm);
        long deadline = System.currentTimeMillis() + 5_000L;
        while (System.currentTimeMillis() < deadline
                && (fsm.snapshot().state() != McpServerState.READY || refreshCount.get() < 1)) {
            Thread.sleep(25L);
        }

        assertFalse("Double-401 race must NOT push FSM into AUTH_FAILED; observed states=" + states,
                states.contains(McpServerState.AUTH_FAILED));
        assertEquals(McpServerState.READY, fsm.snapshot().state());
        assertEquals("Bearer realm=\"sse-refresh\"", observedWwwAuth.get());

        manager.disconnect("auth-http").get(5, TimeUnit.SECONDS);
    }

    @Test
    public void postTextEventStreamTruncatedBeforeResponseFailsFast() throws Exception {
        postReturnsTruncatedSse.set(true);
        StreamableHttpMcpTransport transport = new StreamableHttpMcpTransport(
                ioExecutor, sseExecutor, AgentLogger.SILENT);
        McpServerConfig config = McpServerConfig.builder(
                        "trunc-http", McpTransportType.STREAMABLE_HTTP, endpointUrl)
                .build();
        transport.connect(config, Map.of(), new McpTransportPort.InboundMessageListener() {
            @Override
            public void onJsonRpcMessage(@NonNull String jsonPayload) {
            }

            @Override
            public void onTransportClosed(boolean normal, @Nullable String reason, int httpStatus) {
            }

            @Override
            public void onTransportError(@NonNull Throwable error) {
            }
        }).get(3, TimeUnit.SECONDS);

        try {
            transport.sendRequest(
                    "{\"jsonrpc\":\"2.0\",\"id\":\"77\",\"method\":\"ping\"}",
                    Map.of()).get(3, TimeUnit.SECONDS);
            fail("Expected truncated POST SSE stream to fail fast instead of silently returning null jsonBody");
        } catch (ExecutionException ex) {
            assertTrue("Expected McpTransportException, got " + ex.getCause(),
                    ex.getCause() instanceof McpTransportPort.McpTransportException);
            assertTrue(ex.getCause().getMessage().contains("EOF"));
        } finally {
            transport.close();
        }
    }

    private McpClientManager createManager(@NonNull McpAuthProvider authProvider) {
        McpTransportPort.Factory factory = cfg -> new StreamableHttpMcpTransport(
                ioExecutor, sseExecutor, AgentLogger.SILENT);
        McpServerSessionFsm.SessionOptions options = new McpServerSessionFsm.SessionOptions(
                "YoAgentIntegrationTest",
                "1.0.0",
                3_000L,
                0L,
                1_500L,
                1,
                3,
                50L,
                250L,
                0.0,
                10,
                true,
                () -> 0.5);
        return new McpClientManager(
                factory,
                authProvider,
                new McpToolBridge(toolRegistry, AgentLogger.SILENT),
                resourceRegistry,
                skillEngine,
                new McpElicitationBridge(null, AgentLogger.SILENT),
                new McpSamplingBridge(null, null, AgentLogger.SILENT),
                scheduler,
                clock,
                AgentLogger.SILENT,
                null,
                options);
    }

    private void handleSocket(@NonNull Socket socket) {
        try (Socket s = socket) {
            s.setSoTimeout(5_000);
            BufferedInputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();
            String requestLine = readAsciiLine(in);
            if (requestLine == null || requestLine.isBlank()) {
                return;
            }
            String[] parts = requestLine.split(" ");
            String method = parts[0];
            Map<String, String> headers = new LinkedHashMap<>();
            String line;
            while ((line = readAsciiLine(in)) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    headers.put(
                            line.substring(0, colon).trim().toLowerCase(Locale.ROOT),
                            line.substring(colon + 1).trim());
                }
            }
            byte[] reqBodyBytes = new byte[0];
            String cl = headers.get("content-length");
            if (cl != null) {
                int len = Integer.parseInt(cl.trim());
                reqBodyBytes = readExact(in, len);
            }
            handleMcpExchange(method, headers, reqBodyBytes, out);
        } catch (IOException ignored) {
        }
    }

    private void handleMcpExchange(
            @NonNull String method,
            @NonNull Map<String, String> headers,
            @NonNull byte[] reqBytes,
            @NonNull OutputStream out) throws IOException {
        Map<String, String> respHeaders = new LinkedHashMap<>();
        String auth = headers.get("authorization");
        String requiredAuth = requiredAuthHeader.get();
        if (requiredAuth != null && !requiredAuth.equals(auth)) {
            respHeaders.put("WWW-Authenticate", "Bearer realm=\"mcp-required\"");
            sendBytes(out, 401, "text/plain; charset=utf-8", respHeaders, "unauthorized".getBytes(StandardCharsets.UTF_8));
            return;
        }

        if ("DELETE".equalsIgnoreCase(method)) {
            sendBytes(out, 204, "text/plain; charset=utf-8", respHeaders, new byte[0]);
            return;
        }

        if ("GET".equalsIgnoreCase(method)) {
            int attempt = getSseAttempts.incrementAndGet();
            if (failGetSseWith401Once.compareAndSet(true, false)) {
                respHeaders.put("WWW-Authenticate", "Bearer realm=\"sse-refresh\"");
                sendBytes(out, 401, "text/plain; charset=utf-8", respHeaders, "sse-auth-expired".getBytes(StandardCharsets.UTF_8));
                return;
            }
            String lastEventId = headers.get("last-event-id");
            if (lastEventId != null && !lastEventId.isBlank()) {
                lastSeenSseLastEventId.set(lastEventId);
            }
            if (attempt == 1) {
                byte[] priming = "retry: 60\nid: prime-evt-1\n\n".getBytes(StandardCharsets.UTF_8);
                sendBytes(out, 200, "text/event-stream; charset=utf-8", respHeaders, priming);
                return;
            }
            byte[] keepalive = ": keepalive\n\n".getBytes(StandardCharsets.UTF_8);
            String head = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream; charset=utf-8\r\nConnection: close\r\n\r\n";
            out.write(head.getBytes(StandardCharsets.US_ASCII));
            out.write(keepalive);
            out.flush();
            try {
                Thread.sleep(2_000L);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            return;
        }

        String reqBody = new String(reqBytes, StandardCharsets.UTF_8);
        if (postReturnsTruncatedSse.get()) {
            byte[] truncated = ": comment-only\nid: partial-1\n\n".getBytes(StandardCharsets.UTF_8);
            sendBytes(out, 200, "text/event-stream; charset=utf-8", respHeaders, truncated);
            return;
        }

        JSONObject rpc;
        try {
            rpc = new JSONObject(reqBody);
        } catch (JSONException ex) {
            sendBytes(out, 400, "text/plain; charset=utf-8", respHeaders, "bad json".getBytes(StandardCharsets.UTF_8));
            return;
        }

        if (!rpc.has("id") || rpc.isNull("id")) {
            sendBytes(out, 202, "text/plain; charset=utf-8", respHeaders, new byte[0]);
            return;
        }

        Object id = rpc.opt("id");
        String rpcMethod = rpc.optString("method", "");
        JSONObject params = rpc.optJSONObject("params");
        try {
            switch (rpcMethod) {
                case McpProtocolCodec.METHOD_INITIALIZE -> {
                    lastInitializeParams.set(params);
                    String sid = "real-sess-" + sessionCounter.incrementAndGet();
                    respHeaders.put("Mcp-Session-Id", sid);
                    JSONObject result = new JSONObject()
                            .put("protocolVersion", McpProtocolVersion.V_2025_11_25)
                            .put("serverInfo", new JSONObject().put("name", "real-http-mcp").put("version", "1.0"))
                            .put("capabilities", new JSONObject()
                                    .put("tools", new JSONObject().put("listChanged", true))
                                    .put("prompts", new JSONObject().put("listChanged", true)));
                    sendJson(out, 200, respHeaders, okEnvelope(id, result));
                }
                case McpProtocolCodec.METHOD_PING -> {
                    if (failPings.get()) {
                        sendBytes(out, 503, "text/plain; charset=utf-8", respHeaders,
                                "ping failed".getBytes(StandardCharsets.UTF_8));
                        return;
                    }
                    sendJson(out, 200, respHeaders, okEnvelope(id, new JSONObject()));
                }
                case McpProtocolCodec.METHOD_TOOLS_LIST -> {
                    JSONArray arr = new JSONArray();
                    for (String name : observedTools) {
                        arr.put(new JSONObject()
                                .put("name", name)
                                .put("description", "Tool " + name)
                                .put("inputSchema", new JSONObject()
                                        .put("type", "object")
                                        .put("properties", new JSONObject()
                                                .put("msg", new JSONObject().put("type", "string")))));
                    }
                    sendJson(out, 200, respHeaders, okEnvelope(id, new JSONObject().put("tools", arr)));
                }
                case McpProtocolCodec.METHOD_TOOLS_CALL -> {
                    String name = params != null ? params.optString("name", "") : "";
                    JSONObject args = params != null ? params.optJSONObject("arguments") : null;
                    String msg = args != null ? args.optString("msg", "") : "";
                    JSONObject result = new JSONObject()
                            .put("content", new JSONArray().put(new JSONObject()
                                    .put("type", "text")
                                    .put("text", name + ":" + msg)));
                    sendJson(out, 200, respHeaders, okEnvelope(id, result));
                }
                case McpProtocolCodec.METHOD_PROMPTS_LIST -> {
                    JSONArray arr = new JSONArray();
                    for (String promptName : observedPrompts) {
                        arr.put(new JSONObject()
                                .put("name", promptName)
                                .put("description", "Review code quality thoroughly."));
                    }
                    sendJson(out, 200, respHeaders, okEnvelope(id, new JSONObject().put("prompts", arr)));
                }
                case McpProtocolCodec.METHOD_PROMPTS_GET -> {
                    String promptName = params != null ? params.optString("name", "") : "";
                    lastPromptGetRawName.set(promptName);
                    JSONObject result = new JSONObject()
                            .put("messages", new JSONArray().put(new JSONObject()
                                    .put("role", "user")
                                    .put("content", new JSONObject()
                                            .put("type", "text")
                                            .put("text", "Remote prompt content for " + promptName))));
                    sendJson(out, 200, respHeaders, okEnvelope(id, result));
                }
                default -> sendJson(out, 200, respHeaders, okEnvelope(id, new JSONObject()));
            }
        } catch (JSONException ex) {
            sendBytes(out, 500, "text/plain; charset=utf-8", respHeaders, ex.getMessage().getBytes(StandardCharsets.UTF_8));
        }
    }

    private static void sendJson(
            @NonNull OutputStream out,
            int status,
            @NonNull Map<String, String> headers,
            @NonNull String json) throws IOException {
        sendBytes(out, status, "application/json; charset=utf-8", headers, json.getBytes(StandardCharsets.UTF_8));
    }

    private static void sendBytes(
            @NonNull OutputStream out,
            int status,
            @NonNull String contentType,
            @NonNull Map<String, String> extraHeaders,
            @NonNull byte[] body) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("HTTP/1.1 ").append(status).append(" OK\r\n");
        sb.append("Content-Type: ").append(contentType).append("\r\n");
        sb.append("Content-Length: ").append(body.length).append("\r\n");
        sb.append("Connection: close\r\n");
        for (Map.Entry<String, String> e : extraHeaders.entrySet()) {
            sb.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
        }
        sb.append("\r\n");
        out.write(sb.toString().getBytes(StandardCharsets.US_ASCII));
        if (body.length > 0) {
            out.write(body);
        }
        out.flush();
    }

    @Nullable
    private static String readAsciiLine(@NonNull InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') {
                break;
            }
            if (b != '\r') {
                baos.write(b);
            }
        }
        if (b == -1 && baos.size() == 0) {
            return null;
        }
        return baos.toString(StandardCharsets.US_ASCII);
    }

    private static byte[] readExact(@NonNull InputStream in, int length) throws IOException {
        byte[] buf = new byte[length];
        int offset = 0;
        while (offset < length) {
            int n = in.read(buf, offset, length - offset);
            if (n < 0) {
                break;
            }
            offset += n;
        }
        return buf;
    }

    private static String okEnvelope(@NonNull Object id, @NonNull JSONObject result) throws JSONException {
        return new JSONObject()
                .put("jsonrpc", "2.0")
                .put("id", id)
                .put("result", result)
                .toString();
    }
}
