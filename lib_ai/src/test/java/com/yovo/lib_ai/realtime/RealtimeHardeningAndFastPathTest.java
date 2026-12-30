package com.yovo.lib_ai.realtime;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;

import com.yovo.lib_ai.error.YoAiErrorKind;
import com.yovo.lib_ai.error.YoAiErrors;
import com.yovo.lib_ai.error.YoAiHttpException;

import org.json.JSONObject;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okio.ByteString;

public final class RealtimeHardeningAndFastPathTest {

    @Test
    public void geminiLiveHandlesBinaryWebSocketFramesEndToEnd() throws Exception {
        BlockingQueue<JSONObject> serverReceived = new LinkedBlockingQueue<>();
        BlockingQueue<YoRealtimeOutput> outputs = new LinkedBlockingQueue<>();

        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().withWebSocketUpgrade(new WebSocketListener() {
                @Override
                public void onMessage(@NonNull WebSocket webSocket, @NonNull String text) {
                    try {
                        JSONObject json = new JSONObject(text);
                        serverReceived.add(json);
                        if (json.has("setup")) {
                            // Gemini Live sends JSON over binary WebSocket frames in production
                            webSocket.send(ByteString.encodeUtf8("{\"setupComplete\":{}}"));
                            String audioB64 = Base64.getEncoder().encodeToString(new byte[]{9, 8, 7, 6});
                            webSocket.send(ByteString.encodeUtf8(
                                    "{\"serverContent\":{\"modelTurn\":{\"parts\":["
                                            + "{\"inlineData\":{\"mimeType\":\"audio/pcm;rate=24000\",\"data\":\""
                                            + audioB64 + "\"}}"
                                            + "]},\"outputTranscription\":{\"text\":\"收到\"},\"turnComplete\":true}}"));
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
                    .apiKey("AIzaSyTest1234567890abcdefghijk")
                    .model("gemini-2.5-flash-native-audio-preview")
                    .dialect(YoRealtimeDialect.GEMINI_LIVE)
                    .build();

            try (YoRealtime.Connection conn = YoRealtime.open(config, outputs::add)) {
                JSONObject setup = serverReceived.poll(3, TimeUnit.SECONDS);
                assertNotNull(setup);
                assertTrue(setup.has("setup"));

                YoRealtimeOutput opened = outputs.poll(3, TimeUnit.SECONDS);
                assertTrue(opened instanceof YoRealtimeOutput.Opened);
                YoRealtimeOutput created = outputs.poll(3, TimeUnit.SECONDS);
                assertTrue(created instanceof YoRealtimeOutput.ResponseCreated);
                YoRealtimeOutput audio = outputs.poll(3, TimeUnit.SECONDS);
                assertTrue(audio instanceof YoRealtimeOutput.AssistantAudio);
                assertArrayEquals(new byte[]{9, 8, 7, 6}, ((YoRealtimeOutput.AssistantAudio) audio).pcm16());
                YoRealtimeOutput text = outputs.poll(3, TimeUnit.SECONDS);
                assertTrue(text instanceof YoRealtimeOutput.AssistantText);
                assertEquals("收到", ((YoRealtimeOutput.AssistantText) text).delta());
                YoRealtimeOutput done = outputs.poll(3, TimeUnit.SECONDS);
                assertTrue(done instanceof YoRealtimeOutput.ResponseDone);
            }
        }
    }

    @Test
    public void base64FastPathAndZeroJsonObjectAudioFramesMatchProtocolSchema() throws Exception {
        byte[] pcm = new byte[640];
        for (int i = 0; i < pcm.length; i++) {
            pcm[i] = (byte) (i * 17 + 3);
        }
        String expectedB64 = Base64.getEncoder().encodeToString(pcm);

        StringBuilder sb = new StringBuilder("prefix:");
        RealtimeWireCodec.encodeInto(pcm, sb);
        assertEquals("prefix:" + expectedB64, sb.toString());
        assertArrayEquals(pcm, RealtimeWireCodec.unbase64(" \t" + expectedB64 + "\r\n "));

        // BaseRealtimeProtocol (OpenAI GA / Beta / Qwen)
        YoRealtimeConfig gaCfg = YoRealtimeConfig.builder()
                .baseUrl("https://api.openai.com")
                .apiKey("sk-test")
                .model("gpt-realtime")
                .build();
        String gaFast = OpenAiRealtimeGaProtocol.INSTANCE.encodeAudioFrame(pcm, gaCfg);
        assertNotNull(gaFast);
        JSONObject gaJson = new JSONObject(gaFast);
        assertEquals("input_audio_buffer.append", gaJson.getString("type"));
        assertEquals(expectedB64, gaJson.getString("audio"));

        // OpenAiLiveProtocol
        YoRealtimeConfig liveCfg = YoRealtimeConfig.builder()
                .baseUrl("https://api.openai.com")
                .apiKey("sk-live")
                .model("gpt-live-1.1")
                .build();
        String liveFast = OpenAiLiveProtocol.INSTANCE.encodeAudioFrame(pcm, liveCfg);
        assertNotNull(liveFast);
        JSONObject liveJson = new JSONObject(liveFast);
        assertEquals("session.input_audio.append", liveJson.getString("type"));
        assertEquals(expectedB64, liveJson.getString("audio"));

        // GeminiLiveProtocol (auto VAD -> fast path immediately)
        YoRealtimeConfig geminiAutoCfg = YoRealtimeConfig.builder()
                .baseUrl("https://generativelanguage.googleapis.com")
                .apiKey("AIzaSyTest1234567890abcdefghijk")
                .model("gemini-2.5-flash-native-audio-preview")
                .build();
        GeminiLiveProtocol geminiAuto = new GeminiLiveProtocol();
        String geminiFast = geminiAuto.encodeAudioFrame(pcm, geminiAutoCfg);
        assertNotNull(geminiFast);
        JSONObject geminiJson = new JSONObject(geminiFast);
        JSONObject audioObj = geminiJson.getJSONObject("realtimeInput").getJSONObject("audio");
        assertEquals("audio/pcm;rate=16000", audioObj.getString("mimeType"));
        assertEquals(expectedB64, audioObj.getString("data"));

        // GeminiLiveProtocol (manual VAD Disabled -> null for first frame to trigger activityStart, fast path after)
        YoRealtimeConfig geminiManualCfg = YoRealtimeConfig.builder()
                .baseUrl("https://generativelanguage.googleapis.com")
                .apiKey("AIzaSyTest1234567890abcdefghijk")
                .model("gemini-2.5-flash-native-audio-preview")
                .turnDetection(new YoRealtimeTurnDetection.Disabled())
                .build();
        GeminiLiveProtocol geminiManual = new GeminiLiveProtocol();
        assertNull(geminiManual.encodeAudioFrame(pcm, geminiManualCfg));
        assertEquals(2, geminiManual.encodeInputs(new YoRealtimeInput.Audio(pcm), geminiManualCfg).size());
        assertNotNull(geminiManual.encodeAudioFrame(pcm, geminiManualCfg));
    }

    @Test
    public void qwenRejectsOversizedImageCleanlyWithoutClosingWebSocket() throws Exception {
        BlockingQueue<JSONObject> serverReceived = new LinkedBlockingQueue<>();
        BlockingQueue<YoRealtimeOutput> outputs = new LinkedBlockingQueue<>();

        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().withWebSocketUpgrade(new WebSocketListener() {
                @Override
                public void onOpen(@NonNull WebSocket webSocket, @NonNull Response response) {
                    webSocket.send("{\"type\":\"session.created\",\"session\":{\"id\":\"s_budget\"}}");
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
                assertTrue(outputs.poll(3, TimeUnit.SECONDS) instanceof YoRealtimeOutput.Opened);
                assertEquals("session.update", serverReceived.poll(3, TimeUnit.SECONDS).getString("type"));

                // Send oversized image (> 180KB): must emit BAD_REQUEST Failed without sending over wire or closing WS
                byte[] oversized = new byte[YoRealtimeCapabilities.QWEN_MAX_IMAGE_BYTES + 1];
                conn.send(new YoRealtimeInput.Image(oversized, "image/jpeg"));

                YoRealtimeOutput failedOut = outputs.poll(3, TimeUnit.SECONDS);
                assertTrue(failedOut instanceof YoRealtimeOutput.Failed);
                assertEquals(YoAiErrorKind.BAD_REQUEST, ((YoRealtimeOutput.Failed) failedOut).kind());
                assertNull("Oversized image must not be transmitted on WebSocket",
                        serverReceived.poll(200, TimeUnit.MILLISECONDS));

                // Connection remains alive and can still send valid frames
                conn.send(new YoRealtimeInput.Audio(new byte[]{1, 2, 3, 4}));
                JSONObject audioFrame = serverReceived.poll(3, TimeUnit.SECONDS);
                assertNotNull(audioFrame);
                assertEquals("input_audio_buffer.append", audioFrame.getString("type"));
            }
        }
    }

    @Test
    public void errorTaxonomyAndQwenSessionPatchVoiceSync() throws Exception {
        // RealtimeWireCodec default unknown error must NOT be retryable SERVER
        YoAiErrorKind unknown = RealtimeWireCodec.errorKindOf("mystery_type", "e999", "unclassified issue");
        assertEquals(YoAiErrorKind.UNKNOWN, unknown);
        assertFalse(YoAiErrors.retryable(unknown));

        // YoAiErrors gates overloaded/unavailable to status >= 500 || status == 0 || status == 429
        assertEquals(YoAiErrorKind.BAD_REQUEST,
                YoAiErrors.kindOf(new YoAiHttpException("m", 400, null, "feature_unavailable", null)));
        assertEquals(YoAiErrorKind.NOT_FOUND,
                YoAiErrors.kindOf(new YoAiHttpException("m", 404, null, "model_unavailable", null)));
        assertEquals(YoAiErrorKind.OVERLOADED,
                YoAiErrors.kindOf(new YoAiHttpException("m", 503, null, "service_unavailable", null)));
        assertEquals(YoAiErrorKind.OVERLOADED,
                YoAiErrors.kindOf(new YoAiHttpException("m", 429, null, "overloaded_error", null)));
        assertEquals(YoAiErrorKind.OVERLOADED,
                YoAiErrors.kindOf(new YoAiHttpException("m", 529, null, null, null)));

        // QwenRealtimeProtocol.encodeSessionPatch syncs both session.voice and session.audio.output.voice
        JSONObject voicePatch = QwenRealtimeProtocol.INSTANCE.encodeInput(
                new YoRealtimeInput.UpdateSession(null, "Ethan", null, null));
        assertNotNull(voicePatch);
        JSONObject session = voicePatch.getJSONObject("session");
        assertEquals("Ethan", session.getString("voice"));
        assertEquals("Ethan", session.getJSONObject("audio").getJSONObject("output").getString("voice"));

        // GeminiLiveProtocol.onBinaryFrame empty payload is ignored cleanly
        YoRealtimeConfig geminiCfg = YoRealtimeConfig.builder()
                .baseUrl("https://generativelanguage.googleapis.com")
                .apiKey("AIzaSyTest1234567890abcdefghijk")
                .model("gemini-2.5-flash-native-audio-preview")
                .build();
        GeminiLiveProtocol proto = new GeminiLiveProtocol();
        assertTrue(proto.onBinaryFrame(new byte[0], geminiCfg) instanceof RealtimeWireProtocol.InboundAction.Ignore);
        assertTrue(proto.onBinaryFrame("{\"setupComplete\":{}}".getBytes(StandardCharsets.UTF_8), geminiCfg)
                instanceof RealtimeWireProtocol.InboundAction.Handshake);
    }
}
