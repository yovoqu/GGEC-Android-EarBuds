package com.yovo.lib_ai.realtime;

import com.yovo.lib_ai.models.YoModelInference;
import com.yovo.lib_ai.models.YoModelInfo;
import com.yovo.lib_ai.models.YoModelRequirement;
import com.yovo.lib_ai.models.YoServiceEndpoints;
import com.yovo.lib_ai.models.YoServiceKind;
import com.yovo.lib_ai.models.spec.YoModelCategory;

import org.json.JSONObject;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * 验证 L0 AI SDK 对 ChatGPT Live、ChatGPT Realtime 与 Qwen Omni Realtime 的模型归类与协议隔离。
 */
public final class OpenAiLiveAndRealtimeIsolationTest {

    @Test
    public void classifiesLiveAndRealtimeIntoDistinctCategoriesAndServices() {
        assertEquals(YoModelCategory.LIVE, YoModelInference.categoryOf("gpt-live-1"));
        assertEquals(YoModelCategory.LIVE, YoModelInference.categoryOf("gpt-live-1.1"));
        assertEquals(YoModelCategory.LIVE, YoModelInference.categoryOf("gpt-live-1.2"));

        assertEquals(YoModelCategory.REALTIME, YoModelInference.categoryOf("gpt-realtime"));
        assertEquals(YoModelCategory.REALTIME, YoModelInference.categoryOf("gpt-realtime-1.5"));
        assertEquals(YoModelCategory.REALTIME, YoModelInference.categoryOf("gpt-realtime-2.1"));
        assertEquals(YoModelCategory.REALTIME, YoModelInference.categoryOf("gpt-realtime-mini"));
        assertEquals(YoModelCategory.REALTIME, YoModelInference.categoryOf("qwen3.8-omni-flash-realtime"));

        assertEquals(YoServiceKind.LIVE_SESSIONS, YoServiceKind.dedicatedFor(YoModelCategory.LIVE));
        assertEquals(YoServiceKind.REALTIME, YoServiceKind.dedicatedFor(YoModelCategory.REALTIME));
        assertTrue(YoModelCategory.LIVE.streamingVoice());
        assertTrue(YoModelCategory.REALTIME.streamingVoice());
        assertFalse(YoModelCategory.LIVE.canServe(YoModelCategory.REALTIME));
        assertFalse(YoModelCategory.REALTIME.canServe(YoModelCategory.LIVE));

        assertEquals("wss://api.openai.com/v1/live/sessions",
                YoServiceEndpoints.endpoint("https://api.openai.com", YoServiceKind.LIVE_SESSIONS, "gpt-live-1.1"));
        assertEquals("wss://api.openai.com/v1/realtime?model=gpt-realtime-2.1",
                YoServiceEndpoints.endpoint("https://api.openai.com", YoServiceKind.REALTIME, "gpt-realtime-2.1"));
        assertEquals("wss://dashscope.aliyuncs.com/api-ws/v1/realtime?model=qwen3.8-omni-flash-realtime",
                YoServiceEndpoints.endpoint("https://dashscope.aliyuncs.com", YoServiceKind.REALTIME, "qwen3.8-omni-flash-realtime"));
        assertEquals(com.yovo.lib_ai.error.YoAiErrorKind.BAD_REQUEST,
                RealtimeWireCodec.errorKindOf("", "", "<400> InternalError.Algo.InvalidParameter: Voice 'Cherry' is not supported."));
    }

    @Test
    public void chatGptCatalogSeparatesLiveAndRealtimeOffersAndCapabilities() {
        List<YoModelInfo> models = List.of(
                YoModelInfo.builder(YoModelInference.infer("gpt-realtime-2.1")).build(),
                YoModelInfo.builder(YoModelInference.infer("gpt-live-1.2")).build(),
                YoModelInfo.builder(YoModelInference.infer("gpt-4o")).build(),
                YoModelInfo.builder(YoModelInference.infer("whisper-1")).build());

        List<YoModelInfo> realtimeOnly = YoChatGptRealtime.offeredRealtime(models);
        List<YoModelInfo> liveOnly = YoChatGptRealtime.offeredLive(models);
        List<YoModelInfo> combined = YoChatGptRealtime.offered(models);

        assertEquals(1, realtimeOnly.size());
        assertEquals("gpt-realtime-2.1", realtimeOnly.get(0).id());
        assertEquals(1, liveOnly.size());
        assertEquals("gpt-live-1.2", liveOnly.get(0).id());
        assertEquals(2, combined.size());
        assertTrue(YoModelRequirement.live().fit(liveOnly.get(0).spec()).accepted());
        assertFalse(YoModelRequirement.realtime().fit(liveOnly.get(0).spec()).accepted());

        YoRealtimeCapabilities liveCaps = YoRealtimeCapabilities.resolve(
                YoChatGptRealtime.OFFICIAL_BASE_URL, "gpt-live-1.2");
        assertEquals(YoRealtimeSessionKind.FULL_DUPLEX_LIVE, liveCaps.sessionKind());
        assertTrue(liveCaps.nativeFullDuplex());
        assertTrue(liveCaps.delegationSupported());
        assertTrue(liveCaps.instructionAppendSupported());
        assertTrue(liveCaps.commentaryAppendSupported());
        assertFalse(liveCaps.toolCalling());
        assertFalse(liveCaps.visionInput());
        assertFalse(liveCaps.manualTurnControl());

        YoRealtimeCapabilities rtCaps = YoRealtimeCapabilities.resolve(
                YoChatGptRealtime.OFFICIAL_BASE_URL, "gpt-realtime-2.1");
        assertEquals(YoRealtimeSessionKind.TURN_BASED_REALTIME, rtCaps.sessionKind());
        assertFalse(rtCaps.nativeFullDuplex());
        assertFalse(rtCaps.delegationSupported());
        assertTrue(rtCaps.toolCalling());
        assertTrue(rtCaps.visionInput());
        assertTrue(rtCaps.manualTurnControl());
    }

    @Test
    public void openAiLiveProtocolEncodesOfficialSessionStartAndControlEvents() throws Exception {
        YoRealtimeConfig cfg = YoRealtimeConfig.builder()
                .baseUrl("https://api.openai.com")
                .apiKey("sk-test")
                .model("gpt-live-1.2")
                .instructions("Be concise")
                .voice("marin")
                .liveOptions(YoLiveSessionOptions.clientDelegation(YoLiveSessionOptions.SpeechEagerness.LOW))
                .applyDialectDefaults()
                .build();

        assertEquals(YoRealtimeDialect.OPENAI_LIVE, cfg.dialect());
        JSONObject start = OpenAiLiveProtocol.INSTANCE.encodeSessionStart(cfg);
        assertEquals("session.start", start.getString("type"));
        JSONObject session = start.getJSONObject("session");
        assertEquals("gpt-live-1.2", session.getString("model"));
        assertEquals("low", session.getString("speech_eagerness"));
        assertEquals("client", session.getJSONObject("delegation").getString("type"));
        assertEquals("marin", session.getJSONObject("audio").getJSONObject("output").getString("voice"));

        JSONObject instrAppend = OpenAiLiveProtocol.INSTANCE.encodeInput(
                new YoRealtimeInput.AppendInstructions("Speak softly", "del_1"));
        assertNotNull(instrAppend);
        assertEquals("session.instructions.append", instrAppend.getString("type"));
        assertEquals("del_1", instrAppend.getString("delegation_id"));
        assertEquals("Speak softly", instrAppend.getString("content"));

        JSONObject commentary = OpenAiLiveProtocol.INSTANCE.encodeInput(
                new YoRealtimeInput.AppendCommentary("Booking confirmed for 7:30 PM", "del_1"));
        assertNotNull(commentary);
        assertEquals("session.commentary.append", commentary.getString("type"));
        assertEquals("del_1", commentary.getString("delegation_id"));

        JSONObject thinking = OpenAiLiveProtocol.INSTANCE.encodeInput(
                new YoRealtimeInput.AppendThinking("Checking calendar", "del_1"));
        assertNotNull(thinking);
        assertEquals("session.thinking.append", thinking.getString("type"));

        // Session-wide append (delegationId == null) must explicitly serialize "delegation_id": null
        JSONObject globalText = OpenAiLiveProtocol.INSTANCE.encodeInput(
                new YoRealtimeInput.TextMessage("user", "Quick status check"));
        assertNotNull(globalText);
        assertEquals("session.commentary.append", globalText.getString("type"));
        assertTrue(globalText.has("delegation_id"));
        assertTrue(globalText.isNull("delegation_id"));

        JSONObject globalInstr = OpenAiLiveProtocol.INSTANCE.encodeInput(
                new YoRealtimeInput.AppendInstructions("Speak in Chinese", null));
        assertNotNull(globalInstr);
        assertEquals("session.instructions.append", globalInstr.getString("type"));
        assertTrue(globalInstr.has("delegation_id"));
        assertTrue(globalInstr.isNull("delegation_id"));

        assertTrue(OpenAiLiveProtocol.INSTANCE.onTextFrame(
                "{\"type\":\"session.commentary.appended\",\"start_ms\":10,\"end_ms\":20}", cfg)
                instanceof RealtimeWireProtocol.InboundAction.Ignore);
        assertTrue(OpenAiLiveProtocol.INSTANCE.onTextFrame(
                "{\"type\":\"session.instructions.appended\"}", cfg)
                instanceof RealtimeWireProtocol.InboundAction.Ignore);

        // 500-token hard budget guard on commentary/thinking/instructions append (ASCII & CJK)
        String longCjk = "实时语音全双工委派结果摘要测试内容".repeat(80);
        JSONObject clampedCjk = OpenAiLiveProtocol.INSTANCE.encodeInput(
                new YoRealtimeInput.AppendCommentary(longCjk, "del_9"));
        assertNotNull(clampedCjk);
        String clampedContent = clampedCjk.getString("content");
        assertTrue(clampedContent.endsWith("..."));
        assertTrue(OpenAiLiveProtocol.estimateLiveTokens(clampedContent) <= 500);

        String longAscii = "backend delegation status report payload ".repeat(120);
        JSONObject clampedAscii = OpenAiLiveProtocol.INSTANCE.encodeInput(
                new YoRealtimeInput.AppendThinking(longAscii, null));
        assertNotNull(clampedAscii);
        assertTrue(clampedAscii.isNull("delegation_id"));
        assertTrue(OpenAiLiveProtocol.estimateLiveTokens(clampedAscii.getString("content")) <= 500);

        // DelegationCreated preserves full envelope including offset_ms
        RealtimeWireProtocol.InboundAction delWithOffset = OpenAiLiveProtocol.INSTANCE.onTextFrame(
                "{\"type\":\"session.delegation.created\",\"offset_ms\":4250,\"delegation\":{\"id\":\"item_del_42\",\"type\":\"delegation\",\"target\":\"client\"}}",
                cfg);
        assertTrue(delWithOffset instanceof RealtimeWireProtocol.InboundAction.Emit);
        YoRealtimeOutput.DelegationCreated delOut =
                (YoRealtimeOutput.DelegationCreated) ((RealtimeWireProtocol.InboundAction.Emit) delWithOffset).output();
        assertEquals("item_del_42", delOut.delegationId());
        assertEquals("delegation", delOut.delegationType());
        assertEquals("client", delOut.target());
        assertNotNull(delOut.payloadJson());
        assertTrue(delOut.payloadJson().contains("\"offset_ms\":4250"));

        RealtimeWireProtocol.InboundAction action = OpenAiLiveProtocol.INSTANCE.onTextFrame(
                "{\"type\":\"session.delegation.created\",\"delegation\":{\"id\":\"del_9\",\"type\":\"client\",\"target\":\"lookup_order\"}}",
                cfg);
        assertTrue(action instanceof RealtimeWireProtocol.InboundAction.Emit);
        YoRealtimeOutput output = ((RealtimeWireProtocol.InboundAction.Emit) action).output();
        assertTrue(output instanceof YoRealtimeOutput.DelegationCreated);
        YoRealtimeOutput.DelegationCreated created = (YoRealtimeOutput.DelegationCreated) output;
        assertEquals("del_9", created.delegationId());
        assertEquals("client", created.delegationType());
        assertEquals("lookup_order", created.target());
    }
}
