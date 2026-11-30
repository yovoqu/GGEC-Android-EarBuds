package com.yovo.lib_ggec_audiocodec.internal.mp3;

import androidx.annotation.NonNull;

import com.yovo.lib_ggec_audiocodec.api.AudioEncoder;

/**
 * MP3 编码服务构造入口（本包唯一的对外类型）。
 *
 * <p>内置 LAME 只有编码器，故本包只提供编码；实现类 {@link Mp3EncoderCore} 包内可见，
 * 模块外只经门面 {@code GgecAudioCodecSdk} 获取 {@link AudioEncoder} 契约。</p>
 */
public final class Mp3Codecs {

    private Mp3Codecs() {
    }

    @NonNull
    public static AudioEncoder openEncoder() {
        return new Mp3EncoderCore();
    }
}
