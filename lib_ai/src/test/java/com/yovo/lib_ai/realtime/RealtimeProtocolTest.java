package com.yovo.lib_ai.realtime;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.yovo.lib_ai.error.YoAiErrorKind;
import com.yovo.lib_ai.error.YoAiProtocolException;
import com.yovo.lib_ai.models.YoServiceEndpoints;

import org.json.JSONObject;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;

/**
 * 协议编解码与配置构建单测：验证 Beta / GA / Qwen 与 OpenAI Live Sessions 的帧编解码与默认解析。
 */
public final class RealtimeProtocolTest {

    @Test
    public void audioAppendUsesBase64OfRawPcm16() throws Exception {
        byte[] pcm = {0x00, 0x01, 0x02, (byte) 0xFF};

        JSONObject frame = RealtimeWireProtocol.forDialect(YoRealtimeDialect.OPENAI_BETA)
                .encodeInput(new YoRealtimeInput.Audio(pcm));

        assertNotNull(frame);
        assertEquals("input_audio_buffer.append", frame.getString("type"));
        assertEquals(Base64.getEncoder().encodeToString(pcm), frame.getString("audio"));
        assertEquals("AAEC/w==", frame.getString("audio"));
    }

    @Test
    public void imageInputEncodesPerDialectForOpenAiAndQwen() throws Exception {
        byte[] jpeg = {(byte) 0xFF, (byte) 0xD8, 0x01, (byte) 0xFF, (byte) 0xD9};
        String b64 = Base64.getEncoder().encodeToString(jpeg);

        JSONObject openAi = RealtimeWireProtocol.forDialect(YoRealtimeDialect.OPENAI_GA)
                .encodeInput(new YoRealtimeInput.Image(jpeg));
        assertNotNull(openAi);
        assertEquals("conversation.item.create", openAi.getString("type"));
        JSONObject item = openAi.getJSONObject("item");
        assertEquals("message", item.getString("type"));
        assertEquals("user", item.getString("role"));
        JSONObject part = item.getJSONArray("content").getJSONObject(0);
        assertEquals("input_image", part.getString("type"));
        assertEquals("data:image/jpeg;base64," + b64, part.getString("image_url"));

        JSONObject qwen = RealtimeWireProtocol.forDialect(YoRealtimeDialect.QWEN)
                .encodeInput(new YoRealtimeInput.Image(jpeg));
        assertNotNull(qwen);
        assertEquals("input_image_buffer.append", qwen.getString("type"));
        assertEquals(b64, qwen.getString("image"));
    }

    @Test
    public void liveAudioAppendAndMuteUseLiveSessionFrameTypes() throws Exception {
        byte[] pcm = {0x00, 0x01, 0x02, (byte) 0xFF};
        RealtimeWireProtocol live = RealtimeWireProtocol.forDialect(YoRealtimeDialect.OPENAI_LIVE);

        JSONObject audio = live.encodeInput(new YoRealtimeInput.Audio(pcm));
        JSONObject mute = live.encodeInput(new YoRealtimeInput.MuteInput(true));
        JSONObject unmute = live.encodeInput(new YoRealtimeInput.MuteInput(false));
        JSONObject close = live.encodeGracefulClose();

        assertNotNull(audio);
        assertEquals("session.input_audio.append", audio.getString("type"));
        assertEquals("AAEC/w==", audio.getString("audio"));
        assertNotNull(mute);
        assertEquals("session.input_audio.mute", mute.getString("type"));
        assertNotNull(unmute);
        assertEquals("session.input_audio.unmute", unmute.getString("type"));
        assertNotNull(close);
        assertEquals("session.close", close.getString("type"));

        // 轮次制控制指令在 Live Sessions 下为安全空操作
        assertNull(live.encodeInput(new YoRealtimeInput.Cancel()));
        assertNull(live.encodeInput(new YoRealtimeInput.Clear()));
        assertNull(live.encodeInput(new YoRealtimeInput.Truncate("item_1", 0, 100)));
    }

    @Test
    public void liveSessionStartDeclaresModelInstructionsAndAudioFormatWithoutTurnDetection()
            throws Exception {
        YoRealtimeConfig config = YoRealtimeConfig.builder()
                .baseUrl("https://api.openai.com")
                .apiKey("sk-live")
                .model("gpt-live-1.1")
                .instructions("Be concise.")
                .applyDialectDefaults()
                .build();

        assertEquals(YoRealtimeDialect.OPENAI_LIVE, config.dialect());
        assertEquals("marin", config.voice());
        assertNull(config.transcription());
        assertNull(config.noiseReduction());

        OpenAiLiveProtocol live = OpenAiLiveProtocol.INSTANCE;
        assertEquals("wss://api.openai.com/v1/live/sessions", live.webSocketUrl(config));
        assertEquals("Bearer sk-live", live.handshakeHeaders(config).get("Authorization"));
        assertFalse(live.handshakeHeaders(config).containsKey("OpenAI-Beta"));

        JSONObject start = live.onTransportOpen(config).get(0);
        assertEquals("session.start", start.getString("type"));
        JSONObject session = start.getJSONObject("session");
        assertEquals("gpt-live-1.1", session.getString("model"));
        assertEquals("Be concise.", session.getString("instructions"));
        assertFalse(session.has("turn_detection"));
        assertFalse(session.has("delegation"));
        JSONObject audio = session.getJSONObject("audio");
        assertEquals("audio/pcm", audio.getJSONObject("format").getString("type"));
        assertEquals(24_000, audio.getJSONObject("format").getInt("rate"));
        assertEquals("marin", audio.getJSONObject("output").getString("voice"));
    }

    @Test
    public void liveServerFramesDecodeAudioTranscriptsErrorsAndClose() throws Exception {
        YoRealtimeConfig config = YoRealtimeConfig.builder()
                .baseUrl("https://api.openai.com")
                .apiKey("sk-live")
                .model("gpt-live-1.1")
                .build();
        OpenAiLiveProtocol live = OpenAiLiveProtocol.INSTANCE;

        RealtimeWireProtocol.InboundAction.Handshake started = assertInstanceOf(
                RealtimeWireProtocol.InboundAction.Handshake.class,
                live.onTextFrame("{\"type\":\"session.started\",\"session\":{\"id\":\"live_1\"}}", config));
        assertTrue(started.markReady());
        assertTrue(started.emitOpened());
        assertTrue(started.replyFrames().isEmpty());

        byte[] pcm = {0x11, 0x22, 0x33, 0x44};
        RealtimeWireProtocol.InboundAction.Emit audioEmit = assertInstanceOf(
                RealtimeWireProtocol.InboundAction.Emit.class,
                live.onTextFrame("{\"type\":\"session.output_audio.delta\",\"delta\":\""
                        + Base64.getEncoder().encodeToString(pcm) + "\"}", config));
        YoRealtimeOutput.AssistantAudio audio =
                assertInstanceOf(YoRealtimeOutput.AssistantAudio.class, audioEmit.output());
        assertArrayEquals(pcm, audio.pcm16());

        RealtimeWireProtocol.InboundAction.Emit outTranscript = assertInstanceOf(
                RealtimeWireProtocol.InboundAction.Emit.class,
                live.onTextFrame("{\"type\":\"session.output_transcript.delta\",\"delta\":\"你好\"}", config));
        assertEquals("你好", assertInstanceOf(YoRealtimeOutput.AssistantText.class, outTranscript.output()).delta());

        RealtimeWireProtocol.InboundAction.Emit outTranscriptDone = assertInstanceOf(
                RealtimeWireProtocol.InboundAction.Emit.class,
                live.onTextFrame("{\"type\":\"session.output_transcript.done\",\"transcript\":\"你好\"}", config));
        assertEquals("你好",
                assertInstanceOf(YoRealtimeOutput.AssistantTranscriptDone.class, outTranscriptDone.output()).transcript());

        assertInstanceOf(RealtimeWireProtocol.InboundAction.Ignore.class,
                live.onTextFrame("{\"type\":\"session.usage.updated\",\"usage\":{}}", config));

        RealtimeWireProtocol.InboundAction.Emit inTranscript = assertInstanceOf(
                RealtimeWireProtocol.InboundAction.Emit.class,
                live.onTextFrame("{\"type\":\"session.input_transcript.delta\",\"delta\":\"今天天气\"}", config));
        assertEquals("今天天气",
                assertInstanceOf(YoRealtimeOutput.UserTranscriptDelta.class, inTranscript.output()).delta());

        RealtimeWireProtocol.InboundAction.ServerClosed closed = assertInstanceOf(
                RealtimeWireProtocol.InboundAction.ServerClosed.class,
                live.onTextFrame("{\"type\":\"session.closed\",\"reason\":\"close_requested\"}", config));
        assertEquals("close_requested", closed.reason());

        RealtimeWireProtocol.InboundAction.Emit error = assertInstanceOf(
                RealtimeWireProtocol.InboundAction.Emit.class,
                live.onTextFrame("{\"type\":\"session.error\",\"error\":{\"type\":\"invalid_request_error\",\"message\":\"bad audio\"}}", config));
        assertEquals(YoAiErrorKind.BAD_REQUEST,
                assertInstanceOf(YoRealtimeOutput.Failed.class, error.output()).kind());
    }

    @Test
    public void sessionUpdateDeclaresPcm16AndServerVad() throws Exception {
        JSONObject frame = OpenAiRealtimeBetaProtocol.INSTANCE.encodeSessionUpdate(base().build());

        assertEquals("session.update", frame.getString("type"));
        JSONObject session = frame.getJSONObject("session");
        assertEquals("pcm16", session.getString("input_audio_format"));
        assertEquals("pcm16", session.getString("output_audio_format"));
        assertEquals("server_vad", session.getJSONObject("turn_detection").getString("type"));
        assertEquals(1, session.getJSONObject("turn_detection").length());
        assertFalse(session.has("tools"));
        assertFalse(session.has("type"));
        assertFalse(session.has("voice"));
        assertFalse(session.has("instructions"));
    }

    @Test
    public void sessionUpdateCarriesVoiceAndInstructionsWhenConfigured() throws Exception {
        JSONObject frame = OpenAiRealtimeBetaProtocol.INSTANCE.encodeSessionUpdate(base()
                .voice("alloy")
                .instructions("用中文，回答短一点。")
                .build());

        JSONObject session = frame.getJSONObject("session");
        assertEquals("alloy", session.getString("voice"));
        assertEquals("用中文，回答短一点。", session.getString("instructions"));
    }

    @Test
    public void blankVoiceIsDropped() throws Exception {
        JSONObject frame = OpenAiRealtimeBetaProtocol.INSTANCE
                .encodeSessionUpdate(base().voice("   ").build());

        assertFalse(frame.getJSONObject("session").has("voice"));
    }

    @Test
    public void cancelResponseIsResponseCancel() throws Exception {
        JSONObject frame = OpenAiRealtimeGaProtocol.INSTANCE
                .encodeInput(new YoRealtimeInput.Cancel());

        assertNotNull(frame);
        assertEquals("response.cancel", frame.getString("type"));
        assertEquals(1, frame.length());
    }

    @Test
    public void sessionCreatedAndUpdatedReturnHandshakeActions() throws Exception {
        YoRealtimeConfig ga = base().dialect(YoRealtimeDialect.OPENAI_GA).build();
        RealtimeWireProtocol wire = RealtimeWireProtocol.forDialect(YoRealtimeDialect.OPENAI_GA);

        RealtimeWireProtocol.InboundAction.Handshake created = assertInstanceOf(
                RealtimeWireProtocol.InboundAction.Handshake.class,
                wire.onTextFrame("{\"type\":\"session.created\",\"session\":{\"id\":\"sess_1\"}}", ga));
        RealtimeWireProtocol.InboundAction.Handshake updated = assertInstanceOf(
                RealtimeWireProtocol.InboundAction.Handshake.class,
                wire.onTextFrame("{\"type\":\"session.updated\"}", ga));

        assertEquals(1, created.replyFrames().size());
        assertFalse(created.markReady());
        assertFalse(created.emitOpened());
        assertTrue(updated.replyFrames().isEmpty());
        assertTrue(updated.markReady());
        assertTrue(updated.emitOpened());
    }

    @Test
    public void mapsServerVadSpeechEvents() throws Exception {
        YoRealtimeOutput started = parseOutput(
                "{\"type\":\"input_audio_buffer.speech_started\",\"audio_start_ms\":120}");
        YoRealtimeOutput stopped = parseOutput(
                "{\"type\":\"input_audio_buffer.speech_stopped\",\"audio_end_ms\":980}");

        assertInstanceOf(YoRealtimeOutput.SpeechStarted.class, started);
        assertInstanceOf(YoRealtimeOutput.SpeechStopped.class, stopped);
    }

    @Test
    public void decodesAssistantAudioDelta() throws Exception {
        byte[] pcm = {0x10, 0x20, (byte) 0x80, (byte) 0xFF, 0x00, 0x01};
        String frame = "{\"type\":\"response.audio.delta\",\"response_id\":\"resp_1\",\"delta\":\""
                + Base64.getEncoder().encodeToString(pcm) + "\"}";

        YoRealtimeOutput.AssistantAudio audio =
                assertInstanceOf(YoRealtimeOutput.AssistantAudio.class, parseOutput(frame));

        assertArrayEquals(pcm, audio.pcm16());
        assertNull(audio.itemId());
        assertEquals(0, audio.contentIndex());
    }

    @Test
    public void mapsTranscriptDeltaOfBothModalities() throws Exception {
        YoRealtimeOutput.AssistantText audio = assertInstanceOf(
                YoRealtimeOutput.AssistantText.class,
                parseOutput("{\"type\":\"response.audio_transcript.delta\",\"delta\":\"你好\"}"));
        YoRealtimeOutput.AssistantText text = assertInstanceOf(
                YoRealtimeOutput.AssistantText.class,
                parseOutput("{\"type\":\"response.text.delta\",\"delta\":\"，我是\"}"));

        assertEquals("你好", audio.delta());
        assertEquals("，我是", text.delta());
    }

    @Test
    public void responseDoneMaps() throws Exception {
        YoRealtimeOutput.ResponseDone done = assertInstanceOf(
                YoRealtimeOutput.ResponseDone.class,
                parseOutput("{\"type\":\"response.done\",\"response\":{\"status\":\"cancelled\"}}"));

        assertEquals("cancelled", done.status());
    }

    @Test
    public void unknownAndIrrelevantFramesAreIgnored() throws Exception {
        YoRealtimeConfig cfg = base().build();
        RealtimeWireProtocol wire = RealtimeWireProtocol.forDialect(cfg.dialect());
        assertInstanceOf(RealtimeWireProtocol.InboundAction.Ignore.class,
                wire.onTextFrame("{\"type\":\"conversation.item.created\"}", cfg));
        assertInstanceOf(RealtimeWireProtocol.InboundAction.Ignore.class,
                wire.onTextFrame("{\"type\":\"rate_limits.updated\"}", cfg));
        assertInstanceOf(RealtimeWireProtocol.InboundAction.Ignore.class,
                wire.onTextFrame("{\"foo\":1}", cfg));
    }

    @Test
    public void nonJsonFrameIsProtocolError() {
        YoRealtimeConfig cfg = base().build();
        RealtimeWireProtocol wire = RealtimeWireProtocol.forDialect(cfg.dialect());
        assertThrows(YoAiProtocolException.class, () -> wire.onTextFrame("<html>502</html>", cfg));
        assertThrows(YoAiProtocolException.class, () -> wire.onTextFrame("", cfg));
        assertThrows(YoAiProtocolException.class, () -> wire.onTextFrame("[1,2,3]", cfg));
    }

    @Test
    public void errorFrameBecomesFailedOutputWithClassification() throws Exception {
        YoRealtimeOutput.Failed auth = assertInstanceOf(
                YoRealtimeOutput.Failed.class,
                parseOutput("{\"type\":\"error\",\"error\":{\"type\":\"invalid_request_error\","
                        + "\"code\":\"invalid_api_key\",\"message\":\"Incorrect API key provided.\"}}"));
        YoRealtimeOutput.Failed server = assertInstanceOf(
                YoRealtimeOutput.Failed.class,
                parseOutput("{\"type\":\"error\",\"error\":{\"type\":\"server_error\",\"message\":\"内部错误\"}}"));
        YoRealtimeOutput.Failed flat = assertInstanceOf(
                YoRealtimeOutput.Failed.class,
                parseOutput("{\"type\":\"error\",\"message\":\"模型不支持实时语音\"}"));

        assertEquals(YoAiErrorKind.AUTHENTICATION, auth.kind());
        assertEquals("Incorrect API key provided.", auth.message());
        assertEquals(YoAiErrorKind.SERVER, server.kind());
        assertEquals("内部错误", server.message());
        assertEquals("模型不支持实时语音", flat.message());
    }

    @Test
    public void malformedAudioDeltaIsProtocolError() {
        YoRealtimeConfig cfg = base().build();
        RealtimeWireProtocol wire = RealtimeWireProtocol.forDialect(cfg.dialect());
        assertThrows(YoAiProtocolException.class,
                () -> wire.onTextFrame("{\"type\":\"response.audio.delta\"}", cfg));
        assertThrows(YoAiProtocolException.class,
                () -> wire.onTextFrame("{\"type\":\"response.audio.delta\",\"delta\":\"@@@?\"}", cfg));
        assertThrows(YoAiProtocolException.class,
                () -> wire.onTextFrame("{\"type\":\"response.audio.delta\",\"delta\":\"AAA\"}", cfg));
    }

    @Test
    public void base64MatchesJdkForEveryTail() throws Exception {
        for (int length = 0; length <= 24; length++) {
            byte[] data = new byte[length];
            for (int index = 0; index < length; index++) {
                data[index] = (byte) (index * 37 + 11);
            }

            assertEquals("length=" + length,
                    Base64.getEncoder().encodeToString(data), RealtimeWireCodec.base64(data));
            assertArrayEquals("length=" + length, data,
                    RealtimeWireCodec.unbase64(RealtimeWireCodec.base64(data)));
        }
    }

    @Test
    public void unbase64ToleratesLineWrappingButNotGarbage() throws Exception {
        byte[] data = "pcm16".getBytes(StandardCharsets.UTF_8);
        String encoded = Base64.getEncoder().encodeToString(data);

        assertArrayEquals(data, RealtimeWireCodec.unbase64(" \n" + encoded + "\r\n"));
        assertThrows(YoAiProtocolException.class, () -> RealtimeWireCodec.unbase64("****"));
        assertThrows(YoAiProtocolException.class, () -> RealtimeWireCodec.unbase64("A=AA"));
    }

    @Test
    public void buildWebSocketUrlFromPlatformBaseUrl() {
        assertEquals("wss://api.example.com/v1/realtime?model=gpt-4o-realtime-preview",
                urlOf(base().build()));
        assertEquals("wss://api.example.com/v1/realtime?model=m",
                urlOf(base().baseUrl("https://api.example.com///").model("m").build()));
        assertEquals("ws://127.0.0.1:8080/v1/realtime?model=m",
                urlOf(base().baseUrl("http://127.0.0.1:8080").model("m").build()));
        assertEquals("wss://gw.example.com/v1/realtime?model=org%2Frt",
                urlOf(base().baseUrl("https://gw.example.com").model("org/rt").build()));
        assertEquals("wss://api.example.com/v1/realtime?model=m",
                urlOf(base().baseUrl("https://api.example.com/v1").model("m").build()));
    }

    @Test
    public void handshakeHeadersCarryBearerAndBetaChannel() {
        YoRealtimeConfig cfg = base().build();
        Map<String, String> headers = RealtimeWireProtocol.forDialect(cfg.dialect()).handshakeHeaders(cfg);

        assertEquals("Bearer sk-test", headers.get("Authorization"));
        assertEquals("realtime=v1", headers.get("OpenAI-Beta"));
    }

    @Test
    public void configResolvesWireFormatsPerDialect() {
        YoRealtimeConfig openAiPreview = base().build();
        assertNull(openAiPreview.voice());
        assertNull(openAiPreview.instructions());
        assertEquals(YoRealtimeDialect.OPENAI_BETA, openAiPreview.dialect());
        assertEquals(24_000, openAiPreview.inputWireFormat().sampleRateHz());
        assertEquals(24_000, openAiPreview.outputWireFormat().sampleRateHz());
        assertFalse(openAiPreview.toString().contains("sk-test"));

        YoRealtimeConfig openAiGa = YoRealtimeConfig.builder()
                .baseUrl("https://api.openai.com")
                .apiKey("sk-test")
                .model("gpt-realtime")
                .build();
        assertEquals(YoRealtimeDialect.OPENAI_GA, openAiGa.dialect());
        assertEquals(24_000, openAiGa.inputWireFormat().sampleRateHz());

        YoRealtimeConfig openAiLive = YoRealtimeConfig.builder()
                .baseUrl("https://api.openai.com")
                .apiKey("sk-live")
                .model("gpt-live-1.1")
                .build();
        assertEquals(YoRealtimeDialect.OPENAI_LIVE, openAiLive.dialect());
        assertTrue(openAiLive.dialect().nativeFullDuplex());
        assertTrue(openAiLive.dialect().holdsAudioUntilConfigured());
        assertEquals(24_000, openAiLive.inputWireFormat().sampleRateHz());

        YoRealtimeConfig qwen = YoRealtimeConfig.builder()
                .baseUrl("https://dashscope.aliyuncs.com")
                .apiKey("sk-qwen")
                .model("qwen3.8-omni-flash-realtime")
                .build();
        assertEquals(YoRealtimeDialect.QWEN, qwen.dialect());
        assertEquals("自动推断 QWEN 方言时，默认上行线速率应为 16k",
                16_000, qwen.inputWireFormat().sampleRateHz());
        assertEquals(24_000, qwen.outputWireFormat().sampleRateHz());
        assertEquals("Tina", qwen.voice());
    }

    @Test
    public void configRejectsIncompleteOrInvalidInput() {
        assertThrows(IllegalArgumentException.class, () -> YoRealtimeConfig.builder()
                .apiKey("sk-test").model("m").build());
        assertThrows(IllegalArgumentException.class, () -> YoRealtimeConfig.builder()
                .baseUrl("api.example.com").apiKey("sk-test").model("m").build());
        assertThrows(IllegalArgumentException.class, () -> YoRealtimeConfig.builder()
                .baseUrl("https://api.example.com").apiKey("  ").model("m").build());
        assertThrows(IllegalArgumentException.class, () -> YoRealtimeConfig.builder()
                .baseUrl("https://api.example.com").apiKey("k").model("").build());
    }

    @Test
    public void baseUrlIsNormalizedWithoutTrailingSlashes() {
        YoRealtimeConfig config = base().baseUrl(" https://api.example.com/// ").build();

        assertEquals("https://api.example.com", config.baseUrl());
        assertTrue(config.toString().contains("https://api.example.com"));
    }

    @Test
    public void gaSessionDeclaresNestedRateAndFormat() throws Exception {
        JSONObject frame = OpenAiRealtimeGaProtocol.INSTANCE.encodeSessionUpdate(base()
                .dialect(YoRealtimeDialect.OPENAI_GA)
                .voice("marin")
                .build());

        JSONObject session = frame.getJSONObject("session");
        assertEquals("realtime", session.getString("type"));
        assertEquals("gpt-4o-realtime-preview", session.getString("model"));
        JSONObject input = session.getJSONObject("audio").getJSONObject("input");
        assertEquals("audio/pcm", input.getJSONObject("format").getString("type"));
        assertEquals(24_000, input.getJSONObject("format").getInt("rate"));
        JSONObject turn = input.getJSONObject("turn_detection");
        assertEquals("server_vad", turn.getString("type"));
        assertTrue(turn.getBoolean("interrupt_response"));
        assertEquals("marin", session.getJSONObject("audio").getJSONObject("output").getString("voice"));
        assertFalse(session.has("voice"));
    }

    @Test
    public void gaHandshakeOmitsBetaHeader() {
        YoRealtimeConfig ga = base().dialect(YoRealtimeDialect.OPENAI_GA).build();
        Map<String, String> headers = OpenAiRealtimeGaProtocol.INSTANCE.handshakeHeaders(ga);

        assertEquals("Bearer sk-test", headers.get("Authorization"));
        assertFalse(headers.containsKey("OpenAI-Beta"));
        assertTrue(YoRealtimeDialect.OPENAI_GA.holdsAudioUntilConfigured());
        assertFalse(YoRealtimeDialect.OPENAI_BETA.holdsAudioUntilConfigured());
    }

    @Test
    public void qwenSessionUsesTopLevelTurnDetectionAndTranscriptionAndSampleRate() throws Exception {
        JSONObject session = QwenRealtimeProtocol.INSTANCE.encodeSessionUpdate(base()
                .dialect(YoRealtimeDialect.QWEN)
                .inputWireFormat(YoRealtimeAudioFormat.pcm16(16_000))
                .voice("Cherry")
                .applyDialectDefaults()
                .build()).getJSONObject("session");

        assertEquals(16_000, session.getJSONObject("audio").getJSONObject("input")
                .getJSONObject("format").getInt("sample_rate"));
        assertEquals("pcm", session.getJSONObject("audio").getJSONObject("input")
                .getJSONObject("format").getString("type"));
        assertEquals("pcm", session.getString("input_audio_format"));
        assertEquals("pcm", session.getString("output_audio_format"));
        assertEquals("Cherry", session.getString("voice"));
        assertEquals("text", session.getJSONArray("modalities").getString(0));
        assertEquals("audio", session.getJSONArray("modalities").getString(1));
        assertTrue(session.has("turn_detection"));
        assertEquals("qwen3-asr-flash-realtime",
                session.getJSONObject("input_audio_transcription").getString("model"));

        // 动态 patch 也必须将 turn_detection 放在 session 顶层，且空 tools 列表显式下发 [] 以注销旧工具
        JSONObject patch = QwenRealtimeProtocol.INSTANCE.encodeInput(new YoRealtimeInput.UpdateSession(
                new YoRealtimeTurnDetection.Disabled(), null, "新指令", java.util.List.of()));
        assertNotNull(patch);
        JSONObject patchSession = patch.getJSONObject("session");
        assertTrue(patchSession.isNull("turn_detection"));
        assertEquals("新指令", patchSession.getString("instructions"));
        assertEquals(0, patchSession.getJSONArray("tools").length());

        // response.create 显式携带 modalities: ["text", "audio"]
        JSONObject createResp = QwenRealtimeProtocol.INSTANCE.encodeInput(new YoRealtimeInput.CreateResponse());
        assertNotNull(createResp);
        assertEquals("response.create", createResp.getString("type"));
        assertEquals(2, createResp.getJSONObject("response").getJSONArray("modalities").length());
    }

    @Test
    public void parsesGaAudioAndUserTranscriptAndToolCall() throws Exception {
        byte[] pcm = {0x01, 0x02};
        String audio = "{\"type\":\"response.output_audio.delta\",\"item_id\":\"item_9\",\"content_index\":0,"
                + "\"delta\":\"" + Base64.getEncoder().encodeToString(pcm) + "\"}";
        YoRealtimeOutput.AssistantAudio chunk =
                assertInstanceOf(YoRealtimeOutput.AssistantAudio.class, parseOutput(audio));
        assertEquals("item_9", chunk.itemId());
        assertEquals(0, chunk.contentIndex());
        assertArrayEquals(pcm, chunk.pcm16());

        YoRealtimeOutput.UserTranscript said = assertInstanceOf(
                YoRealtimeOutput.UserTranscript.class,
                parseOutput("{\"type\":\"conversation.item.input_audio_transcription.completed\","
                        + "\"item_id\":\"item_u\",\"transcript\":\"开灯\"}"));
        assertEquals("开灯", said.transcript());
        assertEquals("item_u", said.itemId());

        YoRealtimeOutput.ToolCall call = assertInstanceOf(
                YoRealtimeOutput.ToolCall.class,
                parseOutput("{\"type\":\"response.function_call_arguments.done\",\"call_id\":\"call_1\","
                        + "\"name\":\"set_volume\",\"arguments\":\"{\\\"level\\\":1}\"}"));
        assertEquals("set_volume", call.name());
        assertEquals("call_1", call.callId());
    }

    @Test
    public void responseDoneCarriesUsage() throws Exception {
        YoRealtimeOutput.ResponseDone event = assertInstanceOf(
                YoRealtimeOutput.ResponseDone.class,
                parseOutput("{\"type\":\"response.done\",\"response\":{\"status\":\"completed\",\"usage\":{"
                        + "\"input_tokens\":3,\"output_tokens\":4,\"total_tokens\":7}}}"));

        assertEquals("completed", event.status());
        assertNotNull(event.usage());
        assertEquals(3, event.usage().inputTokens());
        assertEquals(4, event.usage().outputTokens());
        assertEquals(7, event.usage().totalTokens());
    }

    @Test
    public void truncateAndToolOutputUseConversationItems() throws Exception {
        JSONObject truncate = OpenAiRealtimeGaProtocol.INSTANCE
                .encodeInput(new YoRealtimeInput.Truncate("item_1", 0, 250));
        assertNotNull(truncate);
        assertEquals("conversation.item.truncate", truncate.getString("type"));
        assertEquals("item_1", truncate.getString("item_id"));
        assertEquals(250, truncate.getInt("audio_end_ms"));

        JSONObject deleted = OpenAiRealtimeGaProtocol.INSTANCE
                .encodeInput(new YoRealtimeInput.DeleteItem("item_amb_1"));
        assertNotNull(deleted);
        assertEquals("conversation.item.delete", deleted.getString("type"));
        assertEquals("item_amb_1", deleted.getString("item_id"));

        JSONObject tool = OpenAiRealtimeGaProtocol.INSTANCE
                .encodeInput(new YoRealtimeInput.ToolOutput("call_1", "{\"ok\":true}"));
        assertNotNull(tool);
        assertEquals("conversation.item.create", tool.getString("type"));
        assertEquals("function_call_output", tool.getJSONObject("item").getString("type"));
        assertEquals("call_1", tool.getJSONObject("item").getString("call_id"));
        assertEquals("{\"ok\":true}", tool.getJSONObject("item").getString("output"));
    }

    @Test
    public void clientSecretRequestAndResponseFollowGaSchema() throws Exception {
        assertEquals("https://api.openai.com/v1/realtime/client_secrets",
                YoServiceEndpoints.realtimeClientSecrets("https://api.openai.com"));

        YoRealtimeConfig config = YoRealtimeConfig.builder()
                .baseUrl("https://api.openai.com")
                .apiKey("sk-test")
                .model("gpt-realtime-2.1")
                .voice("marin")
                .transcription(YoRealtimeTranscription.of("gpt-4o-mini-transcribe"))
                .noiseReduction(YoRealtimeNoiseReduction.NEAR_FIELD)
                .build();

        JSONObject req = OpenAiRealtimeGaProtocol.encodeClientSecretRequest(config, 600);
        assertEquals("created_at", req.getJSONObject("expires_after").getString("anchor"));
        assertEquals(600, req.getJSONObject("expires_after").getInt("seconds"));
        JSONObject session = req.getJSONObject("session");
        assertEquals("realtime", session.getString("type"));
        assertEquals("gpt-realtime-2.1", session.getString("model"));
        assertEquals("gpt-4o-mini-transcribe", session.getJSONObject("audio").getJSONObject("input")
                .getJSONObject("transcription").getString("model"));
        assertEquals("near_field", session.getJSONObject("audio").getJSONObject("input")
                .getJSONObject("noise_reduction").getString("type"));

        YoRealtimeClientSecret secret = OpenAiRealtimeGaProtocol.parseClientSecret(
                "{\"value\":\"ek_test_123\",\"expires_at\":1756310470}");
        assertEquals("ek_test_123", secret.value());
        assertEquals(1756310470L, secret.expiresAtEpochSeconds());

        YoRealtimeConfig qwen = YoRealtimeConfig.builder()
                .baseUrl("https://dashscope.aliyuncs.com")
                .apiKey("sk-qwen")
                .model("qwen3.8-omni-flash-realtime")
                .build();
        assertThrows(IllegalArgumentException.class,
                () -> OpenAiRealtimeGaProtocol.encodeClientSecretRequest(qwen, 600));
    }

    @Test
    public void benignBargeInRaceErrorsAreIgnored() throws Exception {
        YoRealtimeConfig cfg = base().build();
        RealtimeWireProtocol wire = RealtimeWireProtocol.forDialect(cfg.dialect());
        assertInstanceOf(RealtimeWireProtocol.InboundAction.Ignore.class,
                wire.onTextFrame("{\"type\":\"error\",\"error\":{\"type\":\"invalid_request_error\","
                        + "\"code\":\"response_cancel_not_active\","
                        + "\"message\":\"Cancellation failed: no active response found\"}}", cfg));
        assertInstanceOf(RealtimeWireProtocol.InboundAction.Ignore.class,
                wire.onTextFrame("{\"type\":\"error\",\"error\":{\"type\":\"invalid_request_error\","
                        + "\"code\":\"invalid_value\","
                        + "\"message\":\"Invalid audio_end_ms: audio is already shorter than 1500ms\"}}", cfg));
        assertInstanceOf(RealtimeWireProtocol.InboundAction.Ignore.class,
                wire.onTextFrame("{\"type\":\"error\",\"error\":{\"type\":\"invalid_request_error\","
                        + "\"code\":\"conversation_already_has_active_response\","
                        + "\"message\":\"Conversation already has an active response in progress: resp_1. Wait until the response is finished before creating a new one.\"}}", cfg));
        assertInstanceOf(RealtimeWireProtocol.InboundAction.Ignore.class,
                wire.onTextFrame("{\"type\":\"error\",\"error\":{\"type\":\"invalid_request_error\","
                        + "\"message\":\"Conversation already has an active response in progress: resp_2.\"}}", cfg));
    }

    @Test
    public void applyDialectDefaultsFillsMissingFieldsWithoutOverridingExplicitValues() {
        YoRealtimeConfig ga = YoRealtimeConfig.builder()
                .baseUrl("https://api.openai.com")
                .apiKey("sk-test")
                .model("gpt-realtime")
                .voice("alloy")
                .applyDialectDefaults()
                .build();
        assertEquals("alloy", ga.voice());
        assertNotNull(ga.transcription());
        assertEquals("gpt-4o-mini-transcribe", ga.transcription().model());
        assertEquals(YoRealtimeNoiseReduction.NEAR_FIELD, ga.noiseReduction());
    }

    @Test
    public void qwenEncodesNestedFunctionToolSchemaWhileOpenAiUsesFlatSchema() throws Exception {
        YoRealtimeTool batteryTool = YoRealtimeTool.function(
                "ep__pendant__pendant_get_device_info",
                "Get AI Pendant battery level and status",
                new JSONObject("{\"type\":\"object\",\"properties\":{}}"));

        JSONObject qwenSession = QwenRealtimeProtocol.INSTANCE.encodeSessionUpdate(base()
                .dialect(YoRealtimeDialect.QWEN)
                .tools(java.util.List.of(batteryTool))
                .build()).getJSONObject("session");
        JSONObject qwenTool = qwenSession.getJSONArray("tools").getJSONObject(0);
        assertEquals("function", qwenTool.getString("type"));
        assertTrue("Qwen tool must nest function object", qwenTool.has("function"));
        assertFalse("Qwen tool must not flatten name at top level", qwenTool.has("name"));
        assertEquals("ep__pendant__pendant_get_device_info",
                qwenTool.getJSONObject("function").getString("name"));
        assertEquals("Get AI Pendant battery level and status",
                qwenTool.getJSONObject("function").getString("description"));

        JSONObject qwenPatch = QwenRealtimeProtocol.INSTANCE.encodeInput(
                new YoRealtimeInput.UpdateSession(null, null, null, java.util.List.of(batteryTool)));
        assertNotNull(qwenPatch);
        JSONObject patchedTool = qwenPatch.getJSONObject("session").getJSONArray("tools").getJSONObject(0);
        assertEquals("ep__pendant__pendant_get_device_info",
                patchedTool.getJSONObject("function").getString("name"));

        JSONObject gaSession = OpenAiRealtimeGaProtocol.INSTANCE.encodeSessionUpdate(base()
                .dialect(YoRealtimeDialect.OPENAI_GA)
                .tools(java.util.List.of(batteryTool))
                .build()).getJSONObject("session");
        JSONObject gaTool = gaSession.getJSONArray("tools").getJSONObject(0);
        assertEquals("function", gaTool.getString("type"));
        assertEquals("ep__pendant__pendant_get_device_info", gaTool.getString("name"));
        assertFalse("OpenAI Realtime GA uses flat tool schema", gaTool.has("function"));
    }

    @Test
    public void decodesToolCallsAcrossOutputItemAddedDoneAndResponseDoneFallback() throws Exception {
        YoRealtimeConfig qwenCfg = base().dialect(YoRealtimeDialect.QWEN).build();
        RealtimeWireProtocol wire = RealtimeWireProtocol.forDialect(YoRealtimeDialect.QWEN);

        // Path 1: output_item.added provides name, function_call_arguments.done omits name, output_item.done is deduped
        assertInstanceOf(RealtimeWireProtocol.InboundAction.Emit.class,
                wire.onTextFrame("{\"type\":\"response.created\",\"response\":{\"id\":\"resp_1\"}}", qwenCfg));
        assertInstanceOf(RealtimeWireProtocol.InboundAction.Ignore.class,
                wire.onTextFrame("{\"type\":\"response.output_item.added\",\"item\":{\"id\":\"item_1\","
                        + "\"type\":\"function_call\",\"call_id\":\"call_1\",\"name\":\"pendant_get_device_info\"}}", qwenCfg));
        RealtimeWireProtocol.InboundAction.Emit argsDone = assertInstanceOf(
                RealtimeWireProtocol.InboundAction.Emit.class,
                wire.onTextFrame("{\"type\":\"response.function_call_arguments.done\",\"call_id\":\"call_1\","
                        + "\"item_id\":\"item_1\",\"arguments\":\"{}\"}", qwenCfg));
        YoRealtimeOutput.ToolCall firstCall = assertInstanceOf(YoRealtimeOutput.ToolCall.class, argsDone.output());
        assertEquals("call_1", firstCall.callId());
        assertEquals("pendant_get_device_info", firstCall.name());
        assertEquals("{}", firstCall.arguments());

        assertInstanceOf(RealtimeWireProtocol.InboundAction.Ignore.class,
                wire.onTextFrame("{\"type\":\"response.output_item.done\",\"item\":{\"id\":\"item_1\","
                        + "\"type\":\"function_call\",\"call_id\":\"call_1\",\"name\":\"pendant_get_device_info\","
                        + "\"arguments\":\"{}\"}}", qwenCfg));
        assertInstanceOf(RealtimeWireProtocol.InboundAction.Emit.class,
                wire.onTextFrame("{\"type\":\"response.done\",\"response\":{\"id\":\"resp_1\",\"status\":\"completed\","
                        + "\"output\":[{\"id\":\"item_1\",\"type\":\"function_call\",\"call_id\":\"call_1\","
                        + "\"name\":\"pendant_get_device_info\",\"arguments\":\"{}\"}]}}", qwenCfg));

        // Path 2: response.done output[] fallback emits ToolCall BEFORE ResponseDone
        RealtimeWireProtocol.InboundAction.EmitAll fallback = assertInstanceOf(
                RealtimeWireProtocol.InboundAction.EmitAll.class,
                wire.onTextFrame("{\"type\":\"response.done\",\"response\":{\"id\":\"resp_2\",\"status\":\"completed\","
                        + "\"output\":[{\"id\":\"item_2\",\"type\":\"function_call\",\"call_id\":\"call_2\","
                        + "\"name\":\"pendant_take_photo\",\"arguments\":\"{}\"}]}}", qwenCfg));
        assertEquals(2, fallback.events().size());
        YoRealtimeOutput.ToolCall fallbackCall = assertInstanceOf(
                YoRealtimeOutput.ToolCall.class, fallback.events().get(0).output());
        assertEquals("call_2", fallbackCall.callId());
        assertEquals("pendant_take_photo", fallbackCall.name());
        assertInstanceOf(YoRealtimeOutput.ResponseDone.class, fallback.events().get(1).output());
    }

    @Test
    public void realtimeProtocolsCompileNonCanonicalToolSchemasForEveryDialect() throws Exception {
        JSONObject legacyForgetSchema = new JSONObject("{"
                + "\"type\":\"object\","
                + "\"properties\":{"
                + "\"fact_id\":{\"type\":\"string\",\"minLength\":1},"
                + "\"topic\":{\"type\":\"string\",\"minLength\":1}"
                + "},"
                + "\"anyOf\":[{\"required\":[\"fact_id\"]},{\"required\":[\"topic\"]}],"
                + "\"additionalProperties\":false"
                + "}");
        YoRealtimeTool forgetTool = YoRealtimeTool.function("forget_memory", "Forget memory", legacyForgetSchema);
        YoRealtimeTool emptyTool = YoRealtimeTool.function("ping", "Ping",
                new JSONObject("{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}"));

        // OpenAI Realtime GA
        JSONObject gaParams = OpenAiRealtimeGaProtocol.INSTANCE.encodeSessionUpdate(base()
                .dialect(YoRealtimeDialect.OPENAI_GA)
                .tools(java.util.List.of(forgetTool))
                .build()).getJSONObject("session").getJSONArray("tools").getJSONObject(0).getJSONObject("parameters");
        assertEquals("object", gaParams.getString("type"));
        assertFalse("OpenAI Realtime GA must strip top-level anyOf", gaParams.has("anyOf"));
        assertTrue(gaParams.getJSONObject("properties").has("fact_id"));
        assertTrue(gaParams.getJSONObject("properties").has("topic"));

        // OpenAI Realtime Beta
        JSONObject betaParams = OpenAiRealtimeBetaProtocol.INSTANCE.encodeSessionUpdate(base()
                .dialect(YoRealtimeDialect.OPENAI_BETA)
                .tools(java.util.List.of(forgetTool))
                .build()).getJSONObject("session").getJSONArray("tools").getJSONObject(0).getJSONObject("parameters");
        assertEquals("object", betaParams.getString("type"));
        assertFalse("OpenAI Realtime Beta must strip top-level anyOf", betaParams.has("anyOf"));

        // Qwen Omni-Realtime
        JSONObject qwenParams = QwenRealtimeProtocol.INSTANCE.encodeSessionUpdate(base()
                .dialect(YoRealtimeDialect.QWEN)
                .tools(java.util.List.of(forgetTool))
                .build()).getJSONObject("session").getJSONArray("tools").getJSONObject(0)
                .getJSONObject("function").getJSONObject("parameters");
        assertEquals("object", qwenParams.getString("type"));
        assertFalse("Qwen Realtime must strip top-level anyOf", qwenParams.has("anyOf"));

        // Gemini Live: strips additionalProperties & anyOf; omits parameters for zero-arg tool
        JSONObject gemSetup = new GeminiLiveProtocol().encodeSetup(base()
                .dialect(YoRealtimeDialect.GEMINI_LIVE)
                .model("gemini-2.5-flash-native-audio-preview-12-2025")
                .tools(java.util.List.of(forgetTool, emptyTool))
                .build()).getJSONObject("setup");
        org.json.JSONArray decls = gemSetup.getJSONArray("tools").getJSONObject(0)
                .getJSONArray("functionDeclarations");
        JSONObject gemForgetParams = decls.getJSONObject(0).getJSONObject("parameters");
        assertEquals("OBJECT", gemForgetParams.getString("type"));
        assertFalse("Gemini Live must strip additionalProperties", gemForgetParams.has("additionalProperties"));
        assertFalse("Gemini Live must strip top-level anyOf", gemForgetParams.has("anyOf"));
        assertFalse("Gemini Live should omit parameters for zero-arg tool", decls.getJSONObject(1).has("parameters"));
    }

    private static String urlOf(YoRealtimeConfig config) {
        return RealtimeWireProtocol.forDialect(config.dialect()).webSocketUrl(config);
    }

    private static YoRealtimeOutput parseOutput(String raw) throws Exception {
        YoRealtimeConfig cfg = base().build();
        RealtimeWireProtocol.InboundAction action =
                RealtimeWireProtocol.forDialect(cfg.dialect()).onTextFrame(raw, cfg);
        RealtimeWireProtocol.InboundAction.Emit emit =
                assertInstanceOf(RealtimeWireProtocol.InboundAction.Emit.class, action);
        return emit.output();
    }

    private static <T> T assertInstanceOf(Class<T> type, Object value) {
        assertTrue("expected " + type.getSimpleName() + " but got "
                + (value == null ? "null" : value.getClass().getSimpleName()),
                type.isInstance(value));
        return type.cast(value);
    }

    private static YoRealtimeConfig.Builder base() {
        return YoRealtimeConfig.builder()
                .baseUrl("https://api.example.com")
                .apiKey("sk-test")
                .model("gpt-4o-realtime-preview");
    }
}
