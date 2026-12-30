package com.yovo.biz_ggec_record.internal.media;

import android.os.SystemClock;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_ggec_record.provider.lib_common.log.RecordLog;

import java.util.ArrayList;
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
    /** START/DATA 之后超过这么久没有收到 DATA/END → 判本张图超时。 */
    public static final long IMAGE_TIMEOUT_MS = 10_000L;

    private static final byte[] EMPTY_BYTES = new byte[0];

    private final CRC32 crc32 = new CRC32();
    private boolean open;
    private int expected;
    /** 本张图 DATA 每片载荷大小（START 的 chunk_size，缺省 240）。 */
    private int chunkSize = PendantMediaProtocol.JPEG_DATA_PAYLOAD_MAX_BYTES;
    private long timestampMs;
    private int imageId = -1;
    private byte[] body = EMPTY_BYTES;
    private int filled;
    /** 当前这张图已收到的 DATA 帧数。 */
    private int dataFrames;
    /** 本张图应有 DATA 帧数 = ceil(total_len / 240)（不满 240 也算一帧）。 */
    private int expectedFrames;
    /** 本张图 DATA 的 seq 跟踪（图片独立 seq）与缺帧统计。 */
    private int lastDataSeq = -1;
    private int dataSeqMissing;
    private final ArrayList<Integer> missingDataSeqs = new ArrayList<>();
    private static final int MAX_SEQ_GAP_TO_COUNT = 64;
    private static final int MAX_MISSING_DATA_SEQ_SAMPLES = 64;
    /** 本张图 START 时刻 / 最近一次 START|DATA 时刻（elapsedRealtime）。 */
    private long imageStartElapsedMs;
    private long lastActivityElapsedMs;
    private int timeoutCount;
    /** 会话累计：START 里 total_len 之和 / 收到 DATA 的字节数之和。 */
    private long totalExpectedBytes;
    private long totalReceivedBytes;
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
    private int dataIdMismatch;
    private int dataChunkOver;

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
        if (open) {
            // 设备可能没发成功上一张的 END；收到新 START 说明上一张结束，统计为未完成。
            incompleteAtReset++;
            logImageStat(imageId, expected, filled, dataFrames, false, "newStart", currentDurationMs());
            totalReceivedBytes += filled;
            RecordLog.w(TAG, "JPEG 新 START 打断未完成图 id=" + imageId
                    + " filled=" + filled + "/" + expected
                    + " dataFrames=" + dataFrames);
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
        chunkSize = readInt(frame.payload,
                PendantMediaProtocol.JPEG_TOTAL_LEN_BYTES + PendantMediaProtocol.JPEG_TS_BYTES);
        if (chunkSize <= 0 || chunkSize > 4096) {
            failStartShort++;
            RecordLog.w(TAG, "JPEG START chunk_size 非法 chunk=" + chunkSize
                    + " seq=" + frame.seq
                    + " head=" + hexPrefix(frame.payload, 16));
            resetImage();
            return null;
        }
        open = true;
        imageId = frame.id & 0xFF;
        body = new byte[expected];
        filled = 0;
        dataFrames = 0;
        expectedFrames = framesExpected(expected, chunkSize);
        lastDataSeq = -1;
        dataSeqMissing = 0;
        missingDataSeqs.clear();
        totalExpectedBytes += expected;
        long now = SystemClock.elapsedRealtime();
        imageStartElapsedMs = now;
        lastActivityElapsedMs = now;
        RecordLog.i(TAG, "JPEG START id=" + imageId
                + " seq=" + frame.seq
                + " totalLen=" + expected
                + " chunkSize=" + chunkSize
                + " expectedFrames=" + expectedFrames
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
        if (frame.id != imageId) {
            dataIdMismatch++;
            if (dataIdMismatch <= 5 || (dataIdMismatch % 20) == 0) {
                RecordLog.w(TAG, "JPEG DATA id 不匹配，丢弃 frameId=" + frame.id
                        + " imageId=" + imageId
                        + " seq=" + frame.seq
                        + " len=" + frame.payload.length
                        + " mismatch=" + dataIdMismatch);
            }
            return null;
        }
        if (frame.payload.length > chunkSize) {
            dataChunkOver++;
            if (dataChunkOver <= 5 || (dataChunkOver % 20) == 0) {
                RecordLog.w(TAG, "JPEG DATA 超过 chunk_size id=" + imageId
                        + " seq=" + frame.seq
                        + " len=" + frame.payload.length
                        + " chunkSize=" + chunkSize
                        + " over=" + dataChunkOver);
            }
        }
        int room = expected - filled;
        if (frame.payload.length > room) {
            failOverflow++;
            incompleteAtReset++;
            logImageStat(imageId, expected, filled, dataFrames, false, "overflow", currentDurationMs());
            totalReceivedBytes += filled;
            RecordLog.w(TAG, "JPEG DATA 溢出（可能上一张 END 丢失 / 下一张 START 丢失） id=" + imageId
                    + " seq=" + frame.seq
                    + " chunk=" + frame.payload.length
                    + " filled=" + filled
                    + " expected=" + expected);
            resetImage();
            return null;
        }
        trackDataSeq(frame.seq);
        System.arraycopy(frame.payload, 0, body, filled, frame.payload.length);
        filled += frame.payload.length;
        dataFrames++;
        lastActivityElapsedMs = SystemClock.elapsedRealtime();
        return null;
    }

    /** 按图片独立 seq 跟踪本张图 DATA 的缺帧，记录丢失的 seq。 */
    private void trackDataSeq(int seq) {
        int s = seq & 0xFF;
        if (lastDataSeq >= 0) {
            int expect = (lastDataSeq + 1) & 0xFF;
            if (s != expect) {
                int miss = (s - expect) & 0xFF;
                if (miss > 0 && miss <= MAX_SEQ_GAP_TO_COUNT) {
                    dataSeqMissing += miss;
                    for (int i = 0; i < miss; i++) {
                        int lost = (expect + i) & 0xFF;
                        if (missingDataSeqs.size() < MAX_MISSING_DATA_SEQ_SAMPLES) {
                            missingDataSeqs.add(lost);
                        }
                    }
                    RecordLog.w(TAG, "图片 DATA 帧缺失 id=" + imageId
                            + " expectSeq=" + expect
                            + " gotSeq=" + s
                            + " miss=" + miss
                            + " missingTotal=" + dataSeqMissing
                            + " lostSeq=[" + formatSeqRange(expect, miss) + "]");
                } else if (miss != 0) {
                    RecordLog.w(TAG, "图片 DATA seq 异常/乱序 id=" + imageId
                            + " seq=" + s + " last=" + lastDataSeq + " gap=" + miss);
                }
            }
        }
        lastDataSeq = s;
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
        if (frame.id != imageId) {
            dataIdMismatch++;
            if (dataIdMismatch <= 5 || (dataIdMismatch % 20) == 0) {
                RecordLog.w(TAG, "JPEG END id 不匹配，丢弃 frameId=" + frame.id
                        + " imageId=" + imageId
                        + " seq=" + frame.seq
                        + " mismatch=" + dataIdMismatch);
            }
            return null;
        }
        if (frame.payload.length < PendantMediaProtocol.JPEG_END_PAYLOAD_BYTES) {
            failSizeMismatch++;
            RecordLog.w(TAG, "JPEG END payload 过短 len=" + frame.payload.length
                    + " id=" + imageId + " seq=" + frame.seq);
            logImageStat(imageId, expected, filled, dataFrames, false, "endShort", currentDurationMs());
            totalReceivedBytes += filled;
            resetImage();
            return null;
        }
        if (filled != expected) {
            failSizeMismatch++;
            RecordLog.w(TAG, "JPEG END 长度不匹配 id=" + imageId
                    + " seq=" + frame.seq
                    + " filled=" + filled
                    + " expected=" + expected
                    + " dataFrames=" + dataFrames);
            logImageStat(imageId, expected, filled, dataFrames, false, "sizeMismatch", currentDurationMs());
            totalReceivedBytes += filled;
            resetImage();
            return null;
        }
        int crc = readInt(frame.payload, 0);
        crc32.reset();
        crc32.update(body, 0, filled);
        int actual = (int) crc32.getValue();
        byte[] jpeg = filled == body.length ? body : Arrays.copyOf(body, filled);
        long ts = timestampMs;
        int id = imageId;
        boolean crcOk = crc == actual;
        logImageStat(id, expected, filled, dataFrames, true, crcOk ? "ok" : "crcFail", currentDurationMs());
        totalReceivedBytes += filled;
        resetImage();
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
        if (open) {
            incompleteAtReset++;
            RecordLog.w(TAG, "JPEG reset 丢弃未完成图 id=" + imageId
                    + " filled=" + filled + "/" + expected
                    + " dataFrames=" + dataFrames);
            logImageStat(imageId, expected, filled, dataFrames, false, "reset", currentDurationMs());
            totalReceivedBytes += filled;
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
        dataIdMismatch = 0;
        dataChunkOver = 0;
        timeoutCount = 0;
        totalExpectedBytes = 0;
        totalReceivedBytes = 0;
    }

    /** 停流收尾：未完成 JPEG 直接丢弃，保留会话计数供汇总。 */
    public void discardIncompleteAndKeepStats() {
        if (open) {
            incompleteAtReset++;
            RecordLog.i(TAG, "停流丢弃未完成 JPEG id=" + imageId
                    + " filled=" + filled + "/" + expected
                    + " dataFrames=" + dataFrames);
            logImageStat(imageId, expected, filled, dataFrames, false, "stop", currentDurationMs());
            totalReceivedBytes += filled;
        }
        resetImage();
    }

    private void resetImage() {
        open = false;
        expected = 0;
        timestampMs = 0;
        imageId = -1;
        filled = 0;
        dataFrames = 0;
        expectedFrames = 0;
        chunkSize = PendantMediaProtocol.JPEG_DATA_PAYLOAD_MAX_BYTES;
        lastDataSeq = -1;
        dataSeqMissing = 0;
        missingDataSeqs.clear();
        imageStartElapsedMs = 0;
        lastActivityElapsedMs = 0;
        body = EMPTY_BYTES;
    }

    /**
     * 单张图片接收统计：START(total_len)=expected，DATA 累加=received，对比是否完整。
     * reason: ok / crcFail / sizeMismatch / endShort / newStart / overflow / timeout / reset / stop
     */
    private void logImageStat(int id, int expected, int received, int frames,
                              boolean complete, @NonNull String reason, long durationMs) {
        RecordLog.i(TAG, "JPEG 图片统计 id=" + id
                + " expected=" + expected
                + " received=" + received
                + " remain=" + Math.max(0, expected - received)
                + " dataFrames=" + frames
                + " chunkSize=" + chunkSize
                + " expectedFrames=" + expectedFrames
                + " missingFrames=" + Math.max(0, expectedFrames - frames)
                + " dataSeqMissing=" + dataSeqMissing
                + " lostSeq=" + formatMissingDataSeqs()
                + " complete=" + complete
                + " reason=" + reason
                + " durationMs=" + durationMs);
    }

    /** 应有多少 DATA 帧：ceil(total_len / chunk_size)，不满 chunk 也算一帧。 */
    private static int framesExpected(int totalLen, int chunk) {
        int c = chunk > 0 ? chunk : PendantMediaProtocol.JPEG_DATA_PAYLOAD_MAX_BYTES;
        return (totalLen + c - 1) / c;
    }

    @NonNull
    private static String formatSeqRange(int start, int miss) {
        if (miss <= 1) {
            return String.valueOf(start & 0xFF);
        }
        int end = (start + miss - 1) & 0xFF;
        return (start & 0xFF) + ".." + end;
    }

    @NonNull
    private String formatMissingDataSeqs() {
        if (missingDataSeqs.isEmpty()) {
            return "[]";
        }
        StringBuilder sb = new StringBuilder(missingDataSeqs.size() * 4 + 8);
        sb.append('[');
        for (int i = 0; i < missingDataSeqs.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(missingDataSeqs.get(i));
        }
        if (dataSeqMissing > missingDataSeqs.size()) {
            sb.append(",...(+").append(dataSeqMissing - missingDataSeqs.size()).append(')');
        }
        sb.append(']');
        return sb.toString();
    }

    /** 本张图 START 到当前的耗时；未开图返回 -1。 */
    private long currentDurationMs() {
        return imageStartElapsedMs > 0 ? SystemClock.elapsedRealtime() - imageStartElapsedMs : -1L;
    }

    /**
     * 距上次收到 START/DATA 超过 {@link #IMAGE_TIMEOUT_MS} 仍未收到 DATA/END → 判超时。
     * 打日志并丢弃本张图；由外部定时器（PendantMediaRecorder）在最后活动后 10s 调用。
     */
    public boolean checkTimeout() {
        if (!open) {
            return false;
        }
        long now = SystemClock.elapsedRealtime();
        long idleMs = now - lastActivityElapsedMs;
        if (idleMs < IMAGE_TIMEOUT_MS) {
            return false;
        }
        timeoutCount++;
        incompleteAtReset++;
        logImageStat(imageId, expected, filled, dataFrames, false, "timeout",
                now - imageStartElapsedMs);
        totalReceivedBytes += filled;
        RecordLog.w(TAG, "JPEG 图片超时 id=" + imageId
                + " idleMs=" + idleMs
                + " filled=" + filled + "/" + expected
                + " dataFrames=" + dataFrames);
        resetImage();
        return true;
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
                + " incomplete=" + incompleteAtReset
                + " timeout=" + timeoutCount
                + " dataIdMismatch=" + dataIdMismatch
                + " dataChunkOver=" + dataChunkOver
                + " jpegExpectedBytes=" + totalExpectedBytes
                + " jpegReceivedBytes=" + totalReceivedBytes;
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
