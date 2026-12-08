package com.yovo.lib_ggec_audiocodec.internal.opus;

import androidx.annotation.NonNull;

import com.yovo.lib_ggec_audiocodec.api.AudioDecoder;
import com.yovo.lib_ggec_audiocodec.api.AudioEncoder;

/**
 * Opus 编解码服务构造入口（本包唯一的对外类型）。
 *
 * <p>实现类 {@link OpusDecoderCore} / {@link OpusEncoderCore} 是包内可见：
 * 模块外只能通过门面 {@code GgecAudioCodecSdk} 拿到 {@link AudioDecoder} / {@link AudioEncoder} 契约。</p>
 */
public final class OpusCodecs {

    private OpusCodecs() {
    }

    @NonNull
    public static AudioDecoder openDecoder() {
        return new OpusDecoderCore();
    }

    @NonNull
    public static AudioDecoder openDecoder(int sampleRate, int channelCount) {
        return new OpusDecoderCore(sampleRate, channelCount);
    }

    @NonNull
    public static AudioEncoder openEncoder() {
        return new OpusEncoderCore();
    }
}
