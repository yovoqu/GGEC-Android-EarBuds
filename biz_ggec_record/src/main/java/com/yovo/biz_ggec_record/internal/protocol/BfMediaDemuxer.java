package com.yovo.biz_ggec_record.internal.protocol;

import androidx.annotation.NonNull;

import com.yovo.biz_ggec_record.internal.media.MediaFrame;
import com.yovo.biz_ggec_record.internal.media.PendantMediaProtocol;
import com.yovo.biz_ggec_record.provider.lib_common.log.RecordLog;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 同一 Notify 特征上混传 BF 指令帧与 FF FF 媒体帧时的流式分流。
 * 按帧头识别完整帧后分别吐出；无法识别的前导字节逐个丢弃以重同步。
 * <p>
 * FF FF 媒体帧布局见 {@link PendantMediaProtocol}。
 */
public final class BfMediaDemuxer {

    private static final String TAG = "BfMediaDemux";
    private static final int MEDIA_HEADER = PendantMediaProtocol.COMMON_HEADER_BYTES;
    private static final int MAX_MEDIA_PAYLOAD = 512;

    public static final class Slice {
        public final List<byte[]> bfFrames;
        public final List<MediaFrame> mediaFrames;

        private Slice(@NonNull List<byte[]> bfFrames, @NonNull List<MediaFrame> mediaFrames) {
            this.bfFrames = bfFrames;
            this.mediaFrames = mediaFrames;
        }

        @NonNull
        public static Slice empty() {
            return new Slice(Collections.emptyList(), Collections.emptyList());
        }
    }

    private byte[] buffer = new byte[1024];
    private int length;

    @NonNull
    public Slice feed(@NonNull byte[] chunk) {
        if (chunk.length == 0) {
            return Slice.empty();
        }
        append(chunk);
        List<byte[]> bfFrames = new ArrayList<>();
        List<MediaFrame> mediaFrames = new ArrayList<>();
        int offset = 0;
        int skipped = 0;
        while (length - offset >= 2) {
            int b0 = buffer[offset] & 0xFF;
            int b1 = buffer[offset + 1] & 0xFF;
            if (b0 == 0x42 && b1 == 0x46) {
                int consumed = takeBf(offset, bfFrames);
                if (consumed < 0) {
                    break;
                }
                if (consumed == 0) {
                    offset++;
                    skipped++;
                    continue;
                }
                offset += consumed;
                continue;
            }
            if (b0 == 0xFF && b1 == 0xFF) {
                int consumed = takeMedia(offset, mediaFrames);
                if (consumed < 0) {
                    break;
                }
                if (consumed == 0) {
                    offset++;
                    skipped++;
                    continue;
                }
                offset += consumed;
                continue;
            }
            offset++;
            skipped++;
        }
        if (skipped > 0) {
            RecordLog.w(TAG, "重同步丢弃 bytes=" + skipped
                    + " 剩余缓冲=" + (length - offset));
        }
        compact(offset);
        if (bfFrames.isEmpty() && mediaFrames.isEmpty()) {
            return Slice.empty();
        }
        return new Slice(bfFrames, mediaFrames);
    }

    public void reset() {
        length = 0;
    }

    public int bufferedSize() {
        return length;
    }

    /** @return 消耗字节数；0 表示头无效需跳过 1；-1 表示等更多数据 */
    private int takeBf(int offset, @NonNull List<byte[]> out) {
        int available = length - offset;
        if (available < 8) {
            return -1;
        }
        byte[] view = new byte[Math.min(available, 10)];
        System.arraycopy(buffer, offset, view, 0, view.length);
        int total = BfCodec.frameLength(view);
        if (total < 0) {
            return -1;
        }
        if (available < total) {
            return -1;
        }
        byte[] frame = new byte[total];
        System.arraycopy(buffer, offset, frame, 0, total);
        if (!BfChecksum.verify(frame)) {
            return 0;
        }
        out.add(frame);
        return total;
    }

    /** @return 消耗字节数；0 表示头无效需跳过 1；-1 表示等更多数据 */
    private int takeMedia(int offset, @NonNull List<MediaFrame> out) {
        int available = length - offset;
        if (available < MEDIA_HEADER) {
            return -1;
        }
        int type = buffer[offset + 2] & 0xFF;
        int declaredLen = ((buffer[offset + 6] & 0xFF) << 8) | (buffer[offset + 7] & 0xFF);
        // 音频 len 纠正规则见 PendantMediaProtocol。
        int payloadLen = PendantMediaProtocol.resolvePayloadLen(type, declaredLen);
        if (payloadLen > MAX_MEDIA_PAYLOAD) {
            return 0;
        }
        int frameLen = MEDIA_HEADER + payloadLen;
        if (available < frameLen) {
            return -1;
        }
        byte[] payload = new byte[payloadLen];
        if (payloadLen > 0) {
            System.arraycopy(buffer, offset + MEDIA_HEADER, payload, 0, payloadLen);
        }
        out.add(new MediaFrame(
                type,
                buffer[offset + 3] & 0xFF,
                buffer[offset + 4] & 0xFF,
                buffer[offset + 5] & 0xFF,
                payload));
        return frameLen;
    }

    private void append(@NonNull byte[] chunk) {
        ensure(length + chunk.length);
        System.arraycopy(chunk, 0, buffer, length, chunk.length);
        length += chunk.length;
    }

    private void compact(int offset) {
        if (offset <= 0) {
            return;
        }
        int remain = length - offset;
        if (remain > 0) {
            System.arraycopy(buffer, offset, buffer, 0, remain);
        }
        length = Math.max(0, remain);
    }

    private void ensure(int needed) {
        if (needed <= buffer.length) {
            return;
        }
        int next = buffer.length;
        while (next < needed) {
            next *= 2;
        }
        byte[] grown = new byte[next];
        System.arraycopy(buffer, 0, grown, 0, length);
        buffer = grown;
    }
}
