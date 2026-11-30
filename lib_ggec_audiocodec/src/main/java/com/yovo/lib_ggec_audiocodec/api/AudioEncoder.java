package com.yovo.lib_ggec_audiocodec.api;

import androidx.annotation.NonNull;

/**
 * 编码服务统一契约：把 16 kHz / 16-bit / 单声道 PCM 编码为指定格式。
 *
 * <p>Opus、MP3、PCM 等「可编码」格式共用本契约。编码器可能缓存尾部数据，
 * 收尾时必须调用一次 {@link #flush()} 取回剩余编码帧，再 {@link #release()}。</p>
 */
public interface AudioEncoder {

    /** 本编码器产出的编码格式。 */
    @NonNull
    AudioCodecFormat format();

    /**
     * 编码一帧 PCM。
     *
     * <p>契约：一次只喂**恰好一帧**（长度 {@link AudioCodecContract#PCM_FRAME_BYTES}）。
     * 多帧连续数据请调用方按帧循环调用，不要把多帧拼成一个 {@code pcmFrame}
     * （否则 Opus 的 frame_size 与 MP3 的输出缓冲区都会失真）。</p>
     *
     * @param pcmFrame 16 kHz / 16-bit / 单声道 PCM 一帧字节（{@link AudioCodecContract#PCM_FRAME_BYTES}）
     * @return 本帧产出的编码字节；无输出（如编码器内部缓存中）返回空数组，绝不返回 {@code null}
     */
    @NonNull
    byte[] encode(@NonNull byte[] pcmFrame);

    /**
     * 冲刷编码器缓存，取回尾部编码字节。
     *
     * @return 尾部编码字节；无剩余返回空数组，绝不返回 {@code null}
     */
    @NonNull
    byte[] flush();

    /** 释放底层 native 资源；实现须幂等。 */
    void release();
}
