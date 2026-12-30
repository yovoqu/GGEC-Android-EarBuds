package com.yovo.biz_ggec_record.internal.media;

import androidx.annotation.NonNull;

/**
 * 一帧已切好的 FF FF 媒体包（公共头已剥离）。
 * <p>
 * 帧布局与字段含义见 {@link PendantMediaProtocol}。
 * 音频 {@link #payload} = ts_ms(8) + Opus(240)，落盘前须去掉时间戳。
 */
public final class MediaFrame {

    public static final int TYPE_OPUS = PendantMediaProtocol.TYPE_OPUS;
    public static final int TYPE_JPEG = PendantMediaProtocol.TYPE_JPEG;
    public static final int FLAG_DATA = PendantMediaProtocol.FLAG_DATA;
    public static final int FLAG_START = PendantMediaProtocol.FLAG_START;
    public static final int FLAG_END = PendantMediaProtocol.FLAG_END;

    public final int type;
    public final int seq;
    public final int id;
    public final int flags;
    @NonNull
    public final byte[] payload;
    /** 帧头声明解析后的期望 payload 长度（正常帧等于 payload.length；MTU 截断恢复帧大于 payload.length）。 */
    public final int expectedPayloadLen;

    public MediaFrame(int type, int seq, int id, int flags, @NonNull byte[] payload) {
        this(type, seq, id, flags, payload, payload.length);
    }

    public MediaFrame(
            int type,
            int seq,
            int id,
            int flags,
            @NonNull byte[] payload,
            int expectedPayloadLen) {
        this.type = type;
        this.seq = seq & 0xFF;
        this.id = id & 0xFF;
        this.flags = flags & 0xFF;
        this.payload = payload;
        this.expectedPayloadLen = Math.max(payload.length, expectedPayloadLen);
    }

    public boolean isTruncated() {
        return expectedPayloadLen > payload.length;
    }
}
