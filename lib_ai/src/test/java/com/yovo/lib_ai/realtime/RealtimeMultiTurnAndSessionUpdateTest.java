package com.yovo.lib_ai.realtime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public final class RealtimeMultiTurnAndSessionUpdateTest {

    @Test
    public void gaEncodesDynamicSessionUpdateAndTextMessages() throws Exception {
        YoRealtimeTurnDetection semantic = YoRealtimeTurnDetection.semanticVadFor(
                YoRealtimeDialect.OPENAI_GA, false);
        JSONObject updateFrame = OpenAiRealtimeGaProtocol.INSTANCE.encodeInput(
                YoRealtimeInput.UpdateSession.turnDetection(semantic));
        assertNotNull(updateFrame);
        assertEquals("session.update", updateFrame.getString("type"));
        JSONObject turnDetection = updateFrame.getJSONObject("session")
                .getJSONObject("audio")
                .getJSONObject("input")
                .getJSONObject("turn_detection");
        assertEquals("semantic_vad", turnDetection.getString("type"));
        assertEquals("auto", turnDetection.getString("eagerness"));
        assertFalse(turnDetection.getBoolean("interrupt_response"));

        JSONObject userText = OpenAiRealtimeGaProtocol.INSTANCE.encodeInput(
                new YoRealtimeInput.TextMessage("user", "继续刚才的话题"));
        assertNotNull(userText);
        assertEquals("conversation.item.create", userText.getString("type"));
        JSONObject item = userText.getJSONObject("item");
        assertEquals("user", item.getString("role"));
        JSONArray content = item.getJSONArray("content");
        assertEquals("input_text", content.getJSONObject(0).getString("type"));
        assertEquals("继续刚才的话题", content.getJSONObject(0).getString("text"));

        JSONObject assistantTextGa = OpenAiRealtimeGaProtocol.INSTANCE.encodeInput(
                new YoRealtimeInput.TextMessage("assistant", "好的，刚才说到这里"));
        assertNotNull(assistantTextGa);
        assertEquals("output_text", assistantTextGa.getJSONObject("item")
                .getJSONArray("content").getJSONObject(0).getString("type"));

        JSONObject assistantTextBeta = OpenAiRealtimeBetaProtocol.INSTANCE.encodeInput(
                new YoRealtimeInput.TextMessage("assistant", "好的"));
        assertNotNull(assistantTextBeta);
        assertEquals("text", assistantTextBeta.getJSONObject("item")
                .getJSONArray("content").getJSONObject(0).getString("type"));
    }

    @Test
    public void gaEmitsOpenedOnlyAfterSessionUpdated() throws Exception {
        YoRealtimeConfig config = YoRealtimeConfig.builder()
                .baseUrl("https://api.openai.com")
                .apiKey("sk-test")
                .model("gpt-realtime")
                .dialect(YoRealtimeDialect.OPENAI_GA)
                .build();

        RealtimeWireProtocol.InboundAction created = OpenAiRealtimeGaProtocol.INSTANCE.onTextFrame(
                "{\"type\":\"session.created\"}", config);
        RealtimeWireProtocol.InboundAction.Handshake h1 =
                (RealtimeWireProtocol.InboundAction.Handshake) created;
        assertFalse(h1.markReady());
        assertFalse(h1.emitOpened());
        assertEquals(1, h1.replyFrames().size());

        RealtimeWireProtocol.InboundAction updated = OpenAiRealtimeGaProtocol.INSTANCE.onTextFrame(
                "{\"type\":\"session.updated\"}", config);
        RealtimeWireProtocol.InboundAction.Handshake h2 =
                (RealtimeWireProtocol.InboundAction.Handshake) updated;
        assertTrue(h2.markReady());
        assertTrue(h2.emitOpened());
    }

    @Test
    public void gaParsesInputTranscriptDeltaResponseCreatedCommittedAndResponseIds() throws Exception {
        YoRealtimeConfig config = YoRealtimeConfig.builder()
                .baseUrl("https://api.openai.com")
                .apiKey("sk-test")
                .model("gpt-realtime")
                .dialect(YoRealtimeDialect.OPENAI_GA)
                .build();

        RealtimeWireProtocol.InboundAction committed = OpenAiRealtimeGaProtocol.INSTANCE.onTextFrame(
                "{\"type\":\"input_audio_buffer.committed\",\"item_id\":\"item_u1\"}", config);
        assertTrue(committed instanceof RealtimeWireProtocol.InboundAction.Emit);
        YoRealtimeOutput committedOut = ((RealtimeWireProtocol.InboundAction.Emit) committed).output();
        assertEquals(new YoRealtimeOutput.InputCommitted("item_u1"), committedOut);

        RealtimeWireProtocol.InboundAction userDelta = OpenAiRealtimeGaProtocol.INSTANCE.onTextFrame(
                "{\"type\":\"conversation.item.input_audio_transcription.delta\","
                        + "\"item_id\":\"item_u1\",\"delta\":\"你好\"}", config);
        YoRealtimeOutput userDeltaOut = ((RealtimeWireProtocol.InboundAction.Emit) userDelta).output();
        assertEquals(new YoRealtimeOutput.UserTranscriptDelta("你好", "item_u1"), userDeltaOut);

        RealtimeWireProtocol.InboundAction created = OpenAiRealtimeGaProtocol.INSTANCE.onTextFrame(
                "{\"type\":\"response.created\",\"response\":{\"id\":\"resp_42\"}}", config);
        YoRealtimeOutput createdOut = ((RealtimeWireProtocol.InboundAction.Emit) created).output();
        assertEquals(new YoRealtimeOutput.ResponseCreated("resp_42"), createdOut);

        RealtimeWireProtocol.InboundAction textDelta = OpenAiRealtimeGaProtocol.INSTANCE.onTextFrame(
                "{\"type\":\"response.output_audio_transcript.delta\","
                        + "\"response_id\":\"resp_42\",\"delta\":\"世界\"}", config);
        YoRealtimeOutput textOut = ((RealtimeWireProtocol.InboundAction.Emit) textDelta).output();
        assertEquals(new YoRealtimeOutput.AssistantText("世界", "resp_42"), textOut);

        RealtimeWireProtocol.InboundAction done = OpenAiRealtimeGaProtocol.INSTANCE.onTextFrame(
                "{\"type\":\"response.done\",\"response\":{\"id\":\"resp_42\",\"status\":\"completed\"}}",
                config);
        YoRealtimeOutput.ResponseDone doneOut = (YoRealtimeOutput.ResponseDone)
                ((RealtimeWireProtocol.InboundAction.Emit) done).output();
        assertEquals("resp_42", doneOut.responseId());
        assertEquals("completed", doneOut.status());
    }

    @Test
    public void dialectCapabilitiesDistinguishGaFromLive() {
        assertEquals(YoRealtimeSessionKind.TURN_BASED_REALTIME, YoRealtimeDialect.OPENAI_GA.sessionKind());
        assertTrue(YoRealtimeDialect.OPENAI_GA.supportsDynamicSessionUpdate());
        assertTrue(YoRealtimeDialect.OPENAI_GA.supportsTools());
        assertTrue(YoRealtimeDialect.OPENAI_GA.supportsImageInput());
        assertTrue(YoRealtimeDialect.OPENAI_GA.supportsTextInjection());
        assertTrue(YoRealtimeDialect.OPENAI_GA.supportsManualTurnControl());
        assertFalse(YoRealtimeDialect.OPENAI_GA.supportsDelegation());

        assertEquals(YoRealtimeSessionKind.FULL_DUPLEX_LIVE, YoRealtimeDialect.OPENAI_LIVE.sessionKind());
        assertFalse(YoRealtimeDialect.OPENAI_LIVE.supportsDynamicSessionUpdate());
        assertFalse(YoRealtimeDialect.OPENAI_LIVE.supportsTools());
        assertFalse(YoRealtimeDialect.OPENAI_LIVE.supportsImageInput());
        assertTrue(YoRealtimeDialect.OPENAI_LIVE.supportsTextInjection());
        assertTrue(YoRealtimeDialect.OPENAI_LIVE.supportsDelegation());
        assertTrue(YoRealtimeDialect.OPENAI_LIVE.supportsInstructionAppend());
        assertTrue(YoRealtimeDialect.OPENAI_LIVE.supportsCommentaryAppend());
        assertFalse(YoRealtimeDialect.OPENAI_LIVE.supportsManualTurnControl());
    }
}
