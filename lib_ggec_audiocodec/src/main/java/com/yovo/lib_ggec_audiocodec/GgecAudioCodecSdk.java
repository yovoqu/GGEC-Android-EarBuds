package com.yovo.lib_ggec_audiocodec;

import androidx.annotation.NonNull;

import com.yovo.lib_ggec_audiocodec.api.AudioCodecFormat;
import com.yovo.lib_ggec_audiocodec.api.AudioDecoder;
import com.yovo.lib_ggec_audiocodec.api.AudioEncoder;
import com.yovo.lib_ggec_audiocodec.api.AudioPcmSink;
import com.yovo.lib_ggec_audiocodec.internal.mp3.Mp3Codecs;
import com.yovo.lib_ggec_audiocodec.internal.opus.OpusCodecs;
import com.yovo.lib_ggec_audiocodec.internal.pcm.PcmCodecs;

import java.io.File;
import java.util.Objects;

/**
 * lib_ggec_audiocodec 唯一门面入口工厂。
 *
 * <p>公开面只有本类与 {@code api/**}：三种格式（Opus / PCM / MP3）的编解码服务都经本门面
 * 按 {@link AudioCodecFormat} 暴露，实现类全部在 {@code internal/**} 里包内可见，按格式分包
 * （{@code internal.opus} / {@code internal.pcm} / {@code internal.mp3}），互不引用。</p>
 *
 * <p>上层只需「选格式 → 拿服务 → 用完释放」，不需要知道任何格式是 JNI、是直通还是 LAME。</p>
 */
public final class GgecAudioCodecSdk {

    private static final String VERSION = "2.0.0";

    private GgecAudioCodecSdk() {
    }

    @NonNull
    public static String getVersion() {
        return VERSION;
    }

    /** 该格式是否支持解码服务。 */
    public static boolean isDecoderSupported(@NonNull AudioCodecFormat format) {
        return Objects.requireNonNull(format, "format").supportsDecoding();
    }

    /** 该格式是否支持编码服务。 */
    public static boolean isEncoderSupported(@NonNull AudioCodecFormat format) {
        return Objects.requireNonNull(format, "format").supportsEncoding();
    }

    /**
     * 打开一个解码器。
     *
     * @throws UnsupportedOperationException 该格式不支持解码（如 MP3）
     */
    @NonNull
    public static AudioDecoder openDecoder(@NonNull AudioCodecFormat format) {
        switch (Objects.requireNonNull(format, "format")) {
            case OPUS:
                return OpusCodecs.openDecoder();
            case PCM:
                return PcmCodecs.openDecoder();
            case MP3:
            default:
                throw new UnsupportedOperationException("decoder not supported: " + format);
        }
    }

    /**
     * 打开指定采样率、声道的 Opus 解码器。输出为 16-bit 交错 PCM。
     * 目前仅 Opus 支持该重载。
     */
    @NonNull
    public static AudioDecoder openDecoder(@NonNull AudioCodecFormat format,
                                           int sampleRateHz,
                                           int channelCount) {
        if (Objects.requireNonNull(format, "format") != AudioCodecFormat.OPUS) {
            throw new UnsupportedOperationException("configured decoder not supported: " + format);
        }
        return OpusCodecs.openDecoder(sampleRateHz, channelCount);
    }

    /**
     * 打开一个编码器。
     *
     * @throws UnsupportedOperationException 该格式不支持编码
     */
    @NonNull
    public static AudioEncoder openEncoder(@NonNull AudioCodecFormat format) {
        switch (Objects.requireNonNull(format, "format")) {
            case OPUS:
                return OpusCodecs.openEncoder();
            case PCM:
                return PcmCodecs.openEncoder();
            case MP3:
                return Mp3Codecs.openEncoder();
            default:
                throw new UnsupportedOperationException("encoder not supported: " + format);
        }
    }

    /**
     * 打开一个 PCM 文件落盘写入器。
     *
     * <p>打开失败不会抛异常，而是反映到 {@link AudioPcmSink#status()} 的
     * {@code OPEN_FAILED} 分类；录制结束时请检查一次状态再确认文件可用。</p>
     *
     * @param targetFile 目标落盘文件
     */
    @NonNull
    public static AudioPcmSink openPcmSink(@NonNull File targetFile) {
        return PcmCodecs.openSink(Objects.requireNonNull(targetFile, "targetFile"));
    }
}
