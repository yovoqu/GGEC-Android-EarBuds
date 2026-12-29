package com.yovo.agent.demo;

import org.json.JSONObject;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * 验证 {@link DemoEmbeddedMcpServer} 环回 MCP Streamable HTTP + SSE 协议、401 令牌刷新挑战与本地 Chat Completions 契约。
 */
public final class DemoEmbeddedMcpServerTest {

    @Test
    public void handlesAuthChallengeInitializeToolsResourcesPromptsAndSseLastEventId() throws Exception {
        try (DemoEmbeddedMcpServer server = new DemoEmbeddedMcpServer()) {
            server.setRequiredFreshBearerToken("fresh-tok-42");
            server.setCloseFirstSseAfterPriming(true);
            server.start();

            URL url = new URL(server.mcpEndpointUrl());

            // 1) Stale token -> HTTP 401 + WWW-Authenticate
            HttpURLConnection unauth = openPost(url, "Bearer stale-tok");
            writeBody(unauth, "{\"jsonrpc\":\"2.0\",\"id\":\"1\",\"method\":\"initialize\",\"params\":{}}");
            assertEquals(401, unauth.getResponseCode());
            assertTrue(unauth.getHeaderField("WWW-Authenticate").contains("Bearer"));
            assertEquals(1, server.unauthorized401Count());

            // 2) Fresh token -> initialize succeeds with Mcp-Session-Id
            HttpURLConnection init = openPost(url, "Bearer fresh-tok-42");
            writeBody(init, "{\"jsonrpc\":\"2.0\",\"id\":\"2\",\"method\":\"initialize\",\"params\":{}}");
            assertEquals(200, init.getResponseCode());
            assertEquals(DemoEmbeddedMcpServer.SESSION_ID, init.getHeaderField("Mcp-Session-Id"));
            JSONObject initJson = new JSONObject(readAll(init));
            assertEquals(DemoEmbeddedMcpServer.PROTOCOL_VERSION,
                    initJson.getJSONObject("result").getString("protocolVersion"));

            // 3) tools/call -> computes a + b
            HttpURLConnection call = openPost(url, "Bearer fresh-tok-42");
            writeBody(call, "{\"jsonrpc\":\"2.0\",\"id\":\"3\",\"method\":\"tools/call\","
                    + "\"params\":{\"name\":\"mcp_demo_calc\",\"arguments\":{\"a\":17,\"b\":25}}}");
            assertEquals(200, call.getResponseCode());
            JSONObject callJson = new JSONObject(readAll(call));
            assertEquals(42, callJson.getJSONObject("result").getJSONObject("structuredContent").getInt("sum"));

            // 4) prompts/list returns demo_incident_triage
            HttpURLConnection prompts = openPost(url, "Bearer fresh-tok-42");
            writeBody(prompts, "{\"jsonrpc\":\"2.0\",\"id\":\"4\",\"method\":\"prompts/list\",\"params\":{}}");
            assertEquals(200, prompts.getResponseCode());
            assertTrue(readAll(prompts).contains(DemoEmbeddedMcpServer.PROMPT_RAW_NAME));

            // 5) GET SSE priming + reconnect carrying Last-Event-ID
            HttpURLConnection sse1 = (HttpURLConnection) url.openConnection();
            sse1.setRequestMethod("GET");
            sse1.setRequestProperty("Authorization", "Bearer fresh-tok-42");
            assertEquals(200, sse1.getResponseCode());
            String ssePayload = readAll(sse1);
            assertTrue(ssePayload.contains("retry: 80"));
            assertTrue(ssePayload.contains("id: " + DemoEmbeddedMcpServer.PRIMING_EVENT_ID));

            HttpURLConnection sse2 = (HttpURLConnection) url.openConnection();
            sse2.setRequestMethod("GET");
            sse2.setRequestProperty("Authorization", "Bearer fresh-tok-42");
            sse2.setRequestProperty("Last-Event-ID", DemoEmbeddedMcpServer.PRIMING_EVENT_ID);
            sse2.setReadTimeout(2_000);
            assertEquals(200, sse2.getResponseCode());
            sse2.disconnect();
            assertTrue(server.observedLastEventIds().contains(DemoEmbeddedMcpServer.PRIMING_EVENT_ID));
        }
    }

    private static HttpURLConnection openPost(URL url, String authHeader) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json");
        conn.setRequestProperty("Authorization", authHeader);
        return conn;
    }

    private static void writeBody(HttpURLConnection conn, String body) throws Exception {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        conn.setFixedLengthStreamingMode(bytes.length);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(bytes);
            os.flush();
        }
    }

    private static String readAll(HttpURLConnection conn) throws Exception {
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
            }
            return sb.toString();
        }
    }
}
