package com.yovo.biz_agent.internal.android.model;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.model.context.PromptBlock;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.RealtimeProtocolProfile;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.RealtimeBehaviorHook;
import com.yovo.lib_ai.api.YoAiCall;
import com.yovo.lib_ai.api.YoProtocol;
import com.yovo.lib_ai.catalog.YoPlatformCatalog;
import com.yovo.lib_ai.chat.YoChatChoice;
import com.yovo.lib_ai.chat.YoChatChunk;
import com.yovo.lib_ai.chat.YoChatCompletion;
import com.yovo.lib_ai.chat.YoChatCompletionRequest;
import com.yovo.lib_ai.chat.YoChatContentPart;
import com.yovo.lib_ai.chat.YoChatMessage;
import com.yovo.lib_ai.chat.YoChatOptions;
import com.yovo.lib_ai.chat.YoChatResponseFormat;
import com.yovo.lib_ai.chat.YoChatStreamListener;
import com.yovo.lib_ai.chat.YoChatTool;
import com.yovo.lib_ai.chat.YoChatToolCall;
import com.yovo.lib_ai.chat.YoChatUsage;
import com.yovo.lib_ai.error.YoAiException;
import com.yovo.lib_ai.gemini.YoGeminiPart;
import com.yovo.lib_ai.gemini.YoGeminiRequest;
import com.yovo.lib_ai.gemini.YoGeminiResponse;
import com.yovo.lib_ai.gemini.YoGeminiResponseSchema;
import com.yovo.lib_ai.gemini.YoGeminiStreamListener;
import com.yovo.lib_ai.gemini.YoGeminiThinkingConfig;
import com.yovo.lib_ai.gemini.YoGeminiTool;
import com.yovo.lib_ai.gemini.YoGeminiTurn;
import com.yovo.lib_ai.gemini.YoGeminiUsage;
import com.yovo.lib_ai.messages.YoMessage;
import com.yovo.lib_ai.messages.YoMessageContent;
import com.yovo.lib_ai.messages.YoMessageRequest;
import com.yovo.lib_ai.messages.YoMessageStreamEvent;
import com.yovo.lib_ai.messages.YoMessageStreamListener;
import com.yovo.lib_ai.messages.YoMessageTool;
import com.yovo.lib_ai.messages.YoMessageTurn;
import com.yovo.lib_ai.messages.YoMessageUsage;
import com.yovo.lib_ai.messages.YoSystemBlock;
import com.yovo.lib_ai.messages.YoThinkingConfig;
import com.yovo.lib_ai.platform.anthropic.AnthropicPlatform;
import com.yovo.lib_ai.platform.deepseek.DeepSeekPlatform;
import com.yovo.lib_ai.platform.gemini.GeminiPlatform;
import com.yovo.lib_ai.platform.openai.OpenAiPlatform;
import com.yovo.lib_ai.platform.qwen.QwenPlatform;
import com.yovo.lib_ai.realtime.YoLiveSessionOptions;
import com.yovo.lib_ai.realtime.YoRealtime;
import com.yovo.lib_ai.realtime.YoRealtimeCapabilities;
import com.yovo.lib_ai.realtime.YoRealtimeConfig;
import com.yovo.lib_ai.realtime.YoRealtimeDialect;
import com.yovo.lib_ai.realtime.YoRealtimeInput;
import com.yovo.lib_ai.realtime.YoRealtimeOutput;
import com.yovo.lib_ai.realtime.YoRealtimeTool;
import com.yovo.lib_ai.realtime.YoRealtimeTurnDetection;
import com.yovo.lib_ai.realtime.YoRealtimeUsage;
import com.yovo.lib_ai.responses.YoResponseContentPart;
import com.yovo.lib_ai.responses.YoResponseInput;
import com.yovo.lib_ai.responses.YoResponseObject;
import com.yovo.lib_ai.responses.YoResponseOutputItem;
import com.yovo.lib_ai.responses.YoResponseRequest;
import com.yovo.lib_ai.responses.YoResponseStreamEvent;
import com.yovo.lib_ai.responses.YoResponseStreamListener;
import com.yovo.lib_ai.responses.YoResponseTextFormat;
import com.yovo.lib_ai.responses.YoResponseTool;
import com.yovo.lib_ai.responses.YoResponseUsage;
import com.yovo.lib_ai.retrieval.YoEmbedding;
import com.yovo.lib_ai.retrieval.YoEmbeddingRequest;
import com.yovo.lib_ai.retrieval.YoEmbeddingResult;
import com.yovo.lib_ai.retrieval.YoRerankItem;
import com.yovo.lib_ai.retrieval.YoRerankRequest;
import com.yovo.lib_ai.retrieval.YoRerankResult;
import com.yovo.lib_ai.retrieval.YoTokenCountRequest;
import com.yovo.lib_ai.retrieval.YoTokenCountResult;
import com.yovo.lib_ai.schema.YoJsonSchema;
import com.yovo.lib_ai.schema.YoSchemaDialect;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * `:lib_ai` 到 {@link ModelGatewayPort} 的统一协议桥接层：
 * <ul>
 *   <li>四大一等协议直连：Google Gemini ({@code gemini()})、OpenAI Responses ({@code responses()})、
 *       Anthropic Messages ({@code messages()}) 与 OpenAI Chat Completions ({@code chatCompletions()})；</li>
 *   <li>完整透传多块 {@link PromptBlock} 缓存断点、Reasoning/Thinking 配置、结构化输出 Schema 与工具调用/多模态图片；</li>
 *   <li>打通 {@link #embed} 与 {@link #countTokens} 检索辅助端口；</li>
 *   <li>Realtime 通道支持 {@code GEMINI_LIVE / OPENAI_GA / OPENAI_LIVE / QWEN}，透传续传句柄与 {@code GoAway} 预告。</li>
 * </ul>
 */
public final class LibAiModelGateway implements ModelGatewayPort {

    private static final int DEFAULT_MAX_OUTPUT_TOKENS = 4096;
    private static final int MIN_ANTHROPIC_THINKING_BUDGET = 1024;
    private static final int ANTHROPIC_THINKING_HEADROOM_TOKENS = 1024;
    private static final int MAX_ANTHROPIC_CACHE_BREAKPOINTS = 4;
    private static final int MAX_CACHED_SIGNATURES = 512;
    private static final double DEFAULT_CHAT_TEMPERATURE = 0.7;

    private final LibAiClientPool clientPool;
    private final Executor ioExecutor;
    private final AtomicLong fallbackCallSeq = new AtomicLong();
    private final Map<String, String> geminiThoughtSignatures = boundedLruMap(MAX_CACHED_SIGNATURES);
    private final Map<String, String> anthropicThinkingSignatures = boundedLruMap(MAX_CACHED_SIGNATURES);
    private final Map<String, List<String>> anthropicRedactedByAnchor = boundedLruMap(MAX_CACHED_SIGNATURES);

    private static <K, V> Map<K, V> boundedLruMap(int maxEntries) {
        return Collections.synchronizedMap(new LinkedHashMap<>(32, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
                return size() > maxEntries;
            }
        });
    }

    public LibAiModelGateway(@NonNull Executor callbackExecutor) {
        this(new LibAiClientPool(callbackExecutor), callbackExecutor);
    }

    public LibAiModelGateway(@NonNull LibAiClientPool clientPool, @NonNull Executor callbackExecutor) {
        this.clientPool = Objects.requireNonNull(clientPool, "clientPool");
        this.ioExecutor = Objects.requireNonNull(callbackExecutor, "callbackExecutor");
    }

    @NonNull
    @Override
    public AgentSubscription streamChat(
            @NonNull ResolvedModelEndpoint endpoint,
            @NonNull ChatRequest request,
            @NonNull ChatListener listener) {
        Objects.requireNonNull(endpoint, "endpoint");
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(listener, "listener");

        YoProtocol yoProtocol = resolveProtocol(endpoint);
        String templateId = resolveTemplateId(endpoint, yoProtocol);
        String providerId = endpoint.descriptor().ref().providerId();

        LibAiClientPool.Lease lease = clientPool.acquire(
                providerId, templateId, endpoint.baseUrl(), endpoint.apiKey());

        if (yoProtocol == YoProtocol.GEMINI_GENERATE_CONTENT || GeminiPlatform.ID.equals(templateId)) {
            return streamViaGemini(lease, providerId, endpoint, request, listener);
        }
        if (yoProtocol == YoProtocol.RESPONSES) {
            return streamViaResponses(lease, providerId, endpoint, request, listener);
        }
        if (yoProtocol == YoProtocol.MESSAGES) {
            return streamViaAnthropicMessages(lease, providerId, endpoint, request, listener);
        }
        return streamViaChatCompletions(lease, providerId, endpoint, request, listener);
    }

    @Override
    public void embed(
            @NonNull ResolvedModelEndpoint endpoint,
            @NonNull List<String> texts,
            @NonNull Consumer<List<float[]>> onVectors,
            @NonNull Consumer<AgentError> onError) {
        Objects.requireNonNull(endpoint, "endpoint");
        Objects.requireNonNull(texts, "texts");
        Objects.requireNonNull(onVectors, "onVectors");
        Objects.requireNonNull(onError, "onError");
        if (texts.isEmpty()) {
            onVectors.accept(List.of());
            return;
        }
        ioExecutor.execute(() -> {
            YoProtocol protocol = resolveProtocol(endpoint);
            String templateId = resolveTemplateId(endpoint, protocol);
            String providerId = endpoint.descriptor().ref().providerId();
            try (LibAiClientPool.Lease lease = clientPool.acquire(
                    providerId, templateId, endpoint.baseUrl(), endpoint.apiKey())) {
                YoEmbeddingRequest embedReq = YoEmbeddingRequest.builder()
                        .model(endpoint.descriptor().ref().modelId())
                        .inputs(texts)
                        .build();
                YoEmbeddingResult result = lease.client().embeddings(providerId).embed(embedReq);
                List<float[]> vectors = new ArrayList<>(result.embeddings().size());
                for (YoEmbedding item : result.embeddings()) {
                    List<Float> raw = item.vector();
                    float[] vec = new float[raw.size()];
                    for (int i = 0; i < raw.size(); i++) {
                        Float value = raw.get(i);
                        vec[i] = value != null ? value : 0f;
                    }
                    vectors.add(vec);
                }
                onVectors.accept(List.copyOf(vectors));
            } catch (IllegalStateException unsupported) {
                onError.accept(AgentError.of(
                        AgentError.Kind.MODEL_INCOMPATIBLE,
                        LibAiErrorMapper.redact(unsupported.getMessage(), endpoint.apiKey())));
            } catch (RuntimeException error) {
                onError.accept(LibAiErrorMapper.toAgentError(error, endpoint.apiKey()));
            }
        });
    }

    @Override
    public void countTokens(
            @NonNull ResolvedModelEndpoint endpoint,
            @NonNull ChatRequest request,
            @NonNull Consumer<Integer> onTokenCount,
            @NonNull Consumer<AgentError> onError) {
        Objects.requireNonNull(endpoint, "endpoint");
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(onTokenCount, "onTokenCount");
        Objects.requireNonNull(onError, "onError");
        ioExecutor.execute(() -> {
            YoProtocol protocol = resolveProtocol(endpoint);
            String templateId = resolveTemplateId(endpoint, protocol);
            String providerId = endpoint.descriptor().ref().providerId();
            try (LibAiClientPool.Lease lease = clientPool.acquire(
                    providerId, templateId, endpoint.baseUrl(), endpoint.apiKey())) {
                YoTokenCountRequest tokenReq = buildTokenCountRequest(
                        endpoint.descriptor().ref().modelId(), protocol, request);
                YoTokenCountResult result = lease.client().tokenCounter(providerId).count(tokenReq);
                onTokenCount.accept(result.inputTokens());
            } catch (IllegalStateException unsupported) {
                onError.accept(AgentError.of(
                        AgentError.Kind.MODEL_INCOMPATIBLE,
                        LibAiErrorMapper.redact(unsupported.getMessage(), endpoint.apiKey())));
            } catch (RuntimeException error) {
                onError.accept(LibAiErrorMapper.toAgentError(error, endpoint.apiKey()));
            }
        });
    }

    @Override
    public void rerank(
            @NonNull ResolvedModelEndpoint endpoint,
            @NonNull String query,
            @NonNull List<String> documents,
            int topN,
            @NonNull Consumer<List<RerankHit>> onResult,
            @NonNull Consumer<AgentError> onError) {
        Objects.requireNonNull(endpoint, "endpoint");
        Objects.requireNonNull(query, "query");
        Objects.requireNonNull(documents, "documents");
        Objects.requireNonNull(onResult, "onResult");
        Objects.requireNonNull(onError, "onError");
        if (documents.isEmpty() || query.isBlank()) {
            onResult.accept(List.of());
            return;
        }
        ioExecutor.execute(() -> {
            YoProtocol protocol = resolveProtocol(endpoint);
            String templateId = resolveTemplateId(endpoint, protocol);
            String providerId = endpoint.descriptor().ref().providerId();
            try (LibAiClientPool.Lease lease = clientPool.acquire(
                    providerId, templateId, endpoint.baseUrl(), endpoint.apiKey())) {
                YoRerankRequest.Builder reqBuilder = YoRerankRequest.builder()
                        .model(endpoint.descriptor().ref().modelId())
                        .query(query)
                        .documents(documents)
                        .returnDocuments(false);
                if (topN > 0) {
                    reqBuilder.topN(Math.min(topN, documents.size()));
                }
                YoRerankResult result = lease.client().rerank(providerId).rerank(reqBuilder.build());
                List<RerankHit> hits = new ArrayList<>(result.results().size());
                for (YoRerankItem item : result.results()) {
                    hits.add(new RerankHit(item.index(), item.score()));
                }
                onResult.accept(List.copyOf(hits));
            } catch (IllegalStateException unsupported) {
                onError.accept(AgentError.of(
                        AgentError.Kind.MODEL_INCOMPATIBLE,
                        LibAiErrorMapper.redact(unsupported.getMessage(), endpoint.apiKey())));
            } catch (RuntimeException error) {
                onError.accept(LibAiErrorMapper.toAgentError(error, endpoint.apiKey()));
            }
        });
    }

    @NonNull
    String nextFallbackCallId(@NonNull String prefix) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        return prefix + "_" + fallbackCallSeq.incrementAndGet() + "_" + suffix;
    }

    // ---------------------------------------------------------------- Google Gemini

    @NonNull
    private AgentSubscription streamViaGemini(
            @NonNull LibAiClientPool.Lease lease,
            @NonNull String providerId,
            @NonNull ResolvedModelEndpoint endpoint,
            @NonNull ChatRequest request,
            @NonNull ChatListener listener) {
        YoGeminiRequest geminiRequest;
        try {
            geminiRequest = buildGeminiRequest(
                    endpoint.descriptor().ref().modelId(), request, snapshotMap(geminiThoughtSignatures));
        } catch (RuntimeException error) {
            lease.close();
            listener.onError(LibAiErrorMapper.toAgentError(error, endpoint.apiKey()));
            return () -> {
            };
        }

        YoAiCall call = lease.client().gemini(providerId)
                .stream(geminiRequest, new YoGeminiStreamListener() {
                    @Override
                    public void onTextDelta(@NonNull String delta) {
                        if (!delta.isEmpty()) {
                            listener.onTextDelta(delta);
                        }
                    }

                    @Override
                    public void onThoughtDelta(@NonNull String delta) {
                        if (!delta.isEmpty()) {
                            listener.onReasoningDelta(delta);
                        }
                    }

                    @Override
                    public void onComplete(@NonNull YoGeminiResponse response) {
                        lease.close();
                        for (YoGeminiPart part : response.parts()) {
                            if (part.type() == YoGeminiPart.Type.THOUGHT
                                    && part.thoughtSignature() != null
                                    && !part.thoughtSignature().isBlank()) {
                                listener.onThinkingBlock(
                                        part.text() != null ? part.text() : "",
                                        part.thoughtSignature());
                            }
                        }
                        List<YoGeminiPart> calls = response.functionCalls();
                        for (YoGeminiPart part : calls) {
                            String name = part.functionName();
                            if (name == null || name.isBlank()) {
                                continue;
                            }
                            String callId = part.functionCallId();
                            if (callId == null || callId.isBlank()) {
                                callId = nextFallbackCallId("gemini_call");
                            }
                            String thoughtSig = part.thoughtSignature();
                            if (thoughtSig != null && !thoughtSig.isBlank()) {
                                geminiThoughtSignatures.put(callId, thoughtSig);
                            }
                            JSONObject args = part.functionArgs();
                            String argsJson = args != null ? args.toString() : "{}";
                            listener.onToolCall(callId, name, argsJson, thoughtSig);
                        }
                        listener.onComplete(
                                mapGeminiFinish(response.finishReason(), !calls.isEmpty()),
                                mapGeminiUsage(response.usage()));
                    }

                    @Override
                    public void onFailure(@NonNull YoAiException error) {
                        lease.close();
                        listener.onError(LibAiErrorMapper.toAgentError(error, endpoint.apiKey()));
                    }
                });

        return () -> {
            call.cancel();
            lease.close();
        };
    }

    @NonNull
    static YoGeminiRequest buildGeminiRequest(@NonNull String modelId, @NonNull ChatRequest request) {
        return buildGeminiRequest(modelId, request, Map.of());
    }

    @NonNull
    static YoGeminiRequest buildGeminiRequest(
            @NonNull String modelId,
            @NonNull ChatRequest request,
            @NonNull Map<String, String> thoughtSignaturesByCallId) {
        YoGeminiRequest.Builder builder = YoGeminiRequest.builder()
                .model(modelId)
                .maxOutputTokens(request.maxOutputTokens() != null
                        ? request.maxOutputTokens()
                        : DEFAULT_MAX_OUTPUT_TOKENS);

        if (request.temperature() != null) {
            builder.temperature(request.temperature());
        }
        String cachedContent = (request.promptCacheKey() != null
                && request.promptCacheKey().trim().startsWith("cachedContents/"))
                ? request.promptCacheKey().trim()
                : null;
        if (cachedContent != null) {
            // Gemini 显式 cachedContent 已固化 systemInstruction 与 tools，重复下发会被服务端拒绝
            builder.cachedContent(cachedContent);
        } else {
            String systemPrompt = request.systemPrompt();
            if (!systemPrompt.isBlank()) {
                builder.systemInstruction(systemPrompt);
            }
        }

        for (YoGeminiTurn turn : toGeminiTurns(request.messages(), thoughtSignaturesByCallId)) {
            builder.addContent(turn);
        }

        if (cachedContent == null) {
            for (ToolSpec tool : request.tools()) {
                builder.addTool(YoGeminiTool.function(
                        tool.name(),
                        tool.description(),
                        parseJsonObjectOrEmpty(tool.parametersJsonSchema())));
            }
        }

        ReasoningConfig reasoning = request.reasoning();
        if (reasoning.enabled()) {
            // thinkingBudget 与 thinkingLevel 严格互斥：仅 Gemini 3+ 支持 thinkingLevel，Gemini 2.5 统一映射为 thinkingBudget
            YoGeminiThinkingConfig thinkingConfig;
            if (reasoning.budgetTokens() != null) {
                thinkingConfig = YoGeminiThinkingConfig.ofBudget(reasoning.budgetTokens(), true);
            } else if (supportsGeminiThinkingLevel(modelId)) {
                thinkingConfig = YoGeminiThinkingConfig.ofLevel(mapGeminiThinkingLevel(reasoning.effort()), true);
            } else {
                thinkingConfig = YoGeminiThinkingConfig.ofBudget(mapGeminiThinkingBudget(reasoning.effort()), true);
            }
            builder.thinkingConfig(thinkingConfig);
        }

        StructuredOutputSchema responseSchema = request.responseSchema();
        if (responseSchema != null) {
            JSONObject parsed = parseJsonObjectOrNull(responseSchema.jsonSchema());
            if (parsed != null && parsed.length() > 0) {
                builder.responseSchema(YoGeminiResponseSchema.jsonSchema(parsed));
            } else {
                builder.responseSchema(YoGeminiResponseSchema.jsonObject());
            }
        }

        return builder.build();
    }

    // ---------------------------------------------------------------- OpenAI Responses

    @NonNull
    private AgentSubscription streamViaResponses(
            @NonNull LibAiClientPool.Lease lease,
            @NonNull String providerId,
            @NonNull ResolvedModelEndpoint endpoint,
            @NonNull ChatRequest request,
            @NonNull ChatListener listener) {
        YoResponseRequest responseRequest;
        try {
            responseRequest = buildResponsesRequest(endpoint.descriptor().ref().modelId(), request);
        } catch (RuntimeException error) {
            lease.close();
            listener.onError(LibAiErrorMapper.toAgentError(error, endpoint.apiKey()));
            return () -> {
            };
        }

        YoAiCall call = lease.client().responses(providerId)
                .stream(responseRequest, new YoResponseStreamListener() {
                    @Override
                    public void onEvent(@NonNull YoResponseStreamEvent event) {
                        String delta = event.delta();
                        if (delta == null || delta.isEmpty()) {
                            return;
                        }
                        if ("response.output_text.delta".equals(event.type())) {
                            listener.onTextDelta(delta);
                        } else if ("response.reasoning_summary_text.delta".equals(event.type())
                                || "response.reasoning_text.delta".equals(event.type())) {
                            listener.onReasoningDelta(delta);
                        } else if ("response.refusal.delta".equals(event.type())) {
                            listener.onRefusalDelta(delta);
                        }
                    }

                    @Override
                    public void onComplete(@NonNull YoResponseObject response) {
                        lease.close();
                        boolean hasToolCalls = false;
                        for (YoResponseOutputItem item : response.output()) {
                            if (item.kind() == YoResponseOutputItem.Kind.FUNCTION_CALL
                                    && item.name() != null && !item.name().isBlank()) {
                                String callId = item.callId();
                                if (callId == null || callId.isBlank()) {
                                    callId = item.id() != null && !item.id().isBlank()
                                            ? item.id()
                                            : nextFallbackCallId("response_call");
                                }
                                String argsJson = normalizeToolArguments(item.arguments());
                                listener.onToolCall(callId, item.name(), argsJson);
                                hasToolCalls = true;
                            }
                        }
                        listener.onComplete(
                                mapResponsesFinish(response.status(), response.incompleteReason(), hasToolCalls),
                                mapResponsesUsage(response.usage()));
                    }

                    @Override
                    public void onFailure(@NonNull YoAiException error) {
                        lease.close();
                        listener.onError(LibAiErrorMapper.toAgentError(error, endpoint.apiKey()));
                    }
                });

        return () -> {
            call.cancel();
            lease.close();
        };
    }

    @NonNull
    static YoResponseRequest buildResponsesRequest(@NonNull String modelId, @NonNull ChatRequest request) {
        YoResponseRequest.Builder builder = YoResponseRequest.builder()
                .model(modelId)
                .maxOutputTokens(request.maxOutputTokens() != null
                        ? request.maxOutputTokens()
                        : DEFAULT_MAX_OUTPUT_TOKENS);

        ReasoningConfig reasoning = request.reasoning();
        if (request.temperature() != null && !reasoning.enabled()) {
            builder.temperature(request.temperature());
        }
        String systemPrompt = request.systemPrompt();
        if (!systemPrompt.isBlank()) {
            builder.instructions(systemPrompt);
        }

        List<YoResponseInput> inputs = toResponsesInputs(request.messages());
        builder.inputItems(inputs);

        for (ToolSpec tool : request.tools()) {
            builder.addTool(YoResponseTool.function(
                    tool.name(),
                    tool.description(),
                    parseJsonObjectOrEmpty(tool.parametersJsonSchema())));
        }

        if (reasoning.enabled()) {
            builder.reasoning(buildResponsesReasoningJson(reasoning.effort()));
        }

        StructuredOutputSchema responseSchema = request.responseSchema();
        if (responseSchema != null) {
            JSONObject parsed = parseJsonObjectOrNull(responseSchema.jsonSchema());
            if (parsed != null && parsed.length() > 0 && !responseSchema.name().isBlank()) {
                builder.textFormat(YoResponseTextFormat.jsonSchema(
                        responseSchema.name(), parsed, responseSchema.strict()));
            } else {
                builder.textFormat(YoResponseTextFormat.jsonObject());
            }
        }

        if (request.promptCacheKey() != null && !request.promptCacheKey().isBlank()) {
            builder.promptCacheKey(request.promptCacheKey().trim());
        }

        return builder.build();
    }

    // ---------------------------------------------------------------- Anthropic Messages

    @NonNull
    private AgentSubscription streamViaAnthropicMessages(
            @NonNull LibAiClientPool.Lease lease,
            @NonNull String providerId,
            @NonNull ResolvedModelEndpoint endpoint,
            @NonNull ChatRequest request,
            @NonNull ChatListener listener) {
        YoMessageRequest messageRequest;
        try {
            messageRequest = buildAnthropicRequest(
                    endpoint.descriptor().ref().modelId(),
                    request,
                    snapshotMap(anthropicThinkingSignatures),
                    snapshotMap(anthropicRedactedByAnchor));
        } catch (RuntimeException error) {
            lease.close();
            listener.onError(LibAiErrorMapper.toAgentError(error, endpoint.apiKey()));
            return () -> {
            };
        }

        YoAiCall call = lease.client().messages(providerId)
                .stream(messageRequest, new YoMessageStreamListener() {
                    @Override
                    public void onEvent(@NonNull YoMessageStreamEvent event) {
                        String delta = event.delta();
                        if (delta == null || delta.isEmpty()) {
                            return;
                        }
                        String deltaType = resolveAnthropicDeltaType(event);
                        if ("thinking_delta".equals(deltaType)) {
                            listener.onReasoningDelta(delta);
                        } else if ("text_delta".equals(deltaType)) {
                            listener.onTextDelta(delta);
                        }
                    }

                    @Override
                    public void onComplete(@NonNull YoMessage message) {
                        lease.close();
                        List<String> redactedPayloads = new ArrayList<>();
                        String firstToolCallId = null;
                        StringBuilder textBuf = new StringBuilder();
                        for (YoMessageContent block : message.content()) {
                            if (block.type() == YoMessageContent.Type.THINKING) {
                                String thinkingText = block.text() != null ? block.text() : "";
                                String signature = block.signature();
                                if (!thinkingText.isEmpty() && signature != null && !signature.isBlank()) {
                                    anthropicThinkingSignatures.put(thinkingText, signature);
                                }
                                listener.onThinkingBlock(thinkingText, signature);
                            } else if (block.type() == YoMessageContent.Type.REDACTED_THINKING) {
                                String data = block.payload();
                                if (data != null && !data.isBlank()) {
                                    redactedPayloads.add(data);
                                    listener.onRedactedThinkingBlock(data);
                                }
                            } else if (block.type() == YoMessageContent.Type.TEXT && block.text() != null) {
                                textBuf.append(block.text());
                            } else if (block.type() == YoMessageContent.Type.TOOL_USE
                                    && block.id() != null && block.name() != null) {
                                if (firstToolCallId == null) {
                                    firstToolCallId = block.id();
                                }
                                String argsJson = block.input() != null ? block.input().toString() : "{}";
                                listener.onToolCall(block.id(), block.name(), argsJson);
                            }
                        }
                        if (!redactedPayloads.isEmpty()) {
                            String anchor = firstToolCallId != null
                                    ? "call:" + firstToolCallId
                                    : (textBuf.length() > 0 ? "text:" + textBuf : null);
                            if (anchor != null) {
                                anthropicRedactedByAnchor.put(anchor, List.copyOf(redactedPayloads));
                            }
                        }
                        listener.onComplete(
                                mapAnthropicFinish(message.stopReason()),
                                mapAnthropicUsage(message.usage()));
                    }

                    @Override
                    public void onFailure(@NonNull YoAiException error) {
                        lease.close();
                        listener.onError(LibAiErrorMapper.toAgentError(error, endpoint.apiKey()));
                    }
                });

        return () -> {
            call.cancel();
            lease.close();
        };
    }

    @NonNull
    static YoMessageRequest buildAnthropicRequest(@NonNull String modelId, @NonNull ChatRequest request) {
        return buildAnthropicRequest(modelId, request, Map.of(), Map.of());
    }

    @NonNull
    static YoMessageRequest buildAnthropicRequest(
            @NonNull String modelId,
            @NonNull ChatRequest request,
            @NonNull Map<String, String> thinkingSignatures,
            @NonNull Map<String, List<String>> redactedThinkingByAnchor) {
        ReasoningConfig reasoning = request.reasoning();
        Integer effectiveThinkingBudget = null;
        if (reasoning.enabled()) {
            if (reasoning.budgetTokens() != null) {
                effectiveThinkingBudget = Math.max(MIN_ANTHROPIC_THINKING_BUDGET, reasoning.budgetTokens());
            } else if (!supportsAnthropicAdaptiveThinking(modelId)) {
                effectiveThinkingBudget = mapAnthropicThinkingBudget(reasoning.effort());
            }
        }

        int maxTokens = request.maxOutputTokens() != null
                ? request.maxOutputTokens()
                : DEFAULT_MAX_OUTPUT_TOKENS;
        if (effectiveThinkingBudget != null && maxTokens <= effectiveThinkingBudget) {
            maxTokens = effectiveThinkingBudget + ANTHROPIC_THINKING_HEADROOM_TOKENS;
        }

        YoMessageRequest.Builder builder = YoMessageRequest.builder()
                .model(modelId)
                .maxTokens(maxTokens);

        if (request.temperature() != null && !reasoning.enabled()) {
            builder.temperature(request.temperature());
        }

        // 严格跟踪 Anthropic cache_control 断点总数（systemBlocks + tools <= 4）
        int cacheBreakpointsUsed = 0;
        for (PromptBlock block : request.systemBlocks()) {
            if (block.text().isBlank()) {
                continue;
            }
            if (block.cacheBreakpoint() && cacheBreakpointsUsed < MAX_ANTHROPIC_CACHE_BREAKPOINTS) {
                builder.addSystemBlock(YoSystemBlock.ephemeral(block.text()));
                cacheBreakpointsUsed++;
            } else {
                builder.addSystemBlock(YoSystemBlock.of(block.text()));
            }
        }

        for (YoMessageTurn turn : toAnthropicTurns(
                request.messages(), thinkingSignatures, redactedThinkingByAnchor)) {
            builder.addMessage(turn);
        }

        List<ToolSpec> tools = request.tools();
        for (int i = 0; i < tools.size(); i++) {
            ToolSpec spec = tools.get(i);
            YoMessageTool tool = YoMessageTool.function(
                    spec.name(),
                    spec.description(),
                    parseJsonObjectOrEmpty(spec.parametersJsonSchema()));
            if (i == tools.size() - 1 && cacheBreakpointsUsed < MAX_ANTHROPIC_CACHE_BREAKPOINTS) {
                tool = tool.withCacheControl(ephemeralCacheControl());
                cacheBreakpointsUsed++;
            }
            builder.addTool(tool);
        }

        if (reasoning.enabled()) {
            if (effectiveThinkingBudget != null) {
                builder.thinking(YoThinkingConfig.enabled(effectiveThinkingBudget));
            } else {
                builder.thinking(YoThinkingConfig.adaptive(YoThinkingConfig.Display.SUMMARIZED));
            }
        }

        StructuredOutputSchema responseSchema = request.responseSchema();
        if (responseSchema != null) {
            builder.outputConfig(buildAnthropicOutputConfig(responseSchema));
        }

        return builder.build();
    }

    // ---------------------------------------------------------------- OpenAI Chat Completions

    @NonNull
    private AgentSubscription streamViaChatCompletions(
            @NonNull LibAiClientPool.Lease lease,
            @NonNull String providerId,
            @NonNull ResolvedModelEndpoint endpoint,
            @NonNull ChatRequest request,
            @NonNull ChatListener listener) {
        String templateId = resolveTemplateId(endpoint, YoProtocol.CHAT_COMPLETIONS);
        YoChatCompletionRequest chatRequest;
        try {
            chatRequest = buildChatRequest(endpoint.descriptor().ref().modelId(), templateId, request);
        } catch (RuntimeException error) {
            lease.close();
            listener.onError(LibAiErrorMapper.toAgentError(error, endpoint.apiKey()));
            return () -> {
            };
        }

        YoAiCall call = lease.client().chatCompletions(providerId)
                .stream(chatRequest, new YoChatStreamListener() {
                    @Override
                    public void onChunk(@NonNull YoChatChunk chunk) {
                        if (chunk.choices().isEmpty()) {
                            return;
                        }
                        YoChatMessage delta = chunk.choices().get(0).message();
                        if (delta == null) {
                            return;
                        }
                        if (delta.reasoningContent() != null && !delta.reasoningContent().isEmpty()) {
                            listener.onReasoningDelta(delta.reasoningContent());
                        }
                        if (delta.refusal() != null && !delta.refusal().isEmpty()) {
                            listener.onRefusalDelta(delta.refusal());
                        }
                        if (delta.content() != null && !delta.content().isEmpty()) {
                            listener.onTextDelta(delta.content());
                        }
                    }

                    @Override
                    public void onComplete(@NonNull YoChatCompletion completion) {
                        lease.close();
                        String finishRaw = null;
                        if (!completion.choices().isEmpty()) {
                            YoChatChoice choice = completion.choices().get(0);
                            finishRaw = choice.finishReason();
                            YoChatMessage msg = choice.message();
                            if (msg != null) {
                                for (YoChatToolCall tc : msg.toolCalls()) {
                                    String callId = (tc.id() != null && !tc.id().isBlank())
                                            ? tc.id()
                                            : nextFallbackCallId("chat_call");
                                    listener.onToolCall(callId, tc.name(), normalizeToolArguments(tc.arguments()));
                                }
                            }
                        }
                        listener.onComplete(mapChatFinish(finishRaw), mapChatUsage(completion.usage()));
                    }

                    @Override
                    public void onFailure(@NonNull YoAiException error) {
                        lease.close();
                        listener.onError(LibAiErrorMapper.toAgentError(error, endpoint.apiKey()));
                    }
                });

        return () -> {
            call.cancel();
            lease.close();
        };
    }

    @NonNull
    static YoChatCompletionRequest buildChatRequest(@NonNull String modelId, @NonNull ChatRequest request) {
        return buildChatRequest(modelId, YoPlatformCatalog.OPENAI_COMPATIBLE, request);
    }

    @NonNull
    static YoChatCompletionRequest buildChatRequest(
            @NonNull String modelId,
            @NonNull String templateId,
            @NonNull ChatRequest request) {
        ReasoningConfig reasoning = request.reasoning();
        YoChatCompletionRequest.Builder builder = YoChatCompletionRequest.builder()
                .model(modelId)
                .maxCompletionTokens(request.maxOutputTokens() != null
                        ? request.maxOutputTokens()
                        : DEFAULT_MAX_OUTPUT_TOKENS);

        if (request.temperature() != null) {
            builder.temperature(request.temperature());
        } else if (!reasoning.enabled()) {
            builder.temperature(DEFAULT_CHAT_TEMPERATURE);
        }

        StructuredOutputSchema responseSchema = request.responseSchema();
        boolean isDeepSeek = DeepSeekPlatform.ID.equals(templateId);
        String systemPrompt = request.systemPrompt();
        if (isDeepSeek && responseSchema != null) {
            String schemaNote = buildJsonSchemaGuidanceNote(responseSchema);
            systemPrompt = systemPrompt.isBlank() ? schemaNote : systemPrompt + "\n\n" + schemaNote;
        }
        if (!systemPrompt.isBlank()) {
            builder.addMessage(YoChatMessage.system(systemPrompt));
        }

        boolean includeReasoningContent = supportsChatReasoningContentReplay(templateId, modelId);
        for (YoChatMessage mapped : toChatMessages(request.messages(), includeReasoningContent)) {
            builder.addMessage(mapped);
        }
        for (ToolSpec tool : request.tools()) {
            builder.addTool(YoChatTool.function(
                    tool.name(),
                    tool.description(),
                    parseJsonObjectOrEmpty(tool.parametersJsonSchema())));
        }

        if (reasoning.enabled()) {
            builder.reasoningEffort(mapOpenAiReasoningEffort(reasoning.effort()));
        }

        if (responseSchema != null) {
            if (isDeepSeek) {
                // DeepSeek Chat 不支持 response_format=json_schema，降级为 json_object 并在 system 中附加 Schema 约束
                builder.responseFormat(YoChatResponseFormat.jsonObject());
            } else {
                JSONObject parsed = parseJsonObjectOrNull(responseSchema.jsonSchema());
                if (parsed != null && parsed.length() > 0 && !responseSchema.name().isBlank()) {
                    builder.responseFormat(YoChatResponseFormat.jsonSchema(
                            responseSchema.name(), parsed, responseSchema.strict()));
                } else {
                    builder.responseFormat(YoChatResponseFormat.jsonObject());
                }
            }
        }

        boolean hasCacheKey = request.promptCacheKey() != null && !request.promptCacheKey().isBlank();
        boolean isQwen = QwenPlatform.ID.equals(templateId);
        boolean isThinkingToggleProvider = DeepSeekPlatform.ID.equals(templateId) || isQwen;
        boolean explicitThinkingToggle = (isThinkingToggleProvider && reasoning.enabled())
                || (isQwen && !reasoning.enabled());
        if (hasCacheKey || explicitThinkingToggle) {
            YoChatOptions.Builder optionsBuilder = YoChatOptions.builder();
            if (hasCacheKey) {
                optionsBuilder.promptCacheKey(request.promptCacheKey().trim());
            }
            if (explicitThinkingToggle) {
                // Qwen3.5+ defaults to thinking enabled on DashScope; explicitly emit
                // enable_thinking=false when ReasoningConfig.DISABLED is requested so fast utility
                // calls (visual observer / proactive composer / memory consolidation) stay low-latency.
                optionsBuilder.thinkingEnabled(reasoning.enabled());
            }
            builder.options(optionsBuilder.build());
        }

        return builder.build();
    }

    // ---------------------------------------------------------------- Realtime

    @NonNull
    @Override
    public Set<ModelCapability> resolveRealtimeCapabilities(
            @NonNull String baseUrl,
            @NonNull String modelId) {
        YoRealtimeCapabilities caps = YoRealtimeCapabilities.resolve(baseUrl, modelId);
        EnumSet<ModelCapability> out = EnumSet.noneOf(ModelCapability.class);
        if (caps.audioBidi()) {
            out.add(ModelCapability.AUDIO_BIDI);
        }
        if (caps.visionInput()) {
            out.add(ModelCapability.VISION_IMAGE);
        }
        if (caps.toolCalling()) {
            out.add(ModelCapability.TOOL_CALLING);
        }
        if (caps.semanticVad()) {
            out.add(ModelCapability.SEMANTIC_VAD);
        }
        if (caps.perTurnInstructions()) {
            out.add(ModelCapability.PER_TURN_INSTRUCTION_OVERRIDE);
        }
        if (caps.nativeFullDuplex()) {
            out.add(ModelCapability.NATIVE_FULL_DUPLEX);
        }
        if (caps.delegationSupported()) {
            out.add(ModelCapability.CLIENT_DELEGATION);
        }
        if (caps.instructionAppendSupported() || caps.commentaryAppendSupported()) {
            out.add(ModelCapability.LIVE_CONTEXT_INJECTION);
        }
        return Set.copyOf(out);
    }

    @NonNull
    static RealtimeProtocolProfile toProtocolProfile(@NonNull YoRealtimeCapabilities caps) {
        Objects.requireNonNull(caps, "caps");
        RealtimeProtocolProfile.VadAutoResponsePolicy vadPolicy = switch (caps.serverVadAutoResponse()) {
            case SUPPRESSIBLE -> RealtimeProtocolProfile.VadAutoResponsePolicy.SUPPRESSIBLE;
            case ALWAYS_AUTO -> RealtimeProtocolProfile.VadAutoResponsePolicy.ALWAYS_AUTO;
            case NATIVE_FULL_DUPLEX -> RealtimeProtocolProfile.VadAutoResponsePolicy.NATIVE_FULL_DUPLEX;
        };
        RealtimeProtocolProfile.ToolImageDeliveryPolicy imagePolicy;
        if (caps.delegationSupported()) {
            imagePolicy = RealtimeProtocolProfile.ToolImageDeliveryPolicy.BACKEND_DELEGATION;
        } else if (caps.supportsInlineToolImageDelivery()) {
            imagePolicy = RealtimeProtocolProfile.ToolImageDeliveryPolicy.INLINE_ATTACH;
        } else {
            imagePolicy = RealtimeProtocolProfile.ToolImageDeliveryPolicy.GROUNDED_TEXT_FALLBACK;
        }
        RealtimeProtocolProfile.ContextInjectionPolicy contextPolicy = switch (caps.contextDeliveryMode()) {
            case PER_TURN_INSTRUCTIONS -> RealtimeProtocolProfile.ContextInjectionPolicy.PER_TURN_OVERRIDE;
            case LIVE_CONTEXT_APPEND -> RealtimeProtocolProfile.ContextInjectionPolicy.LIVE_APPEND;
            case SYSTEM_MESSAGE_THEN_CREATE -> RealtimeProtocolProfile.ContextInjectionPolicy.SYSTEM_ITEM_THEN_CREATE;
        };
        return new RealtimeProtocolProfile(
                vadPolicy,
                imagePolicy,
                contextPolicy,
                caps.manualTurnControl(),
                caps.dynamicSessionUpdate(),
                caps.delegationSupported(),
                caps.requiresAudioPrimerBeforeImage());
    }

    @NonNull
    @Override
    public RealtimeChannel openRealtime(
            @NonNull ResolvedModelEndpoint endpoint,
            @NonNull RealtimeOpenRequest request,
            @NonNull RealtimeListener listener) {
        String requestedModel = endpoint.descriptor().ref().modelId();
        YoRealtimeConfig config = buildRealtimeConfig(endpoint, request);
        String effectiveModel = config.model();
        YoRealtimeCapabilities effectiveCaps = YoRealtimeCapabilities.forDialectAndModel(
                config.dialect(), effectiveModel);
        RealtimeProtocolProfile protocolProfile = toProtocolProfile(effectiveCaps);
        YoRealtimeDialect dialect = config.dialect();
        AtomicReference<YoRealtimeTurnDetection> activeTurnDetection =
                new AtomicReference<>(config.turnDetection());

        StringBuilder assistantBuf = new StringBuilder();
        YoRealtime.Connection conn = YoRealtime.open(config, output -> dispatchRealtimeOutput(
                output, requestedModel, effectiveModel, endpoint.apiKey(), assistantBuf, listener));

        return new RealtimeChannel() {
            @NonNull
            @Override
            public RealtimeProtocolProfile protocolProfile() {
                return protocolProfile;
            }

            @Override
            public void appendThinking(@NonNull String content, @Nullable String delegationId) {
                if (!content.isBlank() && effectiveCaps.commentaryAppendSupported()) {
                    conn.send(new YoRealtimeInput.AppendThinking(content, delegationId));
                }
            }

            @Override
            public void appendCommentary(@NonNull String content, @Nullable String delegationId) {
                if (!content.isBlank() && effectiveCaps.commentaryAppendSupported()) {
                    conn.send(new YoRealtimeInput.AppendCommentary(content, delegationId));
                }
            }

            @Override
            public void appendInstructions(@NonNull String content, @Nullable String delegationId) {
                if (!content.isBlank() && effectiveCaps.instructionAppendSupported()) {
                    conn.send(new YoRealtimeInput.AppendInstructions(content, delegationId));
                }
            }

            @Override
            public void sendAudio(@NonNull byte[] pcm16) {
                conn.send(new YoRealtimeInput.Audio(pcm16));
            }

            @Override
            public void sendImage(@NonNull byte[] data, @NonNull String mimeType) {
                int maxBytes = effectiveCaps.maxImagePayloadBytes();
                if (!effectiveCaps.visionInput() || maxBytes <= 0 || data.length == 0) {
                    return;
                }
                YoRealtimeInput.Image prepared = prepareRealtimeImageSync(data, mimeType, maxBytes);
                if (prepared != null) {
                    conn.send(prepared);
                }
            }

            @Override
            public void sendText(@NonNull String role, @NonNull String text) {
                if (dialect.supportsTextInjection()) {
                    conn.send(new YoRealtimeInput.TextMessage(role, text));
                }
            }

            @Override
            public void commitAudio() {
                conn.send(new YoRealtimeInput.Commit());
            }

            @Override
            public void clearAudio() {
                conn.send(new YoRealtimeInput.Clear());
            }

            @Override
            public void createResponse(@Nullable String instructionsOverride) {
                conn.send(new YoRealtimeInput.CreateResponse(instructionsOverride));
            }

            @Override
            public void cancelResponse() {
                conn.send(new YoRealtimeInput.Cancel());
            }

            @Override
            public void truncateItem(@NonNull String itemId, int contentIndex, int audioEndMs) {
                conn.send(new YoRealtimeInput.Truncate(itemId, contentIndex, audioEndMs));
            }

            @Override
            public void deleteConversationItem(@NonNull String itemId) {
                if (!itemId.isBlank()) {
                    conn.send(new YoRealtimeInput.DeleteItem(itemId));
                }
            }

            @Override
            public void sendToolOutput(@NonNull String callId, @NonNull String outputJson) {
                conn.send(new YoRealtimeInput.ToolOutput(callId, outputJson));
            }

            @Override
            public int sendToolOutputWithImages(
                    @NonNull String callId,
                    @NonNull String outputJson,
                    @NonNull List<ContentPart.Image> images) {
                boolean manualTurn = activeTurnDetection.get() instanceof YoRealtimeTurnDetection.Disabled;
                return deliverRealtimeToolOutputWithImages(
                        conn, dialect, effectiveCaps, callId, outputJson, images, manualTurn);
            }

            @Override
            public void updateSession(
                    @Nullable RealtimeBehaviorHook.TurnDetectionPreference turnDetection,
                    @Nullable String instructions,
                    @Nullable List<ToolSpec> tools) {
                tryUpdateSession(turnDetection, instructions, tools);
            }

            @Override
            public boolean tryUpdateSession(
                    @Nullable RealtimeBehaviorHook.TurnDetectionPreference turnDetection,
                    @Nullable String instructions,
                    @Nullable List<ToolSpec> tools) {
                if (!protocolProfile.dynamicSessionUpdate()) {
                    return false;
                }
                YoRealtimeTurnDetection tdNext = turnDetection != null
                        ? mapTurnDetection(dialect, effectiveModel, turnDetection) : null;
                List<YoRealtimeTool> sdkTools = tools != null ? toSdkTools(tools) : null;
                YoRealtimeInput.UpdateSession patch = new YoRealtimeInput.UpdateSession(
                        tdNext, null, instructions, sdkTools);
                if (!conn.supportsLiveUpdate(patch)) {
                    return false;
                }
                if (tdNext != null) {
                    activeTurnDetection.set(tdNext);
                }
                conn.send(patch);
                return true;
            }

            @Override
            public void muteInput(boolean muted) {
                conn.send(new YoRealtimeInput.MuteInput(muted));
            }

            @Override
            public void close() {
                conn.close();
            }
        };
    }

    static int deliverRealtimeToolOutputWithImages(
            @NonNull YoRealtime.Connection conn,
            @NonNull YoRealtimeDialect dialect,
            @NonNull YoRealtimeCapabilities effectiveCaps,
            @NonNull String callId,
            @NonNull String outputJson,
            @NonNull List<ContentPart.Image> images) {
        return deliverRealtimeToolOutputWithImages(
                conn, dialect, effectiveCaps, callId, outputJson, images, false);
    }

    static int deliverRealtimeToolOutputWithImages(
            @NonNull YoRealtime.Connection conn,
            @NonNull YoRealtimeDialect dialect,
            @NonNull YoRealtimeCapabilities effectiveCaps,
            @NonNull String callId,
            @NonNull String outputJson,
            @NonNull List<ContentPart.Image> images,
            boolean manualTurn) {
        if (images.isEmpty()) {
            conn.send(new YoRealtimeInput.ToolOutput(callId, outputJson));
            return 0;
        }
        int maxBytes = effectiveCaps.maxImagePayloadBytes();
        boolean visionCapable = effectiveCaps.visionInput() && maxBytes > 0;
        boolean inlineImageSupported = visionCapable && effectiveCaps.supportsInlineToolImageDelivery();
        if (!inlineImageSupported) {
            String reason = !visionCapable
                    ? "Active realtime model does not support vision input; images were attached only to this turn's ephemeral tool trace and were NOT delivered to the model. Do NOT claim you can see them."
                    : "Active realtime dialect does not support inline mid-turn tool image delivery; images were attached only to this turn's ephemeral tool trace and were NOT delivered to the model. Do NOT claim you can see them.";
            conn.send(new YoRealtimeInput.ToolOutput(callId, injectImageDeliveryWarning(outputJson, reason)));
            return 0;
        }

        List<YoRealtimeInput.Image> prepared = new ArrayList<>(images.size());
        for (ContentPart.Image img : images) {
            if (img == null || img.data().length == 0) {
                continue;
            }
            YoRealtimeInput.Image ready = prepareRealtimeImageSync(img.data(), img.mimeType(), maxBytes);
            if (ready != null) {
                prepared.add(ready);
            }
        }

        String effectiveOutputJson = outputJson;
        if (prepared.isEmpty()) {
            String reason = "Tool image attachment failed compression to the model payload budget (" + maxBytes
                    + " bytes); images were attached only to this turn's ephemeral tool trace and were NOT delivered to the model. Do NOT claim you can see them.";
            effectiveOutputJson = injectImageDeliveryWarning(outputJson, reason);
        }

        // OpenAI Realtime / Gemini Live：function_call_output 严格紧邻 function_call 发送，再追加 input_image
        conn.send(new YoRealtimeInput.ToolOutput(callId, effectiveOutputJson));
        for (YoRealtimeInput.Image img : prepared) {
            conn.send(img);
        }
        return prepared.size();
    }

    @Nullable
    private static YoRealtimeInput.Image prepareRealtimeImageSync(
            @NonNull byte[] data,
            @NonNull String mimeType,
            int maxBytes) {
        if (maxBytes <= 0 || data.length == 0) {
            return null;
        }
        if (data.length <= maxBytes) {
            return new YoRealtimeInput.Image(data, normalizeImageMime(mimeType));
        }
        byte[] compressed = compressImageToBudget(data, maxBytes);
        if (compressed == null || compressed.length == 0 || compressed.length > maxBytes) {
            return null;
        }
        return new YoRealtimeInput.Image(compressed, "image/jpeg");
    }

    @NonNull
    private static String injectImageDeliveryWarning(@NonNull String rawJson, @NonNull String warning) {
        String trimmed = rawJson.trim();
        if (!trimmed.startsWith("{")) {
            return rawJson;
        }
        try {
            JSONObject obj = new JSONObject(trimmed);
            obj.put("imagesDeliveredToModel", false);
            obj.put("imageDeliveryWarning", warning);
            return obj.toString();
        } catch (JSONException ignored) {
            return rawJson;
        }
    }

    @NonNull
    static YoRealtimeConfig buildRealtimeConfig(
            @NonNull ResolvedModelEndpoint endpoint,
            @NonNull RealtimeOpenRequest request) {
        String requestedModel = endpoint.descriptor().ref().modelId();
        // 严格尊重调用方显式选定的 Live / Realtime 模型：
        // gpt-live-* 走 /v1/live/sessions（启用 client 委派桥接 Agent 工具/System 2），绝不静默篡改为 gpt-realtime。
        YoRealtimeCapabilities effectiveCaps = YoRealtimeCapabilities.resolve(endpoint.baseUrl(), requestedModel);
        YoRealtimeDialect dialect = effectiveCaps.dialect();
        YoRealtimeTurnDetection td = mapTurnDetection(dialect, requestedModel, request.turnDetection());

        YoRealtimeConfig.Builder builder = YoRealtimeConfig.builder()
                .baseUrl(endpoint.baseUrl())
                .apiKey(endpoint.apiKey())
                .model(requestedModel)
                .dialect(dialect)
                .turnDetection(td)
                .instructions(request.instructions());
        if (dialect == YoRealtimeDialect.OPENAI_LIVE) {
            YoLiveSessionOptions.SpeechEagerness eagerness = mapLiveSpeechEagerness(request.turnDetection());
            builder.liveOptions(YoLiveSessionOptions.clientDelegation(eagerness));
        }
        if (request.voice() != null && !request.voice().isBlank()) {
            builder.voice(request.voice().trim());
        }
        if (request.resumptionHandle() != null && !request.resumptionHandle().isBlank()) {
            builder.resumptionHandle(request.resumptionHandle().trim());
        }
        if (!request.tools().isEmpty() && dialect.supportsTools()) {
            builder.tools(toSdkTools(request.tools()));
        }
        return builder.applyDialectDefaults().build();
    }

    static void dispatchRealtimeOutput(
            @NonNull YoRealtimeOutput output,
            @NonNull String requestedModel,
            @NonNull String effectiveModel,
            @NonNull String apiKey,
            @NonNull StringBuilder assistantBuf,
            @NonNull RealtimeListener listener) {
        switch (output) {
            case YoRealtimeOutput.Opened opened -> {
                if (!effectiveModel.equals(requestedModel)) {
                    listener.onEffectiveModelResolved(effectiveModel);
                }
                listener.onOpened(
                        opened.inputSampleRateHz(), opened.outputSampleRateHz(), opened.nativeFullDuplex());
            }
            case YoRealtimeOutput.SpeechStarted ignored -> listener.onSpeechStarted();
            case YoRealtimeOutput.SpeechStopped ignored -> listener.onSpeechStopped();
            case YoRealtimeOutput.ResponseCreated created -> {
                assistantBuf.setLength(0);
                listener.onResponseCreated(created.responseId());
            }
            case YoRealtimeOutput.AssistantAudio audio -> {
                if (audio.pcm16().length > 0) {
                    String safeItemId = audio.itemId() != null ? audio.itemId() : "live";
                    listener.onAudioDelta(audio.responseId(), safeItemId, audio.contentIndex(), audio.pcm16());
                }
            }
            case YoRealtimeOutput.AssistantText text -> {
                if (!text.delta().isEmpty()) {
                    assistantBuf.append(text.delta());
                    listener.onAssistantTranscriptDelta(text.responseId(), text.delta());
                }
            }
            case YoRealtimeOutput.AssistantTranscriptDone transcriptDone -> {
                String finalized = !transcriptDone.transcript().isBlank()
                        ? transcriptDone.transcript()
                        : assistantBuf.toString();
                assistantBuf.setLength(0);
                if (!finalized.isBlank()) {
                    listener.onAssistantTranscriptDone(finalized);
                }
            }
            case YoRealtimeOutput.UsageUpdated usageUpdated ->
                    listener.onUsageUpdated(mapRealtimeUsage(usageUpdated.usage()));
            case YoRealtimeOutput.UserTranscriptDelta userDelta -> {
                if (!userDelta.delta().isEmpty()) {
                    listener.onUserTranscriptDelta(userDelta.delta());
                }
            }
            case YoRealtimeOutput.UserTranscript user -> {
                if (!user.transcript().isBlank()) {
                    listener.onUserTranscriptDone(user.transcript(), user.itemId());
                } else if (user.itemId() != null && !user.itemId().isBlank()) {
                    listener.onUserTranscriptDone("", user.itemId());
                }
            }
            case YoRealtimeOutput.ToolCall toolCall ->
                    listener.onToolCall(toolCall.callId(), toolCall.name(), toolCall.arguments());
            case YoRealtimeOutput.DelegationCreated delegation -> listener.onDelegationCreated(
                    delegation.delegationId(),
                    delegation.delegationType(),
                    normalizeDelegationTarget(delegation.target()),
                    delegation.payloadJson());
            case YoRealtimeOutput.DelegationCompleted completed ->
                    listener.onDelegationCompleted(completed.delegationId());
            case YoRealtimeOutput.ResponseDone done -> {
                if (assistantBuf.length() > 0) {
                    listener.onAssistantTranscriptDone(assistantBuf.toString());
                    assistantBuf.setLength(0);
                }
                listener.onResponseDone(mapRealtimeUsage(done.usage()));
            }
            case YoRealtimeOutput.ResumptionHandleUpdated updated -> {
                if (updated.resumable() && !updated.handle().isBlank()) {
                    listener.onResumptionHandleUpdated(updated.handle());
                }
            }
            case YoRealtimeOutput.GoAway goAway ->
                    listener.onGoAway(goAway.timeLeftMs());
            case YoRealtimeOutput.Failed failed ->
                    listener.onError(LibAiErrorMapper.toAgentError(
                            failed.kind(), failed.message(), apiKey, failed.retryAfterMs()));
            case YoRealtimeOutput.Closed ignored ->
                    listener.onClosed(false, "transport_closed");
            case YoRealtimeOutput.InputCommitted committed ->
                    listener.onInputCommitted(committed.itemId());
            case YoRealtimeOutput.TranslationDelta translation -> {
                if (!translation.delta().isEmpty()) {
                    assistantBuf.append(translation.delta());
                    listener.onAssistantTranscriptDelta(null, translation.delta());
                }
            }
        }
    }

    // ---------------------------------------------------------------- Token Counter Builder

    @NonNull
    static YoTokenCountRequest buildTokenCountRequest(
            @NonNull String modelId,
            @NonNull YoProtocol protocol,
            @NonNull ChatRequest request) {
        YoTokenCountRequest.Builder builder = YoTokenCountRequest.builder().model(modelId);
        String systemPrompt = request.systemPrompt();
        if (!systemPrompt.isBlank()) {
            builder.system(systemPrompt);
        }

        if (protocol == YoProtocol.MESSAGES) {
            int added = 0;
            for (YoMessageTurn turn : toAnthropicTurns(request.messages(), Map.of(), Map.of())) {
                builder.addMessage(encodeAnthropicTurnForTokenCount(turn));
                added++;
            }
            for (ToolSpec tool : request.tools()) {
                builder.addTool(encodeAnthropicToolForTokenCount(tool));
            }
            if (added == 0) {
                builder.addMessage(simpleMessageJson("user", ""));
            }
            return builder.build();
        }

        if (protocol == YoProtocol.GEMINI_GENERATE_CONTENT) {
            int added = 0;
            for (YoGeminiTurn turn : toGeminiTurns(request.messages())) {
                builder.addMessage(encodeGeminiTurnForTokenCount(turn));
                added++;
            }
            for (ToolSpec tool : request.tools()) {
                builder.addTool(encodeGeminiToolForTokenCount(tool));
            }
            if (added == 0) {
                builder.addMessage(simpleGeminiTurnJson("user", ""));
            }
            return builder.build();
        }

        // OpenAI / Responses: builder.system(systemPrompt) 已编码至 instructions，不再重复注入 developer 输入项
        int added = 0;
        for (YoResponseInput item : toResponsesInputs(request.messages())) {
            builder.addInputItem(encodeResponseInputForTokenCount(item));
            added++;
        }
        for (ToolSpec tool : request.tools()) {
            builder.addTool(encodeOpenAiToolForTokenCount(tool));
        }
        if (added == 0) {
            builder.inputText("");
        }
        return builder.build();
    }

    // ---------------------------------------------------------------- Protocol & Template Resolution

    @NonNull
    static YoProtocol resolveProtocol(@NonNull ResolvedModelEndpoint endpoint) {
        String protocolId = endpoint.protocolId();
        int sep = protocolId.indexOf('|');
        String raw = sep > 0 ? protocolId.substring(sep + 1) : protocolId;
        YoProtocol parsed = YoProtocol.fromId(raw.trim().toLowerCase(Locale.ROOT));
        if (parsed != null) {
            return parsed;
        }
        if (isGeminiEndpoint(endpoint)) {
            return YoProtocol.GEMINI_GENERATE_CONTENT;
        }
        return YoProtocol.CHAT_COMPLETIONS;
    }

    @NonNull
    static String resolveTemplateId(@NonNull ResolvedModelEndpoint endpoint, @NonNull YoProtocol protocol) {
        String protocolId = endpoint.protocolId();
        int sep = protocolId.indexOf('|');
        if (sep > 0) {
            String explicit = protocolId.substring(0, sep).trim();
            if (!explicit.isEmpty() && YoPlatformCatalog.standard().find(explicit) != null) {
                return explicit;
            }
        }
        if (protocol == YoProtocol.GEMINI_GENERATE_CONTENT || isGeminiEndpoint(endpoint)) {
            return GeminiPlatform.ID;
        }
        if (protocol == YoProtocol.MESSAGES) {
            String lowerBase = endpoint.baseUrl().toLowerCase(Locale.ROOT);
            return lowerBase.contains("anthropic.com")
                    ? AnthropicPlatform.ID
                    : YoPlatformCatalog.ANTHROPIC_COMPATIBLE;
        }
        String lowerBase = endpoint.baseUrl().toLowerCase(Locale.ROOT);
        if (lowerBase.contains("dashscope") || lowerBase.contains("aliyuncs")) {
            return QwenPlatform.ID;
        }
        if (lowerBase.contains("deepseek")) {
            return DeepSeekPlatform.ID;
        }
        if (lowerBase.contains("api.openai.com")) {
            return OpenAiPlatform.ID;
        }
        return YoPlatformCatalog.OPENAI_COMPATIBLE;
    }

    static boolean isGeminiEndpoint(@NonNull ResolvedModelEndpoint endpoint) {
        String protocolId = endpoint.protocolId().trim();
        int sep = protocolId.indexOf('|');
        if (sep > 0 && GeminiPlatform.ID.equalsIgnoreCase(protocolId.substring(0, sep).trim())) {
            return true;
        }
        if (GeminiPlatform.ID.equalsIgnoreCase(protocolId)) {
            return true;
        }
        if (endpoint.baseUrl().toLowerCase(Locale.ROOT).contains("generativelanguage.googleapis.com")) {
            return true;
        }
        return GeminiPlatform.ID.equalsIgnoreCase(endpoint.descriptor().ref().providerId());
    }

    // ---------------------------------------------------------------- Message Encoders

    @NonNull
    private static List<YoGeminiTurn> toGeminiTurns(@NonNull List<AgentMessage> messages) {
        return toGeminiTurns(messages, Map.of());
    }

    @NonNull
    private static List<YoGeminiTurn> toGeminiTurns(
            @NonNull List<AgentMessage> messages,
            @NonNull Map<String, String> thoughtSignaturesByCallId) {
        List<YoGeminiTurn> turns = new ArrayList<>();
        for (AgentMessage msg : messages) {
            YoGeminiTurn turn = toGeminiTurn(msg, thoughtSignaturesByCallId);
            if (turn == null) {
                continue;
            }
            if (!turns.isEmpty() && turns.get(turns.size() - 1).role().equals(turn.role())) {
                YoGeminiTurn prev = turns.remove(turns.size() - 1);
                List<YoGeminiPart> merged = new ArrayList<>(prev.parts().size() + turn.parts().size());
                merged.addAll(prev.parts());
                merged.addAll(turn.parts());
                turns.add(YoGeminiTurn.of(turn.role(), merged));
            } else {
                turns.add(turn);
            }
        }
        return turns;
    }

    @Nullable
    private static YoGeminiTurn toGeminiTurn(
            @NonNull AgentMessage msg,
            @NonNull Map<String, String> thoughtSignaturesByCallId) {
        if (msg.role() == AgentMessage.Role.TOOL) {
            List<YoGeminiPart> parts = new ArrayList<>();
            for (ContentPart part : msg.parts()) {
                if (part instanceof ContentPart.ToolOutput out) {
                    parts.add(YoGeminiPart.functionResponse(
                            out.callId(),
                            out.toolName(),
                            wrapGeminiToolResponse(out.resultJson(), out.error())));
                } else if (part instanceof ContentPart.Image img && img.data().length > 0) {
                    parts.add(YoGeminiPart.inlineData(normalizeImageMime(img.mimeType()), img.data()));
                }
            }
            return parts.isEmpty() ? null : YoGeminiTurn.user(parts);
        }
        if (msg.role() == AgentMessage.Role.ASSISTANT) {
            List<YoGeminiPart> parts = new ArrayList<>();
            for (ContentPart part : msg.parts()) {
                if (part instanceof ContentPart.Reasoning reasoning
                        && reasoning.signature() != null
                        && !reasoning.signature().isBlank()) {
                    parts.add(YoGeminiPart.thought(reasoning.text(), reasoning.signature()));
                } else if (part instanceof ContentPart.Text t && !t.text().isBlank()) {
                    parts.add(YoGeminiPart.text(t.text()));
                } else if (part instanceof ContentPart.AudioTranscript tr && !tr.transcript().isBlank()) {
                    parts.add(YoGeminiPart.text(tr.transcript()));
                } else if (part instanceof ContentPart.ToolInvocation inv) {
                    String thoughtSig = (inv.thoughtSignature() != null && !inv.thoughtSignature().isBlank())
                            ? inv.thoughtSignature()
                            : thoughtSignaturesByCallId.get(inv.callId());
                    parts.add(YoGeminiPart.functionCall(
                            inv.callId(),
                            inv.toolName(),
                            parseJsonObjectOrEmpty(inv.argumentsJson()),
                            thoughtSig));
                }
            }
            return parts.isEmpty() ? null : YoGeminiTurn.model(parts);
        }
        if (msg.role() == AgentMessage.Role.USER) {
            List<YoGeminiPart> parts = new ArrayList<>();
            for (ContentPart part : msg.parts()) {
                if (part instanceof ContentPart.Text t && !t.text().isBlank()) {
                    parts.add(YoGeminiPart.text(t.text()));
                } else if (part instanceof ContentPart.AudioTranscript tr && !tr.transcript().isBlank()) {
                    parts.add(YoGeminiPart.text(tr.transcript()));
                } else if (part instanceof ContentPart.Image img && img.data().length > 0) {
                    parts.add(YoGeminiPart.inlineData(normalizeImageMime(img.mimeType()), img.data()));
                }
            }
            return parts.isEmpty() ? null : YoGeminiTurn.user(parts);
        }
        return null;
    }

    private record AttributedToolImage(@NonNull String toolName, @NonNull String dataUrl) {
    }

    @NonNull
    private static List<YoResponseInput> toResponsesInputs(@NonNull List<AgentMessage> messages) {
        List<YoResponseInput> items = new ArrayList<>();
        List<AttributedToolImage> pendingToolImages = new ArrayList<>();
        for (AgentMessage msg : messages) {
            if (msg.role() == AgentMessage.Role.TOOL) {
                String msgToolName = resolveToolMessageName(msg);
                for (ContentPart part : msg.parts()) {
                    if (part instanceof ContentPart.ToolOutput out) {
                        items.add(YoResponseInput.functionCallOutput(out.callId(), out.resultJson()));
                    } else if (part instanceof ContentPart.Image img && img.data().length > 0) {
                        String mime = normalizeImageMime(img.mimeType());
                        String b64 = Base64.getEncoder().encodeToString(img.data());
                        pendingToolImages.add(new AttributedToolImage(msgToolName, "data:" + mime + ";base64," + b64));
                    }
                }
                continue;
            }
            // 在连续 Role.TOOL 组完全结束后再统一发射多模态 user 附件帧，避免在并行 function_call_output 之间插队
            if (!pendingToolImages.isEmpty()) {
                items.add(buildResponsesToolImageMessage(pendingToolImages));
                pendingToolImages.clear();
            }
            if (msg.role() == AgentMessage.Role.ASSISTANT) {
                String text = msg.plainText();
                if (!text.isBlank()) {
                    items.add(YoResponseInput.message("assistant", text));
                }
                for (ContentPart part : msg.parts()) {
                    if (part instanceof ContentPart.ToolInvocation inv) {
                        items.add(YoResponseInput.functionCall(
                                inv.callId(), inv.toolName(), inv.argumentsJson()));
                    }
                }
            } else if (msg.role() == AgentMessage.Role.USER) {
                List<YoResponseContentPart> parts = new ArrayList<>();
                boolean hasMedia = false;
                for (ContentPart part : msg.parts()) {
                    if (part instanceof ContentPart.Text t && !t.text().isBlank()) {
                        parts.add(YoResponseContentPart.text(t.text()));
                    } else if (part instanceof ContentPart.AudioTranscript tr && !tr.transcript().isBlank()) {
                        parts.add(YoResponseContentPart.text(tr.transcript()));
                    } else if (part instanceof ContentPart.Image img && img.data().length > 0) {
                        hasMedia = true;
                        String mime = normalizeImageMime(img.mimeType());
                        String b64 = Base64.getEncoder().encodeToString(img.data());
                        parts.add(YoResponseContentPart.imageUrl("data:" + mime + ";base64," + b64));
                    }
                }
                if (!parts.isEmpty()) {
                    if (!hasMedia) {
                        items.add(YoResponseInput.userText(msg.plainText()));
                    } else {
                        items.add(YoResponseInput.message("user", parts.toArray(new YoResponseContentPart[0])));
                    }
                }
            }
        }
        if (!pendingToolImages.isEmpty()) {
            items.add(buildResponsesToolImageMessage(pendingToolImages));
        }
        return items;
    }

    @NonNull
    private static YoResponseInput buildResponsesToolImageMessage(
            @NonNull List<AttributedToolImage> images) {
        List<YoResponseContentPart> attachment = new ArrayList<>(images.size() * 2);
        String lastTool = null;
        for (AttributedToolImage img : images) {
            if (!img.toolName().equals(lastTool)) {
                attachment.add(YoResponseContentPart.text(
                        "Visual attachment returned by tool " + img.toolName() + ":"));
                lastTool = img.toolName();
            }
            attachment.add(YoResponseContentPart.imageUrl(img.dataUrl()));
        }
        return YoResponseInput.message("user", attachment.toArray(new YoResponseContentPart[0]));
    }

    @NonNull
    private static List<YoChatMessage> toChatMessages(
            @NonNull List<AgentMessage> messages,
            boolean includeReasoningContent) {
        List<YoChatMessage> result = new ArrayList<>();
        List<AttributedToolImage> pendingToolImages = new ArrayList<>();
        for (AgentMessage msg : messages) {
            if (msg.role() == AgentMessage.Role.TOOL) {
                String msgToolName = resolveToolMessageName(msg);
                for (ContentPart part : msg.parts()) {
                    if (part instanceof ContentPart.ToolOutput out) {
                        result.add(YoChatMessage.tool(out.callId(), out.resultJson()));
                    } else if (part instanceof ContentPart.Image img && img.data().length > 0) {
                        String mime = normalizeImageMime(img.mimeType());
                        String b64 = Base64.getEncoder().encodeToString(img.data());
                        pendingToolImages.add(new AttributedToolImage(msgToolName, "data:" + mime + ";base64," + b64));
                    }
                }
                continue;
            }
            // OpenAI Chat Completions 严禁在连续 role=tool 之间插入 role=user；缓冲图像待整组工具结果结束后统一附带
            if (!pendingToolImages.isEmpty()) {
                result.add(buildChatToolImageMessage(pendingToolImages));
                pendingToolImages.clear();
            }
            YoChatMessage single = toChatMessage(msg, includeReasoningContent);
            if (single != null) {
                result.add(single);
            }
        }
        if (!pendingToolImages.isEmpty()) {
            result.add(buildChatToolImageMessage(pendingToolImages));
        }
        return result;
    }

    @NonNull
    private static YoChatMessage buildChatToolImageMessage(
            @NonNull List<AttributedToolImage> images) {
        List<YoChatContentPart> attachmentParts = new ArrayList<>(images.size() * 2);
        String lastTool = null;
        for (AttributedToolImage img : images) {
            if (!img.toolName().equals(lastTool)) {
                attachmentParts.add(YoChatContentPart.text(
                        "Visual attachment returned by tool " + img.toolName() + ":"));
                lastTool = img.toolName();
            }
            attachmentParts.add(YoChatContentPart.imageUrl(img.dataUrl()));
        }
        return YoChatMessage.builder()
                .role("user")
                .parts(attachmentParts.toArray(new YoChatContentPart[0]))
                .build();
    }

    @NonNull
    private static String resolveToolMessageName(@NonNull AgentMessage msg) {
        for (ContentPart part : msg.parts()) {
            if (part instanceof ContentPart.ToolOutput out && !out.toolName().isBlank()) {
                return out.toolName();
            }
        }
        for (ContentPart part : msg.parts()) {
            if (part instanceof ContentPart.ToolTrace trace && !trace.toolName().isBlank()) {
                return trace.toolName();
            }
        }
        return "external";
    }

    @Nullable
    private static YoChatMessage toChatMessage(
            @NonNull AgentMessage msg,
            boolean includeReasoningContent) {
        if (msg.role() == AgentMessage.Role.TOOL) {
            for (ContentPart part : msg.parts()) {
                if (part instanceof ContentPart.ToolOutput out) {
                    return YoChatMessage.tool(out.callId(), out.resultJson());
                }
            }
            return null;
        }
        if (msg.role() == AgentMessage.Role.ASSISTANT) {
            List<YoChatToolCall> calls = new ArrayList<>();
            for (ContentPart part : msg.parts()) {
                if (part instanceof ContentPart.ToolInvocation inv) {
                    calls.add(new YoChatToolCall(inv.callId(), inv.toolName(), inv.argumentsJson()));
                }
            }
            String text = msg.plainText();
            String reasoning = includeReasoningContent ? msg.reasoningText() : "";
            if (calls.isEmpty() && text.isBlank() && reasoning.isBlank()) {
                return null;
            }
            YoChatMessage.Builder b = YoChatMessage.builder().role("assistant");
            if (!text.isBlank()) {
                b.content(text);
            }
            if (!reasoning.isBlank()) {
                // 仅向支持 reasoning_content 回放的平台（DeepSeek / Qwen 思考模式）透传，避免污染 OpenAI 官方 Chat 端点
                b.reasoningContent(reasoning);
            }
            if (!calls.isEmpty()) {
                b.toolCalls(calls.toArray(new YoChatToolCall[0]));
            }
            return b.build();
        }
        if (msg.role() == AgentMessage.Role.USER) {
            List<YoChatContentPart> parts = new ArrayList<>();
            boolean hasMedia = false;
            for (ContentPart part : msg.parts()) {
                if (part instanceof ContentPart.Text t && !t.text().isBlank()) {
                    parts.add(YoChatContentPart.text(t.text()));
                } else if (part instanceof ContentPart.AudioTranscript tr && !tr.transcript().isBlank()) {
                    parts.add(YoChatContentPart.text(tr.transcript()));
                } else if (part instanceof ContentPart.Image img && img.data().length > 0) {
                    hasMedia = true;
                    String mime = normalizeImageMime(img.mimeType());
                    String b64 = Base64.getEncoder().encodeToString(img.data());
                    parts.add(YoChatContentPart.imageUrl("data:" + mime + ";base64," + b64));
                }
            }
            if (parts.isEmpty()) {
                return null;
            }
            if (!hasMedia) {
                return YoChatMessage.user(msg.plainText());
            }
            return YoChatMessage.builder()
                    .role("user")
                    .parts(parts.toArray(new YoChatContentPart[0]))
                    .build();
        }
        return null;
    }

    @NonNull
    private static List<YoMessageTurn> toAnthropicTurns(
            @NonNull List<AgentMessage> messages,
            @NonNull Map<String, String> thinkingSignatures,
            @NonNull Map<String, List<String>> redactedThinkingByAnchor) {
        List<YoMessageTurn> turns = new ArrayList<>();
        for (AgentMessage msg : messages) {
            YoMessageTurn turn = toAnthropicTurn(msg, thinkingSignatures, redactedThinkingByAnchor);
            if (turn == null) {
                continue;
            }
            // Anthropic 严格要求 user / assistant 交替：合并任意连续同角色 turn（user->user、tool->user、assistant->assistant 等）
            if (!turns.isEmpty() && turns.get(turns.size() - 1).role().equals(turn.role())) {
                YoMessageTurn prev = turns.remove(turns.size() - 1);
                List<YoMessageContent> merged = new ArrayList<>(prev.blocks().size() + turn.blocks().size());
                merged.addAll(prev.blocks());
                merged.addAll(turn.blocks());
                turns.add(YoMessageTurn.of(turn.role(), merged));
            } else {
                turns.add(turn);
            }
        }
        return turns;
    }

    @Nullable
    private static YoMessageTurn toAnthropicTurn(
            @NonNull AgentMessage msg,
            @NonNull Map<String, String> thinkingSignatures,
            @NonNull Map<String, List<String>> redactedThinkingByAnchor) {
        if (msg.role() == AgentMessage.Role.TOOL) {
            List<YoMessageContent> blocks = new ArrayList<>();
            List<YoMessageContent> imageBlocks = new ArrayList<>();
            for (ContentPart part : msg.parts()) {
                if (part instanceof ContentPart.Image img && img.data().length > 0) {
                    String mime = normalizeImageMime(img.mimeType());
                    String b64 = Base64.getEncoder().encodeToString(img.data());
                    imageBlocks.add(YoMessageContent.imageBase64(mime, b64));
                }
            }
            for (ContentPart part : msg.parts()) {
                if (part instanceof ContentPart.ToolOutput out) {
                    if (imageBlocks.isEmpty()) {
                        blocks.add(YoMessageContent.toolResult(out.callId(), out.resultJson(), out.error()));
                    } else {
                        List<YoMessageContent> nested = new ArrayList<>(imageBlocks.size() + 1);
                        nested.add(YoMessageContent.text(out.resultJson()));
                        nested.addAll(imageBlocks);
                        blocks.add(YoMessageContent.toolResult(out.callId(), nested, out.error()));
                        imageBlocks = List.of();
                    }
                }
            }
            return blocks.isEmpty() ? null : YoMessageTurn.of("user", blocks);
        }
        if (msg.role() == AgentMessage.Role.ASSISTANT) {
            List<YoMessageContent> blocks = new ArrayList<>();
            String firstCallId = null;
            for (ContentPart part : msg.parts()) {
                if (part instanceof ContentPart.ToolInvocation inv) {
                    firstCallId = inv.callId();
                    break;
                }
            }
            String text = msg.plainText();
            // 优先使用持久化在 ContentPart 上的 signature / RedactedReasoning，缺省时再回退至进程内 LRU 缓存
            boolean hasPersistedRedacted = false;
            for (ContentPart part : msg.parts()) {
                if (part instanceof ContentPart.Reasoning reasoning && !reasoning.text().isEmpty()) {
                    String sig = (reasoning.signature() != null && !reasoning.signature().isBlank())
                            ? reasoning.signature()
                            : thinkingSignatures.get(reasoning.text());
                    if (sig != null && !sig.isBlank()) {
                        blocks.add(YoMessageContent.thinking(reasoning.text(), sig));
                    }
                } else if (part instanceof ContentPart.RedactedReasoning redacted && !redacted.data().isBlank()) {
                    blocks.add(YoMessageContent.redactedThinking(redacted.data()));
                    hasPersistedRedacted = true;
                }
            }
            if (!hasPersistedRedacted) {
                String redactedAnchor = firstCallId != null
                        ? "call:" + firstCallId
                        : (!text.isBlank() ? "text:" + text : null);
                if (redactedAnchor != null) {
                    List<String> redactedList = redactedThinkingByAnchor.get(redactedAnchor);
                    if (redactedList != null) {
                        for (String data : redactedList) {
                            if (data != null && !data.isBlank()) {
                                blocks.add(YoMessageContent.redactedThinking(data));
                            }
                        }
                    }
                }
            }
            if (!text.isBlank()) {
                blocks.add(YoMessageContent.text(text));
            }
            for (ContentPart part : msg.parts()) {
                if (part instanceof ContentPart.ToolInvocation inv) {
                    blocks.add(YoMessageContent.toolUse(
                            inv.callId(), inv.toolName(), parseJsonObjectOrEmpty(inv.argumentsJson())));
                }
            }
            return blocks.isEmpty() ? null : YoMessageTurn.of("assistant", blocks);
        }
        if (msg.role() == AgentMessage.Role.USER) {
            List<YoMessageContent> blocks = new ArrayList<>();
            for (ContentPart part : msg.parts()) {
                if (part instanceof ContentPart.Text t && !t.text().isBlank()) {
                    blocks.add(YoMessageContent.text(t.text()));
                } else if (part instanceof ContentPart.AudioTranscript tr && !tr.transcript().isBlank()) {
                    blocks.add(YoMessageContent.text(tr.transcript()));
                } else if (part instanceof ContentPart.Image img && img.data().length > 0) {
                    String mime = normalizeImageMime(img.mimeType());
                    String b64 = Base64.getEncoder().encodeToString(img.data());
                    blocks.add(YoMessageContent.imageBase64(mime, b64));
                }
            }
            return blocks.isEmpty() ? null : YoMessageTurn.of("user", blocks);
        }
        return null;
    }

    // ---------------------------------------------------------------- Mapping Helpers

    static boolean supportsGeminiThinkingLevel(@NonNull String modelId) {
        String normalized = modelId.trim().toLowerCase(Locale.ROOT);
        if (normalized.startsWith("models/")) {
            normalized = normalized.substring("models/".length());
        }
        if (!normalized.startsWith("gemini-")) {
            return false;
        }
        String rest = normalized.substring("gemini-".length());
        int idx = 0;
        while (idx < rest.length() && Character.isDigit(rest.charAt(idx))) {
            idx++;
        }
        if (idx == 0) {
            return false;
        }
        try {
            int major = Integer.parseInt(rest.substring(0, idx));
            return major >= 3;
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    private static int mapGeminiThinkingBudget(@NonNull ReasoningEffort effort) {
        return switch (effort) {
            case MINIMAL, LOW -> 1024;
            case MEDIUM -> 4096;
            case HIGH -> 8192;
        };
    }

    static boolean supportsAnthropicAdaptiveThinking(@NonNull String modelId) {
        String normalized = modelId.trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            return false;
        }
        String[] tokens = normalized.split("[-_./\\s]+");
        for (int i = 0; i < tokens.length; i++) {
            String token = tokens[i];
            if (isShortDigits(token)) {
                int major = Integer.parseInt(token);
                int minor = (i + 1 < tokens.length && isShortDigits(tokens[i + 1]))
                        ? Integer.parseInt(tokens[i + 1])
                        : 0;
                return major > 4 || (major == 4 && minor >= 6);
            }
        }
        return false;
    }

    private static boolean isShortDigits(@NonNull String token) {
        if (token.isEmpty() || token.length() > 2) {
            return false;
        }
        for (int i = 0; i < token.length(); i++) {
            if (!Character.isDigit(token.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static int mapAnthropicThinkingBudget(@NonNull ReasoningEffort effort) {
        return switch (effort) {
            case MINIMAL -> MIN_ANTHROPIC_THINKING_BUDGET;
            case LOW -> 2048;
            case MEDIUM -> 4096;
            case HIGH -> 8192;
        };
    }

    static boolean supportsChatReasoningContentReplay(@NonNull String templateId, @NonNull String modelId) {
        if (DeepSeekPlatform.ID.equals(templateId) || QwenPlatform.ID.equals(templateId)) {
            return true;
        }
        if (OpenAiPlatform.ID.equals(templateId)) {
            return false;
        }
        String lowerModel = modelId.trim().toLowerCase(Locale.ROOT);
        return lowerModel.contains("deepseek")
                || lowerModel.contains("qwen")
                || lowerModel.contains("qwq");
    }

    @NonNull
    private static String buildJsonSchemaGuidanceNote(@NonNull StructuredOutputSchema schema) {
        String name = schema.name().isBlank() ? "response" : schema.name().trim();
        return "Output strictly valid JSON conforming to the \"" + name + "\" JSON schema:\n"
                + schema.jsonSchema().trim();
    }

    @NonNull
    static String normalizeToolArguments(@Nullable String rawArgs) {
        return (rawArgs == null || rawArgs.isBlank()) ? "{}" : rawArgs;
    }

    @Nullable
    private static String normalizeDelegationTarget(@Nullable String target) {
        if (target == null || target.isBlank()) {
            return null;
        }
        return target.trim();
    }

    @NonNull
    private static YoGeminiThinkingConfig.ThinkingLevel mapGeminiThinkingLevel(@NonNull ReasoningEffort effort) {
        return switch (effort) {
            case MINIMAL -> YoGeminiThinkingConfig.ThinkingLevel.MINIMAL;
            case LOW -> YoGeminiThinkingConfig.ThinkingLevel.LOW;
            case MEDIUM -> YoGeminiThinkingConfig.ThinkingLevel.MEDIUM;
            case HIGH -> YoGeminiThinkingConfig.ThinkingLevel.HIGH;
        };
    }

    @NonNull
    private static String mapOpenAiReasoningEffort(@NonNull ReasoningEffort effort) {
        return switch (effort) {
            case MINIMAL -> "minimal";
            case LOW -> "low";
            case MEDIUM -> "medium";
            case HIGH -> "high";
        };
    }

    @NonNull
    private static JSONObject buildResponsesReasoningJson(@NonNull ReasoningEffort effort) {
        try {
            return new JSONObject()
                    .put("effort", mapOpenAiReasoningEffort(effort))
                    .put("summary", "auto");
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    @NonNull
    private static <K, V> Map<K, V> snapshotMap(@NonNull Map<K, V> source) {
        synchronized (source) {
            return source.isEmpty() ? Map.of() : new LinkedHashMap<>(source);
        }
    }

    @NonNull
    private static JSONObject ephemeralCacheControl() {
        try {
            return new JSONObject().put("type", "ephemeral");
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    @NonNull
    private static JSONObject buildAnthropicOutputConfig(@NonNull StructuredOutputSchema schema) {
        try {
            JSONObject format = new JSONObject();
            format.put("type", "json_schema");
            format.put("schema", parseJsonObjectOrEmpty(schema.jsonSchema()));
            return new JSONObject().put("format", format);
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    @NonNull
    private static String resolveAnthropicDeltaType(@NonNull YoMessageStreamEvent event) {
        String type = event.type();
        if ("content_block_delta".equals(type)) {
            try {
                JSONObject raw = new JSONObject(event.rawJson());
                JSONObject deltaObj = raw.optJSONObject("delta");
                if (deltaObj != null) {
                    return deltaObj.optString("type", "");
                }
            } catch (JSONException ignored) {
                return "";
            }
        }
        return type;
    }

    @NonNull
    private static JSONObject wrapGeminiToolResponse(@NonNull String rawResult, boolean isError) {
        JSONObject parsed = parseJsonObjectOrNull(rawResult);
        if (parsed != null) {
            return parsed;
        }
        try {
            return new JSONObject().put(isError ? "error" : "result", rawResult);
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    @NonNull
    private static String normalizeImageMime(@NonNull String raw) {
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        return switch (lower) {
            case "image/png", "image/webp", "image/gif", "image/jpeg" -> lower;
            case "image/jpg" -> "image/jpeg";
            default -> "image/jpeg";
        };
    }

    @NonNull
    static YoLiveSessionOptions.SpeechEagerness mapLiveSpeechEagerness(
            @NonNull RealtimeBehaviorHook.TurnDetectionPreference pref) {
        return switch (pref) {
            case AMBIENT_SILENT_OBSERVE, SEMANTIC_VAD_LOW_EAGERNESS ->
                    YoLiveSessionOptions.SpeechEagerness.LOW;
            case MANUAL_COMMIT ->
                    YoLiveSessionOptions.SpeechEagerness.HIGH;
            case SEMANTIC_VAD_BARGE_IN, SERVER_VAD_NO_BARGE_IN, SERVER_VAD_BARGE_IN ->
                    YoLiveSessionOptions.SpeechEagerness.MEDIUM;
        };
    }

    @NonNull
    private static YoRealtimeTurnDetection mapTurnDetection(
            @NonNull YoRealtimeDialect dialect,
            @NonNull String model,
            @NonNull RealtimeBehaviorHook.TurnDetectionPreference pref) {
        return switch (pref) {
            case MANUAL_COMMIT -> new YoRealtimeTurnDetection.Disabled();
            case AMBIENT_SILENT_OBSERVE -> switch (dialect) {
                case OPENAI_GA, OPENAI_BETA -> new YoRealtimeTurnDetection.OpenAi(
                        YoRealtimeTurnDetection.Kind.SEMANTIC_VAD,
                        null, null, null, "low", Boolean.FALSE, Boolean.FALSE);
                case QWEN -> YoRealtimeTurnDetection.semanticVadForModel(dialect, model, false, "low");
                case XAI_GROK -> YoRealtimeTurnDetection.serverVadFor(dialect, false);
                case OPENAI_LIVE, GEMINI_LIVE -> new YoRealtimeTurnDetection.Native();
            };
            case SEMANTIC_VAD_LOW_EAGERNESS ->
                    YoRealtimeTurnDetection.semanticVadForModel(dialect, model, false, "low");
            case SEMANTIC_VAD_BARGE_IN ->
                    YoRealtimeTurnDetection.semanticVadForModel(dialect, model, true, "auto");
            case SERVER_VAD_NO_BARGE_IN ->
                    YoRealtimeTurnDetection.serverVadFor(dialect, false);
            case SERVER_VAD_BARGE_IN ->
                    YoRealtimeTurnDetection.serverVadFor(dialect, true);
        };
    }

    @NonNull
    private static List<YoRealtimeTool> toSdkTools(@NonNull List<ToolSpec> tools) {
        List<YoRealtimeTool> out = new ArrayList<>(tools.size());
        for (ToolSpec spec : tools) {
            out.add(YoRealtimeTool.function(
                    spec.name(), spec.description(), parseJsonObjectOrEmpty(spec.parametersJsonSchema())));
        }
        return out;
    }

    @NonNull
    private static JSONObject parseJsonObjectOrEmpty(@NonNull String json) {
        JSONObject parsed = parseJsonObjectOrNull(json);
        return parsed != null ? parsed : new JSONObject();
    }

    @Nullable
    private static JSONObject parseJsonObjectOrNull(@Nullable String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return new JSONObject(json);
        } catch (JSONException ignored) {
            return null;
        }
    }

    @NonNull
    private static AgentMessage.FinishReason mapGeminiFinish(@Nullable String reason, boolean hasToolCalls) {
        if (hasToolCalls) {
            return AgentMessage.FinishReason.TOOL_CALLS;
        }
        if (reason == null) {
            return AgentMessage.FinishReason.STOP;
        }
        return switch (reason.trim().toUpperCase(Locale.ROOT)) {
            case "MAX_TOKENS" -> AgentMessage.FinishReason.LENGTH;
            case "SAFETY", "RECITATION", "BLOCKLIST", "PROHIBITED_CONTENT", "SPII" ->
                    AgentMessage.FinishReason.CONTENT_FILTER;
            default -> AgentMessage.FinishReason.STOP;
        };
    }

    @NonNull
    private static AgentUsage mapGeminiUsage(@Nullable YoGeminiUsage usage) {
        if (usage == null) {
            return AgentUsage.EMPTY;
        }
        int reasoning = usage.thoughtsTokenCount() != null ? usage.thoughtsTokenCount() : 0;
        int cacheRead = usage.cachedContentTokenCount() != null ? usage.cachedContentTokenCount() : 0;
        return new AgentUsage(
                usage.promptTokenCount(),
                usage.candidatesTokenCount(),
                usage.totalTokenCount(),
                reasoning,
                cacheRead,
                0);
    }

    @NonNull
    private static AgentMessage.FinishReason mapResponsesFinish(
            @Nullable String status,
            @Nullable String incompleteReason,
            boolean hasToolCalls) {
        if (hasToolCalls) {
            return AgentMessage.FinishReason.TOOL_CALLS;
        }
        if (status == null) {
            return AgentMessage.FinishReason.STOP;
        }
        String normalized = status.trim().toLowerCase(Locale.ROOT);
        if ("incomplete".equals(normalized)) {
            if (incompleteReason != null && "content_filter".equalsIgnoreCase(incompleteReason.trim())) {
                return AgentMessage.FinishReason.CONTENT_FILTER;
            }
            return AgentMessage.FinishReason.LENGTH;
        }
        if ("cancelled".equals(normalized)) {
            return AgentMessage.FinishReason.CANCELLED;
        }
        return AgentMessage.FinishReason.STOP;
    }

    @NonNull
    private static AgentUsage mapResponsesUsage(@Nullable YoResponseUsage usage) {
        if (usage == null) {
            return AgentUsage.EMPTY;
        }
        int reasoning = usage.reasoningTokens() != null ? usage.reasoningTokens() : 0;
        int cacheRead = usage.cacheReadInputTokens() != null ? usage.cacheReadInputTokens() : 0;
        int cacheCreate = usage.cacheCreationInputTokens() != null ? usage.cacheCreationInputTokens() : 0;
        return new AgentUsage(
                usage.inputTokens(),
                usage.outputTokens(),
                usage.totalTokens(),
                reasoning,
                cacheRead,
                cacheCreate);
    }

    @NonNull
    private static AgentMessage.FinishReason mapAnthropicFinish(@Nullable String reason) {
        if (reason == null) {
            return AgentMessage.FinishReason.STOP;
        }
        return switch (reason.trim().toLowerCase(Locale.ROOT)) {
            case "max_tokens" -> AgentMessage.FinishReason.LENGTH;
            case "tool_use" -> AgentMessage.FinishReason.TOOL_CALLS;
            case "refusal" -> AgentMessage.FinishReason.CONTENT_FILTER;
            default -> AgentMessage.FinishReason.STOP;
        };
    }

    @NonNull
    private static AgentUsage mapAnthropicUsage(@Nullable YoMessageUsage usage) {
        if (usage == null) {
            return AgentUsage.EMPTY;
        }
        int total = usage.inputTokens() + usage.outputTokens();
        int cacheRead = usage.cacheReadInputTokens() != null ? usage.cacheReadInputTokens() : 0;
        int cacheCreate = usage.cacheCreationInputTokens() != null ? usage.cacheCreationInputTokens() : 0;
        return new AgentUsage(usage.inputTokens(), usage.outputTokens(), total, 0, cacheRead, cacheCreate);
    }

    @NonNull
    private static AgentMessage.FinishReason mapChatFinish(@Nullable String reason) {
        if (reason == null) {
            return AgentMessage.FinishReason.STOP;
        }
        return switch (reason.trim().toLowerCase(Locale.ROOT)) {
            case "length" -> AgentMessage.FinishReason.LENGTH;
            case "tool_calls", "function_call" -> AgentMessage.FinishReason.TOOL_CALLS;
            case "content_filter" -> AgentMessage.FinishReason.CONTENT_FILTER;
            default -> AgentMessage.FinishReason.STOP;
        };
    }

    @NonNull
    private static AgentUsage mapChatUsage(@Nullable YoChatUsage usage) {
        if (usage == null) {
            return AgentUsage.EMPTY;
        }
        int reasoning = usage.reasoningTokens() != null ? usage.reasoningTokens() : 0;
        int cacheRead = usage.cacheReadInputTokens() != null ? usage.cacheReadInputTokens() : 0;
        int cacheCreate = usage.cacheCreationInputTokens() != null
                ? usage.cacheCreationInputTokens()
                : (usage.cacheWriteTokens() != null ? usage.cacheWriteTokens() : 0);
        return new AgentUsage(
                usage.promptTokens(),
                usage.completionTokens(),
                usage.totalTokens(),
                reasoning,
                cacheRead,
                cacheCreate);
    }

    @NonNull
    private static AgentUsage mapRealtimeUsage(@Nullable YoRealtimeUsage usage) {
        if (usage == null) {
            return AgentUsage.EMPTY;
        }
        int cacheRead = usage.cachedInputTokens() != null ? usage.cachedInputTokens() : 0;
        return new AgentUsage(
                usage.inputTokens(),
                usage.outputTokens(),
                usage.totalTokens(),
                0,
                cacheRead,
                0);
    }

    // ---------------------------------------------------------------- TokenCount JSON Encoders

    @NonNull
    private static JSONObject encodeAnthropicTurnForTokenCount(@NonNull YoMessageTurn turn) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("role", turn.role());
            if (turn.text() != null) {
                obj.put("content", turn.text());
                return obj;
            }
            JSONArray content = new JSONArray();
            for (YoMessageContent block : turn.blocks()) {
                content.put(encodeAnthropicBlockForTokenCount(block));
            }
            obj.put("content", content);
            return obj;
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    @NonNull
    private static JSONObject encodeAnthropicBlockForTokenCount(@NonNull YoMessageContent block) throws JSONException {
        JSONObject json = new JSONObject();
        switch (block.type()) {
            case TEXT -> {
                json.put("type", "text");
                json.put("text", block.text());
            }
            case IMAGE -> {
                json.put("type", "image");
                JSONObject source = new JSONObject();
                source.put("type", block.sourceType());
                if ("base64".equals(block.sourceType())) {
                    source.put("media_type", block.mediaType());
                    source.put("data", block.payload());
                } else {
                    source.put("url", block.payload());
                }
                json.put("source", source);
            }
            case TOOL_USE -> {
                json.put("type", "tool_use");
                json.put("id", block.id());
                json.put("name", block.name());
                json.put("input", block.input() != null ? block.input() : new JSONObject());
            }
            case TOOL_RESULT -> {
                json.put("type", "tool_result");
                json.put("tool_use_id", block.id());
                if (block.isError()) {
                    json.put("is_error", true);
                }
                List<YoMessageContent> nested = block.contentBlocks();
                if (nested != null && !nested.isEmpty()) {
                    JSONArray arr = new JSONArray();
                    for (YoMessageContent child : nested) {
                        arr.put(encodeAnthropicBlockForTokenCount(child));
                    }
                    json.put("content", arr);
                } else {
                    json.put("content", block.text() != null ? block.text() : "");
                }
            }
            default -> {
                json.put("type", "text");
                json.put("text", block.text() != null ? block.text() : "");
            }
        }
        return json;
    }

    @NonNull
    private static JSONObject encodeAnthropicToolForTokenCount(@NonNull ToolSpec tool) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("name", tool.name());
            if (!tool.description().isBlank()) {
                obj.put("description", tool.description());
            }
            obj.put("input_schema", YoJsonSchema.compileToolParameters(
                    parseJsonObjectOrEmpty(tool.parametersJsonSchema()),
                    YoSchemaDialect.ANTHROPIC_TOOL,
                    false));
            return obj;
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    @NonNull
    private static JSONObject encodeGeminiTurnForTokenCount(@NonNull YoGeminiTurn turn) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("role", turn.role());
            JSONArray parts = new JSONArray();
            for (YoGeminiPart part : turn.parts()) {
                JSONObject p = new JSONObject();
                switch (part.type()) {
                    case TEXT -> p.put("text", part.text());
                    case THOUGHT -> {
                        p.put("text", part.text());
                        p.put("thought", true);
                    }
                    case INLINE_DATA -> p.put("inlineData", new JSONObject()
                            .put("mimeType", part.mimeType())
                            .put("data", part.data()));
                    case FUNCTION_CALL -> p.put("functionCall", new JSONObject()
                            .put("name", part.functionName())
                            .put("args", part.functionArgs() != null ? part.functionArgs() : new JSONObject()));
                    case FUNCTION_RESPONSE -> p.put("functionResponse", new JSONObject()
                            .put("name", part.functionName())
                            .put("response", part.functionResponse() != null
                                    ? part.functionResponse()
                                    : new JSONObject()));
                }
                parts.put(p);
            }
            obj.put("parts", parts);
            return obj;
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    @NonNull
    private static JSONObject encodeGeminiToolForTokenCount(@NonNull ToolSpec tool) {
        try {
            JSONObject decl = new JSONObject();
            decl.put("name", tool.name());
            if (!tool.description().isBlank()) {
                decl.put("description", tool.description());
            }
            JSONObject params = YoJsonSchema.compileToolParameters(
                    parseJsonObjectOrEmpty(tool.parametersJsonSchema()),
                    YoSchemaDialect.GEMINI_SCHEMA,
                    false);
            if (params.length() > 0) {
                decl.put("parameters", params);
            }
            return decl;
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    @NonNull
    private static JSONObject encodeOpenAiToolForTokenCount(@NonNull ToolSpec tool) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "function");
            obj.put("name", tool.name());
            if (!tool.description().isBlank()) {
                obj.put("description", tool.description());
            }
            obj.put("parameters", YoJsonSchema.compileToolParameters(
                    parseJsonObjectOrEmpty(tool.parametersJsonSchema()),
                    YoSchemaDialect.OPENAI_FUNCTION,
                    false));
            return obj;
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    @NonNull
    private static JSONObject encodeResponseInputForTokenCount(@NonNull YoResponseInput item) {
        try {
            JSONObject json = new JSONObject();
            switch (item.type()) {
                case MESSAGE -> {
                    json.put("type", "message");
                    json.put("role", item.role());
                    JSONArray content = new JSONArray();
                    if (!item.parts().isEmpty()) {
                        for (YoResponseContentPart part : item.parts()) {
                            JSONObject p = new JSONObject();
                            switch (part.kind()) {
                                case INPUT_TEXT -> {
                                    p.put("type", "input_text");
                                    p.put("text", part.text());
                                }
                                case INPUT_IMAGE -> {
                                    p.put("type", "input_image");
                                    p.put("image_url", part.imageUrl());
                                }
                                case INPUT_FILE -> {
                                    p.put("type", "input_file");
                                    if (part.fileId() != null) {
                                        p.put("file_id", part.fileId());
                                    }
                                }
                            }
                            content.put(p);
                        }
                    } else {
                        content.put(new JSONObject()
                                .put("type", "assistant".equals(item.role()) ? "output_text" : "input_text")
                                .put("text", item.text()));
                    }
                    json.put("content", content);
                }
                case FUNCTION_CALL -> {
                    json.put("type", "function_call");
                    json.put("call_id", item.callId());
                    json.put("name", item.name());
                    json.put("arguments", item.arguments());
                }
                case FUNCTION_CALL_OUTPUT -> {
                    json.put("type", "function_call_output");
                    json.put("call_id", item.callId());
                    json.put("output", item.output());
                }
            }
            return json;
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    @NonNull
    private static JSONObject simpleMessageJson(@NonNull String role, @NonNull String content) {
        try {
            return new JSONObject().put("role", role).put("content", content);
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    @NonNull
    private static JSONObject simpleGeminiTurnJson(@NonNull String role, @NonNull String text) {
        try {
            return new JSONObject()
                    .put("role", role)
                    .put("parts", new JSONArray().put(new JSONObject().put("text", text)));
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    // ---------------------------------------------------------------- Image Compression

    @Nullable
    private static byte[] compressImageToBudget(@NonNull byte[] raw, int maxBytes) {
        if (maxBytes <= 0) {
            return null;
        }
        if (raw.length <= maxBytes) {
            return raw;
        }
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            Bitmap bitmap = BitmapFactory.decodeByteArray(raw, 0, raw.length, opts);
            if (bitmap == null) {
                return null;
            }
            try {
                Bitmap working = bitmap;
                int quality = 76;
                for (int attempt = 0; attempt < 12; attempt++) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    working.compress(Bitmap.CompressFormat.JPEG, quality, out);
                    byte[] candidate = out.toByteArray();
                    if (candidate.length <= maxBytes) {
                        if (working != bitmap) {
                            working.recycle();
                        }
                        return candidate;
                    }
                    if (quality > 40) {
                        quality -= 15;
                    } else {
                        int nextW = Math.max(64, (working.getWidth() * 3) / 4);
                        int nextH = Math.max(48, (working.getHeight() * 3) / 4);
                        if (nextW == working.getWidth() && nextH == working.getHeight()) {
                            if (quality <= 20) {
                                break;
                            }
                            quality = Math.max(20, quality - 10);
                        } else {
                            Bitmap scaled = Bitmap.createScaledBitmap(working, nextW, nextH, true);
                            if (working != bitmap) {
                                working.recycle();
                            }
                            working = scaled;
                            quality = 60;
                        }
                    }
                }
                ByteArrayOutputStream fallback = new ByteArrayOutputStream();
                working.compress(Bitmap.CompressFormat.JPEG, 20, fallback);
                if (working != bitmap) {
                    working.recycle();
                }
                byte[] finalBytes = fallback.toByteArray();
                return finalBytes.length <= maxBytes ? finalBytes : null;
            } finally {
                bitmap.recycle();
            }
        } catch (RuntimeException ignored) {
            return null;
        }
    }
}
