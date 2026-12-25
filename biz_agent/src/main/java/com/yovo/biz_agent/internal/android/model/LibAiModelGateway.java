package com.yovo.biz_agent.internal.android.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.spi.RealtimeBehaviorHook;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.lib_ai.api.YoAiCall;
import com.yovo.lib_ai.api.YoAiClient;
import com.yovo.lib_ai.api.YoProtocol;
import com.yovo.lib_ai.catalog.YoPlatformCatalog;
import com.yovo.lib_ai.catalog.YoPlatformSettings;
import com.yovo.lib_ai.completion.YoCompletionEvent;
import com.yovo.lib_ai.completion.YoCompletionListener;
import com.yovo.lib_ai.completion.YoCompletionRequest;
import com.yovo.lib_ai.completion.YoCompletionResult;
import com.yovo.lib_ai.completion.YoCompletionTurn;
import com.yovo.lib_ai.completion.YoCompletionUsage;
import com.yovo.lib_ai.error.YoAiErrorKind;
import com.yovo.lib_ai.error.YoAiErrors;
import com.yovo.lib_ai.error.YoAiException;
import com.yovo.lib_ai.platform.YoPlatform;
import com.yovo.lib_ai.realtime.YoChatGptRealtime;
import com.yovo.lib_ai.realtime.YoRealtime;
import com.yovo.lib_ai.realtime.YoRealtimeConfig;
import com.yovo.lib_ai.realtime.YoRealtimeDialect;
import com.yovo.lib_ai.realtime.YoRealtimeInput;
import com.yovo.lib_ai.realtime.YoRealtimeOutput;
import com.yovo.lib_ai.realtime.YoRealtimeTool;
import com.yovo.lib_ai.realtime.YoRealtimeTurnDetection;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executor;

/**
 * `:lib_ai` 到 {@link ModelGatewayPort} 的纯协议适配层：
 * 将 Chat/Completions 与 Realtime WebSocket 翻译为纯 Java 模型网关契约。
 */
public final class LibAiModelGateway implements ModelGatewayPort {

    private static final long CONNECT_TIMEOUT_MS = 15_000L;
    private static final long READ_TIMEOUT_MS = 120_000L;
    private static final long WRITE_TIMEOUT_MS = 30_000L;

    private final Executor callbackExecutor;

    public LibAiModelGateway(@NonNull Executor callbackExecutor) {
        this.callbackExecutor = Objects.requireNonNull(callbackExecutor, "callbackExecutor");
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
        YoPlatform platform = YoPlatformCatalog.standard().create(
                YoPlatformSettings.builder(templateId)
                        .instanceId(endpoint.descriptor().ref().providerId())
                        .apiKey(endpoint.apiKey())
                        .baseUrl(endpoint.baseUrl())
                        .build());
        YoAiClient client = YoAiClient.builder()
                .platform(platform)
                .maxRetries(2)
                .connectTimeoutMillis(CONNECT_TIMEOUT_MS)
                .readTimeoutMillis(READ_TIMEOUT_MS)
                .writeTimeoutMillis(WRITE_TIMEOUT_MS)
                .callbackExecutor(callbackExecutor)
                .build();

        YoCompletionRequest.Builder builder = YoCompletionRequest.builder()
                .model(endpoint.descriptor().ref().modelId())
                .protocol(yoProtocol)
                .system(request.systemPrompt());
        if (request.temperature() != null) {
            builder.temperature(request.temperature());
        } else {
            builder.temperature(0.7);
        }
        builder.maxOutputTokens(request.maxOutputTokens() != null ? request.maxOutputTokens() : 4096);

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

        YoAiCall call = client.completions(endpoint.descriptor().ref().providerId())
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
                        closeQuietly(client);
                        listener.onComplete(mapFinish(result.finishReason()), mapUsage(result.usage()));
                    }

                    @Override
                    public void onFailure(YoAiException error) {
                        closeQuietly(client);
                        listener.onError(mapError(YoAiErrors.kindOf(error), error.getMessage()));
                    }
                });

        return () -> {
            call.cancel();
            closeQuietly(client);
        };
    }

    @NonNull
    @Override
    public RealtimeChannel openRealtime(
            @NonNull ResolvedModelEndpoint endpoint,
            @NonNull RealtimeOpenRequest request,
            @NonNull RealtimeListener listener) {
        boolean requiresTools = !request.tools().isEmpty();
        String effectiveModel = YoChatGptRealtime.resolveModelForCapabilities(
                endpoint.baseUrl(), endpoint.descriptor().ref().modelId(), requiresTools);
        YoRealtimeDialect dialect = YoRealtimeDialect.infer(endpoint.baseUrl(), effectiveModel);
        YoRealtimeTurnDetection td = mapTurnDetection(dialect, request.turnDetection());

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
                case YoRealtimeOutput.Opened opened -> listener.onOpened(
                        opened.inputSampleRateHz(), opened.outputSampleRateHz(), opened.nativeFullDuplex());
                case YoRealtimeOutput.SpeechStarted ignored -> listener.onSpeechStarted();
                case YoRealtimeOutput.SpeechStopped ignored -> listener.onSpeechStopped();
                case YoRealtimeOutput.ResponseCreated ignored -> {
                    assistantBuf.setLength(0);
                    listener.onResponseCreated();
                }
                case YoRealtimeOutput.AssistantAudio audio -> {
                    if (audio.pcm16().length > 0) {
                        listener.onAudioDelta(audio.itemId(), audio.contentIndex(), audio.pcm16());
                    }
                }
                case YoRealtimeOutput.AssistantText text -> {
                    if (!text.delta().isEmpty()) {
                        assistantBuf.append(text.delta());
                        listener.onAssistantTranscriptDelta(text.delta());
                    }
                }
                case YoRealtimeOutput.UserTranscript user -> {
                    if (!user.transcript().isBlank()) {
                        listener.onUserTranscriptDone(user.transcript());
                    }
                }
                case YoRealtimeOutput.ToolCall toolCall ->
                        listener.onToolCall(toolCall.callId(), toolCall.name(), toolCall.arguments());
                case YoRealtimeOutput.ResponseDone ignored -> {
                    if (assistantBuf.length() > 0) {
                        listener.onAssistantTranscriptDone(assistantBuf.toString());
                        assistantBuf.setLength(0);
                    }
                    listener.onResponseDone(AgentUsage.EMPTY);
                }
                case YoRealtimeOutput.Failed failed ->
                        listener.onError(mapRealtimeError(failed.kind(), failed.message()));
                case YoRealtimeOutput.Closed ignored ->
                        listener.onClosed(false, "transport_closed");
                case YoRealtimeOutput.InputCommitted ignored ->
                        listener.onInputCommitted();
                case YoRealtimeOutput.UserTranscriptDelta ignored -> {
                }
                case YoRealtimeOutput.TranslationDelta ignored -> {
                }
            }
        });

        return new RealtimeChannel() {
            @Override
            public void sendAudio(@NonNull byte[] pcm16) {
                conn.send(new YoRealtimeInput.Audio(pcm16));
            }

            @Override
            public void sendImage(@NonNull byte[] data, @NonNull String mimeType) {
                conn.send(new YoRealtimeInput.Image(data, mimeType));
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
                if (!dialect.supportsDynamicSessionUpdate()) {
                    return;
                }
                YoRealtimeTurnDetection nextTd = turnDetection != null
                        ? mapTurnDetection(dialect, turnDetection) : null;
                List<YoRealtimeTool> nextTools = tools != null ? toSdkTools(tools) : null;
                conn.send(new YoRealtimeInput.UpdateSession(nextTd, null, instructions, nextTools));
            }

            @Override
            public void muteInput(boolean muted) {
                conn.send(new YoRealtimeInput.MuteInput(muted));
            }

            @Override
            public void close() {
                try {
                    conn.close();
                } catch (RuntimeException ignored) {
                }
            }
        };
    }

    private static List<YoRealtimeTool> toSdkTools(@NonNull List<ToolSpec> specs) {
        List<YoRealtimeTool> out = new ArrayList<>(specs.size());
        for (ToolSpec s : specs) {
            JSONObject schema;
            try {
                schema = new JSONObject(s.parametersJsonSchema());
            } catch (JSONException ignored) {
                schema = new JSONObject();
            }
            out.add(YoRealtimeTool.function(s.name(), s.description(), schema));
        }
        return out;
    }

    private static YoRealtimeTurnDetection mapTurnDetection(
            @NonNull YoRealtimeDialect dialect,
            @NonNull RealtimeBehaviorHook.TurnDetectionPreference pref) {
        return switch (pref) {
            case MANUAL_COMMIT -> new YoRealtimeTurnDetection.Disabled();
            case SEMANTIC_VAD_LOW_EAGERNESS -> YoRealtimeTurnDetection.semanticVadFor(dialect, true, "low");
            case SERVER_VAD_BARGE_IN -> YoRealtimeTurnDetection.serverVadFor(dialect, true);
        };
    }

    private static String extractTemplateId(@NonNull String protocolId) {
        int idx = protocolId.indexOf('|');
        return idx > 0 ? protocolId.substring(0, idx) : "openai";
    }

    private static YoProtocol parseProtocol(@NonNull String protocolId) {
        int idx = protocolId.indexOf('|');
        String proto = idx > 0 ? protocolId.substring(idx + 1) : protocolId;
        return switch (proto.toUpperCase()) {
            case "OPENAI_RESPONSES", "RESPONSES" -> YoProtocol.RESPONSES;
            case "ANTHROPIC_MESSAGES", "ANTHROPIC", "MESSAGES" -> YoProtocol.MESSAGES;
            default -> YoProtocol.CHAT_COMPLETIONS;
        };
    }

    private static AgentMessage.FinishReason mapFinish(com.yovo.lib_ai.completion.YoFinishReason r) {
        return switch (r) {
            case STOP -> AgentMessage.FinishReason.STOP;
            case LENGTH -> AgentMessage.FinishReason.LENGTH;
            case FILTERED -> AgentMessage.FinishReason.CONTENT_FILTER;
            case OTHER -> AgentMessage.FinishReason.UNKNOWN;
        };
    }

    private static AgentUsage mapUsage(@Nullable YoCompletionUsage u) {
        if (u == null) {
            return AgentUsage.EMPTY;
        }
        return new AgentUsage(u.inputTokens(), u.outputTokens(), u.totalTokens(), 0);
    }

    private static AgentError mapRealtimeError(@Nullable YoAiErrorKind kind, @Nullable String msg) {
        if (kind == YoAiErrorKind.BAD_REQUEST) {
            return AgentError.of(AgentError.Kind.TURN_REJECTED, msg);
        }
        return mapError(kind, msg);
    }

    private static AgentError mapError(@Nullable YoAiErrorKind kind, @Nullable String msg) {
        if (kind == null) {
            return AgentError.of(AgentError.Kind.INTERNAL, msg);
        }
        return switch (kind) {
            case AUTHENTICATION, PERMISSION -> AgentError.of(AgentError.Kind.AUTH_INVALID, msg);
            case RATE_LIMITED -> AgentError.of(AgentError.Kind.RATE_LIMITED, msg);
            case NETWORK, TIMEOUT -> AgentError.of(AgentError.Kind.TRANSPORT_DROPPED, msg);
            case SERVER, OVERLOADED -> AgentError.of(AgentError.Kind.UPSTREAM_UNAVAILABLE, msg);
            default -> AgentError.of(AgentError.Kind.INTERNAL, msg);
        };
    }

    private static void closeQuietly(YoAiClient client) {
        try {
            client.close();
        } catch (RuntimeException ignored) {
        }
    }
}
