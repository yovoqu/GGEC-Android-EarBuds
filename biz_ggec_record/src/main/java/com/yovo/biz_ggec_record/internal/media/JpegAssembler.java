package com.yovo.biz_ggec_record.internal.media;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_ggec_record.provider.lib_common.log.RecordLog;

import java.util.Arrays;
import java.util.zip.CRC32;

/**
 * 一张 JPEG：START → DATA* → END。
 * <p>
 * 每帧 payload 长度由媒体帧头 [6-7] {@code len} 决定（拆帧阶段已按 len 切好），
 * DATA 不是固定 240，而是 {@code len≤240} 的变长分片。
 * 仅 START 带 {@code ts_ms}；END 用 crc32 校验拼接后的 JPEG 本体。
 * 协议详见 {@link PendantMediaProtocol}。
 */
public final class JpegAssembler {

    private static final String TAG = "YoRecordJpegAsm";

    private boolean open;
    private int expected;
    private long timestampMs;
    private int imageId = -1;
    private byte[] body = new byte[0];
    private int filled;
    private int startCount;
    private int dataCount;
    private int endCount;
    private int savedCount;
    private int failStartShort;
    private int failNoOpen;
    private int failOverflow;
    private int failSizeMismatch;
    private int failCrc;
    private int failBadFlags;
    private int incompleteAtReset;

    @Nullable
    public JpegImage feed(@Nullable MediaFrame frame) {
        if (frame == null || frame.type != MediaFrame.TYPE_JPEG) {
            return null;
        }
        if (frame.flags == MediaFrame.FLAG_START) {
            return onStart(frame);
        }
        if (frame.flags == MediaFrame.FLAG_DATA) {
            return onData(frame);
        }
        if (frame.flags == MediaFrame.FLAG_END) {
            return onEnd(frame);
        }
        failBadFlags++;
        RecordLog.w(TAG, "JPEG 未知 flags=0x" + Integer.toHexString(frame.flags & 0xFF)
                + " seq=" + frame.seq + " len=" + frame.payload.length);
        return null;
    }

    @Nullable
    private JpegImage onStart(@NonNull MediaFrame frame) {
        startCount++;
        if (open && filled > 0) {
            incompleteAtReset++;
            RecordLog.w(TAG, "JPEG 新 START 打断未完成图 id=" + imageId
                    + " filled=" + filled + "/" + expected);
        }
        if (frame.payload.length < PendantMediaProtocol.JPEG_START_PAYLOAD_BYTES) {
            failStartShort++;
            RecordLog.w(TAG, "JPEG START payload 过短 len=" + frame.payload.length
                    + " need=" + PendantMediaProtocol.JPEG_START_PAYLOAD_BYTES
                    + " seq=" + frame.seq);
            resetImage();
            return null;
        }
        expected = readInt(frame.payload, 0);
        timestampMs = readLong(frame.payload, PendantMediaProtocol.JPEG_TOTAL_LEN_BYTES);
        if (expected <= 0 || expected > 8 * 1024 * 1024) {
            failStartShort++;
            RecordLog.w(TAG, "JPEG START total_len 非法 expected=" + expected
                    + " seq=" + frame.seq
                    + " head=" + hexPrefix(frame.payload, 12));
            resetImage();
            return null;
        }
        open = true;
        imageId = frame.id & 0xFF;
        body = new byte[expected];
        filled = 0;
        RecordLog.i(TAG, "JPEG START id=" + imageId
                + " seq=" + frame.seq
                + " totalLen=" + expected
                + " ts=" + timestampMs);
        return null;
    }

    @Nullable
    private JpegImage onData(@NonNull MediaFrame frame) {
        dataCount++;
        if (!open) {
            failNoOpen++;
            if (failNoOpen <= 5 || (failNoOpen % 20) == 0) {
                RecordLog.w(TAG, "JPEG DATA 但未 START seq=" + frame.seq
                        + " id=" + frame.id
                        + " len=" + frame.payload.length
                        + " failNoOpen=" + failNoOpen);
            }
            return null;
        }
        int room = expected - filled;
        if (frame.payload.length > room) {
            failOverflow++;
            RecordLog.w(TAG, "JPEG DATA 溢出 id=" + imageId
                    + " seq=" + frame.seq
                    + " chunk=" + frame.payload.length
                    + " filled=" + filled
                    + " expected=" + expected);
            resetImage();
            return null;
        }
        System.arraycopy(frame.payload, 0, body, filled, frame.payload.length);
        filled += frame.payload.length;
        return null;
    }

    @Nullable
    private JpegImage onEnd(@NonNull MediaFrame frame) {
        endCount++;
        if (!open) {
            failNoOpen++;
            RecordLog.w(TAG, "JPEG END 但未 START seq=" + frame.seq
                    + " id=" + frame.id
                    + " len=" + frame.payload.length);
            return null;
        }
        if (frame.payload.length < PendantMediaProtocol.JPEG_END_PAYLOAD_BYTES) {
            failSizeMismatch++;
            RecordLog.w(TAG, "JPEG END payload 过短 len=" + frame.payload.length
                    + " id=" + imageId + " seq=" + frame.seq);
            resetImage();
            return null;
        }
        if (filled != expected) {
            failSizeMismatch++;
            RecordLog.w(TAG, "JPEG END 长度不匹配 id=" + imageId
                    + " seq=" + frame.seq
                    + " filled=" + filled
                    + " expected=" + expected
                    + " dataFrames~=" + dataCount);
            resetImage();
            return null;
        }
        int crc = readInt(frame.payload, 0);
        CRC32 calc = new CRC32();
        calc.update(body, 0, filled);
        int actual = (int) calc.getValue();
        byte[] jpeg = Arrays.copyOf(body, filled);
        long ts = timestampMs;
        int id = imageId;
        resetImage();
        boolean crcOk = crc == actual;
        if (!crcOk) {
            failCrc++;
            RecordLog.w(TAG, "JPEG CRC 失败仍落盘 id=" + id
                    + " seq=" + frame.seq
                    + " expectCrc=0x" + Integer.toHexString(crc)
                    + " actualCrc=0x" + Integer.toHexString(actual)
                    + " bytes=" + jpeg.length
                    + " jpegHead=" + hexPrefix(jpeg, 8));
        } else {
            savedCount++;
            RecordLog.i(TAG, "JPEG 组装成功 id=" + id
                    + " bytes=" + jpeg.length
                    + " ts=" + ts
                    + " saved=" + savedCount);
        }
        return new JpegImage(ts, jpeg, crcOk);
    }

    public void reset() {
        if (open && filled > 0) {
            incompleteAtReset++;
            RecordLog.w(TAG, "JPEG reset 丢弃未完成图 id=" + imageId
                    + " filled=" + filled + "/" + expected);
        }
        resetImage();
        startCount = 0;
        dataCount = 0;
        endCount = 0;
        savedCount = 0;
        failStartShort = 0;
        failNoOpen = 0;
        failOverflow = 0;
        failSizeMismatch = 0;
        failCrc = 0;
        failBadFlags = 0;
        incompleteAtReset = 0;
    }

    /** 停流收尾：未完成 JPEG 直接丢弃，保留会话计数供汇总。 */
    public void discardIncompleteAndKeepStats() {
        if (open) {
            incompleteAtReset++;
            RecordLog.i(TAG, "停流丢弃未完成 JPEG id=" + imageId
                    + " filled=" + filled + "/" + expected);
        }
        resetImage();
    }

    private void resetImage() {
        open = false;
        expected = 0;
        timestampMs = 0;
        imageId = -1;
        filled = 0;
        body = new byte[0];
    }

    @NonNull
    public String summary() {
        return "jpegStart=" + startCount
                + " jpegData=" + dataCount
                + " jpegEnd=" + endCount
                + " jpegOk=" + savedCount
                + " failNoOpen=" + failNoOpen
                + " failStart=" + failStartShort
                + " failOverflow=" + failOverflow
                + " failSize=" + failSizeMismatch
                + " failCrc=" + failCrc
                + " failFlags=" + failBadFlags
                + " incomplete=" + incompleteAtReset;
    }

    private static int readInt(byte[] data, int offset) {
        return ((data[offset] & 0xFF) << 24)
                | ((data[offset + 1] & 0xFF) << 16)
                | ((data[offset + 2] & 0xFF) << 8)
                | (data[offset + 3] & 0xFF);
    }

    private static long readLong(byte[] data, int offset) {
        long value = 0;
        for (int i = 0; i < 8; i++) {
            value = (value << 8) | (data[offset + i] & 0xFFL);
        }
        return value;
    }

    @NonNull
    private static String hexPrefix(@NonNull byte[] data, int max) {
        int n = Math.min(max, data.length);
        StringBuilder sb = new StringBuilder(n * 3);
        for (int i = 0; i < n; i++) {
            if (i > 0) {
                sb.append(' ');
            }
            sb.append(String.format("%02X", data[i] & 0xFF));
        }
        return sb.toString();
    }

    public record JpegImage(long timestampMs, byte[] jpeg, boolean crcOk) {
        public JpegImage(long timestampMs, byte[] jpeg) {
            this(timestampMs, jpeg, true);
        }
    }
}
