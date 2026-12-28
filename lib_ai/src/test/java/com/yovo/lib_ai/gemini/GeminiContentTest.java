package com.yovo.lib_ai.gemini;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;

import com.yovo.lib_ai.api.YoAiClient;
import com.yovo.lib_ai.api.YoProtocol;
import com.yovo.lib_ai.catalog.YoPlatformCatalog;
import com.yovo.lib_ai.catalog.YoPlatformDescriptor;
import com.yovo.lib_ai.catalog.YoPlatformSettings;
import com.yovo.lib_ai.completion.YoCompletionEvent;
import com.yovo.lib_ai.completion.YoCompletionListener;
import com.yovo.lib_ai.completion.YoCompletionRequest;
import com.yovo.lib_ai.completion.YoCompletionResult;
import com.yovo.lib_ai.completion.YoCompletionTurn;
import com.yovo.lib_ai.completion.YoFinishReason;
import com.yovo.lib_ai.error.YoAiException;
import com.yovo.lib_ai.models.YoModelInfo;
import com.yovo.lib_ai.models.YoModelInference;
import com.yovo.lib_ai.models.spec.YoModelCategory;
import com.yovo.lib_ai.platform.YoPlatform;
import com.yovo.lib_ai.platform.gemini.GeminiPlatform;
import com.yovo.lib_ai.retrieval.YoEmbeddingRequest;
import com.yovo.lib_ai.retrieval.YoEmbeddingResult;
import com.yovo.lib_ai.retrieval.YoTokenCountRequest;
import com.yovo.lib_ai.retrieval.YoTokenCountResult;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;

/**
 * Google Gemini 全家桶测试：SSE 流式文本、Thinking、FunctionCall、Structured Output、
 * cachedContent、Embeddings（单条 + 批量）、TokenCounter、模型列表与统一补全适配。
 */
public final class GeminiContentTest {

    @Test
    public void streamsThinkingTextFunctionCallStructuredOutputAndCachedContent() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            String sseBody = ""
                    + "data: {\"responseId\":\"resp_gem_1\",\"modelVersion\":\"gemini-2.5-pro\","
                    + "\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"text\":\"Checking weather\",\"thought\":true,\"thoughtSignature\":\"sig_1\"}]}}]}\n\n"
                    + "data: {\"responseId\":\"resp_gem_1\",\"modelVersion\":\"gemini-2.5-pro\","
                    + "\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"text\":\"{\\\"city\\\":\"}]}}]}\n\n"
                    + "data: {\"responseId\":\"resp_gem_1\",\"modelVersion\":\"gemini-2.5-pro\","
                    + "\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"text\":\"\\\"SZ\\\"}\"},{\"functionCall\":{\"id\":\"fc_1\",\"name\":\"get_weather\",\"args\":{\"city\":\"SZ\"}}}]},\"finishReason\":\"STOP\"}],"
                    + "\"usageMetadata\":{\"promptTokenCount\":120,\"candidatesTokenCount\":25,\"totalTokenCount\":175,\"thoughtsTokenCount\":30,\"cachedContentTokenCount\":80}}\n\n";
            server.enqueue(new MockResponse()
                    .setHeader("Content-Type", "text/event-stream")
                    .setBody(sseBody));

            String baseUrl = server.url("/").toString().replaceAll("/+$", "");
            YoPlatform platform = YoPlatformCatalog.standard().create(
                    YoPlatformSettings.builder(GeminiPlatform.ID)
                            .apiKey("AIza-test-key")
                            .baseUrl(baseUrl)
                            .build());
            try (YoAiClient client = YoAiClient.builder()
                    .platform(platform)
                    .callbackExecutor(Runnable::run)
                    .build()) {
                JSONObject toolSchema = new JSONObject()
                        .put("type", "OBJECT")
                        .put("properties", new JSONObject().put("city", new JSONObject().put("type", "STRING")));
                JSONObject responseSchema = new JSONObject()
                        .put("type", "OBJECT")
                        .put("properties", new JSONObject().put("city", new JSONObject().put("type", "STRING")));

                YoGeminiRequest request = YoGeminiRequest.builder()
                        .model("gemini-2.5-pro")
                        .systemInstruction("Return structured JSON")
                        .cachedContent("cachedContents/ctx-001")
                        .addContent(YoGeminiTurn.user(List.of(
                                YoGeminiPart.text("What is the weather in SZ?"),
                                YoGeminiPart.inlineData("image/jpeg", new byte[]{1, 2, 3}))))
                        .addTool(YoGeminiTool.function("get_weather", "Lookup city weather", toolSchema))
                        .thinkingConfig(YoGeminiThinkingConfig.builder()
                                .thinkingLevel(YoGeminiThinkingConfig.ThinkingLevel.HIGH)
                                .thinkingBudget(2048)
                                .includeThoughts(true)
                                .build())
                        .responseSchema(YoGeminiResponseSchema.jsonSchema(responseSchema))
                        .temperature(0.2)
                        .maxOutputTokens(512)
                        .build();

                CountDownLatch done = new CountDownLatch(1);
                List<String> textDeltas = new ArrayList<>();
                List<String> thoughtDeltas = new ArrayList<>();
                List<YoGeminiPart> calls = new ArrayList<>();
                AtomicReference<YoGeminiResponse> completedRef = new AtomicReference<>();
                AtomicReference<YoAiException> failureRef = new AtomicReference<>();

                client.gemini().stream(request, new YoGeminiStreamListener() {
                    @Override
                    public void onTextDelta(@NonNull String delta) {
                        textDeltas.add(delta);
                    }

                    @Override
                    public void onThoughtDelta(@NonNull String delta) {
                        thoughtDeltas.add(delta);
                    }

                    @Override
                    public void onFunctionCall(@NonNull YoGeminiPart functionCall) {
                        calls.add(functionCall);
                    }

                    @Override
                    public void onComplete(@NonNull YoGeminiResponse response) {
                        completedRef.set(response);
                        done.countDown();
                    }

                    @Override
                    public void onFailure(@NonNull YoAiException error) {
                        failureRef.set(error);
                        done.countDown();
                    }
                });

                assertTrue(done.await(5, TimeUnit.SECONDS));
                assertEquals(null, failureRef.get());

                RecordedRequest recorded = server.takeRequest();
                assertEquals("/v1beta/models/gemini-2.5-pro:streamGenerateContent?alt=sse", recorded.getPath());
                assertEquals("AIza-test-key", recorded.getHeader("x-goog-api-key"));
                JSONObject sent = new JSONObject(recorded.getBody().readUtf8());
                assertEquals("cachedContents/ctx-001", sent.getString("cachedContent"));
                assertEquals("Return structured JSON",
                        sent.getJSONObject("systemInstruction").getJSONArray("parts")
                                .getJSONObject(0).getString("text"));
                JSONObject genCfg = sent.getJSONObject("generationConfig");
                assertEquals("application/json", genCfg.getString("responseMimeType"));
                assertEquals("OBJECT", genCfg.getJSONObject("responseSchema").getString("type"));
                JSONObject thinking = genCfg.getJSONObject("thinkingConfig");
                assertEquals("HIGH", thinking.getString("thinkingLevel"));
                assertEquals(2048, thinking.getInt("thinkingBudget"));
                assertTrue(thinking.getBoolean("includeThoughts"));
                assertEquals("get_weather", sent.getJSONArray("tools").getJSONObject(0)
                        .getJSONArray("functionDeclarations").getJSONObject(0).getString("name"));
                JSONArray userParts = sent.getJSONArray("contents").getJSONObject(0).getJSONArray("parts");
                assertEquals("image/jpeg", userParts.getJSONObject(1).getJSONObject("inlineData").getString("mimeType"));

                YoGeminiResponse response = completedRef.get();
                assertNotNull(response);
                assertEquals("resp_gem_1", response.responseId());
                assertEquals("gemini-2.5-pro", response.modelVersion());
                assertEquals("STOP", response.finishReason());
                assertEquals("Checking weather", response.thoughtText());
                assertEquals("{\"city\":\"SZ\"}", response.text());
                assertEquals(List.of("Checking weather"), thoughtDeltas);
                assertEquals(List.of("{\"city\":", "\"SZ\"}"), textDeltas);
                assertEquals(1, calls.size());
                assertEquals("fc_1", calls.get(0).functionCallId());
                assertEquals("get_weather", calls.get(0).functionName());
                assertEquals("SZ", calls.get(0).functionArgs().getString("city"));
                assertNotNull(response.usage());
                assertEquals(120, response.usage().promptTokenCount());
                assertEquals(25, response.usage().candidatesTokenCount());
                assertEquals(175, response.usage().totalTokenCount());
                assertEquals(Integer.valueOf(30), response.usage().thoughtsTokenCount());
                assertEquals(Integer.valueOf(80), response.usage().cachedContentTokenCount());
                assertEquals(Integer.valueOf(80), response.usage().cacheReadInputTokens());
            }
        }
    }

    @Test
    public void supportsUnifiedCompletionsAdapterAndModelListing() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse().setBody("""
                    {
                      "models": [
                        {
                          "name": "models/gemini-2.0-flash",
                          "displayName": "Gemini 2.0 Flash",
                          "inputTokenLimit": 1048576,
                          "outputTokenLimit": 8192,
                          "supportedGenerationMethods": ["generateContent"]
                        },
                        {
                          "name": "models/gemini-2.5-pro",
                          "displayName": "Gemini 2.5 Pro",
                          "inputTokenLimit": 1048576,
                          "outputTokenLimit": 65536,
                          "thinking": true,
                          "supportedGenerationMethods": ["generateContent"]
                        },
                        {
                          "name": "models/text-embedding-004",
                          "displayName": "Text Embedding 004",
                          "supportedGenerationMethods": ["embedContent"]
                        }
                      ]
                    }
                    """));
            server.enqueue(new MockResponse().setHeader("Content-Type", "text/event-stream").setBody(""
                    + "data: {\"responseId\":\"r2\",\"modelVersion\":\"gemini-2.5-pro\","
                    + "\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"text\":\"plan\",\"thought\":true},{\"text\":\"Hi!\"}]},\"finishReason\":\"STOP\"}],"
                    + "\"usageMetadata\":{\"promptTokenCount\":10,\"candidatesTokenCount\":5,\"totalTokenCount\":15,\"cachedContentTokenCount\":4}}\n\n"));

            String baseUrl = server.url("/").toString().replaceAll("/+$", "");
            YoAiClient client = YoAiClient.builder()
                    .platform(GeminiPlatform.builder().baseUrl(baseUrl).apiKey("k-gem").build())
                    .callbackExecutor(Runnable::run)
                    .build();
            try {
                List<YoModelInfo> models = client.models().list();
                assertEquals(3, models.size());
                assertEquals("gemini-2.5-pro", GeminiPlatform.inferDefaultFlagshipModel(models));
                assertEquals(YoModelCategory.EMBEDDING, models.get(2).spec().category());
                assertTrue(models.get(1).spec().reasons());
                assertEquals(YoModelCategory.REALTIME,
                        YoModelInference.categoryOf("gemini-2.5-flash-native-audio-preview"));
                assertTrue(YoModelInference.looksLikeReasoning("gemini-2.5-flash"));

                CountDownLatch done = new CountDownLatch(1);
                List<YoCompletionEvent> events = new ArrayList<>();
                AtomicReference<YoCompletionResult> resultRef = new AtomicReference<>();
                client.completions().stream(
                        YoCompletionRequest.builder()
                                .model("gemini-2.5-pro")
                                .protocol(YoProtocol.GEMINI_GENERATE_CONTENT)
                                .system("Be helpful")
                                .addTurn(YoCompletionTurn.user("Hello"))
                                .build(),
                        new YoCompletionListener() {
                            @Override
                            public void onEvent(@NonNull YoCompletionEvent event) {
                                events.add(event);
                            }

                            @Override
                            public void onComplete(@NonNull YoCompletionResult result) {
                                resultRef.set(result);
                                done.countDown();
                            }

                            @Override
                            public void onFailure(@NonNull YoAiException error) {
                                done.countDown();
                            }
                        });
                assertTrue(done.await(5, TimeUnit.SECONDS));
                YoCompletionResult result = resultRef.get();
                assertNotNull(result);
                assertEquals(YoProtocol.GEMINI_GENERATE_CONTENT, result.protocol());
                assertEquals("Hi!", result.text());
                assertEquals("plan", result.reasoning());
                assertEquals(YoFinishReason.STOP, result.finishReason());
                assertEquals(Integer.valueOf(4), result.usage().cacheReadInputTokens());
                assertEquals(2, events.size());
            } finally {
                client.close();
            }
        }
    }

    @Test
    public void embeddingsSingleBatchAndTokenCounterHitGeminiEndpoints() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse().setBody("{\"embedding\":{\"values\":[0.1,0.2,0.3]}}"));
            server.enqueue(new MockResponse().setBody(
                    "{\"embeddings\":[{\"values\":[1.0,2.0]},{\"values\":[3.0,4.0]}]}"));
            server.enqueue(new MockResponse().setBody("{\"totalTokens\":42}"));

            String baseUrl = server.url("/").toString().replaceAll("/+$", "");
            try (YoAiClient client = YoAiClient.builder()
                    .platform(GeminiPlatform.builder().baseUrl(baseUrl).apiKey("AIza-emb").build())
                    .callbackExecutor(Runnable::run)
                    .build()) {
                YoEmbeddingResult single = client.embeddings().embed(
                        YoEmbeddingRequest.builder()
                                .model("text-embedding-004")
                                .input("hello world")
                                .dimensions(256)
                                .build());
                assertEquals(1, single.size());
                assertEquals(3, single.vector(0).size());
                assertEquals(0.2f, single.vector(0).get(1), 0.0001f);

                RecordedRequest singleReq = server.takeRequest();
                assertEquals("/v1beta/models/text-embedding-004:embedContent", singleReq.getPath());
                assertEquals("AIza-emb", singleReq.getHeader("x-goog-api-key"));
                JSONObject singleBody = new JSONObject(singleReq.getBody().readUtf8());
                assertEquals("models/text-embedding-004", singleBody.getString("model"));
                assertEquals(256, singleBody.getInt("outputDimensionality"));

                YoEmbeddingResult batch = client.embeddings().embed(
                        YoEmbeddingRequest.builder()
                                .model("text-embedding-004")
                                .inputs(List.of("first", "second"))
                                .build());
                assertEquals(2, batch.size());
                assertEquals(3.0f, batch.vector(1).get(0), 0.0001f);

                RecordedRequest batchReq = server.takeRequest();
                assertEquals("/v1beta/models/text-embedding-004:batchEmbedContents", batchReq.getPath());
                JSONObject batchBody = new JSONObject(batchReq.getBody().readUtf8());
                assertEquals(2, batchBody.getJSONArray("requests").length());

                YoTokenCountResult count = client.tokenCounter().count(
                        YoTokenCountRequest.builder()
                                .model("gemini-2.5-pro")
                                .system("system rules")
                                .addMessage(new JSONObject().put("role", "user").put("content", "Count this"))
                                .build());
                assertEquals(42, count.inputTokens());
                assertEquals("gemini-2.5-pro", count.model());

                RecordedRequest countReq = server.takeRequest();
                assertEquals("/v1beta/models/gemini-2.5-pro:countTokens", countReq.getPath());
                JSONObject countBody = new JSONObject(countReq.getBody().readUtf8());
                assertEquals("models/gemini-2.5-pro",
                        countBody.getJSONObject("generateContentRequest").getString("model"));
            }
        }
    }

    @Test
    public void catalogRegistersGeminiDescriptorWithExpectedDefaults() {
        YoPlatformDescriptor descriptor = YoPlatformCatalog.standard().find(GeminiPlatform.ID);
        assertNotNull(descriptor);
        assertEquals("https://generativelanguage.googleapis.com", descriptor.defaultBaseUrl());
        assertEquals(List.of(YoProtocol.GEMINI_GENERATE_CONTENT), descriptor.protocols());
    }
}
