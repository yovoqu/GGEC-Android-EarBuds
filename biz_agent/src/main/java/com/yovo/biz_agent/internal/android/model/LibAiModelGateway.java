package com.yovo.biz_agent.internal.android.model;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.RealtimeBehaviorHook;
import com.yovo.lib_ai.api.YoAiCall;
import com.yovo.lib_ai.api.YoProtocol;
import com.yovo.lib_ai.chat.YoChatChoice;
import com.yovo.lib_ai.chat.YoChatChunk;
import com.yovo.lib_ai.chat.YoChatCompletion;
import com.yovo.lib_ai.chat.YoChatCompletionRequest;
import com.yovo.lib_ai.chat.YoChatContentPart;
import com.yovo.lib_ai.chat.YoChatMessage;
import com.yovo.lib_ai.chat.YoChatStreamListener;
import com.yovo.lib_ai.chat.YoChatTool;
import com.yovo.lib_ai.chat.YoChatToolCall;
import com.yovo.lib_ai.chat.YoChatUsage;
import com.yovo.lib_ai.completion.YoCompletionEvent;
import com.yovo.lib_ai.completion.YoCompletionListener;
import com.yovo.lib_ai.completion.YoCompletionRequest;
import com.yovo.lib_ai.completion.YoCompletionResult;
import com.yovo.lib_ai.completion.YoCompletionTurn;
import com.yovo.lib_ai.completion.YoCompletionUsage;
import com.yovo.lib_ai.completion.YoFinishReason;
import com.yovo.lib_ai.error.YoAiErrors;
import com.yovo.lib_ai.error.YoAiException;
import com.yovo.lib_ai.messages.YoMessage;
import com.yovo.lib_ai.messages.YoMessageContent;
import com.yovo.lib_ai.messages.YoMessageRequest;
import com.yovo.lib_ai.messages.YoMessageStreamEvent;
import com.yovo.lib_ai.messages.YoMessageStreamListener;
import com.yovo.lib_ai.messages.YoMessageTool;
import com.yovo.lib_ai.messages.YoMessageTurn;
import com.yovo.lib_ai.messages.YoMessageUsage;
import com.yovo.lib_ai.realtime.YoChatGptRealtime;
import com.yovo.lib_ai.realtime.YoRealtime;
import com.yovo.lib_ai.realtime.YoRealtimeCapabilities;
import com.yovo.lib_ai.realtime.YoRealtimeConfig;
import com.yovo.lib_ai.realtime.YoRealtimeDialect;
import com.yovo.lib_ai.realtime.YoRealtimeInput;
import com.yovo.lib_ai.realtime.YoRealtimeOutput;
import com.yovo.lib_ai.realtime.YoRealtimeTool;
import com.yovo.lib_ai.realtime.YoRealtimeTurnDetection;
import com.yovo.lib_ai.realtime.YoRealtimeUsage;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Base64;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executor;

/**
 * `:lib_ai` 到 {@link ModelGatewayPort} 的协议适配层：
 * <ul>
 *   <li>复用共享 {@link LibAiClientPool}，杜绝每次对话新建/销毁 OkHttpClient；</li>
 *   <li>OpenAI Chat Completions 协议直连 {@code chatCompletions()}，完整支持多模态图片、工具调用、工具结果回传与思考流；</li>
 *   <li>Realtime 通道完整透传 {@code UserTranscriptDelta}、{@code responseId}、{@code itemId}、真实 {@code AgentUsage} 及模型回退校正。</li>
 * </ul>
 */
public final class LibAiModelGateway implements ModelGatewayPort {

    private final LibAiClientPool clientPool;

    public LibAiModelGateway(@NonNull Executor callbackExecutor) {
        this(new LibAiClientPool(callbackExecutor), callbackExecutor);
    }

    public LibAiModelGateway(@NonNull LibAiClientPool clientPool, @NonNull Executor callbackExecutor) {
        this.clientPool = Objects.requireNonNull(clientPool, "clientPool");
        Objects.requireNonNull(callbackExecutor, "callbackExecutor");
    }

    @NonNull
    @Override
    public AgentSubscription streamChat(
            @NonNull ResolvedModelEndpoint endpoint,
            @NonNull ChatRequest request,
            @NonNull ChatListener listener) {
        String protocolId = endpoint.protocolId();
        String templateId = extractTemplateId(protocolId);
        YoProtocol yoProtocol = parseProtocol(protocolId);
        String providerId = endpoint.descriptor().ref().providerId();

        LibAiClientPool.Lease lease = clientPool.acquire(
                providerId, templateId, endpoint.baseUrl(), endpoint.apiKey());

        if (yoProtocol == YoProtocol.CHAT_COMPLETIONS) {
            return streamViaChatCompletions(lease, providerId, endpoint, request, listener);
        }
        if (yoProtocol == YoProtocol.MESSAGES) {
            return streamViaAnthropicMessages(lease, providerId, endpoint, request, listener);
        }
        return streamViaUnifiedCompletions(lease, providerId, yoProtocol, endpoint, request, listener);
    }

    @NonNull
    private AgentSubscription streamViaAnthropicMessages(
            @NonNull LibAiClientPool.Lease lease,
            @NonNull String providerId,
            @NonNull ResolvedModelEndpoint endpoint,
            @NonNull ChatRequest request,
            @NonNull ChatListener listener) {
        YoMessageRequest.Builder builder = YoMessageRequest.builder()
                .model(endpoint.descriptor().ref().modelId())
                .maxTokens(request.maxOutputTokens() != null ? request.maxOutputTokens() : 4096);
        if (request.temperature() != null) {
            builder.temperature(request.temperature());
        }
        if (!request.systemPrompt().isBlank()) {
            builder.system(request.systemPrompt());
        }
        for (AgentMessage msg : request.messages()) {
            YoMessageTurn turn = toAnthropicTurn(msg);
            if (turn != null) {
                builder.addMessage(turn);
            }
        }
        for (ToolSpec tool : request.tools()) {
            builder.addTool(YoMessageTool.function(
                    tool.name(),
                    tool.description(),
                    parseJsonObjectOrEmpty(tool.parametersJsonSchema())));
        }

        YoAiCall call = lease.client().messages(providerId)
                .stream(builder.build(), new YoMessageStreamListener() {
                    @Override
                    public void onEvent(@NonNull YoMessageStreamEvent event) {
                        String delta = event.delta();
                        if (delta == null || delta.isEmpty()) {
                            return;
                        }
                        if ("thinking_delta".equals(event.type())) {
                            listener.onReasoningDelta(delta);
                        } else if ("text_delta".equals(event.type())) {
                            listener.onTextDelta(delta);
                        }
                    }

                    @Override
                    public void onComplete(@NonNull YoMessage message) {
                        lease.close();
                        for (YoMessageContent block : message.content()) {
                            if (block.type() == YoMessageContent.Type.TOOL_USE
                                    && block.id() != null && block.name() != null) {
                                String argsJson = block.input() != null ? block.input().toString() : "{}";
                                listener.onToolCall(block.id(), block.name(), argsJson);
                            }
                        }
                        listener.onComplete(
                                mapAnthropicFinish(message.stopReason()),
                                mapAnthropicUsage(message.usage()));
                    }

                    @Override
                    public void onFailure(@NonNull YoAiException error) {
                        lease.close();
                        listener.onError(LibAiErrorMapper.toAgentError(
                                YoAiErrors.kindOf(error), error.getMessage(), endpoint.apiKey()));
                    }
                });

        return () -> {
            call.cancel();
            lease.close();
        };
    }

    @NonNull
    private AgentSubscription streamViaChatCompletions(
            @NonNull LibAiClientPool.Lease lease,
            @NonNull String providerId,
            @NonNull ResolvedModelEndpoint endpoint,
            @NonNull ChatRequest request,
            @NonNull ChatListener listener) {
        YoChatCompletionRequest.Builder builder = YoChatCompletionRequest.builder()
                .model(endpoint.descriptor().ref().modelId())
                .temperature(request.temperature() != null ? request.temperature() : 0.7)
                .maxCompletionTokens(request.maxOutputTokens() != null ? request.maxOutputTokens() : 4096);

        if (!request.systemPrompt().isBlank()) {
            builder.addMessage(YoChatMessage.system(request.systemPrompt()));
        }
        for (AgentMessage msg : request.messages()) {
            for (YoChatMessage mapped : toChatMessages(msg)) {
                builder.addMessage(mapped);
            }
        }
        for (ToolSpec tool : request.tools()) {
            builder.addTool(YoChatTool.function(
                    tool.name(),
                    tool.description(),
                    parseJsonObjectOrEmpty(tool.parametersJsonSchema())));
        }

        YoAiCall call = lease.client().chatCompletions(providerId)
                .stream(builder.build(), new YoChatStreamListener() {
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
                                    listener.onToolCall(tc.id(), tc.name(), tc.arguments());
                                }
                            }
                        }
                        listener.onComplete(mapChatFinish(finishRaw), mapChatUsage(completion.usage()));
                    }

                    @Override
                    public void onFailure(@NonNull YoAiException error) {
                        lease.close();
                        listener.onError(LibAiErrorMapper.toAgentError(
                                YoAiErrors.kindOf(error), error.getMessage(), endpoint.apiKey()));
                    }
                });

        return () -> {
            call.cancel();
            lease.close();
        };
    }

    @NonNull
    private AgentSubscription streamViaUnifiedCompletions(
            @NonNull LibAiClientPool.Lease lease,
            @NonNull String providerId,
            @NonNull YoProtocol yoProtocol,
            @NonNull ResolvedModelEndpoint endpoint,
            @NonNull ChatRequest request,
            @NonNull ChatListener listener) {
        YoCompletionRequest.Builder builder = YoCompletionRequest.builder()
                .model(endpoint.descriptor().ref().modelId())
                .protocol(yoProtocol)
                .system(request.systemPrompt())
                .temperature(request.temperature() != null ? request.temperature() : 0.7)
                .maxOutputTokens(request.maxOutputTokens() != null ? request.maxOutputTokens() : 4096);

        for (AgentMessage msg : request.messages()) {
            String text = msg.plainText().trim();
            if (text.isEmpty()) {
                continue;
            }
            if (msg.role() == AgentMessage.Role.USER) {
                builder.addTurn(YoCompletionTurn.of(YoCompletionTurn.Role.USER, text));
            } else if (msg.role() == AgentMessage.Role.ASSISTANT) {
                builder.addTurn(YoCompletionTurn.of(YoCompletionTurn.Role.ASSISTANT, text));
            }
        }

        YoAiCall call = lease.client().completions(providerId)
                .stream(builder.build(), new YoCompletionListener() {
                    @Override
                    public void onEvent(YoCompletionEvent event) {
                        if (event.type() == YoCompletionEvent.Type.TEXT) {
                            listener.onTextDelta(event.delta());
                        } else {
                            listener.onReasoningDelta(event.delta());
                        }
                    }

                    @Override
                    public void onComplete(YoCompletionResult result) {
                        lease.close();
                        listener.onComplete(mapCompletionFinish(result.finishReason()), mapCompletionUsage(result.usage()));
                    }

                    @Override
                    public void onFailure(YoAiException error) {
                        lease.close();
                        listener.onError(LibAiErrorMapper.toAgentError(
                                YoAiErrors.kindOf(error), error.getMessage(), endpoint.apiKey()));
                    }
                });

        return () -> {
            call.cancel();
            lease.close();
        };
    }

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
        return Set.copyOf(out);
    }

    @NonNull
    @Override
    public RealtimeChannel openRealtime(
            @NonNull ResolvedModelEndpoint endpoint,
            @NonNull RealtimeOpenRequest request,
            @NonNull RealtimeListener listener) {
        boolean requiresTools = !request.tools().isEmpty();
        String requestedModel = endpoint.descriptor().ref().modelId();
        String effectiveModel = YoChatGptRealtime.resolveModelForCapabilities(
                endpoint.baseUrl(), requestedModel, requiresTools);
        YoRealtimeCapabilities effectiveCaps = YoRealtimeCapabilities.resolve(endpoint.baseUrl(), effectiveModel);
        YoRealtimeDialect dialect = effectiveCaps.dialect();
        YoRealtimeTurnDetection td = mapTurnDetection(dialect, effectiveModel, request.turnDetection());

        YoRealtimeConfig.Builder builder = YoRealtimeConfig.builder()
                .baseUrl(endpoint.baseUrl())
                .apiKey(endpoint.apiKey())
                .model(effectiveModel)
                .dialect(dialect)
                .turnDetection(td)
                .instructions(request.instructions());
        if (request.voice() != null && !request.voice().isBlank()) {
            builder.voice(request.voice().trim());
        }
        if (!request.tools().isEmpty()) {
            builder.tools(toSdkTools(request.tools()));
        }
        YoRealtimeConfig config = builder.applyDialectDefaults().build();

        StringBuilder assistantBuf = new StringBuilder();
        YoRealtime.Connection conn = YoRealtime.open(config, output -> {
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
                case YoRealtimeOutput.UserTranscriptDelta userDelta -> {
                    if (!userDelta.delta().isEmpty()) {
                        listener.onUserTranscriptDelta(userDelta.delta());
                    }
                }
                case YoRealtimeOutput.UserTranscript user -> {
                    if (!user.transcript().isBlank()) {
                        listener.onUserTranscriptDone(user.transcript());
                    }
                }
                case YoRealtimeOutput.ToolCall toolCall ->
                        listener.onToolCall(toolCall.callId(), toolCall.name(), toolCall.arguments());
                case YoRealtimeOutput.ResponseDone done -> {
                    if (assistantBuf.length() > 0) {
                        listener.onAssistantTranscriptDone(assistantBuf.toString());
                        assistantBuf.setLength(0);
                    }
                    listener.onResponseDone(mapRealtimeUsage(done.usage()));
                }
                case YoRealtimeOutput.Failed failed ->
                        listener.onError(LibAiErrorMapper.toAgentError(
                                failed.kind(), failed.message(), endpoint.apiKey()));
                case YoRealtimeOutput.Closed ignored ->
                        listener.onClosed(false, "transport_closed");
                case YoRealtimeOutput.InputCommitted ignored ->
                        listener.onInputCommitted();
                case YoRealtimeOutput.TranslationDelta translation -> {
                    if (!translation.delta().isEmpty()) {
                        assistantBuf.append(translation.delta());
                        listener.onAssistantTranscriptDelta(null, translation.delta());
                    }
                }
            }
        });

        return new RealtimeChannel() {
            @Override
            public boolean supportsManualTurnControl() {
                return dialect.supportsManualTurnControl();
            }

            @Override
            public boolean supportsDynamicSessionUpdate() {
                return dialect.supportsDynamicSessionUpdate();
            }

            @Override
            public boolean nativeFullDuplex() {
                return dialect.nativeFullDuplex();
            }

            @Override
            public void sendAudio(@NonNull byte[] pcm16) {
                conn.send(new YoRealtimeInput.Audio(pcm16));
            }

            @Override
            public void sendImage(@NonNull byte[] data, @NonNull String mimeType) {
                int maxBytes = effectiveCaps.maxImagePayloadBytes();
                if (maxBytes <= 0 || data.length == 0) {
                    return;
                }
                byte[] wireData = (data.length > maxBytes)
                        ? compressImageToBudget(data, maxBytes)
                        : data;
                String wireMime = wireData != data ? "image/jpeg" : mimeType;
                conn.send(new YoRealtimeInput.Image(wireData, wireMime));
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
            public void sendToolOutput(@NonNull String callId, @NonNull String outputJson) {
                conn.send(new YoRealtimeInput.ToolOutput(callId, outputJson));
            }

            @Override
            public void updateSession(
                    @Nullable RealtimeBehaviorHook.TurnDetectionPreference turnDetection,
                    @Nullable String instructions,
                    @Nullable List<ToolSpec> tools) {
                if (dialect == YoRealtimeDialect.OPENAI_LIVE) {
                    return;
                }
                YoRealtimeTurnDetection tdNext = turnDetection != null
                        ? mapTurnDetection(dialect, effectiveModel, turnDetection) : null;
                List<YoRealtimeTool> sdkTools = tools != null ? toSdkTools(tools) : null;
                conn.send(new YoRealtimeInput.UpdateSession(tdNext, null, instructions, sdkTools));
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

    @NonNull
    private static List<YoChatMessage> toChatMessages(@NonNull AgentMessage msg) {
        if (msg.role() == AgentMessage.Role.TOOL) {
            YoChatMessage toolResultMsg = null;
            List<YoChatContentPart> imageParts = new ArrayList<>();
            String toolName = null;
            for (ContentPart part : msg.parts()) {
                if (part instanceof ContentPart.ToolOutput out && toolResultMsg == null) {
                    toolName = out.toolName();
                    toolResultMsg = YoChatMessage.tool(out.callId(), out.resultJson());
                } else if (part instanceof ContentPart.Image img && img.data().length > 0) {
                    String mime = normalizeImageMime(img.mimeType());
                    String b64 = Base64.getEncoder().encodeToString(img.data());
                    imageParts.add(YoChatContentPart.imageUrl("data:" + mime + ";base64," + b64));
                }
            }
            if (toolResultMsg == null) {
                return List.of();
            }
            if (imageParts.isEmpty()) {
                return List.of(toolResultMsg);
            }
            // OpenAI Chat Completions 的 role=tool 不支持内嵌 image_url，紧随一条多模态 user 附件帧供视觉模型识图
            List<YoChatContentPart> attachmentParts = new ArrayList<>(imageParts.size() + 1);
            attachmentParts.add(YoChatContentPart.text(
                    "Visual attachment returned by tool " + (toolName != null ? toolName : "external") + ":"));
            attachmentParts.addAll(imageParts);
            YoChatMessage attachmentMsg = YoChatMessage.builder()
                    .role("user")
                    .parts(attachmentParts.toArray(new YoChatContentPart[0]))
                    .build();
            return List.of(toolResultMsg, attachmentMsg);
        }
        YoChatMessage single = toChatMessage(msg);
        return single == null ? List.of() : List.of(single);
    }

    @NonNull
    private static byte[] compressImageToBudget(@NonNull byte[] raw, int maxBytes) {
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            Bitmap bitmap = BitmapFactory.decodeByteArray(raw, 0, raw.length, opts);
            if (bitmap == null) {
                return raw;
            }
            try {
                Bitmap working = bitmap;
                int quality = 76;
                for (int attempt = 0; attempt < 10; attempt++) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    working.compress(Bitmap.CompressFormat.JPEG, quality, out);
                    byte[] candidate = out.toByteArray();
                    if (candidate.length <= maxBytes) {
                        if (working != bitmap) {
                            working.recycle();
                        }
                        return candidate;
                    }
                    if (quality > 46) {
                        quality -= 15;
                    } else {
                        int nextW = Math.max(240, (working.getWidth() * 3) / 4);
                        int nextH = Math.max(180, (working.getHeight() * 3) / 4);
                        if (nextW == working.getWidth() && nextH == working.getHeight()) {
                            quality = Math.max(25, quality - 10);
                        } else {
                            Bitmap scaled = Bitmap.createScaledBitmap(working, nextW, nextH, true);
                            if (working != bitmap) {
                                working.recycle();
                            }
                            working = scaled;
                            quality = 68;
                        }
                    }
                }
                ByteArrayOutputStream fallback = new ByteArrayOutputStream();
                working.compress(Bitmap.CompressFormat.JPEG, 35, fallback);
                if (working != bitmap) {
                    working.recycle();
                }
                return fallback.toByteArray();
            } finally {
                bitmap.recycle();
            }
        } catch (RuntimeException ignored) {
            return raw;
        }
    }

    @Nullable
    private static YoChatMessage toChatMessage(@NonNull AgentMessage msg) {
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
            if (calls.isEmpty() && text.isBlank()) {
                return null;
            }
            YoChatMessage.Builder b = YoChatMessage.builder().role("assistant");
            if (!text.isBlank()) {
                b.content(text);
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
    private static String normalizeImageMime(@NonNull String raw) {
        String lower = raw.trim().toLowerCase(java.util.Locale.ROOT);
        return switch (lower) {
            case "image/png", "image/webp", "image/gif", "image/jpeg", "image/jpg" -> lower;
            default -> "image/jpeg";
        };
    }

    @NonNull
    private static YoRealtimeTurnDetection mapTurnDetection(
            @NonNull YoRealtimeDialect dialect,
            @NonNull String model,
            @NonNull RealtimeBehaviorHook.TurnDetectionPreference pref) {
        return switch (pref) {
            case MANUAL_COMMIT -> new YoRealtimeTurnDetection.Disabled();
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
        try {
            return new JSONObject(json);
        } catch (JSONException ignored) {
            return new JSONObject();
        }
    }

    @NonNull
    private static String extractTemplateId(@NonNull String protocolId) {
        int sep = protocolId.indexOf('|');
        return sep > 0 ? protocolId.substring(0, sep) : "openai-compatible";
    }

    @Nullable
    private static YoMessageTurn toAnthropicTurn(@NonNull AgentMessage msg) {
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
                        blocks.add(YoMessageContent.toolResult(out.callId(), out.resultJson()));
                    } else {
                        List<YoMessageContent> nested = new ArrayList<>(imageBlocks.size() + 1);
                        nested.add(YoMessageContent.text(out.resultJson()));
                        nested.addAll(imageBlocks);
                        blocks.add(YoMessageContent.toolResult(out.callId(), nested));
                        imageBlocks = List.of();
                    }
                }
            }
            return blocks.isEmpty() ? null : YoMessageTurn.of("user", blocks);
        }
        if (msg.role() == AgentMessage.Role.ASSISTANT) {
            List<YoMessageContent> blocks = new ArrayList<>();
            String text = msg.plainText();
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

    @NonNull
    private static AgentMessage.FinishReason mapAnthropicFinish(@Nullable String reason) {
        if (reason == null) {
            return AgentMessage.FinishReason.STOP;
        }
        return switch (reason.trim().toLowerCase(java.util.Locale.ROOT)) {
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
        return new AgentUsage(usage.inputTokens(), usage.outputTokens(), total, 0);
    }

    @NonNull
    private static YoProtocol parseProtocol(@NonNull String protocolId) {
        int sep = protocolId.indexOf('|');
        String raw = sep > 0 ? protocolId.substring(sep + 1) : protocolId;
        String normalized = raw.trim().toLowerCase(java.util.Locale.ROOT);
        YoProtocol parsed = YoProtocol.fromId(normalized);
        return parsed != null ? parsed : YoProtocol.CHAT_COMPLETIONS;
    }

    @NonNull
    private static AgentMessage.FinishReason mapChatFinish(@Nullable String reason) {
        if (reason == null) {
            return AgentMessage.FinishReason.STOP;
        }
        return switch (reason.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "length" -> AgentMessage.FinishReason.LENGTH;
            case "tool_calls", "function_call" -> AgentMessage.FinishReason.TOOL_CALLS;
            case "content_filter" -> AgentMessage.FinishReason.CONTENT_FILTER;
            default -> AgentMessage.FinishReason.STOP;
        };
    }

    @NonNull
    private static AgentMessage.FinishReason mapCompletionFinish(@Nullable YoFinishReason reason) {
        if (reason == null) {
            return AgentMessage.FinishReason.STOP;
        }
        return switch (reason) {
            case LENGTH -> AgentMessage.FinishReason.LENGTH;
            case FILTERED -> AgentMessage.FinishReason.CONTENT_FILTER;
            case STOP, OTHER -> AgentMessage.FinishReason.STOP;
        };
    }

    @NonNull
    private static AgentUsage mapChatUsage(@Nullable YoChatUsage usage) {
        if (usage == null) {
            return AgentUsage.EMPTY;
        }
        return new AgentUsage(
                usage.promptTokens(),
                usage.completionTokens(),
                usage.totalTokens(),
                0);
    }

    @NonNull
    private static AgentUsage mapCompletionUsage(@Nullable YoCompletionUsage usage) {
        if (usage == null) {
            return AgentUsage.EMPTY;
        }
        return new AgentUsage(
                usage.inputTokens(),
                usage.outputTokens(),
                usage.totalTokens(),
                0);
    }

    @NonNull
    private static AgentUsage mapRealtimeUsage(@Nullable YoRealtimeUsage usage) {
        if (usage == null) {
            return AgentUsage.EMPTY;
        }
        return new AgentUsage(
                usage.inputTokens(),
                usage.outputTokens(),
                usage.totalTokens(),
                0);
    }
}
