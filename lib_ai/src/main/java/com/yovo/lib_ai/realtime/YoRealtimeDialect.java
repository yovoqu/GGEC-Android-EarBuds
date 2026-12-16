package com.yovo.lib_ai.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Locale;

/**
 * 同一条实时会话在不同厂商线上的写法。
 *
 * <p>传输层不关心这些差别。差别全部收在 {@link RealtimeProtocol}：
 * 握手头、{@code session.update} 的形状、以及要不要等 {@code session.updated}
 * 再放行缓存音频。</p>
 */
public enum YoRealtimeDialect {

    /**
     * OpenAI Realtime beta：扁平的 {@code input_audio_format=pcm16}，
     * 握手带 {@code OpenAI-Beta: realtime=v1}。采样率写不进协议，字节必须是 24kHz PCM16。
     * 这是当前默认，已有网关按这个字段集工作。
     */
    OPENAI_BETA,

    /**
     * OpenAI Realtime GA：{@code session.type=realtime}，采样率在
     * {@code audio.input.format.rate}。不发送 beta 头。
     * 要等 {@code session.updated} 再送音频，避免第一段按服务端默认格式被解释。
     */
    OPENAI_GA,

    /**
     * 通义 Omni-Realtime：{@code audio.*.format.sample_rate}，模态字段是 {@code modalities}。
     * 不发送 beta 头。和 beta 一样，连上就放行音频——部分兼容网关不回 {@code session.updated}。
     */
    QWEN;

    /**
     * GA 会在 {@code session.update} 被确认前就收到音频，并按默认 24kHz 解释。
     * 其它方言的确认帧不稳定，缓存音频不能干等。
     */
    public boolean holdsAudioUntilConfigured() {
        return this == OPENAI_GA;
    }

    /** 该方言默认的上行线速率（Hz）。 */
    public int defaultInputSampleRateHz() {
        return this == QWEN
                ? YoRealtimeConfig.DEFAULT_QWEN_INPUT_SAMPLE_RATE_HZ
                : YoRealtimeConfig.DEFAULT_WIRE_SAMPLE_RATE_HZ;
    }

    /** 该方言推荐的默认音色。 */
    @NonNull
    public String defaultVoice() {
        return this == QWEN ? "Tina" : "marin";
    }

    /** 该方言推荐的输入语音转写配置；不需要或不支持时返回 {@code null}。 */
    @Nullable
    public YoRealtimeTranscription defaultTranscription() {
        return switch (this) {
            case OPENAI_GA -> YoRealtimeTranscription.of("gpt-4o-mini-transcribe");
            case OPENAI_BETA -> YoRealtimeTranscription.of("whisper-1");
            case QWEN -> null;
        };
    }

    /** 该方言推荐的近场降噪配置；不支持时返回 {@code null}。 */
    @Nullable
    public YoRealtimeNoiseReduction defaultNoiseReduction() {
        return this == QWEN ? null : YoRealtimeNoiseReduction.NEAR_FIELD;
    }

    /**
     * 根据端点基址与模型标识推断适用的方言。
     * 避免调用方在业务层编写厂商特定的字符串嗅探逻辑。
     *
     * <p>OpenAI 官方已停用 {@code OpenAI-Beta: realtime=v1}，因此除明确带 {@code preview}
     * 标记的旧模型外，OpenAI 及兼容端点默认走 {@link #OPENAI_GA}。</p>
     */
    @NonNull
    public static YoRealtimeDialect infer(@NonNull String baseUrl, @NonNull String model) {
        String lowerBase = baseUrl.toLowerCase(Locale.ROOT);
        String lowerModel = model.toLowerCase(Locale.ROOT);
        if (lowerBase.contains("dashscope") || lowerBase.contains("aliyuncs")
                || lowerModel.contains("qwen") || lowerModel.contains("omni")) {
            return QWEN;
        }
        if (lowerModel.contains("preview")) {
            return OPENAI_BETA;
        }
        return OPENAI_GA;
    }
}
