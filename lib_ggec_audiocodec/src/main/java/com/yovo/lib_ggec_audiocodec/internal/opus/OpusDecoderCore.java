package com.yovo.lib_ggec_audiocodec.internal.opus;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.bes.opus.OpusDecoder;
import com.yovo.lib_ggec_audiocodec.api.AudioCodecFormat;
import com.yovo.lib_ggec_audiocodec.api.AudioDecoder;

/**
 * Opus 解码器实现（包内可见：对外只经 {@link OpusCodecs} 构造）。
 *
 * <p>封装底层 JNI 句柄生命周期：构造期建立，{@link #release()} 销毁；
 * 构造失败与重复销毁由 {@link OpusDecoder} 抛 {@link IllegalStateException}，本类不做兜底。</p>
 */
final class OpusDecoderCore implements AudioDecoder {

    private final OpusDecoder decoder;
    private boolean released = false;

    OpusDecoderCore() {
        this.decoder = new OpusDecoder();
    }

    OpusDecoderCore(int sampleRate, int channelCount) {
        this.decoder = new OpusDecoder(sampleRate, channelCount);
    }

    @NonNull
    @Override
    public AudioCodecFormat format() {
        return AudioCodecFormat.OPUS;
    }

    @Nullable
    @Override
    public synchronized byte[] decode(@NonNull byte[] encodedPacket) {
        if (released) {
            return null;
        }
        return decoder.decode(encodedPacket);
    }

    @Override
    public synchronized void release() {
        if (released) {
            return;
        }
        released = true;
        decoder.destroy();
    }
}
