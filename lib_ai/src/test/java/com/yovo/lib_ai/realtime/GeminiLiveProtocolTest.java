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
        assertTrue(toolAction instanceof RealtimeWireProtocol.InboundAction.EmitAll);
        List<RealtimeWireProtocol.InboundAction.Emit> toolEv =
                ((RealtimeWireProtocol.InboundAction.EmitAll) toolAction).events();
        assertEquals(2, toolEv.size());
        assertTrue(toolEv.get(0).output() instanceof YoRealtimeOutput.ResponseCreated);
        YoRealtimeOutput.ToolCall call = (YoRealtimeOutput.ToolCall) toolEv.get(1).output();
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
        assertEquals(6, events.size());
        assertTrue(events.get(0).output() instanceof YoRealtimeOutput.UserTranscript);
        assertEquals("hello gemini", ((YoRealtimeOutput.UserTranscript) events.get(0).output()).transcript());
        assertTrue(events.get(1).output() instanceof YoRealtimeOutput.ResponseCreated);
        assertTrue(events.get(2).output() instanceof YoRealtimeOutput.AssistantAudio);
        assertArrayEquals(new byte[]{5, 6, 7, 8},
                ((YoRealtimeOutput.AssistantAudio) events.get(2).output()).pcm16());
        assertTrue(events.get(3).output() instanceof YoRealtimeOutput.AssistantText);
        assertTrue(events.get(4).output() instanceof YoRealtimeOutput.AssistantText);
        assertTrue(events.get(5).output() instanceof YoRealtimeOutput.ResponseDone);
        YoRealtimeOutput.ResponseDone done = (YoRealtimeOutput.ResponseDone) events.get(5).output();
        assertEquals(32, done.usage().totalTokens());
    }

    @Test
    public void isolatesToolCallStatePerSessionAndHandlesCancellationAndReset() throws Exception {
        YoRealtimeConfig config = YoRealtimeConfig.builder()
                .baseUrl("https://generativelanguage.googleapis.com")
                .apiKey("AIza-live")
                .model("gemini-2.5-flash-native-audio-preview")
                .build();
        RealtimeWireProtocol sessionA = YoRealtimeDialect.GEMINI_LIVE.createProtocol();
        RealtimeWireProtocol sessionB = YoRealtimeDialect.GEMINI_LIVE.createProtocol();

        assertTrue(sessionA != sessionB);
        sessionA.onTextFrame(
                "{\"toolCall\":{\"functionCalls\":["
                        + "{\"id\":\"c1\",\"name\":\"alpha\",\"args\":{}},"
                        + "{\"id\":\"c2\",\"name\":\"beta\",\"args\":{}}"
                        + "]}}",
                config);

        // Session B must not observe session A's toolCallNames mapping
        JSONObject bResp = sessionB.encodeInput(new YoRealtimeInput.ToolOutput("c1", "{}"), config);
        assertEquals("c1", bResp.getJSONObject("toolResponse")
                .getJSONArray("functionResponses").getJSONObject(0).getString("name"));

        // toolCallCancellation removes only cancelled IDs
        RealtimeWireProtocol.InboundAction cancel = sessionA.onTextFrame(
                "{\"toolCallCancellation\":{\"ids\":[\"c1\"]}}", config);
        assertEquals(RealtimeWireProtocol.InboundAction.Ignore.INSTANCE, cancel);

        JSONObject cancelledResp = sessionA.encodeInput(new YoRealtimeInput.ToolOutput("c1", "{}"), config);
        assertEquals("c1", cancelledResp.getJSONObject("toolResponse")
                .getJSONArray("functionResponses").getJSONObject(0).getString("name"));

        JSONObject activeResp = sessionA.encodeInput(new YoRealtimeInput.ToolOutput("c2", "{}"), config);
        assertEquals("beta", activeResp.getJSONObject("toolResponse")
                .getJSONArray("functionResponses").getJSONObject(0).getString("name"));

        // reset() clears remaining tool call state
        sessionA.onTextFrame(
                "{\"toolCall\":{\"functionCalls\":[{\"id\":\"c3\",\"name\":\"gamma\",\"args\":{}}]}}",
                config);
        sessionA.reset();
        JSONObject afterReset = sessionA.encodeInput(new YoRealtimeInput.ToolOutput("c3", "{}"), config);
        assertEquals("c3", afterReset.getJSONObject("toolResponse")
                .getJSONArray("functionResponses").getJSONObject(0).getString("name"));
    }

    @Test
    public void manualVadPrependsActivityStartUntilCommitInterruptOrReset() throws Exception {
        YoRealtimeConfig config = YoRealtimeConfig.builder()
                .baseUrl("https://generativelanguage.googleapis.com")
                .apiKey("AIza-live")
                .model("gemini-2.5-flash-native-audio-preview")
                .turnDetection(new YoRealtimeTurnDetection.Disabled())
                .build();
        GeminiLiveProtocol protocol = new GeminiLiveProtocol();

        List<JSONObject> first = protocol.encodeInputs(new YoRealtimeInput.Audio(new byte[]{1, 2, 3, 4}), config);
        assertEquals(2, first.size());
        assertTrue(first.get(0).getJSONObject("realtimeInput").has("activityStart"));
        assertTrue(first.get(1).getJSONObject("realtimeInput").has("audio"));

        List<JSONObject> second = protocol.encodeInputs(new YoRealtimeInput.Audio(new byte[]{5, 6, 7, 8}), config);
        assertEquals(1, second.size());
        assertTrue(second.get(0).getJSONObject("realtimeInput").has("audio"));

        List<JSONObject> commit = protocol.encodeInputs(new YoRealtimeInput.Commit(), config);
        assertEquals(1, commit.size());
        assertTrue(commit.get(0).getJSONObject("realtimeInput").has("activityEnd"));

        List<JSONObject> afterCommit = protocol.encodeInputs(new YoRealtimeInput.Audio(new byte[]{9, 10}), config);
        assertEquals(2, afterCommit.size());
        assertTrue(afterCommit.get(0).getJSONObject("realtimeInput").has("activityStart"));

        // interrupted resets manual activity gate
        protocol.onTextFrame("{\"serverContent\":{\"interrupted\":true}}", config);
        List<JSONObject> afterInterrupt = protocol.encodeInputs(new YoRealtimeInput.Audio(new byte[]{1, 2}), config);
        assertEquals(2, afterInterrupt.size());
        assertTrue(afterInterrupt.get(0).getJSONObject("realtimeInput").has("activityStart"));

        // reset() resets manual activity gate
        protocol.reset();
        List<JSONObject> afterReset = protocol.encodeInputs(new YoRealtimeInput.Audio(new byte[]{3, 4}), config);
        assertEquals(2, afterReset.size());
        assertTrue(afterReset.get(0).getJSONObject("realtimeInput").has("activityStart"));
    }

    @Test
    public void handlesInputTranscriptionWithoutFinishedFlagAndEmitsResponseCreatedPerTurn() throws Exception {
        YoRealtimeConfig config = YoRealtimeConfig.builder()
                .baseUrl("https://generativelanguage.googleapis.com")
                .apiKey("AIza-live")
                .model("gemini-2.5-flash-native-audio-preview")
                .build();
        GeminiLiveProtocol protocol = new GeminiLiveProtocol();

        // Missing finished flag must emit interim delta, NOT final UserTranscript
        RealtimeWireProtocol.InboundAction chunk1 = protocol.onTextFrame(
                "{\"serverContent\":{\"inputTranscription\":{\"text\":\"hello \"}}}", config);
        assertTrue(chunk1 instanceof RealtimeWireProtocol.InboundAction.Emit);
        YoRealtimeOutput out1 = ((RealtimeWireProtocol.InboundAction.Emit) chunk1).output();
        assertTrue(out1 instanceof YoRealtimeOutput.UserTranscriptDelta);
        assertEquals("hello ", ((YoRealtimeOutput.UserTranscriptDelta) out1).delta());

        // Explicit finished=false keeps buffering and emits delta
        RealtimeWireProtocol.InboundAction chunk2 = protocol.onTextFrame(
                "{\"serverContent\":{\"inputTranscription\":{\"text\":\"world\",\"finished\":false}}}", config);
        assertTrue(chunk2 instanceof RealtimeWireProtocol.InboundAction.Emit);
        assertTrue(((RealtimeWireProtocol.InboundAction.Emit) chunk2).output()
                instanceof YoRealtimeOutput.UserTranscriptDelta);

        // Turn boundary (modelTurn) flushes buffered user transcript BEFORE ResponseCreated and text
        RealtimeWireProtocol.InboundAction model1 = protocol.onTextFrame(
                "{\"serverContent\":{\"modelTurn\":{\"parts\":[{\"text\":\"Hi\"}]}}}", config);
        assertTrue(model1 instanceof RealtimeWireProtocol.InboundAction.EmitAll);
        List<RealtimeWireProtocol.InboundAction.Emit> ev1 =
                ((RealtimeWireProtocol.InboundAction.EmitAll) model1).events();
        assertEquals(3, ev1.size());
        assertEquals("hello world", ((YoRealtimeOutput.UserTranscript) ev1.get(0).output()).transcript());
        assertTrue(ev1.get(1).output() instanceof YoRealtimeOutput.ResponseCreated);
        assertEquals("Hi", ((YoRealtimeOutput.AssistantText) ev1.get(2).output()).delta());

        // Subsequent modelTurn chunk in same active turn must NOT duplicate ResponseCreated
        RealtimeWireProtocol.InboundAction model2 = protocol.onTextFrame(
                "{\"serverContent\":{\"modelTurn\":{\"parts\":[{\"text\":\"!\"}]}}}", config);
        assertTrue(model2 instanceof RealtimeWireProtocol.InboundAction.Emit);
        assertTrue(((RealtimeWireProtocol.InboundAction.Emit) model2).output()
                instanceof YoRealtimeOutput.AssistantText);

        // turnComplete closes active turn so next model turn emits a fresh ResponseCreated
        protocol.onTextFrame("{\"serverContent\":{\"turnComplete\":true}}", config);
        RealtimeWireProtocol.InboundAction nextTurn = protocol.onTextFrame(
                "{\"serverContent\":{\"inputTranscription\":{\"text\":\"again\"},\"generationComplete\":true}}",
                config);
        assertTrue(nextTurn instanceof RealtimeWireProtocol.InboundAction.EmitAll);
        List<RealtimeWireProtocol.InboundAction.Emit> nextEv =
                ((RealtimeWireProtocol.InboundAction.EmitAll) nextTurn).events();
        assertEquals(2, nextEv.size());
        assertTrue(nextEv.get(0).output() instanceof YoRealtimeOutput.UserTranscriptDelta);
        assertEquals("again", ((YoRealtimeOutput.UserTranscript) nextEv.get(1).output()).transcript());

        // ToolCall starts a new model turn with ResponseCreated before ToolCall
        RealtimeWireProtocol.InboundAction toolAction = protocol.onTextFrame(
                "{\"toolCall\":{\"functionCalls\":[{\"id\":\"tc_1\",\"name\":\"ping\",\"args\":{}}]}}", config);
        assertTrue(toolAction instanceof RealtimeWireProtocol.InboundAction.EmitAll);
        List<RealtimeWireProtocol.InboundAction.Emit> toolEv =
                ((RealtimeWireProtocol.InboundAction.EmitAll) toolAction).events();
        assertEquals(2, toolEv.size());
        assertTrue(toolEv.get(0).output() instanceof YoRealtimeOutput.ResponseCreated);
        assertTrue(toolEv.get(1).output() instanceof YoRealtimeOutput.ToolCall);

        // Explicit finished=true merges any buffered chunks cleanly
        protocol.onTextFrame("{\"serverContent\":{\"inputTranscription\":{\"text\":\"hi \"}}}", config);
        RealtimeWireProtocol.InboundAction doneInput = protocol.onTextFrame(
                "{\"serverContent\":{\"inputTranscription\":{\"text\":\"there\",\"finished\":true}}}", config);
        assertTrue(doneInput instanceof RealtimeWireProtocol.InboundAction.Emit);
        assertEquals("hi there",
                ((YoRealtimeOutput.UserTranscript) ((RealtimeWireProtocol.InboundAction.Emit) doneInput).output())
                        .transcript());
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
