package com.yovo.lib_ggec_audiocodec.internal.opus;

import androidx.annotation.NonNull;

import com.bes.opus.OpusEncoder;
import com.bes.opus.OpusUtils;
import com.yovo.lib_ggec_audiocodec.api.AudioCodecContract;
import com.yovo.lib_ggec_audiocodec.api.AudioCodecFormat;
import com.yovo.lib_ggec_audiocodec.api.AudioEncoder;

/**
 * Opus 编码器实现（包内可见：对外只经 {@link OpusCodecs} 构造）。
 *
 * <p>固定 VOIP 模式、16 kHz / 单声道，与解码侧几何一致；输入为 16-bit 小端 PCM，
 * 输出为单帧 Opus 包。Opus 无内部缓存帧，{@link #flush()} 恒为空。</p>
 */
final class OpusEncoderCore implements AudioEncoder {

    private static final byte[] EMPTY = new byte[0];

    private final OpusEncoder encoder;
    private boolean released = false;

    OpusEncoderCore() {
        this.encoder = new OpusEncoder();
        this.encoder.initVoip(AudioCodecContract.SAMPLE_RATE, AudioCodecContract.CHANNEL_COUNT);
    }

    @NonNull
    @Override
    public AudioCodecFormat format() {
        return AudioCodecFormat.OPUS;
    }

    @NonNull
    @Override
    public synchronized byte[] encode(@NonNull byte[] pcmFrame) {
        if (released || pcmFrame.length == 0) {
            return EMPTY;
        }
        short[] samples = OpusUtils.Bytes2Shorts(pcmFrame);
        if (samples == null || samples.length == 0) {
            return EMPTY;
        }
        int frameSize = samples.length / AudioCodecContract.CHANNEL_COUNT;
        byte[] encoded = encoder.encode(samples, frameSize);
        return encoded == null ? EMPTY : encoded;
    }

    @NonNull
    @Override
    public byte[] flush() {
        return EMPTY;
    }

    @Override
    public synchronized void release() {
        if (released) {
            return;
        }
        released = true;
        encoder.destory();
    }
}
