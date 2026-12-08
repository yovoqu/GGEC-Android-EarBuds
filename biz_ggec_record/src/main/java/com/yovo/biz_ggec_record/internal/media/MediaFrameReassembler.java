package com.yovo.biz_ggec_record.internal.media;

import androidx.annotation.NonNull;

import java.util.ArrayList;
import java.util.List;

/**
 * 把 BLE notify 字节流切成 FF FF 媒体帧。一次回调可以是半帧、整帧或多帧粘包。
 * <p>
 * 帧格式见 {@link PendantMediaProtocol}（音频整帧 256B：头 8 + ts 8 + Opus 240）。
 */
public final class MediaFrameReassembler {

    private static final int HEADER = PendantMediaProtocol.COMMON_HEADER_BYTES;
    private static final int MAX_PAYLOAD = 512;

    private byte[] buffer = new byte[1024];
    private int length;

    @NonNull
    public List<MediaFrame> feed(@NonNull byte[] chunk) {
        if (chunk.length == 0) {
            return List.of();
        }
        append(chunk);
        List<MediaFrame> frames = new ArrayList<>();
        int offset = 0;
        while (length - offset >= HEADER) {
            if ((buffer[offset] & 0xFF) != 0xFF || (buffer[offset + 1] & 0xFF) != 0xFF) {
                offset++;
                continue;
            }
            int type = buffer[offset + 2] & 0xFF;
            int declaredLen = ((buffer[offset + 6] & 0xFF) << 8) | (buffer[offset + 7] & 0xFF);
            int payloadLen = PendantMediaProtocol.resolvePayloadLen(type, declaredLen);
            if (payloadLen > MAX_PAYLOAD) {
                offset++;
                continue;
            }
            int frameLen = HEADER + payloadLen;
            if (length - offset < frameLen) {
                break;
            }
            byte[] payload = new byte[payloadLen];
            if (payloadLen > 0) {
                System.arraycopy(buffer, offset + HEADER, payload, 0, payloadLen);
            }
            frames.add(new MediaFrame(
                    type,
                    buffer[offset + 3] & 0xFF,
                    buffer[offset + 4] & 0xFF,
                    buffer[offset + 5] & 0xFF,
                    payload));
            offset += frameLen;
        }
        compact(offset);
        return frames;
    }

    public void reset() {
        length = 0;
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
