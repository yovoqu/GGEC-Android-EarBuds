package com.yovo.lib_ai.realtime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.util.List;
import java.util.Map;

/**
 * 六大主流 Realtime / Live 厂商协议矩阵测试：
 * <ul>
 *   <li>{@link YoRealtimeDialect#OPENAI_GA}</li>
 *   <li>{@link YoRealtimeDialect#OPENAI_BETA}</li>
 *   <li>{@link YoRealtimeDialect#OPENAI_LIVE}</li>
 *   <li>{@link YoRealtimeDialect#QWEN}</li>
 *   <li>{@link YoRealtimeDialect#GEMINI_LIVE}</li>
 *   <li>{@link YoRealtimeDialect#XAI_GROK}</li>
 * </ul>
 */
public final class RealtimeVendorProtocolMatrixTest {

    @Test
    public void infersAllSixDialectsAndDeclarativeCapabilitiesAccurately() {
        // 1. OPENAI_GA
        assertEquals(YoRealtimeDialect.OPENAI_GA,
                YoRealtimeDialect.infer("https://api.openai.com", "gpt-realtime"));
        assertEquals(YoRealtimeDialect.OPENAI_GA,
                YoRealtimeDialect.infer("https://api.openai.com", "gpt-realtime-mini"));
        YoRealtimeCapabilities ga = YoRealtimeCapabilities.forDialectAndModel(
                YoRealtimeDialect.OPENAI_GA, "gpt-realtime");
        assertEquals(YoRealtimeCapabilities.ServerVadAutoResponse.SUPPRESSIBLE, ga.serverVadAutoResponse());
        assertEquals(YoRealtimeCapabilities.ImageWireBinding.CONVERSATION_ITEM, ga.imageWireBinding());
        assertEquals(YoRealtimeCapabilities.ContextDeliveryMode.PER_TURN_INSTRUCTIONS, ga.contextDeliveryMode());
        assertTrue(ga.supportsInlineToolImageDelivery());
        assertFalse(ga.requiresAudioPrimerBeforeImage());
        assertFalse(ga.serverVadAlwaysAutoCreatesResponse());

        // 2. OPENAI_BETA
        assertEquals(YoRealtimeDialect.OPENAI_BETA,
                YoRealtimeDialect.infer("https://api.openai.com", "gpt-4o-realtime-preview"));
        YoRealtimeCapabilities beta = YoRealtimeCapabilities.forDialectAndModel(
                YoRealtimeDialect.OPENAI_BETA, "gpt-4o-realtime-preview");
        assertEquals(YoRealtimeCapabilities.ServerVadAutoResponse.SUPPRESSIBLE, beta.serverVadAutoResponse());
        assertEquals(YoRealtimeCapabilities.ImageWireBinding.CONVERSATION_ITEM, beta.imageWireBinding());
        assertEquals(YoRealtimeCapabilities.ContextDeliveryMode.PER_TURN_INSTRUCTIONS, beta.contextDeliveryMode());
        assertTrue(beta.supportsInlineToolImageDelivery());
        assertFalse(beta.requiresAudioPrimerBeforeImage());
        assertFalse(beta.serverVadAlwaysAutoCreatesResponse());

        // 3. OPENAI_LIVE
        assertEquals(YoRealtimeDialect.OPENAI_LIVE,
                YoRealtimeDialect.infer("https://api.openai.com", "gpt-live-1.1"));
        YoRealtimeCapabilities live = YoRealtimeCapabilities.forDialectAndModel(
                YoRealtimeDialect.OPENAI_LIVE, "gpt-live-1.1");
        assertEquals(YoRealtimeCapabilities.ServerVadAutoResponse.NATIVE_FULL_DUPLEX, live.serverVadAutoResponse());
        assertEquals(YoRealtimeCapabilities.ImageWireBinding.NONE, live.imageWireBinding());
        assertEquals(YoRealtimeCapabilities.ContextDeliveryMode.LIVE_CONTEXT_APPEND, live.contextDeliveryMode());
        assertFalse(live.supportsInlineToolImageDelivery());
        assertFalse(live.requiresAudioPrimerBeforeImage());
        assertFalse(live.serverVadAlwaysAutoCreatesResponse());

        // 4. QWEN (Omni vs non-Omni)
        assertEquals(YoRealtimeDialect.QWEN,
                YoRealtimeDialect.infer("https://dashscope.aliyuncs.com", "qwen3.8-omni-flash-realtime"));
        YoRealtimeCapabilities qwenOmni = YoRealtimeCapabilities.forDialectAndModel(
                YoRealtimeDialect.QWEN, "qwen3.8-omni-flash-realtime");
        assertEquals(YoRealtimeCapabilities.ServerVadAutoResponse.ALWAYS_AUTO, qwenOmni.serverVadAutoResponse());
        assertEquals(YoRealtimeCapabilities.ImageWireBinding.NEXT_AUDIO_COMMIT_BUFFER, qwenOmni.imageWireBinding());
        assertEquals(YoRealtimeCapabilities.ContextDeliveryMode.SYSTEM_MESSAGE_THEN_CREATE,
                qwenOmni.contextDeliveryMode());
        assertFalse(qwenOmni.supportsInlineToolImageDelivery());
        assertTrue(qwenOmni.requiresAudioPrimerBeforeImage());
        assertTrue(qwenOmni.serverVadAlwaysAutoCreatesResponse());

        YoRealtimeCapabilities qwenNonOmni = YoRealtimeCapabilities.forDialectAndModel(
                YoRealtimeDialect.QWEN, "qwen-audio-realtime");
        assertEquals(YoRealtimeCapabilities.ServerVadAutoResponse.ALWAYS_AUTO, qwenNonOmni.serverVadAutoResponse());
        assertEquals(YoRealtimeCapabilities.ImageWireBinding.NONE, qwenNonOmni.imageWireBinding());
        assertFalse(qwenNonOmni.visionInput());
        assertFalse(qwenNonOmni.supportsInlineToolImageDelivery());
        assertFalse(qwenNonOmni.requiresAudioPrimerBeforeImage());
        assertTrue(qwenNonOmni.serverVadAlwaysAutoCreatesResponse());

        // 5. GEMINI_LIVE
        assertEquals(YoRealtimeDialect.GEMINI_LIVE,
                YoRealtimeDialect.infer("https://generativelanguage.googleapis.com", "gemini-2.5-flash-native-audio-preview"));
        YoRealtimeCapabilities gemini = YoRealtimeCapabilities.forDialectAndModel(
                YoRealtimeDialect.GEMINI_LIVE, "gemini-2.5-flash-native-audio-preview");
        assertEquals(YoRealtimeCapabilities.ServerVadAutoResponse.ALWAYS_AUTO, gemini.serverVadAutoResponse());
        assertEquals(YoRealtimeCapabilities.ImageWireBinding.REALTIME_MEDIA_STREAM, gemini.imageWireBinding());
        assertEquals(YoRealtimeCapabilities.ContextDeliveryMode.SYSTEM_MESSAGE_THEN_CREATE,
                gemini.contextDeliveryMode());
        assertTrue(gemini.supportsInlineToolImageDelivery());
        assertFalse(gemini.requiresAudioPrimerBeforeImage());
        assertTrue(gemini.serverVadAlwaysAutoCreatesResponse());

        // 6. XAI_GROK
        assertEquals(YoRealtimeDialect.XAI_GROK,
                YoRealtimeDialect.infer("https://api.x.ai", "grok-voice-1"));
        assertEquals(YoRealtimeDialect.XAI_GROK,
                YoRealtimeDialect.infer("https://api.grok.com/v1", "custom-voice"));
        assertEquals(YoRealtimeDialect.XAI_GROK,
                YoRealtimeDialect.infer("https://proxy.example.com", "grok-voice-preview"));
        assertEquals(YoRealtimeDialect.XAI_GROK,
                YoRealtimeDialect.infer("https://proxy.example.com", "grok-3-realtime"));
        YoRealtimeCapabilities grok = YoRealtimeCapabilities.forDialectAndModel(
                YoRealtimeDialect.XAI_GROK, "grok-voice-1");
        assertEquals(YoRealtimeSessionKind.TURN_BASED_REALTIME, grok.sessionKind());
        assertTrue(grok.audioBidi());
        assertFalse(grok.visionInput());
        assertTrue(grok.toolCalling());
        assertFalse(grok.delegationSupported());
        assertFalse(grok.instructionAppendSupported());
        assertFalse(grok.commentaryAppendSupported());
        assertTrue(grok.dynamicSessionUpdate());
        assertTrue(grok.manualTurnControl());
        assertFalse(grok.semanticVad());
        assertTrue(grok.perTurnInstructions());
        assertFalse(grok.nativeFullDuplex());
        assertEquals(0, grok.maxImagePayloadBytes());
        assertEquals(YoRealtimeCapabilities.ServerVadAutoResponse.ALWAYS_AUTO, grok.serverVadAutoResponse());
        assertEquals(YoRealtimeCapabilities.ImageWireBinding.NONE, grok.imageWireBinding());
        assertEquals(YoRealtimeCapabilities.ContextDeliveryMode.PER_TURN_INSTRUCTIONS, grok.contextDeliveryMode());
        assertFalse(grok.supportsInlineToolImageDelivery());
        assertFalse(grok.requiresAudioPrimerBeforeImage());
        assertTrue(grok.serverVadAlwaysAutoCreatesResponse());
        assertFalse(grok.isFullFeatured());

        // Dialect property checks for XAI_GROK
        assertTrue(YoRealtimeDialect.XAI_GROK.holdsAudioUntilConfigured());
        assertFalse(YoRealtimeDialect.XAI_GROK.nativeFullDuplex());
        assertEquals(YoRealtimeSessionKind.TURN_BASED_REALTIME, YoRealtimeDialect.XAI_GROK.sessionKind());
        assertTrue(YoRealtimeDialect.XAI_GROK.supportsDynamicSessionUpdate());
        assertTrue(YoRealtimeDialect.XAI_GROK.supportsTools());
        assertFalse(YoRealtimeDialect.XAI_GROK.supportsDelegation());
        assertFalse(YoRealtimeDialect.XAI_GROK.supportsInstructionAppend());
        assertFalse(YoRealtimeDialect.XAI_GROK.supportsCommentaryAppend());
        assertFalse(YoRealtimeDialect.XAI_GROK.supportsImageInput());
        assertTrue(YoRealtimeDialect.XAI_GROK.supportsManualTurnControl());
        assertEquals(YoRealtimeConfig.DEFAULT_WIRE_SAMPLE_RATE_HZ,
                YoRealtimeDialect.XAI_GROK.defaultInputSampleRateHz());
        assertEquals("eve", YoRealtimeDialect.XAI_GROK.defaultVoice());
        assertNotNull(YoRealtimeDialect.XAI_GROK.defaultTranscription());
        assertEquals("grok-transcribe", YoRealtimeDialect.XAI_GROK.defaultTranscription().model());
        assertNull(YoRealtimeDialect.XAI_GROK.defaultNoiseReduction());

        // Backward-compatible 8-arg & 14-arg constructors derive the 3 enums cleanly
        YoRealtimeCapabilities legacy8 = new YoRealtimeCapabilities(
                YoRealtimeDialect.XAI_GROK, true, false, true, false, true, false, 0);
        assertEquals(YoRealtimeCapabilities.ServerVadAutoResponse.ALWAYS_AUTO, legacy8.serverVadAutoResponse());
        assertEquals(YoRealtimeCapabilities.ImageWireBinding.NONE, legacy8.imageWireBinding());
        assertEquals(YoRealtimeCapabilities.ContextDeliveryMode.PER_TURN_INSTRUCTIONS, legacy8.contextDeliveryMode());
    }

    @Test
    public void openAiGaEncodesRetentionRatioTruncationAndOmitsBetaHeader() throws Exception {
        YoRealtimeConfig config = YoRealtimeConfig.builder()
                .baseUrl("https://api.openai.com")
                .apiKey("sk-ga-test")
                .model("gpt-realtime")
                .applyDialectDefaults()
                .build();

        RealtimeWireProtocol wire = RealtimeWireProtocol.forDialect(YoRealtimeDialect.OPENAI_GA);
        Map<String, String> headers = wire.handshakeHeaders(config);
        assertEquals("Bearer sk-ga-test", headers.get("Authorization"));
        assertFalse(headers.containsKey("OpenAI-Beta"));

        JSONObject session = OpenAiRealtimeGaProtocol.INSTANCE.encodeSessionUpdate(config)
                .getJSONObject("session");
        JSONObject truncation = session.getJSONObject("truncation");
        assertEquals("retention_ratio", truncation.getString("type"));
        assertEquals(0.8, truncation.getDouble("retention_ratio"), 0.0001);
    }

    @Test
    public void geminiLiveSetupIncludesContextWindowCompressionAlongsideSessionResumption()
            throws Exception {
        YoRealtimeConfig config = YoRealtimeConfig.builder()
                .baseUrl("https://generativelanguage.googleapis.com")
                .apiKey("AIza-test")
                .model("gemini-2.5-flash-native-audio-preview")
                .resumptionHandle("handle-42")
                .build();

        JSONObject setup = new GeminiLiveProtocol().encodeSetup(config).getJSONObject("setup");
        assertTrue(setup.has("sessionResumption"));
        assertEquals("handle-42", setup.getJSONObject("sessionResumption").getString("handle"));
        assertTrue(setup.has("contextWindowCompression"));
        assertNotNull(setup.getJSONObject("contextWindowCompression").getJSONObject("slidingWindow"));
    }

    @Test
    public void qwenProtocolUsesNestedToolsImageBufferAndCapabilitiesContract() throws Exception {
        YoRealtimeTool weatherTool = YoRealtimeTool.function(
                "get_weather",
                "Get weather forecast",
                new JSONObject("{\"type\":\"object\",\"properties\":{\"city\":{\"type\":\"string\"}}}"));
        YoRealtimeConfig config = YoRealtimeConfig.builder()
                .baseUrl("https://dashscope.aliyuncs.com")
                .apiKey("sk-qwen")
                .model("qwen3.8-omni-flash-realtime")
                .tools(List.of(weatherTool))
                .build();

        JSONObject session = QwenRealtimeProtocol.INSTANCE.encodeSessionUpdate(config)
                .getJSONObject("session");
        JSONObject tool = session.getJSONArray("tools").getJSONObject(0);
        assertEquals("function", tool.getString("type"));
        assertTrue(tool.has("function"));
        assertEquals("get_weather", tool.getJSONObject("function").getString("name"));

        JSONObject imgFrame = QwenRealtimeProtocol.INSTANCE.encodeInput(
                new YoRealtimeInput.Image(new byte[]{1, 2, 3}));
        assertNotNull(imgFrame);
        assertEquals("input_image_buffer.append", imgFrame.getString("type"));

        YoRealtimeCapabilities caps = YoRealtimeCapabilities.resolve(config.baseUrl(), config.model());
        assertEquals(YoRealtimeCapabilities.ServerVadAutoResponse.ALWAYS_AUTO, caps.serverVadAutoResponse());
        assertEquals(YoRealtimeCapabilities.ImageWireBinding.NEXT_AUDIO_COMMIT_BUFFER, caps.imageWireBinding());
        assertTrue(caps.requiresAudioPrimerBeforeImage());
        assertFalse(caps.supportsInlineToolImageDelivery());
        assertTrue(caps.serverVadAlwaysAutoCreatesResponse());
    }

    @Test
    public void xaiGrokProtocolEncodesSessionPatchUrlHeadersAndRejectsImageAndSemanticVad()
            throws Exception {
        YoRealtimeTool tool = YoRealtimeTool.function(
                "play_music",
                "Play music track",
                new JSONObject("{\"type\":\"object\",\"properties\":{\"query\":{\"type\":\"string\"}}}"));
        YoRealtimeConfig config = YoRealtimeConfig.builder()
                .baseUrl("https://api.x.ai")
                .apiKey("xai-secret-key")
                .model("grok-voice-1")
                .instructions("Speak naturally.")
                .turnDetection(YoRealtimeTurnDetection.serverVadFor(YoRealtimeDialect.XAI_GROK, true))
                .tools(List.of(tool))
                .applyDialectDefaults()
                .build();

        assertEquals(YoRealtimeDialect.XAI_GROK, config.dialect());
        assertEquals("eve", config.voice());
        assertNotNull(config.transcription());
        assertEquals("grok-transcribe", config.transcription().model());
        assertNull(config.noiseReduction());

        RealtimeWireProtocol wire = RealtimeWireProtocol.forDialect(YoRealtimeDialect.XAI_GROK);
        assertEquals("wss://api.x.ai/v1/realtime?model=grok-voice-1", wire.webSocketUrl(config));
        Map<String, String> headers = wire.handshakeHeaders(config);
        assertEquals("Bearer xai-secret-key", headers.get("Authorization"));
        assertFalse(headers.containsKey("OpenAI-Beta"));

        // Handshake holds audio until session.updated
        RealtimeWireProtocol.InboundAction created = wire.onTextFrame(
                "{\"type\":\"session.created\",\"session\":{\"id\":\"grok_s1\"}}", config);
        assertTrue(created instanceof RealtimeWireProtocol.InboundAction.Handshake);
        RealtimeWireProtocol.InboundAction.Handshake createdHs =
                (RealtimeWireProtocol.InboundAction.Handshake) created;
        assertEquals(1, createdHs.replyFrames().size());
        assertFalse(createdHs.markReady());
        assertFalse(createdHs.emitOpened());

        JSONObject session = createdHs.replyFrames().get(0).getJSONObject("session");
        assertEquals("eve", session.getString("voice"));
        assertEquals("Speak naturally.", session.getString("instructions"));
        JSONObject td = session.getJSONObject("turn_detection");
        assertEquals("server_vad", td.getString("type"));
        assertEquals(0.5, td.getDouble("threshold"), 0.0001);
        assertEquals(300, td.getInt("prefix_padding_ms"));
        assertEquals(800, td.getInt("silence_duration_ms"));
        assertFalse(td.has("create_response"));
        assertFalse(td.has("interrupt_response"));
        assertFalse(td.has("eagerness"));

        JSONObject audio = session.getJSONObject("audio");
        JSONObject input = audio.getJSONObject("input");
        assertEquals("audio/pcm", input.getJSONObject("format").getString("type"));
        assertEquals(24_000, input.getJSONObject("format").getInt("rate"));
        assertEquals("grok-transcribe", input.getJSONObject("transcription").getString("model"));
        JSONObject output = audio.getJSONObject("output");
        assertEquals("audio/pcm", output.getJSONObject("format").getString("type"));
        assertEquals(24_000, output.getJSONObject("format").getInt("rate"));

        // Flat tools array
        JSONObject encodedTool = session.getJSONArray("tools").getJSONObject(0);
        assertEquals("function", encodedTool.getString("type"));
        assertEquals("play_music", encodedTool.getString("name"));
        assertFalse(encodedTool.has("function"));

        // Audio-only WS: image frames return null
        assertNull(wire.encodeInput(new YoRealtimeInput.Image(new byte[]{1, 2, 3}), config));

        // Assistant text content type matches GA output_text
        JSONObject assistantMsg = wire.encodeInput(
                new YoRealtimeInput.TextMessage("assistant", "Hello"), config);
        assertNotNull(assistantMsg);
        assertEquals("output_text", assistantMsg.getJSONObject("item")
                .getJSONArray("content").getJSONObject(0).getString("type"));

        // Patch encodes top-level voice/instructions/turn_detection/tools and omits create_response
        JSONObject patch = wire.encodeInput(new YoRealtimeInput.UpdateSession(
                new YoRealtimeTurnDetection.OpenAi(
                        YoRealtimeTurnDetection.Kind.SERVER_VAD, 0.6, 200, 500, "high", Boolean.FALSE, Boolean.TRUE),
                "ara",
                "Be brief.",
                List.of()), config);
        assertNotNull(patch);
        JSONObject patchSession = patch.getJSONObject("session");
        assertEquals("ara", patchSession.getString("voice"));
        assertEquals("Be brief.", patchSession.getString("instructions"));
        assertEquals(0, patchSession.getJSONArray("tools").length());
        JSONObject patchTd = patchSession.getJSONObject("turn_detection");
        assertEquals("server_vad", patchTd.getString("type"));
        assertEquals(0.6, patchTd.getDouble("threshold"), 0.0001);
        assertFalse(patchTd.has("create_response"));
        assertFalse(patchTd.has("interrupt_response"));
        assertFalse(patchTd.has("eagerness"));

        // Empty patch returns null
        assertNull(wire.encodeInput(new YoRealtimeInput.UpdateSession(null, null, null, null), config));

        // semanticVadForModel falls back safely to server_vad with null createResponse/interruptResponse
        YoRealtimeTurnDetection grokSemFallback = YoRealtimeTurnDetection.semanticVadForModel(
                YoRealtimeDialect.XAI_GROK, "grok-voice-1", true, "auto");
        assertTrue(grokSemFallback instanceof YoRealtimeTurnDetection.OpenAi);
        YoRealtimeTurnDetection.OpenAi openAiTd = (YoRealtimeTurnDetection.OpenAi) grokSemFallback;
        assertEquals(YoRealtimeTurnDetection.Kind.SERVER_VAD, openAiTd.kind());
        assertNull(openAiTd.createResponse());
        assertNull(openAiTd.interruptResponse());

        // Direct semantic_vad or Qwen/Native turn detection rejected for XAI_GROK at build time
        assertThrows(IllegalArgumentException.class, () -> YoRealtimeConfig.builder()
                .baseUrl("https://api.x.ai")
                .apiKey("xai-secret")
                .model("grok-voice-1")
                .turnDetection(YoRealtimeTurnDetection.OpenAi.semanticVad("auto"))
                .build());
        assertThrows(IllegalArgumentException.class, () -> YoRealtimeConfig.builder()
                .baseUrl("https://api.x.ai")
                .apiKey("xai-secret")
                .model("grok-voice-1")
                .turnDetection(YoRealtimeTurnDetection.Qwen.serverVad())
                .build());
        assertThrows(IllegalArgumentException.class, () -> YoRealtimeConfig.builder()
                .baseUrl("https://api.x.ai")
                .apiKey("xai-secret")
                .model("grok-voice-1")
                .turnDetection(new YoRealtimeTurnDetection.Native())
                .build());
    }

    @Test
    public void cumulativeInputAudioTranscriptionUpdatedEmitsOnlyIncrementalDeltasAndClearsOnCompleted()
            throws Exception {
        YoRealtimeConfig config = YoRealtimeConfig.builder()
                .baseUrl("https://api.x.ai")
                .apiKey("xai-secret")
                .model("grok-voice-1")
                .build();
        RealtimeWireProtocol wire = RealtimeWireProtocol.forDialect(YoRealtimeDialect.XAI_GROK);

        // First cumulative frame emits full initial text
        RealtimeWireProtocol.InboundAction a1 = wire.onTextFrame(
                "{\"type\":\"conversation.item.input_audio_transcription.updated\","
                        + "\"item_id\":\"item_1\",\"transcript\":\"Hello\"}", config);
        assertTrue(a1 instanceof RealtimeWireProtocol.InboundAction.Emit);
        YoRealtimeOutput.UserTranscriptDelta d1 =
                (YoRealtimeOutput.UserTranscriptDelta) ((RealtimeWireProtocol.InboundAction.Emit) a1).output();
        assertEquals("Hello", d1.delta());
        assertEquals("item_1", d1.itemId());

        // Duplicate identical cumulative frame is ignored
        RealtimeWireProtocol.InboundAction dup = wire.onTextFrame(
                "{\"type\":\"conversation.item.input_audio_transcription.updated\","
                        + "\"item_id\":\"item_1\",\"transcript\":\"Hello\"}", config);
        assertEquals(RealtimeWireProtocol.InboundAction.Ignore.INSTANCE, dup);

        // Extended cumulative frame emits only the new suffix
        RealtimeWireProtocol.InboundAction a2 = wire.onTextFrame(
                "{\"type\":\"conversation.item.input_audio_transcription.updated\","
                        + "\"item_id\":\"item_1\",\"transcript\":\"Hello Grok\"}", config);
        assertTrue(a2 instanceof RealtimeWireProtocol.InboundAction.Emit);
        YoRealtimeOutput.UserTranscriptDelta d2 =
                (YoRealtimeOutput.UserTranscriptDelta) ((RealtimeWireProtocol.InboundAction.Emit) a2).output();
        assertEquals(" Grok", d2.delta());
        assertEquals("item_1", d2.itemId());

        // Independent item_id tracks separately
        RealtimeWireProtocol.InboundAction otherItem = wire.onTextFrame(
                "{\"type\":\"conversation.item.input_audio_transcription.updated\","
                        + "\"item_id\":\"item_2\",\"transcript\":\"Second\"}", config);
        assertTrue(otherItem instanceof RealtimeWireProtocol.InboundAction.Emit);
        assertEquals("Second",
                ((YoRealtimeOutput.UserTranscriptDelta) ((RealtimeWireProtocol.InboundAction.Emit) otherItem).output())
                        .delta());

        // .completed emits final UserTranscript and clears tracker for item_1
        RealtimeWireProtocol.InboundAction completed = wire.onTextFrame(
                "{\"type\":\"conversation.item.input_audio_transcription.completed\","
                        + "\"item_id\":\"item_1\",\"transcript\":\"Hello Grok\"}", config);
        assertTrue(completed instanceof RealtimeWireProtocol.InboundAction.Emit);
        YoRealtimeOutput.UserTranscript finalTx =
                (YoRealtimeOutput.UserTranscript) ((RealtimeWireProtocol.InboundAction.Emit) completed).output();
        assertEquals("Hello Grok", finalTx.transcript());
        assertEquals("item_1", finalTx.itemId());

        // After .completed cleared item_1, a subsequent update for item_1 starts fresh
        RealtimeWireProtocol.InboundAction freshAfterComplete = wire.onTextFrame(
                "{\"type\":\"conversation.item.input_audio_transcription.updated\","
                        + "\"item_id\":\"item_1\",\"transcript\":\"Hello\"}", config);
        assertTrue(freshAfterComplete instanceof RealtimeWireProtocol.InboundAction.Emit);
        assertEquals("Hello",
                ((YoRealtimeOutput.UserTranscriptDelta) ((RealtimeWireProtocol.InboundAction.Emit) freshAfterComplete)
                        .output()).delta());

        // reset() clears all tracked item_ids
        wire.reset();
        RealtimeWireProtocol.InboundAction freshAfterReset = wire.onTextFrame(
                "{\"type\":\"conversation.item.input_audio_transcription.updated\","
                        + "\"item_id\":\"item_2\",\"transcript\":\"Second\"}", config);
        assertTrue(freshAfterReset instanceof RealtimeWireProtocol.InboundAction.Emit);
        assertEquals("Second",
                ((YoRealtimeOutput.UserTranscriptDelta) ((RealtimeWireProtocol.InboundAction.Emit) freshAfterReset)
                        .output()).delta());
    }
}
