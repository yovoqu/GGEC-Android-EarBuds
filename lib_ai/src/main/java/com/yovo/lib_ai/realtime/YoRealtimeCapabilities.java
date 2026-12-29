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
        int maxImagePayloadBytes) {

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
        maxImagePayloadBytes = Math.max(0, maxImagePayloadBytes);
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
                dialect.sessionKind(),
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
                    0);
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
                    OPENAI_MAX_IMAGE_BYTES);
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
                    GEMINI_MAX_IMAGE_BYTES);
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
                        isOmni ? QWEN_MAX_IMAGE_BYTES : 0);
            }
        };
    }
}
