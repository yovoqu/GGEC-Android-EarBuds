package com.yovo.lib_ggec_audiocodec.internal.pcm;

import androidx.annotation.NonNull;

import com.yovo.lib_ggec_audiocodec.api.AudioDecoder;
import com.yovo.lib_ggec_audiocodec.api.AudioEncoder;
import com.yovo.lib_ggec_audiocodec.api.AudioPcmSink;

import java.io.File;
import java.util.Objects;

/**
 * PCM 服务构造入口（本包唯一的对外类型）。
 *
 * <p>PCM 是原始采样，编解码都是恒等直通；真正有状态的是文件落盘写入器。
 * 实现类均为包内可见，模块外只经门面 {@code GgecAudioCodecSdk} 获取契约。</p>
 */
public final class PcmCodecs {

    private PcmCodecs() {
    }

    @NonNull
    public static AudioDecoder openDecoder() {
        return new PcmPassthroughDecoder();
    }

    @NonNull
    public static AudioEncoder openEncoder() {
        return new PcmPassthroughEncoder();
    }

    @NonNull
    public static AudioPcmSink openSink(@NonNull File targetFile) {
        return new PcmSinkCore(Objects.requireNonNull(targetFile, "targetFile"));
    }
}
