package com.yovo.lib_ai.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_ai.models.YoModelInference;

import java.util.Locale;

/**
 * 同一条实时会话在不同厂商线上的写法。
 *
 * <p>传输层不关心这些差别。差别全部收在包内协议策略中：
 * 握手端点与头、会话初始化形状、以及何时放行缓存音频。</p>
 */
public enum YoRealtimeDialect {

    /**
     * OpenAI Realtime beta：扁平的 {@code input_audio_format=pcm16}，
     * 握手带 {@code OpenAI-Beta: realtime=v1}。采样率写不进协议，字节必须是 24kHz PCM16。
     */
    OPENAI_BETA,

    /**
     * OpenAI Realtime GA：{@code session.type=realtime}，采样率在
     * {@code audio.input.format.rate}。不发送 beta 头。
     * 要等 {@code session.updated} 再送音频，避免第一段按服务端默认格式被解释。
     */
    OPENAI_GA,

    /**
     * OpenAI Live Sessions（{@code gpt-live-1} / {@code gpt-live-1.1}）：
     * 端点 {@code /v1/live/sessions}，建连后由客户端首发 {@code session.start} 并等待
     * {@code session.started} 再放行音频；模型原生全双工运行，不依赖客户端 VAD/turn_detection。
     */
    OPENAI_LIVE,

    /**
     * 通义 Omni-Realtime：{@code /api-ws/v1/realtime}，顶层 {@code turn_detection} 与
     * {@code input_audio_transcription}，支持 {@code audio.*.format.sample_rate} 与 {@code modalities}。
     * 等待 {@code session.updated} 后再放行音频/图片（并在传输层附带兼容超时兜底）。
     */
    QWEN,

    /**
     * Google Gemini Live（{@code BidiGenerateContent} WebSocket）：
     * 上行默认 16kHz PCM16 + JPEG 视频帧，下行 24kHz PCM16；
     * 建连后首发 {@code setup} 并等待 {@code setupComplete} 再放行缓存音频，
     * 支持工具调用、视觉帧、文本注入、手动轮次控制，以及 {@code sessionResumptionUpdate} 与 {@code goAway}。
     */
    GEMINI_LIVE,

    /**
     * xAI Grok Voice Agent（{@code wss://api.x.ai/v1/realtime}）：
     * 不发送 {@code OpenAI-Beta} 握手头；顶层 {@code voice} / {@code instructions} / {@code turn_detection} / {@code tools}，
     * 嵌套 {@code audio.input/output.format} 与 {@code audio.input.transcription}；
     * 纯音频 WebSocket（不支持图片帧），{@code server_vad} 始终自动触发回复，等待 {@code session.updated} 后再放行缓存音频。
     */
    XAI_GROK;

    /** 为单条实时连接创建独立的线协议策略实例。 */
    @NonNull
    RealtimeWireProtocol createProtocol() {
        return RealtimeWireProtocol.forDialect(this);
    }

    /**
     * GA、通义 Omni-Realtime 与 xAI Grok 需等待 {@code session.updated} 确认配置后再放行音频/图片，
     * OpenAI Live 等待 {@code session.started}，Gemini Live 等待 {@code setupComplete}。
     */
    public boolean holdsAudioUntilConfigured() {
        return this == OPENAI_GA
                || this == OPENAI_LIVE
                || this == QWEN
                || this == GEMINI_LIVE
                || this == XAI_GROK;
    }

    /** 是否由模型原生接管连续全双工对话流（不发射轮次 ResponseDone / SpeechStarted）。 */
    public boolean nativeFullDuplex() {
        return this == OPENAI_LIVE;
    }

    /** 底层会话架构分类（轮次实时 vs 原生全双工 Live）。 */
    @NonNull
    public YoRealtimeSessionKind sessionKind() {
        return this == OPENAI_LIVE
                ? YoRealtimeSessionKind.FULL_DUPLEX_LIVE
                : YoRealtimeSessionKind.TURN_BASED_REALTIME;
    }

    /** 是否支持运行期下发 {@code session.update} 动态调整断句/指令/工具。 */
    public boolean supportsDynamicSessionUpdate() {
        return this != OPENAI_LIVE && this != GEMINI_LIVE;
    }

    /** 是否支持实时会话内 Function Calling 工具调用与结果回写。 */
    public boolean supportsTools() {
        return this != OPENAI_LIVE;
    }

    /** 是否支持解耦的后端委派机制（OpenAI Live {@code delegation: client / responses}）。 */
    public boolean supportsDelegation() {
        return this == OPENAI_LIVE;
    }

    /** 是否支持运行期增量追加指令（OpenAI Live {@code session.instructions.append}）。 */
    public boolean supportsInstructionAppend() {
        return this == OPENAI_LIVE;
    }

    /** 是否支持向实时语音流注入解说/进度播报（OpenAI Live {@code session.commentary.append} / {@code session.thinking.append}）。 */
    public boolean supportsCommentaryAppend() {
        return this == OPENAI_LIVE;
    }

    /** 是否支持实时会话内注入图片帧上下文。 */
    public boolean supportsImageInput() {
        return this != OPENAI_LIVE && this != XAI_GROK;
    }

    /** 是否支持向实时会话注入文本消息或上下文（Realtime 走 {@code conversation.item.create}，Live 走 {@code session.commentary.append / session.instructions.append}）。 */
    public boolean supportsTextInjection() {
        return true;
    }

    /** 是否支持手动提交音频缓冲（PTT）与显式打断/截断指令。 */
    public boolean supportsManualTurnControl() {
        return this != OPENAI_LIVE;
    }

    /** 该方言默认的上行线速率（Hz）。 */
    public int defaultInputSampleRateHz() {
        return switch (this) {
            case QWEN -> YoRealtimeConfig.DEFAULT_QWEN_INPUT_SAMPLE_RATE_HZ;
            case GEMINI_LIVE -> YoRealtimeConfig.DEFAULT_GEMINI_INPUT_SAMPLE_RATE_HZ;
            case OPENAI_BETA, OPENAI_GA, OPENAI_LIVE, XAI_GROK -> YoRealtimeConfig.DEFAULT_WIRE_SAMPLE_RATE_HZ;
        };
    }

    /** 该方言推荐的默认音色。 */
    @NonNull
    public String defaultVoice() {
        return switch (this) {
            case QWEN -> "Tina";
            case GEMINI_LIVE -> "Puck";
            case XAI_GROK -> "eve";
            case OPENAI_BETA, OPENAI_GA, OPENAI_LIVE -> "marin";
        };
    }

    /** 该方言推荐的输入语音转写配置；不需要或不支持时返回 {@code null}。 */
    @Nullable
    public YoRealtimeTranscription defaultTranscription() {
        return switch (this) {
            case OPENAI_GA -> YoRealtimeTranscription.of("gpt-4o-mini-transcribe");
            case OPENAI_BETA -> YoRealtimeTranscription.of("whisper-1");
            case QWEN -> YoRealtimeTranscription.of("qwen3-asr-flash-realtime");
            case XAI_GROK -> YoRealtimeTranscription.of("grok-transcribe");
            case OPENAI_LIVE, GEMINI_LIVE -> null;
        };
    }

    /** 该方言推荐的近场降噪配置；不支持时返回 {@code null}。 */
    @Nullable
    public YoRealtimeNoiseReduction defaultNoiseReduction() {
        return this == QWEN || this == OPENAI_LIVE || this == GEMINI_LIVE || this == XAI_GROK
                ? null
                : YoRealtimeNoiseReduction.NEAR_FIELD;
    }

    /**
     * 根据端点基址与模型标识推断适用的方言。
     * 避免调用方在业务层编写厂商特定的字符串嗅探逻辑。
     */
    @NonNull
    public static YoRealtimeDialect infer(@NonNull String baseUrl, @NonNull String model) {
        String lowerBase = baseUrl.toLowerCase(Locale.ROOT);
        String lowerModel = model.toLowerCase(Locale.ROOT);
        if (lowerBase.contains("generativelanguage.googleapis.com")
                || lowerModel.contains("gemini")) {
            return GEMINI_LIVE;
        }
        if (lowerBase.contains("dashscope") || lowerBase.contains("aliyuncs")
                || lowerModel.contains("qwen")) {
            return QWEN;
        }
        if (lowerBase.contains("api.x.ai")
                || lowerBase.contains("api.grok.com")
                || lowerModel.startsWith("grok-voice")
                || (lowerModel.contains("grok") && lowerModel.contains("realtime"))) {
            return XAI_GROK;
        }
        if (YoModelInference.isLiveVoiceModel(model)) {
            return OPENAI_LIVE;
        }
        if (lowerModel.contains("preview")) {
            return OPENAI_BETA;
        }
        return OPENAI_GA;
    }
}
