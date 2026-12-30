package com.yovo.lib_ai.internal.responses;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.yovo.lib_ai.error.YoAiErrorKind;
import com.yovo.lib_ai.error.YoAiErrors;
import com.yovo.lib_ai.error.YoAiException;
import com.yovo.lib_ai.error.YoAiHttpException;
import com.yovo.lib_ai.internal.messages.MessageAccumulator;
import com.yovo.lib_ai.messages.YoMessage;
import com.yovo.lib_ai.messages.YoMessageContent;
import com.yovo.lib_ai.responses.YoResponseObject;
import com.yovo.lib_ai.responses.YoResponseStreamEvent;
import com.yovo.lib_ai.responses.YoResponseStreamListener;

import org.json.JSONObject;
import org.junit.Test;

public final class ResponsesAndMessagesStreamingTest {

    @Test
    public void responsesSessionNormalizesWebSocketUrlWithoutDoubleV1() {
        assertEquals("wss://api.openai.com/v1/responses",
                ResponsesSession.webSocketUrl("https://api.openai.com"));
        assertEquals("wss://api.openai.com/v1/responses",
                ResponsesSession.webSocketUrl("https://api.openai.com/"));
        assertEquals("wss://api.openai.com/v1/responses",
                ResponsesSession.webSocketUrl("https://api.openai.com/v1"));
        assertEquals("wss://api.openai.com/v1/responses",
                ResponsesSession.webSocketUrl("https://api.openai.com/v1/"));
        assertEquals("ws://127.0.0.1:8080/v1/responses",
                ResponsesSession.webSocketUrl("http://127.0.0.1:8080/v1/"));
    }

    @Test
    public void laneTableCleansUpFinishedCancelledAndFailedLanesAndClassifiesStreamErrors() throws Exception {
        ResponsesLaneTable lanes = new ResponsesLaneTable();
        YoResponseStreamListener noop = new YoResponseStreamListener() {
            @Override
            public void onEvent(YoResponseStreamEvent event) {
            }

            @Override
            public void onComplete(YoResponseObject response) {
            }

            @Override
            public void onFailure(YoAiException error) {
            }
        };

        lanes.begin("lane_complete", noop);
        assertEquals(1, lanes.activeLaneCount());
        lanes.push("lane_complete", new JSONObject("""
                {"type":"response.completed","stream_id":"lane_complete","response":{"id":"r1","status":"completed","output":[]}}
                """));
        assertFalse(lanes.isOpen("lane_complete"));
        assertEquals(0, lanes.activeLaneCount());

        lanes.begin("lane_cancel", noop);
        assertEquals(1, lanes.activeLaneCount());
        lanes.cancel("lane_cancel");
        assertEquals(0, lanes.activeLaneCount());

        lanes.begin("lane_fail", noop);
        ResponsesLaneTable.ResponsesDispatch failed = lanes.push("lane_fail", new JSONObject("""
                {"type":"response.failed","stream_id":"lane_fail","response":{"id":"r2","status":"failed","error":{"code":"rate_limit_exceeded","message":"Slow down"}}}
                """));
        assertNotNull(failed);
        assertTrue(failed.failure instanceof YoAiHttpException);
        assertEquals(YoAiErrorKind.RATE_LIMITED, YoAiErrors.kindOf(failed.failure));
        assertEquals(0, lanes.activeLaneCount());
    }

    @Test
    public void messageAccumulatorBuildsLargeMultiBlockStreamInLinearTime() throws Exception {
        MessageAccumulator accumulator = new MessageAccumulator();
        accumulator.apply(new JSONObject("""
                {"type":"message_start","message":{"id":"msg_big","type":"message","role":"assistant","content":[],"model":"claude","usage":{"input_tokens":10,"output_tokens":0}}}
                """));
        accumulator.apply(new JSONObject("""
                {"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":"Init: "}}
                """));
        accumulator.apply(new JSONObject("""
                {"type":"content_block_start","index":1,"content_block":{"type":"text","text":"Start: "}}
                """));
        accumulator.apply(new JSONObject("""
                {"type":"content_block_start","index":2,"content_block":{"type":"tool_use","id":"t1","name":"search","input":{}}}
                """));

        StringBuilder expectedThinking = new StringBuilder("Init: ");
        StringBuilder expectedText = new StringBuilder("Start: ");
        for (int i = 0; i < 3000; i++) {
            String chunk = "t" + i + " ";
            expectedThinking.append(chunk);
            expectedText.append(chunk);
            accumulator.apply(new JSONObject()
                    .put("type", "content_block_delta")
                    .put("index", 0)
                    .put("delta", new JSONObject().put("type", "thinking_delta").put("thinking", chunk)));
            accumulator.apply(new JSONObject()
                    .put("type", "content_block_delta")
                    .put("index", 1)
                    .put("delta", new JSONObject().put("type", "text_delta").put("text", chunk)));
        }
        accumulator.apply(new JSONObject("""
                {"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"sig_a"}}
                """));
        accumulator.apply(new JSONObject("""
                {"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"_b"}}
                """));
        accumulator.apply(new JSONObject("""
                {"type":"content_block_delta","index":2,"delta":{"type":"input_json_delta","partial_json":"{\\"q\\":\\"ok\\"}"}}
                """));
        accumulator.apply(new JSONObject("{\"type\":\"message_stop\"}"));

        YoMessage msg = accumulator.toMessage();
        assertEquals(3, msg.content().size());
        YoMessageContent thinking = msg.content().get(0);
        assertEquals(expectedThinking.toString(), thinking.text());
        assertEquals("sig_a_b", thinking.signature());
        assertEquals(expectedText.toString(), msg.text());
        assertEquals("ok", msg.content().get(2).input().getString("q"));
    }

    @Test
    public void responsesReducerHandlesLargeStreamsRefusalsArgumentsAndReasoning() throws Exception {
        ResponsesReducer reducer = new ResponsesReducer();
        reducer.apply(new JSONObject("""
                {"type":"response.created","response":{"id":"resp_big","status":"in_progress","model":"gpt-5","output":[]}}
                """));
        reducer.apply(new JSONObject("""
                {"type":"response.output_item.added","output_index":0,"item":{"type":"message","role":"assistant","content":[]}}
                """));
        reducer.apply(new JSONObject("""
                {"type":"response.output_item.added","output_index":1,"item":{"type":"function_call","name":"calc","call_id":"c1","arguments":""}}
                """));
        reducer.apply(new JSONObject("""
                {"type":"response.output_item.added","output_index":2,"item":{"type":"reasoning","summary":[]}}
                """));

        StringBuilder expectedText = new StringBuilder();
        for (int i = 0; i < 3000; i++) {
            String tok = "w" + i + " ";
            expectedText.append(tok);
            reducer.apply(new JSONObject()
                    .put("type", "response.output_text.delta")
                    .put("output_index", 0)
                    .put("content_index", 0)
                    .put("delta", tok));
        }
        // Type lock: function_call delta on message index 0 must be ignored
        reducer.apply(new JSONObject("""
                {"type":"response.function_call_arguments.delta","output_index":0,"delta":"ignored"}
                """));
        reducer.apply(new JSONObject("""
                {"type":"response.function_call_arguments.delta","output_index":1,"delta":"{\\"x\\":"}
                """));
        reducer.apply(new JSONObject("""
                {"type":"response.function_call_arguments.delta","output_index":1,"delta":"42}"}
                """));
        reducer.apply(new JSONObject("""
                {"type":"response.reasoning_summary_text.delta","output_index":2,"summary_index":0,"delta":"step 1, "}
                """));
        reducer.apply(new JSONObject("""
                {"type":"response.reasoning_summary_text.delta","output_index":2,"summary_index":0,"delta":"step 2"}
                """));
        reducer.apply(new JSONObject("""
                {"type":"response.refusal.delta","output_index":0,"content_index":1,"delta":"no "}
                """));
        reducer.apply(new JSONObject("""
                {"type":"response.refusal.delta","output_index":0,"content_index":1,"delta":"thanks"}
                """));

        YoResponseObject obj = reducer.toObject();
        assertEquals("resp_big", obj.id());
        assertEquals(3, obj.output().size());
        assertTrue(obj.text().startsWith(expectedText.toString()));
        assertTrue(obj.text().contains("no thanks"));
        assertEquals("{\"x\":42}", obj.output().get(1).arguments());
        assertTrue(obj.output().get(2).rawJson().contains("step 1, step 2"));
    }
}
