package com.yovo.lib_ggec_audiocodec.internal.mp3;

import androidx.annotation.NonNull;

import com.bes.lame.Mp3Encoder;
import com.yovo.lib_ggec_audiocodec.api.AudioCodecContract;
import com.yovo.lib_ggec_audiocodec.api.AudioCodecFormat;
import com.yovo.lib_ggec_audiocodec.api.AudioEncoder;

import java.util.Arrays;

/**
 * MP3 编码器实现（包内可见：对外只经 {@link Mp3Codecs} 构造），封装 LAME JNI 句柄。
 *
 * <p>固定 16 kHz / 单声道 / {@link AudioCodecContract#MP3_BITRATE_KBPS} kbps，
 * 输入 16-bit 小端 PCM，输出 MP3 帧；收尾用 {@link #flush()} 取回 LAME 缓存尾部。</p>
 */
final class Mp3EncoderCore implements AudioEncoder {

    private static final byte[] EMPTY = new byte[0];

    private final Mp3Encoder encoder;
    private final byte[] outputBuffer = new byte[AudioCodecContract.MP3_ENCODE_BUFFER_BYTES];
    private boolean released = false;

    Mp3EncoderCore() {
        this.encoder = new Mp3Encoder(
                AudioCodecContract.SAMPLE_RATE,
                AudioCodecContract.CHANNEL_COUNT,
                AudioCodecContract.MP3_BITRATE_KBPS,
                AudioCodecContract.MP3_QUALITY);
    }

    @NonNull
    @Override
    public AudioCodecFormat format() {
        return AudioCodecFormat.MP3;
    }

    @NonNull
    @Override
    public synchronized byte[] encode(@NonNull byte[] pcmFrame) {
        if (released || pcmFrame.length == 0) {
            return EMPTY;
        }
        short[] samples = toShorts(pcmFrame);
        if (samples.length == 0) {
            return EMPTY;
        }
        int written = encoder.encodeMono(samples, 0, samples.length, outputBuffer, outputBuffer.length);
        return copyOf(written);
    }

    @NonNull
    @Override
    public synchronized byte[] flush() {
        if (released) {
            return EMPTY;
        }
        int written = encoder.flush(outputBuffer, outputBuffer.length);
        return copyOf(written);
    }

    @Override
    public synchronized void release() {
        if (released) {
            return;
        }
        released = true;
        encoder.close();
    }

    @NonNull
    private byte[] copyOf(int written) {
        if (written <= 0) {
            return EMPTY;
        }
        return Arrays.copyOf(outputBuffer, written);
    }

    /**
     * 16-bit 小端 PCM 字节 → 样本。本格式自带转换，避免 MP3 反向依赖 Opus 的 vendored 工具类，
     * 保持「格式分包互不依赖」。
     */
    @NonNull
    private static short[] toShorts(@NonNull byte[] pcm) {
        int count = pcm.length / 2;
        short[] out = new short[count];
        for (int i = 0; i < count; i++) {
            out[i] = (short) ((pcm[i * 2] & 0xFF) | (pcm[i * 2 + 1] << 8));
        }
        return out;
    }
}
