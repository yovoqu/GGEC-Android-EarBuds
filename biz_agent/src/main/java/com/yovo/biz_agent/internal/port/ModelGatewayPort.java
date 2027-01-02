package com.yovo.biz_agent.internal.port;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.model.context.PromptBlock;
import com.yovo.biz_agent.model.context.PromptZone;
import com.yovo.biz_agent.spi.RealtimeBehaviorHook;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.RealtimeProtocolProfile;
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

    default void countTokens(
            @NonNull ResolvedModelEndpoint endpoint,
            @NonNull ChatRequest request,
            @NonNull Consumer<Integer> onTokenCount,
            @NonNull Consumer<AgentError> onError) {
        onError.accept(AgentError.of(AgentError.Kind.MODEL_INCOMPATIBLE, "Token counting not supported"));
    }

    default void rerank(
            @NonNull ResolvedModelEndpoint endpoint,
            @NonNull String query,
            @NonNull List<String> documents,
            int topN,
            @NonNull Consumer<List<RerankHit>> onResult,
            @NonNull Consumer<AgentError> onError) {
        onError.accept(AgentError.of(AgentError.Kind.MODEL_INCOMPATIBLE, "Rerank not supported"));
    }

    record RerankHit(int index, double score) {
        public RerankHit {
            if (index < 0) {
                throw new IllegalArgumentException("index must be >= 0");
            }
        }
    }

    enum ReasoningEffort {
        MINIMAL,
        LOW,
        MEDIUM,
        HIGH
    }

    record ReasoningConfig(
            boolean enabled,
            @NonNull ReasoningEffort effort,
            @Nullable Integer budgetTokens) {

        public static final ReasoningConfig DISABLED =
                new ReasoningConfig(false, ReasoningEffort.LOW, null);

        public ReasoningConfig {
            Objects.requireNonNull(effort, "effort");
            if (budgetTokens != null && budgetTokens <= 0) {
                budgetTokens = null;
            }
        }

        @NonNull
        public static ReasoningConfig of(@NonNull ReasoningEffort effort) {
            return new ReasoningConfig(true, effort, null);
        }

        @NonNull
        public static ReasoningConfig ofBudget(@NonNull ReasoningEffort effort, int budgetTokens) {
            return new ReasoningConfig(true, effort, budgetTokens);
        }
    }

    record StructuredOutputSchema(
            @NonNull String name,
            @NonNull String jsonSchema,
            boolean strict) {
        public StructuredOutputSchema {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(jsonSchema, "jsonSchema");
        }
    }

    record ChatRequest(
            @NonNull List<PromptBlock> systemBlocks,
            @NonNull List<AgentMessage> messages,
            @NonNull List<ToolSpec> tools,
            @Nullable Double temperature,
            @Nullable Integer maxOutputTokens,
            @NonNull ReasoningConfig reasoning,
            @Nullable StructuredOutputSchema responseSchema,
            @Nullable String promptCacheKey) {

        public ChatRequest(
                @NonNull String systemPrompt,
                @NonNull List<AgentMessage> messages,
                @NonNull List<ToolSpec> tools,
                @Nullable Double temperature,
                @Nullable Integer maxOutputTokens,
                boolean enableReasoning) {
            this(
                    systemPrompt.isBlank()
                            ? List.of()
                            : List.of(new PromptBlock("system.default", PromptZone.ZONE_A_STATIC, true, systemPrompt)),
                    messages,
                    tools,
                    temperature,
                    maxOutputTokens,
                    enableReasoning ? ReasoningConfig.of(ReasoningEffort.MEDIUM) : ReasoningConfig.DISABLED,
                    null,
                    null);
        }

        public ChatRequest {
            systemBlocks = List.copyOf(Objects.requireNonNull(systemBlocks, "systemBlocks"));
            messages = List.copyOf(Objects.requireNonNull(messages, "messages"));
            tools = List.copyOf(Objects.requireNonNull(tools, "tools"));
            Objects.requireNonNull(reasoning, "reasoning");
        }

        @NonNull
        public String systemPrompt() {
            StringBuilder sb = new StringBuilder();
            for (PromptBlock block : systemBlocks) {
                if (block.text().isBlank()) {
                    continue;
                }
                if (sb.length() > 0) {
                    sb.append("\n\n");
                }
                sb.append(block.text());
            }
            return sb.toString();
        }

        public boolean enableReasoning() {
            return reasoning.enabled();
        }
    }

    interface ChatListener {
        void onTextDelta(@NonNull String delta);

        void onReasoningDelta(@NonNull String delta);

        /** 当模型输出安全拒答增量（如 Responses {@code response.refusal.delta}）时回调，默认透传至文本通道避免丢失。 */
        default void onRefusalDelta(@NonNull String delta) {
            onTextDelta(delta);
        }

        /** 捕获带签名思考块（如 Anthropic {@code thinking}），供多轮对话无损回放。 */
        default void onThinkingBlock(@NonNull String text, @Nullable String signature) {
        }

        /** 捕获加密/脱敏思考块（如 Anthropic {@code redacted_thinking}），供多轮对话无损回放。 */
        default void onRedactedThinkingBlock(@NonNull String data) {
        }

        void onToolCall(@NonNull String callId, @NonNull String name, @NonNull String argumentsJson);

        /** 携带可选 {@code thoughtSignature} 的工具调用回调（用于 Gemini 多轮思考签名回放）。 */
        default void onToolCall(
                @NonNull String callId,
                @NonNull String name,
                @NonNull String argumentsJson,
                @Nullable String thoughtSignature) {
            onToolCall(callId, name, argumentsJson);
        }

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
        /** 声明式实时协议能力画像（所有底层协议布尔谓词默认委派至此单一真源）。 */
        @NonNull
        default RealtimeProtocolProfile protocolProfile() {
            return RealtimeProtocolProfile.DEFAULT;
        }

        /** 协议是否支持显式轮次控制（clear / commit / response.create / cancel）。 */
        default boolean supportsManualTurnControl() {
            return protocolProfile().manualTurnControl();
        }

        /** 协议是否支持运行期动态下发 session.update。 */
        default boolean supportsDynamicSessionUpdate() {
            return protocolProfile().dynamicSessionUpdate();
        }

        /** 协议是否由服务端原生全双工流持续接管（如 OpenAI Live Sessions）。 */
        default boolean nativeFullDuplex() {
            return protocolProfile().nativeFullDuplex();
        }

        /** 协议是否支持客户端异步委派（由宿主 Agent Harness 接管工具、记忆与深度推理）。 */
        default boolean supportsClientDelegation() {
            return protocolProfile().clientDelegation();
        }

        /** 协议是否支持运行期增量注入上下文（thinking / commentary / instructions）。 */
        default boolean supportsLiveContextInjection() {
            return protocolProfile().supportsLiveContextInjection();
        }

        /** 协议是否在发送图像帧前要求先发送静音音频引子帧（例如部分语音-视觉流式通道的帧序约束）。 */
        default boolean requiresAudioPrimerBeforeImage() {
            return protocolProfile().requiresAudioPrimerBeforeImage();
        }

        /**
         * 协议是否支持在工具调用回合内把工具返回的图像像素直接绑定到当前 {@code function_call_output}
         * 供紧随其后的 {@code response.create} 立刻读取。
         *
         * <p>例如 OpenAI Realtime ({@code conversation.item.create} + {@code input_image}) 与 Gemini Live
         * 支持直接回合内视觉绑定；而仅支持下一次音频提交缓冲或纯语音的通道返回 {@code false}，
         * 以触发统一的单源视觉接地。</p>
         */
        default boolean supportsInlineToolImageDelivery() {
            return protocolProfile().supportsInlineToolImageDelivery();
        }

        /**
         * 服务端 VAD 在静默陪伴观察态提交语音后是否必定自动生成一条回复
         * （即协议不支持类似 OpenAI 的 {@code turn_detection.create_response=false} 抑制参数）。
         * 返回 {@code true} 时，若核心语义仲裁在服务端自动回复到达前即快速放行，应直接复用该在途自动回复，
         * 严禁再追加第二条 {@code response.create} 造成双份并发响应与工具期间抢答幻觉。
         */
        default boolean serverVadAlwaysAutoCreatesResponse() {
            return protocolProfile().serverVadAlwaysAutoCreatesResponse();
        }

        /** 向全双工通道静默注入后台进度/历史摘要/记忆（不触发立即播报）。 */
        default void appendThinking(@NonNull String content, @Nullable String delegationId) {
        }

        /** 向全双工通道注入可口语播报的委派结论或用户提示（由模型自然转述）。 */
        default void appendCommentary(@NonNull String content, @Nullable String delegationId) {
        }

        /** 向全双工通道运行期增量追加系统指令或行为模式约束。 */
        default void appendInstructions(@NonNull String content, @Nullable String delegationId) {
        }

        void sendAudio(@NonNull byte[] pcm16);

        void sendImage(@NonNull byte[] data, @NonNull String mimeType);

        void sendText(@NonNull String role, @NonNull String text);

        void commitAudio();

        void clearAudio();

        void createResponse(@Nullable String instructionsOverride);

        void cancelResponse();

        void truncateItem(@NonNull String itemId, int contentIndex, int audioEndMs);

        /** 从远端实时会话上下文中删除指定条目（例如静默陪伴被丢弃的环境人声，防止污染远端对话史）。 */
        default void deleteConversationItem(@NonNull String itemId) {
        }

        void sendToolOutput(@NonNull String callId, @NonNull String outputJson);

        /**
         * 原子按方言帧序同步投递工具输出与多模态图片附件（确保压缩与帧序在 {@link #createResponse} 前完成）。
         *
         * @return 实际成功投递至远端模型的图片数量
         */
        default int sendToolOutputWithImages(
                @NonNull String callId,
                @NonNull String outputJson,
                @NonNull List<ContentPart.Image> images) {
            int delivered = 0;
            for (ContentPart.Image img : images) {
                if (img != null && img.data().length > 0) {
                    sendImage(img.data(), img.mimeType());
                    delivered++;
                }
            }
            sendToolOutput(callId, outputJson);
            return delivered;
        }

        void updateSession(
                @Nullable RealtimeBehaviorHook.TurnDetectionPreference turnDetection,
                @Nullable String instructions,
                @Nullable List<ToolSpec> tools);

        /**
         * 尝试在当前实时连接上原地应用会话配置变更。
         *
         * @return {@code true} 表示已在当前连接应用；{@code false} 表示底层协议在当前连接状态下
         * 不支持本次动态变更，上层应执行带历史回注的无损重连。
         */
        default boolean tryUpdateSession(
                @Nullable RealtimeBehaviorHook.TurnDetectionPreference turnDetection,
                @Nullable String instructions,
                @Nullable List<ToolSpec> tools) {
            if (!supportsDynamicSessionUpdate()) {
                return false;
            }
            updateSession(turnDetection, instructions, tools);
            return true;
        }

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

        default void onInputCommitted(@Nullable String itemId) {
            onInputCommitted();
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

        default void onUserTranscriptDone(@NonNull String fullText, @Nullable String itemId) {
            onUserTranscriptDone(fullText);
        }

        void onToolCall(@NonNull String callId, @NonNull String name, @NonNull String argumentsJson);

        /**
         * 当服务端发起客户端委派（如 OpenAI Live {@code session.delegation.created}）时回调。
         * 默认按 {@code target}（为空时退回中性名称 {@code "delegation"}）桥接至 {@link #onToolCall}，
         * 避免网关层绑定具体 Agent 的私有工具名。
         */
        default void onDelegationCreated(
                @NonNull String delegationId,
                @NonNull String delegationType,
                @Nullable String target,
                @Nullable String payloadJson) {
            String resolvedName = (target != null && !target.isBlank()) ? target.trim() : "delegation";
            String argsJson = (payloadJson != null && !payloadJson.isBlank()) ? payloadJson : "{}";
            onToolCall(delegationId, resolvedName, argsJson);
        }

        /** 服务端通知指定委派单元已收敛完成。 */
        default void onDelegationCompleted(@NonNull String delegationId) {
        }

        /** 周期性实时用量更新（不代表当前口语播报回合结束）。 */
        default void onUsageUpdated(@NonNull AgentUsage usage) {
        }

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
