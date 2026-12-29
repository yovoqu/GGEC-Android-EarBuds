package com.yovo.biz_agent.internal.kernel.mcp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.android.mcp.StreamableHttpMcpTransport;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.McpTransportPort;
import com.yovo.biz_agent.model.mcp.McpServerConfig;
import com.yovo.biz_agent.model.mcp.McpTransportType;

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
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * 基于标准 {@link ServerSocket} 迷你 HTTP/1.1 + SSE 服务器验证 {@link StreamableHttpMcpTransport}：
 * <ul>
 *   <li>POST 同步 JSON 响应与 {@code Mcp-Session-Id} 透传；</li>
 *   <li>POST {@code text/event-stream} 流式响应与 SSE 帧解析；</li>
 *   <li>GET SSE 事件流携带 {@code Last-Event-ID} 断点续传；</li>
 *   <li>DELETE 优雅释放会话；</li>
 *   <li>HTTP 401 / 404 / 503 精准异常分类。</li>
 * </ul>
 */
public final class StreamableHttpMcpTransportTest {

    private ServerSocket serverSocket;
    private ExecutorService executor;
    private final AtomicBoolean serverRunning = new AtomicBoolean(false);
    private String endpointUrl;

    private final AtomicReference<String> postMode = new AtomicReference<>("json");
    private final AtomicReference<String> receivedSessionId = new AtomicReference<>();
    private final AtomicReference<String> receivedLastEventId = new AtomicReference<>();
    private final AtomicInteger deleteCount = new AtomicInteger(0);

    @Before
    public void setUp() throws Exception {
        executor = Executors.newCachedThreadPool();
        serverSocket = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
        serverRunning.set(true);
        endpointUrl = "http://127.0.0.1:" + serverSocket.getLocalPort() + "/mcp";

        executor.execute(() -> {
            while (serverRunning.get()) {
                try {
                    Socket socket = serverSocket.accept();
                    executor.execute(() -> handleConnection(socket));
                } catch (IOException ex) {
                    if (!serverRunning.get()) {
                        break;
                    }
                }
            }
        });
    }

    @After
    public void tearDown() throws Exception {
        serverRunning.set(false);
        if (serverSocket != null) {
            serverSocket.close();
        }
        if (executor != null) {
            executor.shutdownNow();
        }
    }

    @Test
    public void streamableHttpHandlesJsonSseLastEventIdDeleteAndStatusCodes() throws Exception {
        StreamableHttpMcpTransport transport = new StreamableHttpMcpTransport(executor, AgentLogger.SILENT);
        List<String> inboundMessages = new CopyOnWriteArrayList<>();
        List<String> eventIds = new CopyOnWriteArrayList<>();
        CountDownLatch getSseReceived = new CountDownLatch(1);

        McpServerConfig cfg = McpServerConfig.builder(
                        "http-srv", McpTransportType.STREAMABLE_HTTP, endpointUrl)
                .build();
        transport.connect(cfg, Map.of("X-Client", "Test"), new McpTransportPort.InboundMessageListener() {
            @Override
            public void onJsonRpcMessage(@NonNull String jsonPayload) {
                inboundMessages.add(jsonPayload);
                if (jsonPayload.contains("notifications/tools/list_changed")) {
                    getSseReceived.countDown();
                }
            }

            @Override
            public void onEventId(@NonNull String eventId) {
                eventIds.add(eventId);
            }

            @Override
            public void onTransportClosed(boolean normal, @Nullable String reason, int httpStatus) {
            }

            @Override
            public void onTransportError(@NonNull Throwable error) {
            }
        }).get(5, TimeUnit.SECONDS);

        // 1. POST 同步 JSON 回包 + 捕获 Mcp-Session-Id
        postMode.set("json");
        McpTransportPort.TransportResponse jsonResp = transport.sendRequest(
                "{\"jsonrpc\":\"2.0\",\"id\":\"1\",\"method\":\"ping\"}",
                Map.of()).get(5, TimeUnit.SECONDS);
        assertEquals(200, jsonResp.httpStatus());
        assertEquals("http-sess-1", jsonResp.sessionId());
        assertEquals("http-sess-1", transport.sessionId());
        assertTrue(jsonResp.jsonBody() != null && jsonResp.jsonBody().contains("\"pong\":true"));

        // 2. POST SSE 流式回包 + 透传 Mcp-Session-Id
        postMode.set("sse");
        McpTransportPort.TransportResponse sseResp = transport.sendRequest(
                "{\"jsonrpc\":\"2.0\",\"id\":\"2\",\"method\":\"tools/list\"}",
                Map.of()).get(5, TimeUnit.SECONDS);
        assertTrue(sseResp.streamedOverSse());
        assertEquals("http-sess-1", receivedSessionId.get());
        assertTrue(eventIds.contains("evt-1"));
        assertTrue(inboundMessages.stream().anyMatch(m -> m.contains("\"ok\":true")));

        // 3. GET SSE 携带 Last-Event-ID 断点续传
        transport.openServerEventStream("evt-1", Map.of()).get(5, TimeUnit.SECONDS);
        assertTrue("Expected GET SSE notification", getSseReceived.await(5, TimeUnit.SECONDS));
        assertEquals("evt-1", receivedLastEventId.get());
        assertTrue(eventIds.contains("evt-99"));

        // 4. HTTP 401 / 404 / 503 精准异常区分
        postMode.set("401");
        McpTransportPort.McpTransportException ex401 = expectTransportException(
                () -> transport.sendRequest(
                        "{\"jsonrpc\":\"2.0\",\"id\":\"3\",\"method\":\"ping\"}", Map.of()).get(5, TimeUnit.SECONDS));
        assertTrue(ex401.isUnauthorized());
        assertEquals("Bearer realm=\"mcp\"", ex401.wwwAuthenticate());

        postMode.set("404");
        McpTransportPort.McpTransportException ex404 = expectTransportException(
                () -> transport.sendRequest(
                        "{\"jsonrpc\":\"2.0\",\"id\":\"4\",\"method\":\"ping\"}", Map.of()).get(5, TimeUnit.SECONDS));
        assertTrue(ex404.isSessionExpired());

        postMode.set("503");
        McpTransportPort.McpTransportException ex503 = expectTransportException(
                () -> transport.sendRequest(
                        "{\"jsonrpc\":\"2.0\",\"id\":\"5\",\"method\":\"ping\"}", Map.of()).get(5, TimeUnit.SECONDS));
        assertTrue(ex503.isServerError());
        assertTrue(ex503.retryable());

        // 5. HTTP DELETE 释放会话
        transport.terminateSession(Map.of()).get(5, TimeUnit.SECONDS);
        assertEquals(1, deleteCount.get());
        assertNull(transport.sessionId());

        transport.close();
    }

    @Test
    public void sseParserParsesRetryPrimingEventIdAndClearsLastEventIdOnEmptyId() {
        List<String> observedIds = new CopyOnWriteArrayList<>();
        List<String> primingIds = new CopyOnWriteArrayList<>();
        AtomicReference<Long> retryMs = new AtomicReference<>(0L);
        StreamableHttpMcpTransport.SseFrameParser parser = new StreamableHttpMcpTransport.SseFrameParser(
                (eventId, eventType, data) -> observedIds.add(eventId == null ? "<null>" : eventId),
                retryMs::set,
                primingIds::add);

        // Priming frame: id + retry with no data: line
        parser.onLine("retry: 2500");
        parser.onLine("id: evt-prime");
        parser.onLine("");

        parser.onLine("id: evt-10");
        parser.onLine("data: {\"a\":1}");
        parser.onLine("");

        parser.onLine("id:");
        parser.onLine("data: {\"a\":2}");
        parser.onLine("");

        assertEquals(Long.valueOf(2500L), retryMs.get());
        assertEquals(List.of("evt-prime"), primingIds);
        assertEquals(List.of("evt-10", ""), observedIds);
    }

    @Test
    public void dedicatedSseExecutorIsolatesGetSseStreamFromIoPool() throws Exception {
        AtomicReference<String> sseThreadName = new AtomicReference<>();
        ExecutorService ioPool = Executors.newSingleThreadExecutor(r -> new Thread(r, "mcp-io-pool"));
        ExecutorService ssePool = Executors.newSingleThreadExecutor(r -> new Thread(() -> {
            sseThreadName.set(Thread.currentThread().getName());
            r.run();
        }, "mcp-sse-pool"));
        try {
            StreamableHttpMcpTransport transport = new StreamableHttpMcpTransport(
                    ioPool, ssePool, AgentLogger.SILENT);
            CountDownLatch received = new CountDownLatch(1);
            transport.connect(
                    McpServerConfig.builder("iso-srv", McpTransportType.STREAMABLE_HTTP, endpointUrl).build(),
                    Map.of(),
                    new McpTransportPort.InboundMessageListener() {
                        @Override
                        public void onJsonRpcMessage(@NonNull String jsonPayload) {
                            received.countDown();
                        }

                        @Override
                        public void onTransportClosed(boolean normal, @Nullable String reason, int httpStatus) {
                        }

                        @Override
                        public void onTransportError(@NonNull Throwable error) {
                        }
                    }).get(5, TimeUnit.SECONDS);

            transport.openServerEventStream(null, Map.of()).get(5, TimeUnit.SECONDS);
            assertTrue(received.await(5, TimeUnit.SECONDS));
            assertEquals("mcp-sse-pool", sseThreadName.get());
            transport.close();
        } finally {
            ioPool.shutdownNow();
            ssePool.shutdownNow();
        }
    }

    private void handleConnection(@NonNull Socket socket) {
        try (Socket s = socket;
             InputStream rawIn = new BufferedInputStream(s.getInputStream());
             OutputStream out = s.getOutputStream()) {
            String requestLine = readLine(rawIn);
            if (requestLine == null || requestLine.isBlank()) {
                return;
            }
            String[] parts = requestLine.split(" ");
            String method = parts.length > 0 ? parts[0] : "GET";

            Map<String, String> headers = new LinkedHashMap<>();
            String line;
            while ((line = readLine(rawIn)) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    String name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                    String val = line.substring(colon + 1).trim();
                    headers.put(name, val);
                }
            }

            int contentLength = 0;
            String cl = headers.get("content-length");
            if (cl != null) {
                try {
                    contentLength = Integer.parseInt(cl);
                } catch (NumberFormatException ignored) {
                }
            }
            if (contentLength > 0) {
                drainExactly(rawIn, contentLength);
            }

            String reqSid = headers.get("mcp-session-id");
            if (reqSid != null) {
                receivedSessionId.set(reqSid);
            }

            if ("DELETE".equalsIgnoreCase(method)) {
                deleteCount.incrementAndGet();
                writeResponse(out, 204, "No Content", Map.of(), new byte[0]);
                return;
            }

            if ("GET".equalsIgnoreCase(method)) {
                receivedLastEventId.set(headers.get("last-event-id"));
                byte[] frame = ("id: evt-99\nevent: message\n"
                        + "data: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/tools/list_changed\"}\n\n")
                        .getBytes(StandardCharsets.UTF_8);
                writeResponse(
                        out,
                        200,
                        "OK",
                        Map.of("Content-Type", "text/event-stream; charset=utf-8"),
                        frame);
                return;
            }

            String mode = postMode.get();
            if ("401".equals(mode)) {
                writeResponse(
                        out,
                        401,
                        "Unauthorized",
                        Map.of(
                                "Content-Type", "text/plain; charset=utf-8",
                                "WWW-Authenticate", "Bearer realm=\"mcp\""),
                        "unauthorized".getBytes(StandardCharsets.UTF_8));
                return;
            }
            if ("404".equals(mode)) {
                writeResponse(
                        out,
                        404,
                        "Not Found",
                        Map.of("Content-Type", "text/plain; charset=utf-8"),
                        "session gone".getBytes(StandardCharsets.UTF_8));
                return;
            }
            if ("503".equals(mode)) {
                writeResponse(
                        out,
                        503,
                        "Service Unavailable",
                        Map.of("Content-Type", "text/plain; charset=utf-8"),
                        "overloaded".getBytes(StandardCharsets.UTF_8));
                return;
            }
            if ("sse".equals(mode)) {
                byte[] sse = (": keepalive\nid: evt-1\n"
                        + "data: {\"jsonrpc\":\"2.0\",\"id\":\"2\",\"result\":{\"ok\":true}}\n\n")
                        .getBytes(StandardCharsets.UTF_8);
                writeResponse(
                        out,
                        200,
                        "OK",
                        Map.of(
                                "Content-Type", "text/event-stream; charset=utf-8",
                                "Mcp-Session-Id", "http-sess-1"),
                        sse);
                return;
            }

            byte[] json = "{\"jsonrpc\":\"2.0\",\"id\":\"1\",\"result\":{\"pong\":true}}"
                    .getBytes(StandardCharsets.UTF_8);
            writeResponse(
                    out,
                    200,
                    "OK",
                    Map.of(
                            "Content-Type", "application/json; charset=utf-8",
                            "Mcp-Session-Id", "http-sess-1"),
                    json);
        } catch (IOException ignored) {
        }
    }

    private static void writeResponse(
            @NonNull OutputStream out,
            int statusCode,
            @NonNull String reasonPhrase,
            @NonNull Map<String, String> headers,
            @NonNull byte[] body) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("HTTP/1.1 ").append(statusCode).append(' ').append(reasonPhrase).append("\r\n");
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            sb.append(entry.getKey()).append(": ").append(entry.getValue()).append("\r\n");
        }
        sb.append("Content-Length: ").append(body.length).append("\r\n");
        sb.append("Connection: close\r\n");
        sb.append("\r\n");
        out.write(sb.toString().getBytes(StandardCharsets.ISO_8859_1));
        if (body.length > 0) {
            out.write(body);
        }
        out.flush();
    }

    @Nullable
    private static String readLine(@NonNull InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int b;
        boolean sawAny = false;
        while ((b = in.read()) != -1) {
            sawAny = true;
            if (b == '\n') {
                break;
            }
            if (b != '\r') {
                buf.write(b);
            }
        }
        return sawAny ? buf.toString(StandardCharsets.ISO_8859_1) : null;
    }

    private static void drainExactly(@NonNull InputStream in, int length) throws IOException {
        int remaining = length;
        byte[] skip = new byte[Math.min(1024, remaining)];
        while (remaining > 0) {
            int n = in.read(skip, 0, Math.min(skip.length, remaining));
            if (n < 0) {
                break;
            }
            remaining -= n;
        }
    }

    @FunctionalInterface
    private interface ThrowingAction {
        void run() throws Exception;
    }

    private static McpTransportPort.McpTransportException expectTransportException(ThrowingAction action) {
        try {
            action.run();
            fail("Expected McpTransportException");
            return null;
        } catch (ExecutionException ex) {
            assertTrue("Expected McpTransportException, got " + ex.getCause(),
                    ex.getCause() instanceof McpTransportPort.McpTransportException);
            return (McpTransportPort.McpTransportException) ex.getCause();
        } catch (Exception ex) {
            fail("Unexpected exception: " + ex);
            return null;
        }
    }
}
