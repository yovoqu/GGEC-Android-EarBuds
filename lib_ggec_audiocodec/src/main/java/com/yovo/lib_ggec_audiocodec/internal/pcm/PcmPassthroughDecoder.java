package com.yovo.lib_ggec_audiocodec.internal.pcm;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_ggec_audiocodec.api.AudioCodecFormat;
import com.yovo.lib_ggec_audiocodec.api.AudioDecoder;

/**
 * PCM 解码器：原始 PCM 帧到 PCM 帧的恒等直通（包内可见）。
 */
final class PcmPassthroughDecoder implements AudioDecoder {

    @NonNull
    @Override
    public AudioCodecFormat format() {
        return AudioCodecFormat.PCM;
    }

    @Nullable
    @Override
    public byte[] decode(@NonNull byte[] encodedPacket) {
        return encodedPacket.clone();
    }

    @Override
    public void release() {
        // 无 native 资源。
    }
}
