package com.yovo.biz_ggec_record.provider.lib_ggec_audiocodec;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_ggec_record.provider.lib_common.log.RecordLog;
import com.yovo.lib_ggec_audio.record.AudioCodecProviderPort;
import com.yovo.lib_ggec_audio.record.AudioDecoder;
import com.yovo.lib_ggec_audio.record.AudioFileWriter;
import com.yovo.lib_ggec_audiocodec.GgecAudioCodecSdk;
import com.yovo.lib_ggec_audiocodec.api.AudioCodecFormat;
import com.yovo.lib_ggec_audiocodec.api.AudioPcmSink;

import java.io.File;
import java.util.Objects;

/** Record 侧 Opus→PCM 与落盘，对齐 HS 使用的编解码库。 */
public final class RecordAudioCodecProvider implements AudioCodecProviderPort {

    private static final String TAG = "RecordAudioCodec";
    /** 挂件媒体：16 kHz / 16-bit / 双声道。 */
    public static final int SAMPLE_RATE_HZ = 16_000;
    public static final int CHANNEL_COUNT = 2;

    @NonNull
    @Override
    public AudioDecoder createDecoder() {
        com.yovo.lib_ggec_audiocodec.api.AudioDecoder delegate =
                GgecAudioCodecSdk.openDecoder(AudioCodecFormat.OPUS, SAMPLE_RATE_HZ, CHANNEL_COUNT);
        RecordLog.i(TAG, "Opus 解码 " + SAMPLE_RATE_HZ + " Hz / " + CHANNEL_COUNT
                + " ch / 16-bit");
        return new AudioDecoder() {
            @Nullable
            @Override
            public byte[] decode(@NonNull byte[] opusPacket) {
                return delegate.decode(opusPacket);
            }

            @Override
            public void release() {
                delegate.release();
            }
        };
    }

    @NonNull
    @Override
    public AudioFileWriter createPcmFileWriter(@NonNull File targetFile) {
        AudioPcmSink delegate = GgecAudioCodecSdk.openPcmSink(
                Objects.requireNonNull(targetFile, "targetFile"));
        if (!delegate.status().isWritable()) {
            RecordLog.w(TAG, "PCM 打开失败 " + targetFile.getAbsolutePath()
                    + " status=" + delegate.status());
        }
        return new AudioFileWriter() {
            @Override
            public void writePcm(@NonNull byte[] pcmData) {
                delegate.writePcm(pcmData);
            }

            @Override
            public void close() {
                delegate.close();
                if (delegate.status().isFailure()) {
                    RecordLog.w(TAG, "PCM 关闭异常 status=" + delegate.status());
                }
            }

            @NonNull
            @Override
            public File getFile() {
                return delegate.getFile();
            }

            @Override
            public long getDurationMs() {
                return delegate.getDurationMs();
            }

            @Override
            public long getFileSizeBytes() {
                return delegate.getFileSizeBytes();
            }
        };
    }
}
