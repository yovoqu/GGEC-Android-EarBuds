package com.yovo.lib_ai.realtime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_ai.error.YoAiErrorKind;

import org.json.JSONObject;
import org.junit.Test;

import java.util.Base64;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;

/**
 * {@link YoRealtime} / {@link RealtimeWebSocketLink} 端到端 MockWebServer 链路测试：
 * 验证建连协商速率透传、GA session.updated 放行门禁、指令编码与对端断开/主动关闭幂等性。
 */
public final class RealtimeWebSocketLinkTest {

    @Test
    public void qwenEmitsNegotiatedRatesAndForwardsTruncateCommand() throws Exception {
        BlockingQueue<JSONObject> serverReceived = new LinkedBlockingQueue<>();
        BlockingQueue<YoRealtimeOutput> outputs = new LinkedBlockingQueue<>();

        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().withWebSocketUpgrade(new WebSocketListener() {
                @Override
                public void onOpen(@NonNull WebSocket webSocket, @NonNull Response response) {
                    webSocket.send("{\"type\":\"session.created\",\"session\":{\"id\":\"s1\"}}");
                }

                @Override
                public void onMessage(@NonNull WebSocket webSocket, @NonNull String text) {
                    try {
                        JSONObject json = new JSONObject(text);
                        serverReceived.add(json);
                        if ("session.update".equals(json.optString("type"))) {
                            webSocket.send("{\"type\":\"session.updated\"}");
                        }
                    } catch (Exception ignored) {
                    }
                }

                @Override
                public void onClosing(@NonNull WebSocket webSocket, int code, @NonNull String reason) {
                    webSocket.close(code, reason);
                }
            }));
            server.start();

            YoRealtimeConfig config = YoRealtimeConfig.builder()
                    .baseUrl(server.url("/").toString())
                    .apiKey("sk-qwen")
                    .model("qwen3.8-omni-flash-realtime")
                    .dialect(YoRealtimeDialect.QWEN)
                    .build();

            try (YoRealtime.Connection conn = YoRealtime.open(config, outputs::add)) {
                YoRealtimeOutput.Opened opened = assertInstanceOf(
                        YoRealtimeOutput.Opened.class, outputs.poll(3, TimeUnit.SECONDS));
                assertEquals(16_000, opened.inputSampleRateHz());
                assertEquals(24_000, opened.outputSampleRateHz());

                JSONObject sessionUpdate = serverReceived.poll(3, TimeUnit.SECONDS);
                assertNotNull(sessionUpdate);
                assertEquals("session.update", sessionUpdate.getString("type"));

                // 非 GA 方言建连后应立即放行上行音频与截断指令
                conn.send(new YoRealtimeInput.Audio(new byte[]{1, 2, 3, 4}));
                conn.send(new YoRealtimeInput.Truncate("item-42", 1, 350));

                JSONObject append = serverReceived.poll(3, TimeUnit.SECONDS);
                assertNotNull(append);
                assertEquals("input_audio_buffer.append", append.getString("type"));

                JSONObject truncate = serverReceived.poll(3, TimeUnit.SECONDS);
                assertNotNull(truncate);
                assertEquals("conversation.item.truncate", truncate.getString("type"));
                assertEquals("item-42", truncate.getString("item_id"));
                assertEquals(1, truncate.getInt("content_index"));
                assertEquals(350, truncate.getInt("audio_end_ms"));
            }

            // 本地主动 close() 不应投递 Closed 或 Failed 噪声
            YoRealtimeOutput unexpected = outputs.poll(200, TimeUnit.MILLISECONDS);
            assertEquals(null, unexpected);
        }
    }

    @Test
    public void gaHoldsBufferedAudioUntilSessionUpdatedArrives() throws Exception {
        BlockingQueue<String> serverTypes = new LinkedBlockingQueue<>();
        BlockingQueue<YoRealtimeOutput> outputs = new LinkedBlockingQueue<>();

        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().withWebSocketUpgrade(new WebSocketListener() {
                @Override
                public void onOpen(@NonNull WebSocket webSocket, @NonNull Response response) {
                    webSocket.send("{\"type\":\"session.created\"}");
                }

                @Override
                public void onMessage(@NonNull WebSocket webSocket, @NonNull String text) {
                    try {
                        String type = new JSONObject(text).getString("type");
                        serverTypes.add(type);
                        if ("session.update".equals(type)) {
                            // 服务端处理完 update 后才发 session.updated
                            webSocket.send("{\"type\":\"session.updated\"}");
                        }
                    } catch (Exception ignored) {
                    }
                }

                @Override
                public void onClosing(@NonNull WebSocket webSocket, int code, @NonNull String reason) {
                    webSocket.close(code, reason);
                }
            }));
            server.start();

            YoRealtimeConfig config = YoRealtimeConfig.builder()
                    .baseUrl(server.url("/").toString())
                    .apiKey("sk-openai")
                    .model("gpt-4o-realtime-preview")
                    .dialect(YoRealtimeDialect.OPENAI_GA)
                    .build();

            try (YoRealtime.Connection conn = YoRealtime.open(config, outputs::add)) {
                YoRealtimeOutput.Opened opened = assertInstanceOf(
                        YoRealtimeOutput.Opened.class, outputs.poll(3, TimeUnit.SECONDS));
                assertEquals(24_000, opened.inputSampleRateHz());

                // 在收到 session.updated 之前发送音频应先缓存，等待 session.updated 后补发
                conn.send(new YoRealtimeInput.Audio(new byte[]{10, 20}));

                assertEquals("session.update", serverTypes.poll(3, TimeUnit.SECONDS));
                assertEquals("input_audio_buffer.append", serverTypes.poll(3, TimeUnit.SECONDS));
            }
        }
    }

    @Test
    public void peerCloseEmitsNetworkFailureAndClosed() throws Exception {
        BlockingQueue<YoRealtimeOutput> outputs = new LinkedBlockingQueue<>();

        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().withWebSocketUpgrade(new WebSocketListener() {
                @Override
                public void onOpen(@NonNull WebSocket webSocket, @NonNull Response response) {
                    webSocket.close(1001, "going away");
                }

                @Override
                public void onClosing(@NonNull WebSocket webSocket, int code, @NonNull String reason) {
                    webSocket.close(code, reason);
                }

                @Override
                public void onFailure(@NonNull WebSocket webSocket, @NonNull Throwable t,
                                      @Nullable Response response) {
                }
            }));
            server.start();

            YoRealtimeConfig config = YoRealtimeConfig.builder()
                    .baseUrl(server.url("/").toString())
                    .apiKey("sk-test")
                    .model("gpt-4o-realtime-preview")
                    .build();

            YoRealtime.Connection conn = YoRealtime.open(config, outputs::add);
            YoRealtimeOutput first = outputs.poll(3, TimeUnit.SECONDS);
            YoRealtimeOutput second = outputs.poll(3, TimeUnit.SECONDS);

            assertInstanceOf(YoRealtimeOutput.Failed.class, first);
            assertEquals(YoAiErrorKind.NETWORK, ((YoRealtimeOutput.Failed) first).kind());
            assertInstanceOf(YoRealtimeOutput.Closed.class, second);
            assertNotNull(conn);
            conn.close();
        }
    }

    @Test
    public void closingBeforeOpenCompletesCancelsHandshakeCleanly() throws Exception {
        BlockingQueue<YoRealtimeOutput> outputs = new LinkedBlockingQueue<>();

        try (MockWebServer server = new MockWebServer()) {
            server.start();
            // 不 enqueue 响应并立刻关闭，验证建连期 close() 不阻塞且幂等安全
            YoRealtimeConfig config = YoRealtimeConfig.builder()
                    .baseUrl(server.url("/").toString())
                    .apiKey("sk-test")
                    .model("gpt-4o-realtime-preview")
                    .build();

            YoRealtime.Connection conn = YoRealtime.open(config, outputs::add);
            conn.close();
            conn.close();

            YoRealtimeOutput maybeEvent = outputs.poll(250, TimeUnit.MILLISECONDS);
            assertFalse("主动 close 后不应上报异常失败",
                    maybeEvent instanceof YoRealtimeOutput.Failed);
            assertTrue("主动 close 后不应再上报 Closed",
                    maybeEvent == null);
        }
    }

    @Test
    public void liveSessionsRunsStartHandshakeAudioStreamingMuteAndGracefulClose() throws Exception {
        BlockingQueue<JSONObject> serverReceived = new LinkedBlockingQueue<>();
        BlockingQueue<YoRealtimeOutput> outputs = new LinkedBlockingQueue<>();

        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().withWebSocketUpgrade(new WebSocketListener() {
                @Override
                public void onOpen(@NonNull WebSocket webSocket, @NonNull Response response) {
                }

                @Override
                public void onMessage(@NonNull WebSocket webSocket, @NonNull String text) {
                    try {
                        JSONObject json = new JSONObject(text);
                        serverReceived.add(json);
                        if ("session.start".equals(json.getString("type"))) {
                            webSocket.send("{\"type\":\"session.started\",\"session\":{\"id\":\"live_1\"}}");
                            webSocket.send("{\"type\":\"session.input_transcript.delta\",\"delta\":\"你好\"}");
                            webSocket.send("{\"type\":\"session.output_transcript.delta\",\"delta\":\"在呢\"}");
                            webSocket.send("{\"type\":\"session.output_audio.delta\",\"delta\":\""
                                    + Base64.getEncoder().encodeToString(new byte[]{5, 6, 7, 8}) + "\"}");
                        }
                    } catch (Exception ignored) {
                    }
                }

                @Override
                public void onClosing(@NonNull WebSocket webSocket, int code, @NonNull String reason) {
                    webSocket.close(code, reason);
                }
            }));
            server.start();

            YoRealtimeConfig config = YoRealtimeConfig.builder()
                    .baseUrl(server.url("/").toString())
                    .apiKey("sk-live")
                    .model("gpt-live-1.1")
                    .instructions("Be helpful.")
                    .applyDialectDefaults()
                    .build();

            try (YoRealtime.Connection conn = YoRealtime.open(config, outputs::add)) {
                // 在 session.started 返回之前发送音频，应缓存等待 session.started
                conn.send(new YoRealtimeInput.Audio(new byte[]{1, 2, 3, 4}));

                RecordedRequest upgrade = server.takeRequest(3, TimeUnit.SECONDS);
                assertNotNull(upgrade);
                assertEquals("/v1/live/sessions", upgrade.getPath());

                JSONObject sessionStart = serverReceived.poll(3, TimeUnit.SECONDS);
                assertNotNull(sessionStart);
                assertEquals("session.start", sessionStart.getString("type"));
                assertEquals("gpt-live-1.1", sessionStart.getJSONObject("session").getString("model"));

                YoRealtimeOutput.Opened opened = assertInstanceOf(
                        YoRealtimeOutput.Opened.class, outputs.poll(3, TimeUnit.SECONDS));
                assertEquals(24_000, opened.inputSampleRateHz());
                assertEquals(24_000, opened.outputSampleRateHz());
                assertTrue(opened.nativeFullDuplex());

                JSONObject flushedAudio = serverReceived.poll(3, TimeUnit.SECONDS);
                assertNotNull(flushedAudio);
                assertEquals("session.input_audio.append", flushedAudio.getString("type"));

                YoRealtimeOutput.UserTranscriptDelta userDelta = assertInstanceOf(
                        YoRealtimeOutput.UserTranscriptDelta.class, outputs.poll(3, TimeUnit.SECONDS));
                assertEquals("你好", userDelta.delta());
                YoRealtimeOutput.AssistantText textDelta = assertInstanceOf(
                        YoRealtimeOutput.AssistantText.class, outputs.poll(3, TimeUnit.SECONDS));
                assertEquals("在呢", textDelta.delta());
                YoRealtimeOutput.AssistantAudio audioDelta = assertInstanceOf(
                        YoRealtimeOutput.AssistantAudio.class, outputs.poll(3, TimeUnit.SECONDS));
                assertEquals(4, audioDelta.pcm16().length);

                conn.send(new YoRealtimeInput.MuteInput(true));
                conn.send(new YoRealtimeInput.MuteInput(false));
                JSONObject mute = serverReceived.poll(3, TimeUnit.SECONDS);
                JSONObject unmute = serverReceived.poll(3, TimeUnit.SECONDS);
                assertNotNull(mute);
                assertNotNull(unmute);
                assertEquals("session.input_audio.mute", mute.getString("type"));
                assertEquals("session.input_audio.unmute", unmute.getString("type"));
            }

            JSONObject closeFrame = serverReceived.poll(3, TimeUnit.SECONDS);
            assertNotNull(closeFrame);
            assertEquals("session.close", closeFrame.getString("type"));
        }
    }

    @Test
    public void serverErrorFollowedImmediatelyByClosePreservesRealErrorKind() throws Exception {
        BlockingQueue<YoRealtimeOutput> outputs = new LinkedBlockingQueue<>();

        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().withWebSocketUpgrade(new WebSocketListener() {
                @Override
                public void onOpen(@NonNull WebSocket webSocket, @NonNull Response response) {
                    webSocket.send("{\"type\":\"error\",\"error\":{\"type\":\"invalid_request_error\","
                            + "\"code\":\"invalid_model\",\"message\":\"bad model\"}}");
                    webSocket.close(1008, "policy violation");
                }

                @Override
                public void onClosing(@NonNull WebSocket webSocket, int code, @NonNull String reason) {
                    webSocket.close(code, reason);
                }
            }));
            server.start();

            YoRealtimeConfig config = YoRealtimeConfig.builder()
                    .baseUrl(server.url("/").toString())
                    .apiKey("sk-live")
                    .model("gpt-live-1.1")
                    .applyDialectDefaults()
                    .build();

            YoRealtime.Connection conn = YoRealtime.open(config, outputs::add);
            YoRealtimeOutput first = outputs.poll(3, TimeUnit.SECONDS);
            YoRealtimeOutput second = outputs.poll(3, TimeUnit.SECONDS);
            YoRealtimeOutput third = outputs.poll(200, TimeUnit.MILLISECONDS);

            YoRealtimeOutput.Failed failed = assertInstanceOf(YoRealtimeOutput.Failed.class, first);
            assertEquals("服务端错误帧紧接关闭时必须保留真实的 BAD_REQUEST，而不是被 onClosing 覆写成 NETWORK",
                    YoAiErrorKind.BAD_REQUEST, failed.kind());
            assertTrue(failed.message().contains("bad model"));
            assertInstanceOf(YoRealtimeOutput.Closed.class, second);
            assertEquals(null, third);
            conn.close();
        }
    }

    @Test
    public void networkDropAfterHealthyFramesStillEmitsNetworkFailure() throws Exception {
        BlockingQueue<YoRealtimeOutput> outputs = new LinkedBlockingQueue<>();

        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().withWebSocketUpgrade(new WebSocketListener() {
                @Override
                public void onOpen(@NonNull WebSocket webSocket, @NonNull Response response) {
                }

                @Override
                public void onMessage(@NonNull WebSocket webSocket, @NonNull String text) {
                    webSocket.send("{\"type\":\"session.started\",\"session\":{\"id\":\"live_2\"}}");
                    webSocket.send("{\"type\":\"session.output_transcript.delta\",\"delta\":\"你好\"}");
                    webSocket.close(1011, "server restart");
                }

                @Override
                public void onClosing(@NonNull WebSocket webSocket, int code, @NonNull String reason) {
                    webSocket.close(code, reason);
                }
            }));
            server.start();

            YoRealtimeConfig config = YoRealtimeConfig.builder()
                    .baseUrl(server.url("/").toString())
                    .apiKey("sk-live")
                    .model("gpt-live-1.1")
                    .applyDialectDefaults()
                    .build();

            YoRealtime.Connection conn = YoRealtime.open(config, outputs::add);
            assertInstanceOf(YoRealtimeOutput.Opened.class, outputs.poll(3, TimeUnit.SECONDS));
            assertInstanceOf(YoRealtimeOutput.AssistantText.class, outputs.poll(3, TimeUnit.SECONDS));
            YoRealtimeOutput.Failed failed = assertInstanceOf(
                    YoRealtimeOutput.Failed.class, outputs.poll(3, TimeUnit.SECONDS));
            assertEquals(YoAiErrorKind.NETWORK, failed.kind());
            assertInstanceOf(YoRealtimeOutput.Closed.class, outputs.poll(3, TimeUnit.SECONDS));
            conn.close();
        }
    }

    @Test
    public void defersCreateResponseUntilActiveResponseCompletes() throws Exception {
        BlockingQueue<JSONObject> serverReceived = new LinkedBlockingQueue<>();
        BlockingQueue<YoRealtimeOutput> outputs = new LinkedBlockingQueue<>();
        WebSocket[] serverSocket = new WebSocket[1];

        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().withWebSocketUpgrade(new WebSocketListener() {
                @Override
                public void onOpen(@NonNull WebSocket webSocket, @NonNull Response response) {
                    serverSocket[0] = webSocket;
                    webSocket.send("{\"type\":\"session.created\",\"session\":{\"id\":\"s1\"}}");
                }

                @Override
                public void onMessage(@NonNull WebSocket webSocket, @NonNull String text) {
                    try {
                        JSONObject json = new JSONObject(text);
                        serverReceived.add(json);
                        if ("session.update".equals(json.optString("type"))) {
                            webSocket.send("{\"type\":\"session.updated\"}");
                        }
                    } catch (Exception ignored) {
                    }
                }

                @Override
                public void onClosing(@NonNull WebSocket webSocket, int code, @NonNull String reason) {
                    webSocket.close(code, reason);
                }
            }));
            server.start();

            YoRealtimeConfig config = YoRealtimeConfig.builder()
                    .baseUrl(server.url("/").toString())
                    .apiKey("sk-qwen")
                    .model("qwen3.8-omni-flash-realtime")
                    .dialect(YoRealtimeDialect.QWEN)
                    .build();

            try (YoRealtime.Connection conn = YoRealtime.open(config, outputs::add)) {
                assertInstanceOf(YoRealtimeOutput.Opened.class, outputs.poll(3, TimeUnit.SECONDS));
                JSONObject sessionUpdate = serverReceived.poll(3, TimeUnit.SECONDS);
                assertNotNull(sessionUpdate);
                assertEquals("session.update", sessionUpdate.getString("type"));

                // 模拟服务端正在生成一轮响应
                serverSocket[0].send("{\"type\":\"response.created\",\"response\":{\"id\":\"resp_1\"}}");
                assertInstanceOf(YoRealtimeOutput.ResponseCreated.class, outputs.poll(3, TimeUnit.SECONDS));

                // 活跃响应未结束且非工具回传时发重复 CreateResponse，必须直接丢弃（防重复回复）
                conn.send(new YoRealtimeInput.CreateResponse());
                assertEquals(null, serverReceived.poll(200, TimeUnit.MILLISECONDS));
                serverSocket[0].send("{\"type\":\"response.done\",\"response\":{\"id\":\"resp_1\",\"status\":\"completed\"}}");
                assertInstanceOf(YoRealtimeOutput.ResponseDone.class, outputs.poll(3, TimeUnit.SECONDS));
                assertEquals(null, serverReceived.poll(200, TimeUnit.MILLISECONDS));

                // 下一轮响应中，工具输出后的 follow-up CreateResponse 必须暂缓到 response.done 后补发
                serverSocket[0].send("{\"type\":\"response.created\",\"response\":{\"id\":\"resp_2\"}}");
                assertInstanceOf(YoRealtimeOutput.ResponseCreated.class, outputs.poll(3, TimeUnit.SECONDS));
                conn.send(new YoRealtimeInput.ToolOutput("call_1", "{\"ok\":true}"));
                JSONObject toolOut = serverReceived.poll(3, TimeUnit.SECONDS);
                assertNotNull(toolOut);
                assertEquals("conversation.item.create", toolOut.getString("type"));
                conn.send(new YoRealtimeInput.CreateResponse());
                assertEquals(null, serverReceived.poll(200, TimeUnit.MILLISECONDS));

                serverSocket[0].send("{\"type\":\"response.done\",\"response\":{\"id\":\"resp_2\",\"status\":\"completed\"}}");
                assertInstanceOf(YoRealtimeOutput.ResponseDone.class, outputs.poll(3, TimeUnit.SECONDS));

                JSONObject create = serverReceived.poll(3, TimeUnit.SECONDS);
                assertNotNull(create);
                assertEquals("response.create", create.getString("type"));
            }
        }
    }

    @Test
    public void deduplicatesDualTextChannelsAndPrimesQwenImageWithAudio() throws Exception {
        BlockingQueue<JSONObject> serverReceived = new LinkedBlockingQueue<>();
        BlockingQueue<YoRealtimeOutput> outputs = new LinkedBlockingQueue<>();
        WebSocket[] serverSocket = new WebSocket[1];

        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().withWebSocketUpgrade(new WebSocketListener() {
                @Override
                public void onOpen(@NonNull WebSocket webSocket, @NonNull Response response) {
                    serverSocket[0] = webSocket;
                    webSocket.send("{\"type\":\"session.created\",\"session\":{\"id\":\"s_qwen\"}}");
                }

                @Override
                public void onMessage(@NonNull WebSocket webSocket, @NonNull String text) {
                    try {
                        JSONObject json = new JSONObject(text);
                        serverReceived.add(json);
                        if ("session.update".equals(json.optString("type"))) {
                            webSocket.send("{\"type\":\"session.updated\"}");
                        }
                    } catch (Exception ignored) {
                    }
                }

                @Override
                public void onClosing(@NonNull WebSocket webSocket, int code, @NonNull String reason) {
                    webSocket.close(code, reason);
                }
            }));
            server.start();

            YoRealtimeConfig config = YoRealtimeConfig.builder()
                    .baseUrl(server.url("/").toString())
                    .apiKey("sk-qwen")
                    .model("qwen3.8-omni-flash-realtime")
                    .dialect(YoRealtimeDialect.QWEN)
                    .build();

            try (YoRealtime.Connection conn = YoRealtime.open(config, outputs::add)) {
                assertInstanceOf(YoRealtimeOutput.Opened.class, outputs.poll(3, TimeUnit.SECONDS));
                JSONObject sessionUpdate = serverReceived.poll(3, TimeUnit.SECONDS);
                assertNotNull(sessionUpdate);
                assertEquals("session.update", sessionUpdate.getString("type"));

                // 发送首帧图片前未发过音频：协议层必须自动补发 100ms 静音音频帧，避免 Qwen 报 append image before audio
                conn.send(new YoRealtimeInput.Image(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xD9}));
                JSONObject primerAudio = serverReceived.poll(3, TimeUnit.SECONDS);
                JSONObject imageFrame = serverReceived.poll(3, TimeUnit.SECONDS);
                assertNotNull(primerAudio);
                assertNotNull(imageFrame);
                assertEquals("input_audio_buffer.append", primerAudio.getString("type"));
                assertEquals("input_image_buffer.append", imageFrame.getString("type"));

                // 同一个 response_id 同时推送 audio_transcript.delta 与 text.delta 时必须去重，仅保留首通道
                serverSocket[0].send("{\"type\":\"response.created\",\"response\":{\"id\":\"resp_dup\"}}");
                serverSocket[0].send("{\"type\":\"response.audio_transcript.delta\",\"response_id\":\"resp_dup\",\"delta\":\"你好\"}");
                serverSocket[0].send("{\"type\":\"response.text.delta\",\"response_id\":\"resp_dup\",\"delta\":\"你好\"}");
                serverSocket[0].send("{\"type\":\"response.audio_transcript.delta\",\"response_id\":\"resp_dup\",\"delta\":\"世界\"}");
                serverSocket[0].send("{\"type\":\"response.text.delta\",\"response_id\":\"resp_dup\",\"delta\":\"世界\"}");
                serverSocket[0].send("{\"type\":\"response.done\",\"response\":{\"id\":\"resp_dup\",\"status\":\"completed\"}}");

                assertInstanceOf(YoRealtimeOutput.ResponseCreated.class, outputs.poll(3, TimeUnit.SECONDS));
                YoRealtimeOutput.AssistantText first = assertInstanceOf(
                        YoRealtimeOutput.AssistantText.class, outputs.poll(3, TimeUnit.SECONDS));
                YoRealtimeOutput.AssistantText second = assertInstanceOf(
                        YoRealtimeOutput.AssistantText.class, outputs.poll(3, TimeUnit.SECONDS));
                assertInstanceOf(YoRealtimeOutput.ResponseDone.class, outputs.poll(3, TimeUnit.SECONDS));
                assertEquals("你好", first.delta());
                assertEquals("世界", second.delta());
            }
        }
    }

    @Test
    public void qwenGuardsTurnDetectionUpdateWhileInputAudioIsPending() throws Exception {
        BlockingQueue<JSONObject> serverReceived = new LinkedBlockingQueue<>();
        BlockingQueue<YoRealtimeOutput> outputs = new LinkedBlockingQueue<>();

        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().withWebSocketUpgrade(new WebSocketListener() {
                @Override
                public void onOpen(@NonNull WebSocket webSocket, @NonNull Response response) {
                    webSocket.send("{\"type\":\"session.created\",\"session\":{\"id\":\"s_qwen_td\"}}");
                }

                @Override
                public void onMessage(@NonNull WebSocket webSocket, @NonNull String text) {
                    try {
                        JSONObject json = new JSONObject(text);
                        serverReceived.add(json);
                        if ("session.update".equals(json.optString("type"))) {
                            webSocket.send("{\"type\":\"session.updated\"}");
                        }
                    } catch (Exception ignored) {
                    }
                }

                @Override
                public void onClosing(@NonNull WebSocket webSocket, int code, @NonNull String reason) {
                    webSocket.close(code, reason);
                }
            }));
            server.start();

            YoRealtimeConfig config = YoRealtimeConfig.builder()
                    .baseUrl(server.url("/").toString())
                    .apiKey("sk-qwen")
                    .model("qwen3.8-omni-flash-realtime")
                    .dialect(YoRealtimeDialect.QWEN)
                    .turnDetection(YoRealtimeTurnDetection.Qwen.serverVad())
                    .build();

            try (YoRealtime.Connection conn = YoRealtime.open(config, outputs::add)) {
                assertInstanceOf(YoRealtimeOutput.Opened.class, outputs.poll(3, TimeUnit.SECONDS));
                JSONObject initialUpdate = serverReceived.poll(3, TimeUnit.SECONDS);
                assertNotNull(initialUpdate);
                assertEquals("session.update", initialUpdate.getString("type"));

                // 发送未提交音频后请求切换 turn_detection + 更新 instructions：
                // 协议层必须省略 turn_detection（防 Qwen BAD_REQUEST），同时保留 instructions 更新
                conn.send(new YoRealtimeInput.Audio(new byte[]{1, 2, 3, 4}));
                JSONObject append = serverReceived.poll(3, TimeUnit.SECONDS);
                assertNotNull(append);
                assertEquals("input_audio_buffer.append", append.getString("type"));

                conn.send(new YoRealtimeInput.UpdateSession(
                        new YoRealtimeTurnDetection.Disabled(), null, "Updated directive", null));
                JSONObject guardedUpdate = serverReceived.poll(3, TimeUnit.SECONDS);
                assertNotNull(guardedUpdate);
                assertEquals("session.update", guardedUpdate.getString("type"));
                JSONObject sessionObj = guardedUpdate.getJSONObject("session");
                assertFalse("VAD 模式下有未提交音频时不得下发 turn_detection 变更", sessionObj.has("turn_detection"));
                assertEquals("Updated directive", sessionObj.getString("instructions"));
            }
        }
    }

    @Test
    public void handshake429PropagatesRetryAfterMillisInFailedOutput() throws Exception {
        BlockingQueue<YoRealtimeOutput> outputs = new LinkedBlockingQueue<>();

        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse()
                    .setResponseCode(429)
                    .addHeader("Retry-After", "7")
                    .setBody("{\"error\":{\"message\":\"rate limited\"}}"));
            server.start();

            YoRealtimeConfig config = YoRealtimeConfig.builder()
                    .baseUrl(server.url("/").toString())
                    .apiKey("sk-test")
                    .model("gpt-realtime")
                    .dialect(YoRealtimeDialect.OPENAI_GA)
                    .build();

            YoRealtime.Connection conn = YoRealtime.open(config, outputs::add);
            YoRealtimeOutput.Failed failed = assertInstanceOf(
                    YoRealtimeOutput.Failed.class, outputs.poll(3, TimeUnit.SECONDS));
            assertEquals(YoAiErrorKind.RATE_LIMITED, failed.kind());
            assertEquals(7_000L, failed.retryAfterMs());
            assertInstanceOf(YoRealtimeOutput.Closed.class, outputs.poll(3, TimeUnit.SECONDS));
            conn.close();
        }
    }

    @Test
    public void qwenPrependsSilentAudioPrimerBeforePostCommitImage() throws Exception {
        BlockingQueue<JSONObject> serverReceived = new LinkedBlockingQueue<>();
        BlockingQueue<YoRealtimeOutput> outputs = new LinkedBlockingQueue<>();

        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().withWebSocketUpgrade(new WebSocketListener() {
                @Override
                public void onOpen(@NonNull WebSocket webSocket, @NonNull Response response) {
                    webSocket.send("{\"type\":\"session.created\",\"session\":{\"id\":\"s_img\"}}");
                }

                @Override
                public void onMessage(@NonNull WebSocket webSocket, @NonNull String text) {
                    try {
                        JSONObject json = new JSONObject(text);
                        serverReceived.add(json);
                        if ("session.update".equals(json.optString("type"))) {
                            webSocket.send("{\"type\":\"session.updated\"}");
                        }
                    } catch (Exception ignored) {
                    }
                }

                @Override
                public void onClosing(@NonNull WebSocket webSocket, int code, @NonNull String reason) {
                    webSocket.close(code, reason);
                }
            }));
            server.start();

            YoRealtimeConfig config = YoRealtimeConfig.builder()
                    .baseUrl(server.url("/").toString())
                    .apiKey("sk-qwen")
                    .model("qwen3.8-omni-flash-realtime")
                    .dialect(YoRealtimeDialect.QWEN)
                    .build();

            try (YoRealtime.Connection conn = YoRealtime.open(config, outputs::add)) {
                assertInstanceOf(YoRealtimeOutput.Opened.class, outputs.poll(3, TimeUnit.SECONDS));
                assertEquals("session.update", serverReceived.poll(3, TimeUnit.SECONDS).getString("type"));

                // Turn 1: send audio then commit (clears server input_audio_buffer)
                conn.send(new YoRealtimeInput.Audio(new byte[]{1, 2, 3, 4}));
                conn.send(new YoRealtimeInput.Commit());
                assertEquals("input_audio_buffer.append", serverReceived.poll(3, TimeUnit.SECONDS).getString("type"));
                assertEquals("input_audio_buffer.commit", serverReceived.poll(3, TimeUnit.SECONDS).getString("type"));

                // Post-commit image must trigger a silent 100ms audio primer before image append
                conn.send(new YoRealtimeInput.Image(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF}, "image/jpeg"));
                JSONObject primer = serverReceived.poll(3, TimeUnit.SECONDS);
                JSONObject image = serverReceived.poll(3, TimeUnit.SECONDS);
                assertNotNull(primer);
                assertNotNull(image);
                assertEquals("input_audio_buffer.append", primer.getString("type"));
                byte[] decodedPrimer = Base64.getDecoder().decode(primer.getString("audio"));
                assertEquals(3_200, decodedPrimer.length);
                assertEquals("input_image_buffer.append", image.getString("type"));
            }
        }
    }

    @Test
    public void speechStartedDoesNotDropPendingToolFollowupCreateResponse() throws Exception {
        BlockingQueue<JSONObject> serverReceived = new LinkedBlockingQueue<>();
        BlockingQueue<YoRealtimeOutput> outputs = new LinkedBlockingQueue<>();
        WebSocket[] serverSocket = new WebSocket[1];

        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().withWebSocketUpgrade(new WebSocketListener() {
                @Override
                public void onOpen(@NonNull WebSocket webSocket, @NonNull Response response) {
                    serverSocket[0] = webSocket;
                    webSocket.send("{\"type\":\"session.created\",\"session\":{\"id\":\"s_tool_ss\"}}");
                }

                @Override
                public void onMessage(@NonNull WebSocket webSocket, @NonNull String text) {
                    try {
                        JSONObject json = new JSONObject(text);
                        serverReceived.add(json);
                        if ("session.update".equals(json.optString("type"))) {
                            webSocket.send("{\"type\":\"session.updated\"}");
                        }
                    } catch (Exception ignored) {
                    }
                }

                @Override
                public void onClosing(@NonNull WebSocket webSocket, int code, @NonNull String reason) {
                    webSocket.close(code, reason);
                }
            }));
            server.start();

            YoRealtimeConfig config = YoRealtimeConfig.builder()
                    .baseUrl(server.url("/").toString())
                    .apiKey("sk-qwen")
                    .model("qwen3.8-omni-flash-realtime")
                    .dialect(YoRealtimeDialect.QWEN)
                    .build();

            try (YoRealtime.Connection conn = YoRealtime.open(config, outputs::add)) {
                assertInstanceOf(YoRealtimeOutput.Opened.class, outputs.poll(3, TimeUnit.SECONDS));
                assertEquals("session.update", serverReceived.poll(3, TimeUnit.SECONDS).getString("type"));

                serverSocket[0].send("{\"type\":\"response.created\",\"response\":{\"id\":\"resp_tool\"}}");
                assertInstanceOf(YoRealtimeOutput.ResponseCreated.class, outputs.poll(3, TimeUnit.SECONDS));

                conn.send(new YoRealtimeInput.ToolOutput("call_1", "{\"ok\":false,\"error\":{\"code\":\"CAMERA_COVERED\"}}"));
                assertEquals("conversation.item.create", serverReceived.poll(3, TimeUnit.SECONDS).getString("type"));
                conn.send(new YoRealtimeInput.CreateResponse());
                assertEquals(null, serverReceived.poll(150, TimeUnit.MILLISECONDS));

                // Transient ambient SpeechStarted arrives before response.done -> must NOT wipe deferred tool followup
                serverSocket[0].send("{\"type\":\"input_audio_buffer.speech_started\"}");
                assertInstanceOf(YoRealtimeOutput.SpeechStarted.class, outputs.poll(3, TimeUnit.SECONDS));

                serverSocket[0].send("{\"type\":\"response.done\",\"response\":{\"id\":\"resp_tool\",\"status\":\"completed\"}}");
                assertInstanceOf(YoRealtimeOutput.ResponseDone.class, outputs.poll(3, TimeUnit.SECONDS));

                JSONObject create = serverReceived.poll(3, TimeUnit.SECONDS);
                assertNotNull("Deferred tool-followup response.create must survive transient SpeechStarted", create);
                assertEquals("response.create", create.getString("type"));
            }
        }
    }

    @Test
    public void qwenManualCommitToolImageCommitsBeforeToolOutputAndUnblocksTurnDetectionUpdate() throws Exception {
        BlockingQueue<JSONObject> serverReceived = new LinkedBlockingQueue<>();
        BlockingQueue<YoRealtimeOutput> outputs = new LinkedBlockingQueue<>();

        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().withWebSocketUpgrade(new WebSocketListener() {
                @Override
                public void onOpen(@NonNull WebSocket webSocket, @NonNull Response response) {
                    webSocket.send("{\"type\":\"session.created\",\"session\":{\"id\":\"s_qwen_manual_img\"}}");
                }

                @Override
                public void onMessage(@NonNull WebSocket webSocket, @NonNull String text) {
                    try {
                        JSONObject json = new JSONObject(text);
                        serverReceived.add(json);
                        if ("session.update".equals(json.optString("type"))) {
                            webSocket.send("{\"type\":\"session.updated\"}");
                        }
                    } catch (Exception ignored) {
                    }
                }

                @Override
                public void onClosing(@NonNull WebSocket webSocket, int code, @NonNull String reason) {
                    webSocket.close(code, reason);
                }
            }));
            server.start();

            YoRealtimeConfig config = YoRealtimeConfig.builder()
                    .baseUrl(server.url("/").toString())
                    .apiKey("sk-qwen")
                    .model("qwen3.8-omni-flash-realtime")
                    .dialect(YoRealtimeDialect.QWEN)
                    .turnDetection(new YoRealtimeTurnDetection.Disabled())
                    .build();

            try (YoRealtime.Connection conn = YoRealtime.open(config, outputs::add)) {
                assertInstanceOf(YoRealtimeOutput.Opened.class, outputs.poll(3, TimeUnit.SECONDS));
                assertEquals("session.update", serverReceived.poll(3, TimeUnit.SECONDS).getString("type"));

                // Manual commit mode: tool image followed by ToolOutput must emit primer -> image -> commit -> tool_output
                conn.send(new YoRealtimeInput.Image(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xD9}, "image/jpeg"));
                conn.send(new YoRealtimeInput.ToolOutput("call_img_1", "{\"ok\":true}"));

                JSONObject primer = serverReceived.poll(3, TimeUnit.SECONDS);
                JSONObject image = serverReceived.poll(3, TimeUnit.SECONDS);
                JSONObject commit = serverReceived.poll(3, TimeUnit.SECONDS);
                JSONObject toolOut = serverReceived.poll(3, TimeUnit.SECONDS);
                assertNotNull(primer);
                assertNotNull(image);
                assertNotNull(commit);
                assertNotNull(toolOut);
                assertEquals("input_audio_buffer.append", primer.getString("type"));
                assertEquals("input_image_buffer.append", image.getString("type"));
                assertEquals("input_audio_buffer.commit", commit.getString("type"));
                assertEquals("conversation.item.create", toolOut.getString("type"));

                // Because audioPendingSinceCommit was reset by commit, a later turn_detection update needs no clear
                conn.send(new YoRealtimeInput.UpdateSession(
                        YoRealtimeTurnDetection.Qwen.serverVad(), null, null, null));
                JSONObject nextUpdate = serverReceived.poll(3, TimeUnit.SECONDS);
                assertNotNull(nextUpdate);
                assertEquals("session.update", nextUpdate.getString("type"));
                assertTrue(nextUpdate.getJSONObject("session").has("turn_detection"));
            }
        }
    }

    @Test
    public void geminiLiveResetsToolOutputFlagOnSubsequentUserInputAfterStaySilent() throws Exception {
        BlockingQueue<JSONObject> serverReceived = new LinkedBlockingQueue<>();
        BlockingQueue<YoRealtimeOutput> outputs = new LinkedBlockingQueue<>();
        WebSocket[] serverSocket = new WebSocket[1];

        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().withWebSocketUpgrade(new WebSocketListener() {
                @Override
                public void onOpen(@NonNull WebSocket webSocket, @NonNull Response response) {
                    serverSocket[0] = webSocket;
                }

                @Override
                public void onMessage(@NonNull WebSocket webSocket, @NonNull String text) {
                    try {
                        JSONObject json = new JSONObject(text);
                        serverReceived.add(json);
                        if (json.has("setup")) {
                            webSocket.send("{\"setupComplete\":{}}");
                        }
                    } catch (Exception ignored) {
                    }
                }

                @Override
                public void onClosing(@NonNull WebSocket webSocket, int code, @NonNull String reason) {
                    webSocket.close(code, reason);
                }
            }));
            server.start();

            YoRealtimeConfig config = YoRealtimeConfig.builder()
                    .baseUrl(server.url("/").toString())
                    .apiKey("AIzaTestKey")
                    .model("gemini-2.5-flash-native-audio-preview")
                    .dialect(YoRealtimeDialect.GEMINI_LIVE)
                    .turnDetection(new YoRealtimeTurnDetection.Disabled())
                    .build();

            try (YoRealtime.Connection conn = YoRealtime.open(config, outputs::add)) {
                JSONObject setup = serverReceived.poll(3, TimeUnit.SECONDS);
                assertNotNull(setup);
                assertTrue(setup.has("setup"));
                assertInstanceOf(YoRealtimeOutput.Opened.class, outputs.poll(3, TimeUnit.SECONDS));

                // StaySilent scenario: ToolOutput sent while no responseInProgress (no CreateResponse sent)
                conn.send(new YoRealtimeInput.ToolOutput("call_silent", "{\"silent\":true}"));
                JSONObject toolResp = serverReceived.poll(3, TimeUnit.SECONDS);
                assertNotNull(toolResp);
                assertTrue(toolResp.has("toolResponse"));

                // Subsequent user audio + Commit resets toolOutputSentSinceResponse so CreateResponse is NOT dropped
                conn.send(new YoRealtimeInput.Audio(new byte[]{1, 2, 3, 4}));
                conn.send(new YoRealtimeInput.Commit());
                conn.send(new YoRealtimeInput.CreateResponse());

                boolean sawTurnCompleteClientContent = false;
                for (int i = 0; i < 5; i++) {
                    JSONObject frame = serverReceived.poll(500, TimeUnit.MILLISECONDS);
                    if (frame == null) {
                        break;
                    }
                    if (frame.has("clientContent")
                            && frame.getJSONObject("clientContent").optBoolean("turnComplete", false)) {
                        sawTurnCompleteClientContent = true;
                        break;
                    }
                }
                assertTrue("GEMINI_LIVE must not drop user CreateResponse after StaySilent + Commit",
                        sawTurnCompleteClientContent);

                // Also verify TextMessage resets toolOutputSentSinceResponse
                conn.send(new YoRealtimeInput.ToolOutput("call_silent_2", "{\"silent\":true}"));
                assertNotNull(serverReceived.poll(3, TimeUnit.SECONDS));
                conn.send(new YoRealtimeInput.TextMessage("user", "Are you there?"));
                JSONObject textFrame = serverReceived.poll(3, TimeUnit.SECONDS);
                assertNotNull(textFrame);
                assertTrue(textFrame.has("clientContent"));
                conn.send(new YoRealtimeInput.CreateResponse());
                JSONObject followCreate = serverReceived.poll(3, TimeUnit.SECONDS);
                assertNotNull("GEMINI_LIVE must not drop CreateResponse after TextMessage", followCreate);
                assertTrue(followCreate.has("clientContent"));
                assertNotNull(serverSocket[0]);
            }
        }
    }

    private static <T> T assertInstanceOf(Class<T> type, Object value) {
        assertTrue("expected " + type.getSimpleName() + " but got "
                + (value == null ? "null" : value.getClass().getSimpleName()),
                type.isInstance(value));
        return type.cast(value);
    }
}
