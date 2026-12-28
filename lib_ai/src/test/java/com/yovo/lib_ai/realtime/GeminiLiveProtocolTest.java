package com.yovo.lib_ai.realtime;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.List;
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
 * {@link GeminiLiveProtocol} 与 {@link YoRealtimeDialect#GEMINI_LIVE} 单元测试：
 * 覆盖方言推断、端点拼装、含 {@code resumptionHandle} 的 {@code setup}、{@code setupComplete} 音频放行闸门、
 * {@code realtimeInput}（音频+视频帧）、{@code clientContent}、{@code toolCall}/{@code toolResponse}、
 * {@code sessionResumptionUpdate}、{@code goAway} 与 {@code serverContent} 解码。
 */
public final class GeminiLiveProtocolTest {

    @Test
    public void infersGeminiLiveDialectAndDefaultCapabilities() {
        assertEquals(YoRealtimeDialect.GEMINI_LIVE,
                YoRealtimeDialect.infer("https://generativelanguage.googleapis.com", "any-model"));
        assertEquals(YoRealtimeDialect.GEMINI_LIVE,
                YoRealtimeDialect.infer("https://proxy.example.com", "gemini-2.5-flash-native-audio-preview"));
        assertEquals(16_000, YoRealtimeDialect.GEMINI_LIVE.defaultInputSampleRateHz());
        assertTrue(YoRealtimeDialect.GEMINI_LIVE.holdsAudioUntilConfigured());
        assertTrue(YoRealtimeDialect.GEMINI_LIVE.supportsTools());
        assertTrue(YoRealtimeDialect.GEMINI_LIVE.supportsImageInput());
        assertTrue(YoRealtimeDialect.GEMINI_LIVE.supportsTextInjection());
        assertTrue(YoRealtimeDialect.GEMINI_LIVE.supportsManualTurnControl());

        YoRealtimeCapabilities caps = YoRealtimeCapabilities.resolve(
                "https://generativelanguage.googleapis.com", "gemini-2.5-flash-native-audio-preview");
        assertTrue(caps.isFullFeatured());
        assertEquals(YoRealtimeDialect.GEMINI_LIVE, caps.dialect());
    }

    @Test
    public void encodesSetupWithResumptionHandleAndTools() throws Exception {
        YoRealtimeConfig config = YoRealtimeConfig.builder()
                .baseUrl("https://generativelanguage.googleapis.com")
                .apiKey("AIza-live-key")
                .model("gemini-2.5-flash-native-audio-preview")
                .instructions("You are an earbud voice assistant.")
                .voice("Puck")
                .resumptionHandle("resume-handle-001")
                .tools(List.of(YoRealtimeTool.function(
                        "set_volume", "Adjust volume",
                        new JSONObject().put("type", "OBJECT"))))
                .build();

        GeminiLiveProtocol protocol = new GeminiLiveProtocol();
        String wsUrl = protocol.webSocketUrl(config);
        assertEquals(
                "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=AIza-live-key",
                wsUrl);
        assertEquals("AIza-live-key", protocol.handshakeHeaders(config).get("x-goog-api-key"));
        assertEquals("wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=***",
                RealtimeWireCodec.redactUrl(wsUrl));

        List<JSONObject> openFrames = protocol.onTransportOpen(config);
        assertEquals(1, openFrames.size());
        JSONObject setup = openFrames.get(0).getJSONObject("setup");
        assertEquals("models/gemini-2.5-flash-native-audio-preview", setup.getString("model"));
        assertEquals("You are an earbud voice assistant.",
                setup.getJSONObject("systemInstruction").getJSONArray("parts").getJSONObject(0).getString("text"));
        assertEquals("Puck", setup.getJSONObject("generationConfig")
                .getJSONObject("speechConfig")
                .getJSONObject("voiceConfig")
                .getJSONObject("prebuiltVoiceConfig")
                .getString("voiceName"));
        assertEquals("resume-handle-001", setup.getJSONObject("sessionResumption").getString("handle"));
        assertEquals("set_volume", setup.getJSONArray("tools").getJSONObject(0)
                .getJSONArray("functionDeclarations").getJSONObject(0).getString("name"));
    }

    @Test
    public void encodesRealtimeInputClientContentAndToolResponse() throws Exception {
        YoRealtimeConfig config = YoRealtimeConfig.builder()
                .baseUrl("https://generativelanguage.googleapis.com")
                .apiKey("AIza-live")
                .model("gemini-2.5-flash-native-audio-preview")
                .build();
        GeminiLiveProtocol protocol = new GeminiLiveProtocol();

        // Register a toolCall first so toolResponse carries matching function name
        RealtimeWireProtocol.InboundAction toolAction = protocol.onTextFrame(
                "{\"toolCall\":{\"functionCalls\":[{\"id\":\"call_7\",\"name\":\"get_time\",\"args\":{\"tz\":\"UTC\"}}]}}",
                config);
        assertTrue(toolAction instanceof RealtimeWireProtocol.InboundAction.Emit);
        YoRealtimeOutput.ToolCall call = (YoRealtimeOutput.ToolCall)
                ((RealtimeWireProtocol.InboundAction.Emit) toolAction).output();
        assertEquals("call_7", call.callId());
        assertEquals("get_time", call.name());
        assertEquals("{\"tz\":\"UTC\"}", call.arguments());

        JSONObject audioFrame = protocol.encodeInput(new YoRealtimeInput.Audio(new byte[]{1, 2, 3, 4}), config);
        assertNotNull(audioFrame);
        JSONObject audioObj = audioFrame.getJSONObject("realtimeInput").getJSONObject("audio");
        assertEquals("audio/pcm;rate=16000", audioObj.getString("mimeType"));
        assertArrayEquals(new byte[]{1, 2, 3, 4}, RealtimeWireCodec.unbase64(audioObj.getString("data")));

        JSONObject imageFrame = protocol.encodeInput(new YoRealtimeInput.Image(new byte[]{9, 8, 7}, "image/jpeg"), config);
        assertNotNull(imageFrame);
        JSONObject videoObj = imageFrame.getJSONObject("realtimeInput").getJSONObject("video");
        assertEquals("image/jpeg", videoObj.getString("mimeType"));

        JSONObject textFrame = protocol.encodeInput(new YoRealtimeInput.TextMessage("user", "Describe this"), config);
        assertNotNull(textFrame);
        JSONObject clientContent = textFrame.getJSONObject("clientContent");
        assertTrue(clientContent.getBoolean("turnComplete"));
        assertEquals("Describe this", clientContent.getJSONArray("turns").getJSONObject(0)
                .getJSONArray("parts").getJSONObject(0).getString("text"));

        JSONObject toolRespFrame = protocol.encodeInput(
                new YoRealtimeInput.ToolOutput("call_7", "{\"time\":\"12:00\"}"), config);
        assertNotNull(toolRespFrame);
        JSONArray fnResponses = toolRespFrame.getJSONObject("toolResponse").getJSONArray("functionResponses");
        assertEquals("call_7", fnResponses.getJSONObject(0).getString("id"));
        assertEquals("get_time", fnResponses.getJSONObject(0).getString("name"));
        assertEquals("12:00", fnResponses.getJSONObject(0).getJSONObject("response").getString("time"));
    }

    @Test
    public void decodesServerContentResumptionUpdateAndGoAway() throws Exception {
        YoRealtimeConfig config = YoRealtimeConfig.builder()
                .baseUrl("https://generativelanguage.googleapis.com")
                .apiKey("AIza-live")
                .model("gemini-2.5-flash-native-audio-preview")
                .build();
        GeminiLiveProtocol protocol = new GeminiLiveProtocol();

        RealtimeWireProtocol.InboundAction setupComplete =
                protocol.onTextFrame("{\"setupComplete\":{}}", config);
        assertTrue(setupComplete instanceof RealtimeWireProtocol.InboundAction.Handshake);
        RealtimeWireProtocol.InboundAction.Handshake hs =
                (RealtimeWireProtocol.InboundAction.Handshake) setupComplete;
        assertTrue(hs.markReady());
        assertTrue(hs.emitOpened());

        RealtimeWireProtocol.InboundAction resumption = protocol.onTextFrame(
                "{\"sessionResumptionUpdate\":{\"newHandle\":\"h_next_99\",\"resumable\":true}}", config);
        assertTrue(resumption instanceof RealtimeWireProtocol.InboundAction.Emit);
        YoRealtimeOutput.ResumptionHandleUpdated handleEvent = (YoRealtimeOutput.ResumptionHandleUpdated)
                ((RealtimeWireProtocol.InboundAction.Emit) resumption).output();
        assertEquals("h_next_99", handleEvent.handle());
        assertTrue(handleEvent.resumable());

        RealtimeWireProtocol.InboundAction goAwayAction = protocol.onTextFrame(
                "{\"goAway\":{\"timeLeft\":\"30.5s\"}}", config);
        assertTrue(goAwayAction instanceof RealtimeWireProtocol.InboundAction.Emit);
        YoRealtimeOutput.GoAway goAway = (YoRealtimeOutput.GoAway)
                ((RealtimeWireProtocol.InboundAction.Emit) goAwayAction).output();
        assertEquals(30_500L, goAway.timeLeftMs());

        String pcmB64 = RealtimeWireCodec.base64(new byte[]{5, 6, 7, 8});
        String serverContentFrame = "{"
                + "\"serverContent\":{"
                + "  \"inputTranscription\":{\"text\":\"hello gemini\",\"finished\":true},"
                + "  \"modelTurn\":{\"parts\":["
                + "    {\"inlineData\":{\"mimeType\":\"audio/pcm;rate=24000\",\"data\":\"" + pcmB64 + "\"}},"
                + "    {\"text\":\"Hi there\"}"
                + "  ]},"
                + "  \"outputTranscription\":{\"text\":\"Hi there\"},"
                + "  \"turnComplete\":true"
                + "},"
                + "\"usageMetadata\":{\"promptTokenCount\":20,\"responseTokenCount\":12,\"totalTokenCount\":32}"
                + "}";
        RealtimeWireProtocol.InboundAction contentAction = protocol.onTextFrame(serverContentFrame, config);
        assertTrue(contentAction instanceof RealtimeWireProtocol.InboundAction.EmitAll);
        List<RealtimeWireProtocol.InboundAction.Emit> events =
                ((RealtimeWireProtocol.InboundAction.EmitAll) contentAction).events();
        assertEquals(5, events.size());
        assertTrue(events.get(0).output() instanceof YoRealtimeOutput.UserTranscript);
        assertEquals("hello gemini", ((YoRealtimeOutput.UserTranscript) events.get(0).output()).transcript());
        assertTrue(events.get(1).output() instanceof YoRealtimeOutput.AssistantAudio);
        assertArrayEquals(new byte[]{5, 6, 7, 8},
                ((YoRealtimeOutput.AssistantAudio) events.get(1).output()).pcm16());
        assertTrue(events.get(2).output() instanceof YoRealtimeOutput.AssistantText);
        assertTrue(events.get(4).output() instanceof YoRealtimeOutput.ResponseDone);
        YoRealtimeOutput.ResponseDone done = (YoRealtimeOutput.ResponseDone) events.get(4).output();
        assertEquals(32, done.usage().totalTokens());
    }

    @Test
    public void websocketLinkHoldsAudioUntilSetupCompleteAndEmitsGoAway() throws Exception {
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
                            webSocket.send("{\"setupComplete\":{}}");
                            webSocket.send("{\"sessionResumptionUpdate\":{\"newHandle\":\"h_ws_1\",\"resumable\":true}}");
                            webSocket.send("{\"goAway\":{\"timeLeft\":\"15s\"}}");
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
                    .apiKey("AIza-ws-key")
                    .model("gemini-2.5-flash-native-audio-preview")
                    .dialect(YoRealtimeDialect.GEMINI_LIVE)
                    .resumptionHandle("prev-handle")
                    .build();

            try (YoRealtime.Connection conn = YoRealtime.open(config, outputs::add)) {
                // Send audio before setupComplete arrives: must be buffered and flushed after setup
                conn.send(new YoRealtimeInput.Audio(new byte[]{11, 22, 33, 44}));

                RecordedRequest upgrade = server.takeRequest(3, TimeUnit.SECONDS);
                assertNotNull(upgrade);
                assertTrue(upgrade.getPath().contains("BidiGenerateContent"));
                assertEquals("AIza-ws-key", upgrade.getHeader("x-goog-api-key"));

                JSONObject first = serverReceived.poll(3, TimeUnit.SECONDS);
                assertNotNull(first);
                assertTrue("setup frame must arrive before audio", first.has("setup"));
                assertEquals("prev-handle",
                        first.getJSONObject("setup").getJSONObject("sessionResumption").getString("handle"));

                JSONObject second = serverReceived.poll(3, TimeUnit.SECONDS);
                assertNotNull(second);
                assertTrue("buffered audio flushed after setupComplete", second.has("realtimeInput"));

                YoRealtimeOutput firstOut = outputs.poll(3, TimeUnit.SECONDS);
                assertTrue(firstOut instanceof YoRealtimeOutput.Opened);
                YoRealtimeOutput.Opened opened = (YoRealtimeOutput.Opened) firstOut;
                assertEquals(16_000, opened.inputSampleRateHz());
                assertEquals(24_000, opened.outputSampleRateHz());

                YoRealtimeOutput secondOut = outputs.poll(3, TimeUnit.SECONDS);
                assertTrue(secondOut instanceof YoRealtimeOutput.ResumptionHandleUpdated);
                assertEquals("h_ws_1", ((YoRealtimeOutput.ResumptionHandleUpdated) secondOut).handle());

                YoRealtimeOutput thirdOut = outputs.poll(3, TimeUnit.SECONDS);
                assertTrue(thirdOut instanceof YoRealtimeOutput.GoAway);
                assertEquals(15_000L, ((YoRealtimeOutput.GoAway) thirdOut).timeLeftMs());
            }
        }
    }
}
