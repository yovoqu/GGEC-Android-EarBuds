package com.yovo.lib_ai.realtime;

import androidx.annotation.NonNull;

import java.util.Locale;
import java.util.Objects;

/**
 * 实时语音与原生 Live 模型的权威协议能力真源（L0 协议层统一收敛与归类，杜绝业务层重复写模型前缀嗅探）。
 *
 * <p>显式区分两类流式语音架构：
 * <ul>
 *   <li>{@link YoRealtimeSessionKind#TURN_BASED_REALTIME}：OpenAI Realtime GA/Beta、Qwen Omni Realtime、Gemini Live；</li>
 *   <li>{@link YoRealtimeSessionKind#FULL_DUPLEX_LIVE}：OpenAI GPT-Live（{@code /v1/live/sessions}），原生全双工 + 后端委派 + {@code instructions/commentary/thinking.append}。</li>
 * </ul>
 * </p>
 */
public record YoRealtimeCapabilities(
        @NonNull YoRealtimeDialect dialect,
        @NonNull YoRealtimeSessionKind sessionKind,
        boolean audioBidi,
        boolean visionInput,
        boolean toolCalling,
        boolean delegationSupported,
        boolean instructionAppendSupported,
        boolean commentaryAppendSupported,
        boolean dynamicSessionUpdate,
        boolean manualTurnControl,
        boolean semanticVad,
        boolean perTurnInstructions,
        boolean nativeFullDuplex,
        int maxImagePayloadBytes,
        @NonNull ServerVadAutoResponse serverVadAutoResponse,
        @NonNull ImageWireBinding imageWireBinding,
        @NonNull ContextDeliveryMode contextDeliveryMode) {

    /** 服务端 VAD 检测到说话结束后的自动回复行为契约。 */
    public enum ServerVadAutoResponse {
        /** 可通过 {@code create_response: false} 抑制自动回复（OpenAI GA / Beta）。 */
        SUPPRESSIBLE,
        /** 服务端 VAD 检测到句尾即必定自动生成回复，无法靠字段关闭（Qwen / Gemini Live / xAI Grok）。 */
        ALWAYS_AUTO,
        /** 原生全双工持续交互，不存在轮次制 Server VAD 自动回复开关（OpenAI Live）。 */
        NATIVE_FULL_DUPLEX
    }

    /** 图像帧在实时线协议上的绑定与生效方式。 */
    public enum ImageWireBinding {
        /** 以 {@code conversation.item.create}（{@code input_image}）写入对话历史（OpenAI GA / Beta）。 */
        CONVERSATION_ITEM,
        /** 以 {@code realtimeInput.video} 实时媒体流帧下发（Gemini Live）。 */
        REALTIME_MEDIA_STREAM,
        /** 写入图片缓冲并与下一次音频提交绑定生效，提交前需确保已有音频帧（Qwen Omni-Realtime）。 */
        NEXT_AUDIO_COMMIT_BUFFER,
        /** 不支持在线协议层发送图像帧（OpenAI Live / xAI Grok / 非视觉模型）。 */
        NONE
    }

    /** 运行期向实时会话注入上下文/单轮指令的首选传输模式。 */
    public enum ContextDeliveryMode {
        /** 支持在 {@code response.create} 内附带 {@code response.instructions} 做单轮覆写（OpenAI GA / Beta / xAI Grok）。 */
        PER_TURN_INSTRUCTIONS,
        /** 走 Live 原生 {@code session.instructions.append} / {@code session.commentary.append} 增量注入（OpenAI Live）。 */
        LIVE_CONTEXT_APPEND,
        /** 通过系统/文本消息注入再触发或等待回复（Gemini Live / Qwen）。 */
        SYSTEM_MESSAGE_THEN_CREATE
    }

    /** OpenAI Realtime GA / Beta 单帧图片建议上限（4MB）。 */
    public static final int OPENAI_MAX_IMAGE_BYTES = 4 * 1024 * 1024;
    /**
     * 阿里云百炼 Qwen Omni-Realtime 单帧原始图片字节预算（180KB）。
     * DashScope WebSocket 单帧硬上限为 262,144 字节（含 Base64 4/3 膨胀与 JSON 信封），
     * 180KB 原始 JPEG 经 Base64 后约 245,760 字节，留足信封安全余量避免触发 1009 超限断连。
     */
    public static final int QWEN_MAX_IMAGE_BYTES = 180 * 1024;
    /** Google Gemini Live 单帧 JPEG 图片载荷建议上限（2MB）。 */
    public static final int GEMINI_MAX_IMAGE_BYTES = 2 * 1024 * 1024;

    public YoRealtimeCapabilities {
        Objects.requireNonNull(dialect, "dialect");
        Objects.requireNonNull(sessionKind, "sessionKind");
        Objects.requireNonNull(serverVadAutoResponse, "serverVadAutoResponse");
        Objects.requireNonNull(imageWireBinding, "imageWireBinding");
        Objects.requireNonNull(contextDeliveryMode, "contextDeliveryMode");
        maxImagePayloadBytes = Math.max(0, maxImagePayloadBytes);
    }

    public YoRealtimeCapabilities(
            @NonNull YoRealtimeDialect dialect,
            @NonNull YoRealtimeSessionKind sessionKind,
            boolean audioBidi,
            boolean visionInput,
            boolean toolCalling,
            boolean delegationSupported,
            boolean instructionAppendSupported,
            boolean commentaryAppendSupported,
            boolean dynamicSessionUpdate,
            boolean manualTurnControl,
            boolean semanticVad,
            boolean perTurnInstructions,
            boolean nativeFullDuplex,
            int maxImagePayloadBytes) {
        this(
                dialect,
                sessionKind,
                audioBidi,
                visionInput,
                toolCalling,
                delegationSupported,
                instructionAppendSupported,
                commentaryAppendSupported,
                dynamicSessionUpdate,
                manualTurnControl,
                semanticVad,
                perTurnInstructions,
                nativeFullDuplex,
                maxImagePayloadBytes,
                deriveServerVadAutoResponse(dialect, nativeFullDuplex),
                deriveImageWireBinding(dialect, visionInput),
                deriveContextDeliveryMode(dialect, perTurnInstructions, nativeFullDuplex));
    }

    public YoRealtimeCapabilities(
            @NonNull YoRealtimeDialect dialect,
            boolean audioBidi,
            boolean visionInput,
            boolean toolCalling,
            boolean semanticVad,
            boolean perTurnInstructions,
            boolean nativeFullDuplex,
            int maxImagePayloadBytes) {
        this(
                dialect,
                Objects.requireNonNull(dialect, "dialect").sessionKind(),
                audioBidi,
                visionInput,
                toolCalling,
                dialect.supportsDelegation(),
                dialect.supportsInstructionAppend(),
                dialect.supportsCommentaryAppend(),
                dialect.supportsDynamicSessionUpdate(),
                dialect.supportsManualTurnControl(),
                semanticVad,
                perTurnInstructions,
                nativeFullDuplex,
                maxImagePayloadBytes);
    }

    /** 是否具备全能力（双向语音 + 视觉输入 + 工具调用）。 */
    public boolean isFullFeatured() {
        return audioBidi && visionInput && toolCalling;
    }

    /** 是否属于原生全双工 Live 会话模型。 */
    public boolean isLiveSession() {
        return sessionKind == YoRealtimeSessionKind.FULL_DUPLEX_LIVE;
    }

    /** 工具调用结果返回时，是否支持直接在线内联下发图片帧并被模型即时感知。 */
    public boolean supportsInlineToolImageDelivery() {
        return visionInput
                && (imageWireBinding == ImageWireBinding.CONVERSATION_ITEM
                        || imageWireBinding == ImageWireBinding.REALTIME_MEDIA_STREAM);
    }

    /** 发送图片帧前是否必须确保已有前置音频帧（如 Qwen {@code input_image_buffer.append}）。 */
    public boolean requiresAudioPrimerBeforeImage() {
        return imageWireBinding == ImageWireBinding.NEXT_AUDIO_COMMIT_BUFFER;
    }

    /** 服务端 VAD 检测到说话结束后是否必定自动创建回复。 */
    public boolean serverVadAlwaysAutoCreatesResponse() {
        return serverVadAutoResponse == ServerVadAutoResponse.ALWAYS_AUTO;
    }

    @NonNull
    private static ServerVadAutoResponse deriveServerVadAutoResponse(
            @NonNull YoRealtimeDialect dialect,
            boolean nativeFullDuplex) {
        Objects.requireNonNull(dialect, "dialect");
        if (nativeFullDuplex || dialect == YoRealtimeDialect.OPENAI_LIVE) {
            return ServerVadAutoResponse.NATIVE_FULL_DUPLEX;
        }
        return switch (dialect) {
            case OPENAI_GA, OPENAI_BETA -> ServerVadAutoResponse.SUPPRESSIBLE;
            case QWEN, GEMINI_LIVE, XAI_GROK -> ServerVadAutoResponse.ALWAYS_AUTO;
            case OPENAI_LIVE -> ServerVadAutoResponse.NATIVE_FULL_DUPLEX;
        };
    }

    @NonNull
    private static ImageWireBinding deriveImageWireBinding(
            @NonNull YoRealtimeDialect dialect,
            boolean visionInput) {
        Objects.requireNonNull(dialect, "dialect");
        if (!visionInput) {
            return ImageWireBinding.NONE;
        }
        return switch (dialect) {
            case OPENAI_GA, OPENAI_BETA -> ImageWireBinding.CONVERSATION_ITEM;
            case GEMINI_LIVE -> ImageWireBinding.REALTIME_MEDIA_STREAM;
            case QWEN -> ImageWireBinding.NEXT_AUDIO_COMMIT_BUFFER;
            case OPENAI_LIVE, XAI_GROK -> ImageWireBinding.NONE;
        };
    }

    @NonNull
    private static ContextDeliveryMode deriveContextDeliveryMode(
            @NonNull YoRealtimeDialect dialect,
            boolean perTurnInstructions,
            boolean nativeFullDuplex) {
        Objects.requireNonNull(dialect, "dialect");
        if (nativeFullDuplex || dialect == YoRealtimeDialect.OPENAI_LIVE) {
            return ContextDeliveryMode.LIVE_CONTEXT_APPEND;
        }
        if (perTurnInstructions) {
            return ContextDeliveryMode.PER_TURN_INSTRUCTIONS;
        }
        return ContextDeliveryMode.SYSTEM_MESSAGE_THEN_CREATE;
    }

    /** 根据端点地址与模型 ID 推导该实时/Live 模型的权威协议能力。 */
    @NonNull
    public static YoRealtimeCapabilities resolve(@NonNull String baseUrl, @NonNull String modelId) {
        Objects.requireNonNull(baseUrl, "baseUrl");
        Objects.requireNonNull(modelId, "modelId");
        YoRealtimeDialect dialect = YoRealtimeDialect.infer(baseUrl, modelId);
        return forDialectAndModel(dialect, modelId);
    }

    /** 根据已确定的方言与模型 ID 推导规范化能力集。 */
    @NonNull
    public static YoRealtimeCapabilities forDialectAndModel(
            @NonNull YoRealtimeDialect dialect,
            @NonNull String modelId) {
        Objects.requireNonNull(dialect, "dialect");
        Objects.requireNonNull(modelId, "modelId");
        String lower = modelId.trim().toLowerCase(Locale.ROOT);
        return switch (dialect) {
            case OPENAI_LIVE -> new YoRealtimeCapabilities(
                    dialect,
                    YoRealtimeSessionKind.FULL_DUPLEX_LIVE,
                    true,
                    false,
                    false,
                    true,
                    true,
                    true,
                    false,
                    false,
                    false,
                    false,
                    true,
                    0,
                    ServerVadAutoResponse.NATIVE_FULL_DUPLEX,
                    ImageWireBinding.NONE,
                    ContextDeliveryMode.LIVE_CONTEXT_APPEND);
            case OPENAI_GA, OPENAI_BETA -> new YoRealtimeCapabilities(
                    dialect,
                    YoRealtimeSessionKind.TURN_BASED_REALTIME,
                    true,
                    true,
                    true,
                    false,
                    false,
                    false,
                    true,
                    true,
                    true,
                    true,
                    false,
                    OPENAI_MAX_IMAGE_BYTES,
                    ServerVadAutoResponse.SUPPRESSIBLE,
                    ImageWireBinding.CONVERSATION_ITEM,
                    ContextDeliveryMode.PER_TURN_INSTRUCTIONS);
            case GEMINI_LIVE -> new YoRealtimeCapabilities(
                    dialect,
                    YoRealtimeSessionKind.TURN_BASED_REALTIME,
                    true,
                    true,
                    true,
                    false,
                    false,
                    false,
                    false,
                    true,
                    true,
                    false,
                    false,
                    GEMINI_MAX_IMAGE_BYTES,
                    ServerVadAutoResponse.ALWAYS_AUTO,
                    ImageWireBinding.REALTIME_MEDIA_STREAM,
                    ContextDeliveryMode.SYSTEM_MESSAGE_THEN_CREATE);
            case QWEN -> {
                boolean isOmni = lower.contains("omni");
                boolean isSemanticVadOmni = lower.startsWith("qwen3.8-omni")
                        || lower.startsWith("qwen3.5-omni")
                        || lower.contains("/qwen3.8-omni")
                        || lower.contains("/qwen3.5-omni");
                yield new YoRealtimeCapabilities(
                        dialect,
                        YoRealtimeSessionKind.TURN_BASED_REALTIME,
                        true,
                        isOmni,
                        isOmni,
                        false,
                        false,
                        false,
                        true,
                        true,
                        isSemanticVadOmni,
                        false,
                        false,
                        isOmni ? QWEN_MAX_IMAGE_BYTES : 0,
                        ServerVadAutoResponse.ALWAYS_AUTO,
                        isOmni ? ImageWireBinding.NEXT_AUDIO_COMMIT_BUFFER : ImageWireBinding.NONE,
                        ContextDeliveryMode.SYSTEM_MESSAGE_THEN_CREATE);
            }
            case XAI_GROK -> new YoRealtimeCapabilities(
                    dialect,
                    YoRealtimeSessionKind.TURN_BASED_REALTIME,
                    true,
                    false,
                    true,
                    false,
                    false,
                    false,
                    true,
                    true,
                    false,
                    true,
                    false,
                    0,
                    ServerVadAutoResponse.ALWAYS_AUTO,
                    ImageWireBinding.NONE,
                    ContextDeliveryMode.PER_TURN_INSTRUCTIONS);
        };
    }
}
