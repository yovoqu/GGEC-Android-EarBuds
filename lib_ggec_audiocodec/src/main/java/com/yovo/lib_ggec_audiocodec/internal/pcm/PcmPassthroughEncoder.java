package com.yovo.lib_ggec_audiocodec.internal.pcm;

import androidx.annotation.NonNull;

import com.yovo.lib_ggec_audiocodec.api.AudioCodecFormat;
import com.yovo.lib_ggec_audiocodec.api.AudioEncoder;

/**
 * PCM 编码器：PCM 帧到 PCM 帧的恒等直通（包内可见）。
 */
final class PcmPassthroughEncoder implements AudioEncoder {

    private static final byte[] EMPTY = new byte[0];

    @NonNull
    @Override
    public AudioCodecFormat format() {
        return AudioCodecFormat.PCM;
    }

    @NonNull
    @Override
    public byte[] encode(@NonNull byte[] pcmFrame) {
        return pcmFrame.clone();
    }

    @NonNull
    @Override
    public byte[] flush() {
        return EMPTY;
    }

    @Override
    public void release() {
        // 无 native 资源。
    }
}
