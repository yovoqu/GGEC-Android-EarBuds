package com.yovo.lib_ggec_audiocodec.api;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * 解码服务统一契约：把一帧编码数据还原为 16 kHz / 16-bit / 单声道 PCM。
 *
 * <p>Opus、PCM 等「可解码」格式共用本契约；调用方只按 {@link #format()} 识别来源，
 * 生命周期由调用方持有（{@link #release()} 成对释放 native 句柄）。</p>
 */
public interface AudioDecoder {

    /** 本解码器对应的编码格式。 */
    @NonNull
    AudioCodecFormat format();

    /**
     * 解码单帧编码数据。
     *
     * @param encodedPacket 单帧编码切片（Opus 包 / 原始 PCM 等）
     * @return 解码后的 PCM 字节数组；失败或已释放返回 {@code null}
     */
    @Nullable
    byte[] decode(@NonNull byte[] encodedPacket);

    /** 释放底层 native 资源；实现须幂等。 */
    void release();
}
