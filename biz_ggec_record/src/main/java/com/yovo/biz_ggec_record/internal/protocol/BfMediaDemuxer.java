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
    private int truncatedFrameCount;
    private MediaFrame takenMedia;

    @NonNull
    public Slice feed(@NonNull byte[] chunk) {
        if (chunk.length == 0) {
            return Slice.empty();
        }
        final int chunkStart = this.length;
        append(chunk);
        List<byte[]> bfFrames = null;
        List<MediaFrame> mediaFrames = null;
        int offset = 0;
        int skipped = 0;
        while (length - offset >= 2) {
            int b0 = buffer[offset] & 0xFF;
            int b1 = buffer[offset + 1] & 0xFF;
            if (b0 == 0x42 && b1 == 0x46) {
                int consumed = probeBf(offset);
                if (consumed < 0) {
                    break;
                }
                if (consumed == 0) {
                    offset++;
                    skipped++;
                    continue;
                }
                byte[] frame = new byte[consumed];
                System.arraycopy(buffer, offset, frame, 0, consumed);
                if (bfFrames == null) {
                    bfFrames = new ArrayList<>(2);
                }
                bfFrames.add(frame);
                offset += consumed;
                continue;
            }
            if (b0 == 0xFF && b1 == 0xFF) {
                int consumed = takeMedia(offset, chunkStart);
                if (consumed < 0) {
                    break;
                }
                if (consumed == 0) {
                    offset++;
                    skipped++;
                    continue;
                }
                if (takenMedia != null) {
                    if (mediaFrames == null) {
                        mediaFrames = new ArrayList<>(2);
                    }
                    mediaFrames.add(takenMedia);
                    takenMedia = null;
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
        if (bfFrames == null && mediaFrames == null) {
            return Slice.empty();
        }
        return new Slice(
                bfFrames != null ? bfFrames : Collections.emptyList(),
                mediaFrames != null ? mediaFrames : Collections.emptyList());
    }

    /**
     * 会话停流/收尾时冲刷缓冲中残留的最后一帧截断媒体帧（例如 BES 248B notify 末尾帧），并清空缓冲。
     */
    @NonNull
    public List<MediaFrame> flushPending() {
        if (length < MEDIA_HEADER) {
            length = 0;
            return Collections.emptyList();
        }
        int b0 = buffer[0] & 0xFF;
        int b1 = buffer[1] & 0xFF;
        if (b0 != 0xFF || b1 != 0xFF) {
            length = 0;
            return Collections.emptyList();
        }
        int type = buffer[2] & 0xFF;
        int seq = buffer[3] & 0xFF;
        int id = buffer[4] & 0xFF;
        int flags = buffer[5] & 0xFF;
        int declaredLen = ((buffer[6] & 0xFF) << 8) | (buffer[7] & 0xFF);
        int payloadLen = PendantMediaProtocol.resolvePayloadLen(type, declaredLen);
        int actualPayloadLen = length - MEDIA_HEADER;
        boolean validHeader = false;
        if (type == MediaFrame.TYPE_OPUS) {
            validHeader = id == 0
                    && (flags == MediaFrame.FLAG_DATA
                            || flags == MediaFrame.FLAG_START
                            || flags == MediaFrame.FLAG_END)
                    && declaredLen >= 1
                    && payloadLen <= MAX_MEDIA_PAYLOAD
                    && actualPayloadLen > PendantMediaProtocol.OPUS_TS_BYTES;
        } else if (type == MediaFrame.TYPE_JPEG) {
            validHeader = declaredLen >= 1
                    && payloadLen <= MAX_MEDIA_PAYLOAD
                    && actualPayloadLen > 0
                    && (flags == MediaFrame.FLAG_DATA
                            || flags == MediaFrame.FLAG_START
                            || flags == MediaFrame.FLAG_END);
        }
        if (!validHeader) {
            length = 0;
            return Collections.emptyList();
        }
        byte[] payload = new byte[actualPayloadLen];
        System.arraycopy(buffer, MEDIA_HEADER, payload, 0, actualPayloadLen);
        length = 0;
        RecordLog.i(TAG, "flushPending: 吐出末尾截断媒体帧 type=" + type
                + " seq=" + seq
                + " expectedPayload=" + payloadLen
                + " actualPayload=" + actualPayloadLen);
        return Collections.singletonList(new MediaFrame(type, seq, id, flags, payload, payloadLen));
    }

    public void reset() {
        length = 0;
        truncatedFrameCount = 0;
        takenMedia = null;
    }

    public int bufferedSize() {
        return length;
    }

    /** @return 消耗字节数；0 表示头/校验无效需跳过 1；-1 表示等更多数据 */
    private int probeBf(int offset) {
        int available = length - offset;
        if (available < 8) {
            return -1;
        }
        int total = BfCodec.frameLength(buffer, offset, available);
        if (total < 0 || available < total) {
            return -1;
        }
        if (!BfChecksum.verify(buffer, offset, total)) {
            return 0;
        }
        return total;
    }

    /** @return 消耗字节数；0 表示头无效需跳过 1；-1 表示等更多数据 */
    private int takeMedia(int offset, int chunkStart) {
        int available = length - offset;
        if (available < MEDIA_HEADER) {
            return -1;
        }
        int type = buffer[offset + 2] & 0xFF;
        int seq = buffer[offset + 3] & 0xFF;
        int id = buffer[offset + 4] & 0xFF;
        int flags = buffer[offset + 5] & 0xFF;
        int declaredLen = ((buffer[offset + 6] & 0xFF) << 8) | (buffer[offset + 7] & 0xFF);
        // 音频 len 纠正规则见 PendantMediaProtocol。
        int payloadLen = PendantMediaProtocol.resolvePayloadLen(type, declaredLen);
        if (payloadLen > MAX_MEDIA_PAYLOAD) {
            return 0;
        }
        int frameLen = MEDIA_HEADER + payloadLen;

        // Chunk 边界前瞻保护：若前一次 notify 中已收齐 8B 媒体头，但按声明长度继续读取会跨越本次
        // notify 起点 chunkStart，且 chunkStart 严格匹配下一合法帧（BF 或 FF FF 媒体帧），
        // 则按实际已收字节吐出截断帧并推进至 chunkStart，避免跨包吞头导致 50% 音频丢失，
        // 同时完整保留真实跨 MTU 分片（如 248B+8B 续包或 20B MTU 拆包）。
        if (offset < chunkStart
                && offset + MEDIA_HEADER <= chunkStart
                && offset + frameLen > chunkStart
                && startsValidNextFrameAt(chunkStart, type, seq)) {
            int actualPayloadLen = chunkStart - (offset + MEDIA_HEADER);
            byte[] payload = new byte[actualPayloadLen];
            if (actualPayloadLen > 0) {
                System.arraycopy(buffer, offset + MEDIA_HEADER, payload, 0, actualPayloadLen);
            }
            truncatedFrameCount++;
            if (truncatedFrameCount <= 3 || (truncatedFrameCount % 100) == 0) {
                RecordLog.i(TAG, "Chunk 边界保护: 恢复截断媒体帧 #" + truncatedFrameCount
                        + " type=" + type
                        + " seq=" + seq
                        + " expectedPayload=" + payloadLen
                        + " actualPayload=" + actualPayloadLen);
            }
            takenMedia = new MediaFrame(type, seq, id, flags, payload, payloadLen);
            return chunkStart - offset;
        }

        if (available < frameLen) {
            return -1;
        }
        byte[] payload = new byte[payloadLen];
        if (payloadLen > 0) {
            System.arraycopy(buffer, offset + MEDIA_HEADER, payload, 0, payloadLen);
        }
        takenMedia = new MediaFrame(type, seq, id, flags, payload);
        return frameLen;
    }

    private boolean startsValidNextFrameAt(int pos, int curType, int curSeq) {
        int chunkAvail = length - pos;
        if (chunkAvail < 8) {
            return false;
        }
        int b0 = buffer[pos] & 0xFF;
        int b1 = buffer[pos + 1] & 0xFF;
        if (b0 == 0x42 && b1 == 0x46) {
            int bfLen = BfCodec.frameLength(buffer, pos, chunkAvail);
            return bfLen >= 8 && bfLen <= chunkAvail && BfChecksum.verify(buffer, pos, bfLen);
        }
        if (b0 == 0xFF && b1 == 0xFF) {
            int nextType = buffer[pos + 2] & 0xFF;
            int nextSeq = buffer[pos + 3] & 0xFF;
            int nextId = buffer[pos + 4] & 0xFF;
            int nextFlags = buffer[pos + 5] & 0xFF;
            int nextDeclaredLen = ((buffer[pos + 6] & 0xFF) << 8) | (buffer[pos + 7] & 0xFF);
            if (nextType == MediaFrame.TYPE_OPUS) {
                if (nextId != 0) {
                    return false;
                }
                if (nextFlags != MediaFrame.FLAG_DATA
                        && nextFlags != MediaFrame.FLAG_START
                        && nextFlags != MediaFrame.FLAG_END) {
                    return false;
                }
                if (nextDeclaredLen < 1 || nextDeclaredLen > MAX_MEDIA_PAYLOAD) {
                    return false;
                }
                if (PendantMediaProtocol.resolvePayloadLen(nextType, nextDeclaredLen) > MAX_MEDIA_PAYLOAD) {
                    return false;
                }
                if (curType == MediaFrame.TYPE_OPUS) {
                    int seqDelta = (nextSeq - curSeq) & 0xFF;
                    return seqDelta >= 1 && seqDelta <= 16;
                }
                return true;
            }
            if (nextType == MediaFrame.TYPE_JPEG) {
                if (nextFlags == MediaFrame.FLAG_START) {
                    return nextDeclaredLen == PendantMediaProtocol.JPEG_START_PAYLOAD_BYTES;
                }
                if (nextFlags == MediaFrame.FLAG_DATA) {
                    return nextDeclaredLen >= 1 && nextDeclaredLen <= MAX_MEDIA_PAYLOAD;
                }
                if (nextFlags == MediaFrame.FLAG_END) {
                    return nextDeclaredLen == PendantMediaProtocol.JPEG_END_PAYLOAD_BYTES;
                }
                return false;
            }
        }
        return false;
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
