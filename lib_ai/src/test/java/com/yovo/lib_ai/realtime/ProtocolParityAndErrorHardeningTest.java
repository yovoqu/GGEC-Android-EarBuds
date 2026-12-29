package com.yovo.lib_ai.realtime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;

import com.yovo.lib_ai.api.YoAiClient;
import com.yovo.lib_ai.catalog.YoPlatformCatalog;
import com.yovo.lib_ai.catalog.YoPlatformSettings;
import com.yovo.lib_ai.chat.YoChatChoice;
import com.yovo.lib_ai.chat.YoChatChunk;
import com.yovo.lib_ai.chat.YoChatCompletion;
import com.yovo.lib_ai.chat.YoChatMessage;
import com.yovo.lib_ai.error.YoAiErrorKind;
import com.yovo.lib_ai.error.YoAiErrors;
import com.yovo.lib_ai.error.YoAiException;
import com.yovo.lib_ai.error.YoAiHttpException;
import com.yovo.lib_ai.gemini.YoGeminiThinkingConfig;
import com.yovo.lib_ai.internal.chat.ChatAccumulator;
import com.yovo.lib_ai.internal.chat.ChatCodec;
import com.yovo.lib_ai.internal.gemini.GeminiCodec;
import com.yovo.lib_ai.internal.protocol.ProtocolSupport;
import com.yovo.lib_ai.internal.responses.ResponsesCodec;
import com.yovo.lib_ai.messages.YoMessage;
import com.yovo.lib_ai.messages.YoMessageRequest;
import com.yovo.lib_ai.messages.YoMessageStreamEvent;
import com.yovo.lib_ai.messages.YoMessageStreamListener;
import com.yovo.lib_ai.models.AnthropicModelListing;
import com.yovo.lib_ai.models.YoModelPage;
import com.yovo.lib_ai.models.YoServiceEndpoints;
import com.yovo.lib_ai.models.YoServiceKind;
import com.yovo.lib_ai.models.spec.YoModelCapability;
import com.yovo.lib_ai.platform.YoPlatform;
import com.yovo.lib_ai.platform.YoServiceTarget;
import com.yovo.lib_ai.platform.anthropic.AnthropicPlatform;
import com.yovo.lib_ai.platform.openai.OpenAiPlatform;
import com.yovo.lib_ai.platform.qwen.QwenPlatform;
import com.yovo.lib_ai.responses.YoResponseObject;
import com.yovo.lib_ai.responses.YoResponseRequest;
import com.yovo.lib_ai.responses.YoResponseStreamEvent;
import com.yovo.lib_ai.responses.YoResponseStreamListener;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;

/**
 * Protocol parity, error classification, streaming accumulator, and realtime edge-case hardening tests.
 */
public final class ProtocolParityAndErrorHardeningTest {

    @Test
    public void httpExceptionClassifiesOpenAiErrorCodesAccurately() {
        YoAiHttpException contextLength = ProtocolSupport.httpException(
                400,
                "req_ctx",
                "{\"error\":{\"type\":\"invalid_request_error\",\"code\":\"context_length_exceeded\","
                        + "\"message\":\"Maximum context length is 128000 tokens.\"}}");
        assertEquals(YoAiErrorKind.CONTEXT_LENGTH, YoAiErrors.kindOf(contextLength));
        assertEquals("context_length_exceeded", contextLength.errorType());

        YoAiHttpException unknownParam = ProtocolSupport.httpException(
                400,
                "req_param",
                "{\"error\":{\"type\":\"invalid_request_error\",\"code\":\"unknown_parameter\","
                        + "\"message\":\"Unknown parameter: foo\"}}");
        assertEquals(YoAiErrorKind.UNSUPPORTED_PARAM, YoAiErrors.kindOf(unknownParam));

        YoAiHttpException contentPolicy = ProtocolSupport.httpException(
                400,
                "req_policy",
                "{\"error\":{\"type\":\"invalid_request_error\",\"code\":\"content_policy_violation\","
                        + "\"message\":\"Blocked by safety policy\"}}");
        assertEquals(YoAiErrorKind.CONTENT_FILTERED, YoAiErrors.kindOf(contentPolicy));
    }

    @Test
    public void midStreamSseErrorsClassifyAsRetryableHttpExceptions() throws Exception {
        // Chat SSE mid-stream rate limit error
        YoAiHttpException chatRateLimit = assertThrows(YoAiHttpException.class, () ->
                ChatCodec.decodeChunk(
                        "{\"error\":{\"type\":\"rate_limit_error\",\"code\":\"rate_limit_exceeded\","
                                + "\"message\":\"Rate limit reached\"}}"));
        assertEquals(429, chatRateLimit.statusCode());
        assertEquals(YoAiErrorKind.RATE_LIMITED, YoAiErrors.kindOf(chatRateLimit));
        assertTrue(YoAiErrors.retryable(YoAiErrors.kindOf(chatRateLimit)));

        // Gemini SSE mid-stream overloaded / unavailable error
        YoAiHttpException geminiOverloaded = assertThrows(YoAiHttpException.class, () ->
                GeminiCodec.decodeResponse(
                        "{\"error\":{\"code\":503,\"status\":\"UNAVAILABLE\","
                                + "\"message\":\"Model overloaded\",\"retryDelay\":\"3s\"}}"));
        assertEquals(503, geminiOverloaded.statusCode());
        assertEquals(YoAiErrorKind.OVERLOADED, YoAiErrors.kindOf(geminiOverloaded));
        assertEquals(3_000L, geminiOverloaded.retryAfterMs());

        // Anthropic Messages SSE mid-stream overloaded_error -> 529 OVERLOADED (retryable)
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse()
                    .setHeader("Content-Type", "text/event-stream")
                    .setBody("event: error\ndata: {\"type\":\"error\",\"error\":{\"type\":\"overloaded_error\","
                            + "\"message\":\"Overloaded\"}}\n\n"));
            String baseUrl = server.url("/").toString().replaceAll("/+$", "");
            try (YoAiClient client = YoAiClient.builder()
                    .platform(AnthropicPlatform.builder().baseUrl(baseUrl).apiKey("sk-ant").build())
                    .callbackExecutor(Runnable::run)
                    .build()) {
                CountDownLatch latch = new CountDownLatch(1);
                AtomicReference<YoAiException> failure = new AtomicReference<>();
                client.messages().stream(
                        YoMessageRequest.builder()
                                .model("claude-sonnet-4-5")
                                .maxTokens(128)
                                .addUserMessage("hi")
                                .build(),
                        new YoMessageStreamListener() {
                            @Override
                            public void onEvent(@NonNull YoMessageStreamEvent event) {
                            }

                            @Override
                            public void onComplete(@NonNull YoMessage message) {
                                latch.countDown();
                            }

                            @Override
                            public void onFailure(@NonNull YoAiException error) {
                                failure.set(error);
                                latch.countDown();
                            }
                        });
                assertTrue(latch.await(5, TimeUnit.SECONDS));
                assertTrue(failure.get() instanceof YoAiHttpException);
                YoAiHttpException http = (YoAiHttpException) failure.get();
                assertEquals(529, http.statusCode());
                assertEquals(YoAiErrorKind.OVERLOADED, YoAiErrors.kindOf(http));
                assertTrue(YoAiErrors.retryable(YoAiErrors.kindOf(http)));
            }
        }

        // OpenAI Responses SSE mid-stream response.failed with rate_limit_exceeded -> 429 RATE_LIMITED
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse()
                    .setHeader("Content-Type", "text/event-stream")
                    .setBody("data: {\"type\":\"response.failed\",\"response\":{\"id\":\"resp_1\","
                            + "\"status\":\"failed\",\"error\":{\"code\":\"rate_limit_exceeded\","
                            + "\"message\":\"Too many requests\"}}}\n\n"));
            String baseUrl = server.url("/").toString().replaceAll("/+$", "");
            try (YoAiClient client = YoAiClient.builder()
                    .platform(OpenAiPlatform.builder().baseUrl(baseUrl).apiKey("sk-oai").build())
                    .callbackExecutor(Runnable::run)
                    .build()) {
                CountDownLatch latch = new CountDownLatch(1);
                AtomicReference<YoAiException> failure = new AtomicReference<>();
                client.responses().stream(
                        YoResponseRequest.builder()
                                .model("gpt-4o-mini")
                                .input("hi")
                                .build(),
                        new YoResponseStreamListener() {
                            @Override
                            public void onEvent(@NonNull YoResponseStreamEvent event) {
                            }

                            @Override
                            public void onComplete(@NonNull YoResponseObject response) {
                                latch.countDown();
                            }

                            @Override
                            public void onFailure(@NonNull YoAiException error) {
                                failure.set(error);
                                latch.countDown();
                            }
                        });
                assertTrue(latch.await(5, TimeUnit.SECONDS));
                assertTrue(failure.get() instanceof YoAiHttpException);
                YoAiHttpException http = (YoAiHttpException) failure.get();
                assertEquals(429, http.statusCode());
                assertEquals(YoAiErrorKind.RATE_LIMITED, YoAiErrors.kindOf(http));
            }
        }
    }

    @Test
    public void chatAccumulatorPreservesReasoningContentAndRefusal() throws Exception {
        ChatAccumulator accumulator = new ChatAccumulator();
        accumulator.add(new YoChatChunk(
                "cmpl_1",
                "deepseek-reasoner",
                List.of(new YoChatChoice(0, YoChatMessage.builder()
                        .role("assistant")
                        .reasoningContent("Step 1. ")
                        .build(), null)),
                null,
                "{}"));
        accumulator.add(new YoChatChunk(
                "cmpl_1",
                "deepseek-reasoner",
                List.of(new YoChatChoice(0, YoChatMessage.builder()
                        .role("assistant")
                        .reasoningContent("Step 2.")
                        .content("Final answer")
                        .refusal("Partial refusal")
                        .build(), "stop")),
                null,
                "{}"));

        YoChatCompletion completion = accumulator.toCompletion();
        YoChatMessage message = completion.choices().get(0).message();
        assertNotNull(message);
        assertEquals("Step 1. Step 2.", message.reasoningContent());
        assertEquals("Final answer", message.content());
        assertEquals("Partial refusal", message.refusal());

        JSONObject rawMessage = new JSONObject(completion.rawJson())
                .getJSONArray("choices").getJSONObject(0).getJSONObject("message");
        assertEquals("Step 1. Step 2.", rawMessage.getString("reasoning_content"));
        assertEquals("Partial refusal", rawMessage.getString("refusal"));
    }

    @Test
    public void geminiLiveEmitsSingleCancelledResponseDoneWhenInterruptedAndTurnCompleteCoOccur()
            throws Exception {
        YoRealtimeConfig config = YoRealtimeConfig.builder()
                .baseUrl("https://generativelanguage.googleapis.com")
                .apiKey("AIza-live")
                .model("gemini-2.5-flash-native-audio-preview")
                .build();
        GeminiLiveProtocol protocol = new GeminiLiveProtocol();

        RealtimeWireProtocol.InboundAction action = protocol.onTextFrame(
                "{\"serverContent\":{\"interrupted\":true,\"turnComplete\":true},"
                        + "\"usageMetadata\":{\"promptTokenCount\":10,\"responseTokenCount\":5,\"totalTokenCount\":15}}",
                config);
        assertTrue(action instanceof RealtimeWireProtocol.InboundAction.EmitAll);
        List<RealtimeWireProtocol.InboundAction.Emit> emits =
                ((RealtimeWireProtocol.InboundAction.EmitAll) action).events();
        assertEquals(2, emits.size());
        assertTrue(emits.get(0).output() instanceof YoRealtimeOutput.SpeechStarted);
        assertTrue(emits.get(1).output() instanceof YoRealtimeOutput.ResponseDone);
        YoRealtimeOutput.ResponseDone done = (YoRealtimeOutput.ResponseDone) emits.get(1).output();
        assertEquals("cancelled", done.status());
        assertNotNull(done.usage());
        assertEquals(15, done.usage().totalTokens());
    }

    @Test
    public void geminiLiveToolOutputFollowedByEmptyCreateResponseDoesNotFireExtraTurn() throws Exception {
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
                    .apiKey("AIza-live")
                    .model("gemini-2.5-flash-native-audio-preview")
                    .dialect(YoRealtimeDialect.GEMINI_LIVE)
                    .build();

            try (YoRealtime.Connection conn = YoRealtime.open(config, outputs::add)) {
                assertTrue(outputs.poll(3, TimeUnit.SECONDS) instanceof YoRealtimeOutput.Opened);
                JSONObject setup = serverReceived.poll(3, TimeUnit.SECONDS);
                assertNotNull(setup);
                assertTrue(setup.has("setup"));

                serverSocket[0].send(
                        "{\"toolCall\":{\"functionCalls\":[{\"id\":\"tc_9\",\"name\":\"get_battery\",\"args\":{}}]}}");
                assertTrue(outputs.poll(3, TimeUnit.SECONDS) instanceof YoRealtimeOutput.ResponseCreated);
                assertTrue(outputs.poll(3, TimeUnit.SECONDS) instanceof YoRealtimeOutput.ToolCall);

                conn.send(new YoRealtimeInput.ToolOutput("tc_9", "{\"level\":95}"));
                conn.send(new YoRealtimeInput.CreateResponse());

                JSONObject toolResp = serverReceived.poll(3, TimeUnit.SECONDS);
                assertNotNull(toolResp);
                assertTrue(toolResp.has("toolResponse"));

                // Gemini completes the turn automatically after toolResponse; NO extra clientContent must be sent
                serverSocket[0].send("{\"serverContent\":{\"turnComplete\":true}}");
                assertTrue(outputs.poll(3, TimeUnit.SECONDS) instanceof YoRealtimeOutput.ResponseDone);
                assertNull("No spurious clientContent turnComplete should be sent after Gemini toolResponse",
                        serverReceived.poll(250, TimeUnit.MILLISECONDS));
            }
        }
    }

    @Test
    public void realtimeWireCodecMapsGrpcErrorsAndRetryDelayAndOpenAiLiveUsage() throws Exception {
        assertEquals(YoAiErrorKind.RATE_LIMITED,
                RealtimeWireCodec.errorKindOf("RESOURCE_EXHAUSTED", "429", "Quota exceeded"));
        assertEquals(YoAiErrorKind.BAD_REQUEST,
                RealtimeWireCodec.errorKindOf("INVALID_ARGUMENT", "400", "Bad field"));
        assertEquals(YoAiErrorKind.AUTHENTICATION,
                RealtimeWireCodec.errorKindOf("UNAUTHENTICATED", "401", "Invalid credentials"));

        YoRealtimeOutput.Failed failed = RealtimeWireCodec.errorOf(new JSONObject(
                "{\"error\":{\"status\":\"RESOURCE_EXHAUSTED\",\"code\":429,"
                        + "\"message\":\"Rate limited\",\"retryDelay\":\"4.5s\"}}"), false);
        assertNotNull(failed);
        assertEquals(YoAiErrorKind.RATE_LIMITED, failed.kind());
        assertEquals(4_500L, failed.retryAfterMs());

        YoRealtimeConfig liveCfg = YoRealtimeConfig.builder()
                .baseUrl("https://api.openai.com")
                .apiKey("sk-live")
                .model("gpt-live-1.1")
                .build();
        RealtimeWireProtocol.InboundAction usageAction = OpenAiLiveProtocol.INSTANCE.onTextFrame(
                "{\"type\":\"session.usage.updated\",\"usage\":{\"input_tokens\":12,\"output_tokens\":8,\"total_tokens\":20}}",
                liveCfg);
        assertTrue(usageAction instanceof RealtimeWireProtocol.InboundAction.Emit);
        YoRealtimeOutput.UsageUpdated usageUpdated =
                (YoRealtimeOutput.UsageUpdated) ((RealtimeWireProtocol.InboundAction.Emit) usageAction).output();
        assertNotNull(usageUpdated.usage());
        assertEquals(20, usageUpdated.usage().totalTokens());

        RealtimeWireProtocol.InboundAction transcriptDoneAction = OpenAiLiveProtocol.INSTANCE.onTextFrame(
                "{\"type\":\"session.output_transcript.done\",\"transcript\":\"All set.\"}",
                liveCfg);
        assertTrue(transcriptDoneAction instanceof RealtimeWireProtocol.InboundAction.Emit);
        YoRealtimeOutput.AssistantTranscriptDone done =
                (YoRealtimeOutput.AssistantTranscriptDone) ((RealtimeWireProtocol.InboundAction.Emit) transcriptDoneAction).output();
        assertEquals("All set.", done.transcript());
    }

    @Test
    public void endpointsDialectTurnDetectionAnthropicQwenGeminiAndResponsesParityChecks() throws Exception {
        // YoServiceEndpoints Gemini Live & Gemini version deduplication
        assertEquals(
                "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent",
                YoServiceEndpoints.endpoint(
                        "https://generativelanguage.googleapis.com",
                        YoServiceKind.REALTIME,
                        "gemini-2.5-flash-native-audio-preview"));
        assertEquals(
                "https://generativelanguage.googleapis.com/v1/models/gemini-2.5-pro:generateContent",
                YoServiceEndpoints.geminiGenerateContent(
                        "https://generativelanguage.googleapis.com/v1", "gemini-2.5-pro"));
        assertEquals(
                "https://generativelanguage.googleapis.com/v1alpha/models/gemini-2.5-pro:generateContent",
                YoServiceEndpoints.geminiGenerateContent(
                        "https://generativelanguage.googleapis.com/v1alpha", "gemini-2.5-pro"));

        // Dialect inference must not route non-Qwen "omni" models to QWEN
        assertEquals(YoRealtimeDialect.OPENAI_GA,
                YoRealtimeDialect.infer("https://api.openai.com", "custom-omni-realtime"));
        assertEquals(YoRealtimeDialect.QWEN,
                YoRealtimeDialect.infer("https://dashscope.aliyuncs.com", "qwen3.8-omni-flash-realtime"));

        // Slash-prefixed Qwen model IDs in semanticVadForModel
        YoRealtimeTurnDetection.Qwen prefixed38 = (YoRealtimeTurnDetection.Qwen)
                YoRealtimeTurnDetection.semanticVadForModel(
                        YoRealtimeDialect.QWEN, "alibaba/qwen3.8-omni-flash-realtime", true, "auto");
        assertEquals(YoRealtimeTurnDetection.Qwen.SEMANTIC_VAD_EC, prefixed38.type());

        // AnthropicModelListing marks Claude models with FUNCTION_CALLING
        YoModelPage page = new AnthropicModelListing(new YoServiceTarget("https://api.anthropic.com", Map.of()))
                .decode("{\"data\":[{\"id\":\"claude-sonnet-4-5\",\"display_name\":\"Claude Sonnet 4.5\"}]}");
        assertTrue(page.models().get(0).spec().capability(YoModelCapability.FUNCTION_CALLING).confirmed());

        // QwenPlatform derives international apiBaseUrl from custom baseUrl host origin
        YoPlatform intlQwen = YoPlatformCatalog.standard().create(
                YoPlatformSettings.builder(QwenPlatform.ID)
                        .apiKey("sk-intl")
                        .baseUrl("https://dashscope-intl.aliyuncs.com/compatible-mode/v1")
                        .build());
        assertEquals("https://dashscope-intl.aliyuncs.com/compatible-mode", intlQwen.chatTarget().baseUrl());
        assertEquals("https://dashscope-intl.aliyuncs.com", intlQwen.apiTarget().baseUrl());

        // YoGeminiThinkingConfig disallows thinkingLevel + thinkingBudget together
        assertThrows(IllegalArgumentException.class, () -> YoGeminiThinkingConfig.builder()
                .thinkingLevel(YoGeminiThinkingConfig.ThinkingLevel.HIGH)
                .thinkingBudget(1024)
                .build());
        assertNotNull(YoGeminiThinkingConfig.builder()
                .thinkingLevel(YoGeminiThinkingConfig.ThinkingLevel.MEDIUM)
                .includeThoughts(true)
                .build());

        // ResponsesCodec decodes refusal content parts
        YoResponseObject refused = ResponsesCodec.decodeResponse("""
                {
                  "id": "resp_refusal",
                  "status": "completed",
                  "model": "gpt-4o",
                  "output": [
                    {
                      "type": "message",
                      "id": "msg_1",
                      "role": "assistant",
                      "status": "completed",
                      "content": [
                        {"type": "refusal", "refusal": "I cannot assist with that request."}
                      ]
                    }
                  ]
                }
                """);
        assertEquals("I cannot assist with that request.", refused.text());

        // QwenRealtimeProtocol respects config.outputModalities() in encodeCreateResponse
        YoRealtimeConfig textOnlyQwen = YoRealtimeConfig.builder()
                .baseUrl("https://dashscope.aliyuncs.com")
                .apiKey("sk-qwen")
                .model("qwen3.8-omni-flash-realtime")
                .outputModalities(List.of(YoRealtimeOutputModality.TEXT))
                .build();
        JSONObject createFrame = QwenRealtimeProtocol.INSTANCE.encodeInput(
                new YoRealtimeInput.CreateResponse("Answer briefly"), textOnlyQwen);
        assertNotNull(createFrame);
        JSONArray modalities = createFrame.getJSONObject("response").getJSONArray("modalities");
        assertEquals(1, modalities.length());
        assertEquals("text", modalities.getString(0));
        assertFalse("AUDIO should not be forced when config specifies TEXT only",
                createFrame.getJSONObject("response").toString().contains("audio"));
        assertEquals("Answer briefly", createFrame.getJSONObject("response").getString("instructions"));
    }
}
