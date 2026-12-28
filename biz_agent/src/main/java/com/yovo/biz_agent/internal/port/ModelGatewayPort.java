package com.yovo.biz_agent.internal.port;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.spi.RealtimeBehaviorHook;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.tool.ToolSpec;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/** 纯 Java 模型网关端口（隔离 :lib_ai 具体实现，便于纯 JVM 确定性单测）。 */
public interface ModelGatewayPort {

    @NonNull
    AgentSubscription streamChat(
            @NonNull ResolvedModelEndpoint endpoint,
            @NonNull ChatRequest request,
            @NonNull ChatListener listener);

    @NonNull
    RealtimeChannel openRealtime(
            @NonNull ResolvedModelEndpoint endpoint,
            @NonNull RealtimeOpenRequest request,
            @NonNull RealtimeListener listener);

    /** 查询某实时模型的协议级能力集合（用于模型回退/切换后的能力同步，默认为 null 表示沿用已有能力）。 */
    @Nullable
    default Set<ModelCapability> resolveRealtimeCapabilities(
            @NonNull String baseUrl,
            @NonNull String modelId) {
        return null;
    }

    default void embed(
            @NonNull ResolvedModelEndpoint endpoint,
            @NonNull List<String> texts,
            @NonNull Consumer<List<float[]>> onVectors,
            @NonNull Consumer<AgentError> onError) {
        onError.accept(AgentError.of(AgentError.Kind.MODEL_INCOMPATIBLE, "Embedding not supported"));
    }

    record ChatRequest(
            @NonNull String systemPrompt,
            @NonNull List<AgentMessage> messages,
            @NonNull List<ToolSpec> tools,
            @Nullable Double temperature,
            @Nullable Integer maxOutputTokens,
            boolean enableReasoning) {
        public ChatRequest {
            Objects.requireNonNull(systemPrompt, "systemPrompt");
            messages = List.copyOf(Objects.requireNonNull(messages, "messages"));
            tools = List.copyOf(Objects.requireNonNull(tools, "tools"));
        }
    }

    interface ChatListener {
        void onTextDelta(@NonNull String delta);

        void onReasoningDelta(@NonNull String delta);

        void onToolCall(@NonNull String callId, @NonNull String name, @NonNull String argumentsJson);

        void onComplete(@NonNull AgentMessage.FinishReason finishReason, @NonNull AgentUsage usage);

        void onError(@NonNull AgentError error);
    }

    record RealtimeOpenRequest(
            @NonNull String instructions,
            @NonNull List<ToolSpec> tools,
            @NonNull RealtimeBehaviorHook.TurnDetectionPreference turnDetection,
            @Nullable String voice,
            @Nullable String resumptionHandle) {
        public RealtimeOpenRequest(
                @NonNull String instructions,
                @NonNull List<ToolSpec> tools,
                @NonNull RealtimeBehaviorHook.TurnDetectionPreference turnDetection,
                @Nullable String voice) {
            this(instructions, tools, turnDetection, voice, null);
        }

        public RealtimeOpenRequest {
            Objects.requireNonNull(instructions, "instructions");
            tools = List.copyOf(Objects.requireNonNull(tools, "tools"));
            Objects.requireNonNull(turnDetection, "turnDetection");
        }
    }

    interface RealtimeChannel {
        /** 协议是否支持显式轮次控制（clear / commit / response.create / cancel）。 */
        default boolean supportsManualTurnControl() {
            return true;
        }

        /** 协议是否支持运行期动态下发 session.update。 */
        default boolean supportsDynamicSessionUpdate() {
            return true;
        }

        /** 协议是否由服务端原生全双工流持续接管（如 OpenAI Live Sessions）。 */
        default boolean nativeFullDuplex() {
            return false;
        }

        void sendAudio(@NonNull byte[] pcm16);

        void sendImage(@NonNull byte[] data, @NonNull String mimeType);

        void sendText(@NonNull String role, @NonNull String text);

        void commitAudio();

        void clearAudio();

        void createResponse(@Nullable String instructionsOverride);

        void cancelResponse();

        void truncateItem(@NonNull String itemId, int contentIndex, int audioEndMs);

        void sendToolOutput(@NonNull String callId, @NonNull String outputJson);

        void updateSession(
                @Nullable RealtimeBehaviorHook.TurnDetectionPreference turnDetection,
                @Nullable String instructions,
                @Nullable List<ToolSpec> tools);

        void muteInput(boolean muted);

        void close();
    }

    interface RealtimeListener {
        void onOpened(int inputSampleRateHz, int outputSampleRateHz, boolean nativeFullDuplex);

        /** 当协议层因能力约束回退到实际模型时回传生效的 modelId，防止 UI 误报模型。 */
        default void onEffectiveModelResolved(@NonNull String effectiveModelId) {
        }

        void onSpeechStarted();

        void onSpeechStopped();

        default void onInputCommitted() {
        }

        void onResponseCreated();

        default void onResponseCreated(@Nullable String responseId) {
            onResponseCreated();
        }

        void onAudioDelta(@NonNull String itemId, int contentIndex, @NonNull byte[] pcm16);

        default void onAudioDelta(
                @Nullable String responseId,
                @NonNull String itemId,
                int contentIndex,
                @NonNull byte[] pcm16) {
            onAudioDelta(itemId, contentIndex, pcm16);
        }

        void onAssistantTranscriptDelta(@NonNull String delta);

        default void onAssistantTranscriptDelta(@Nullable String responseId, @NonNull String delta) {
            onAssistantTranscriptDelta(delta);
        }

        void onAssistantTranscriptDone(@NonNull String fullText);

        default void onUserTranscriptDelta(@NonNull String delta) {
        }

        void onUserTranscriptDone(@NonNull String fullText);

        void onToolCall(@NonNull String callId, @NonNull String name, @NonNull String argumentsJson);

        void onResponseDone(@NonNull AgentUsage usage);

        void onError(@NonNull AgentError error);

        /** 当服务端下发会话续传句柄（如 Grok conversation_id / Gemini SessionResumptionUpdate）时回调持久化。 */
        default void onResumptionHandleUpdated(@NonNull String handle) {
        }

        /** 当服务端发出 GoAway 预告（物理连接临近时长上限）时回调，驱动物理层无感换轨。 */
        default void onGoAway(long timeLeftMs) {
        }

        void onClosed(boolean normal, @Nullable String reason);
    }
}
