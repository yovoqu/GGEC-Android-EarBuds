package com.yovo.biz_ggec_record.internal.media;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_ggec_record.provider.lib_common.log.RecordFault;
import com.yovo.biz_ggec_record.provider.lib_common.log.RecordLog;
import com.yovo.lib_ggec_audio.record.AudioCodecProviderPort;
import com.yovo.lib_ggec_audio.record.AudioDecoder;
import com.yovo.lib_ggec_audio.record.AudioFileWriter;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * 持续媒体流：FF FF 拆帧后，Opus 逐包解码成 PCM 落盘，JPEG 校验通过后另存文件。
 * 解码器在一次开流期间只创建一次。
 * <p>
 * 媒体帧协议见 {@link PendantMediaProtocol}：.opus 只写纯 Opus(240)，不含 ts_ms。
 */
public final class PendantMediaRecorder {

    private static final String TAG = "YoRecordPendantMedia";
    private static final int OPUS_TS_BYTES = PendantMediaProtocol.OPUS_TS_BYTES;
    private static final int OPUS_PACKET_BYTES = PendantMediaProtocol.OPUS_PACKET_BYTES;
    /** 与设备侧对比时，每累计这么多帧打一次中间统计。 */
    private static final int STATS_LOG_EVERY_FRAMES = 20;
    /** HS CBR 常见单帧长度，挂件 240B 也可能是这些长度的拼接。 */
    private static final int[] OPUS_SLICE_CANDIDATES = {40, 80, 160};
    private static final long STOP_POLL_MS = 100L;
    /** 正常停流后该窗口内的在途尾帧降级为 DEBUG 日志，不计入 opusBeforeOpen。 */
    private static final long TRAILING_FRAME_GRACE_MS = 1_500L;
    /** seq 缺帧明细最多保留条数，避免日志过长。 */
    private static final int MAX_MISSING_SEQ_SAMPLES = 64;
    /** 超过该缺口视为乱序/回绕异常，不记入缺帧列表。 */
    private static final int MAX_SEQ_GAP_TO_COUNT = 64;

    /** Opus 累计字节统计，方便和设备侧 bytes=/packets= 对比。 */
    public interface OpusStatsListener {
        void onOpusStats(long opusBytes, int frames, int dropped, int seqMissing, boolean finished);
    }

    /** 一张图片落盘完成（用于 AV 调试页媒体网格实时刷新）。 */
    public interface MediaSavedListener {
        void onJpegSaved(@NonNull String absolutePath, long timestampMs, int bytes, boolean crcOk);
    }

    /** 实时流式 PCM16 单声道回调（AI 对话模式直接流式消费，无需落盘）。 */
    public interface PcmFrameListener {
        void onPcmFrame(@NonNull byte[] pcm16Mono, int sampleRateHz);
    }

    /** 实时流式 JPEG 帧回调（AI 对话模式更新内存最新图片缓存，无需落盘）。 */
    public interface JpegFrameListener {
        void onJpegFrame(@NonNull byte[] jpegBytes, long timestampMs, boolean crcOk);
    }

    /** 内存缓存的最近一张完整 JPEG 帧（含单调时钟到达时间，避免时钟漂移）。 */
    public record LatestJpegFrame(
            @NonNull byte[] jpegBytes,
            long timestampMs,
            long receivedElapsedMs,
            boolean crcOk) {
    }

    private final AudioCodecProviderPort codecs;
    private final JpegAssembler jpeg = new JpegAssembler();
    private final Handler stopHandler = new Handler(Looper.getMainLooper());
    private final Runnable stopPollTask = this::onGracefulStopPoll;
    private final ExecutorService worker = RecordFault.newSingleThreadExecutor(
            RecordFault.Domain.MEDIA, "pendant-media");
    /**
     * 通用只读音频帧异步分发器（有界丢最旧），将外部消费者与媒体主轨线程彻底隔离，
     * 确保外部回调耗时、背压或异常绝不影响 AV 解码与落盘。
     */
    private final AtomicLong audioTapDropped = new AtomicLong();
    private final AtomicLong imageTapDropped = new AtomicLong();
    private final ExecutorService mediaTapAudioExecutor = RecordFault.newBoundedExecutor(
            RecordFault.Domain.AUDIO,
            1, 1, 0L,
            new ArrayBlockingQueue<>(32),
            "pendant-media-tap-audio",
            (r, e) -> {
                if (!e.isShutdown()) {
                    e.getQueue().poll();
                    long dropped = audioTapDropped.incrementAndGet();
                    if (dropped == 1 || (dropped % 50) == 0) {
                        RecordLog.w(TAG, "mediaTapAudio dropped oldest frame totalDropped=" + dropped);
                    }
                    e.execute(r);
                }
            });
    /**
     * 通用只读图片帧异步分发器（只保留最新 2 帧），避免外部消费者阻塞媒体主轨。
     */
    private final ExecutorService mediaTapImageExecutor = RecordFault.newBoundedExecutor(
            RecordFault.Domain.MEDIA,
            1, 1, 0L,
            new ArrayBlockingQueue<>(2),
            "pendant-media-tap-image",
            (r, e) -> {
                if (!e.isShutdown()) {
                    e.getQueue().poll();
                    long dropped = imageTapDropped.incrementAndGet();
                    if (dropped == 1 || (dropped % 10) == 0) {
                        RecordLog.w(TAG, "mediaTapImage dropped oldest frame totalDropped=" + dropped);
                    }
                    e.execute(r);
                }
            });
    /** JPEG 图片超时定时器：START/DATA 后 10s 无 DATA/END → 到 worker 线程判超时。 */
    private final Runnable jpegTimeoutTask = () -> submitWorker(this::checkJpegTimeout);

    private volatile boolean released;
    @Nullable
    private AudioDecoder decoder;
    @Nullable
    private AudioFileWriter writer;
    @Nullable
    private File pcmFile;
    @Nullable
    private BufferedOutputStream opusOut;
    private long opusBytes;
    private int imageIndex;
    /** 本次会话是否已开流（含收尾）；用于避免二次 close 打出 packets=0。 */
    private volatile boolean sessionActive;
    /** 上一次正常关闭会话的时间（elapsedRealtime ms），用于收敛停流后短时在途尾帧日志级别。 */
    private volatile long lastClosedElapsedMs;
    /** 会话内收到的 Opus 帧总数（含未开盘/丢弃），对齐设备 packets=。 */
    private volatile int rxPackets;
    /** 最近一次会话内 Opus 收包时间；停流静默只看音频，不等待 JPEG。 */
    private volatile long lastOpusRxElapsedMs;
    /** 会话内按 240B/包估算的收包字节，对齐设备 bytes=。 */
    private volatile long rxBytes;
    private volatile boolean gracefulStopping;
    private long stopQuietMs;
    private long stopRequestedElapsedMs;
    private long stopMinElapsedMs;
    private long stopMaxElapsedMs;
    private boolean quietArmed;
    private long quietArmedElapsedMs;
    @Nullable
    private Supplier<List<MediaFrame>> gracefulStopFlusher;
    @Nullable
    private Runnable gracefulStopCallback;
    /** 本会话已探测到的 CBR 切片字节数（40/80/160）；0 表示未锁定或单包直解。 */
    private int detectedOpusSliceBytes;
    /** 成功抽出 240B 并落 .opus 的帧数。 */
    private int opusFrames;
    private int opusDropped;
    private int opusBeforeOpen;
    private int decodeOk;
    private int decodeFail;
    private long pcmBytes;
    /** 会话内收到的 JPEG 媒体帧数（含 start/data/end）。 */
    private int jpegRxFrames;
    /** 会话内成功拼完并落盘的图片张数。 */
    private int jpegSavedImages;
    private int jpegDataLogCount;
    /** 音频 / 图片各自独立的 seq 缺帧统计（两者 seq 是独立计数器，不能混算）。 */
    private final SeqStats audioSeq = new SeqStats();
    private final SeqStats imageSeq = new SeqStats();
    /** 当前统计中的图片 id（挂件固件每张新图片都会从 seq=0 重新计数，换图/START 时必须同步重置）。 */
    private int imageSeqImageId = -1;

    private static final class SeqStats {
        int last = -1;
        int missing;
        int reorder;
        final ArrayList<Integer> samples = new ArrayList<>();

        void reset() {
            last = -1;
            missing = 0;
            reorder = 0;
            samples.clear();
        }
    }
    @Nullable
    private OpusStatsListener statsListener;
    @Nullable
    private MediaSavedListener mediaSavedListener;
    @Nullable
    private volatile PcmFrameListener pcmFrameListener;
    @Nullable
    private volatile JpegFrameListener jpegFrameListener;
    @Nullable
    private volatile LatestJpegFrame latestJpegFrame;
    private volatile boolean streamOnly;

    public PendantMediaRecorder(@NonNull AudioCodecProviderPort codecs) {
        this.codecs = codecs;
    }

    public void setOpusStatsListener(@Nullable OpusStatsListener listener) {
        this.statsListener = listener;
    }

    public void setMediaSavedListener(@Nullable MediaSavedListener listener) {
        this.mediaSavedListener = listener;
    }

    public void setPcmFrameListener(@Nullable PcmFrameListener listener) {
        this.pcmFrameListener = listener;
    }

    public void setJpegFrameListener(@Nullable JpegFrameListener listener) {
        this.jpegFrameListener = listener;
    }

    /** 最近一张拼装完成的 JPEG 帧（内存缓存，不依赖落盘）；无缓存返回 null。 */
    @Nullable
    public LatestJpegFrame latestJpegFrame() {
        return latestJpegFrame;
    }

    public boolean isStreamOnly() {
        return streamOnly;
    }

    public boolean isSessionActive() {
        return sessionActive;
    }

    public int rxPacketCount() {
        return rxPackets;
    }

    /** @return elapsedRealtime ms；0 表示本会话尚未收到 Opus。 */
    public long lastOpusRxElapsedRealtime() {
        return lastOpusRxElapsedMs;
    }

    public void start(@NonNull File pcmFile) {
        submitWorker(() -> openLocked(pcmFile));
    }

    /**
     * 纯流式模式（AI 对话期间使用）：只做 Opus 解码与 JPEG 内存最新帧缓存，不写任何本地文件。
     */
    public void startStreamOnly() {
        submitWorker(this::openStreamOnlyLocked);
    }

    /** 共享 Notify 通道已拆出的媒体帧，直接投递解码。 */
    public void feedFrames(@NonNull List<MediaFrame> parsed) {
        if (parsed.isEmpty() || released) {
            return;
        }
        List<MediaFrame> copy = List.copyOf(parsed);
        submitWorker(() -> ingestFrames(copy));
    }

    /**
     * AVStop 后静默收尾：关盘与收包走同一 worker 队列，避免末包与 close 竞态。
     * 须满足最短等待 + 两轮静默确认，或达到最长等待。
     */
    public void stopGracefully(long quietMs, long minMs, long maxMs) {
        stopGracefully(quietMs, minMs, maxMs, null, null);
    }

    /**
     * 静默收尾（支持关盘前冲刷 demuxer 残留尾帧与关盘完成通知）。
     */
    public void stopGracefully(long quietMs, long minMs, long maxMs,
                               @Nullable Supplier<List<MediaFrame>> pendingFrameFlusher,
                               @Nullable Runnable onClosed) {
        submitWorker(() -> beginGracefulStopLocked(
                quietMs, minMs, maxMs, pendingFrameFlusher, onClosed));
    }

    /** 断开/立即结束：取消静默收尾并马上关盘。 */
    public void stop() {
        stopHandler.removeCallbacks(stopPollTask);
        submitWorker(() -> {
            gracefulStopping = false;
            gracefulStopFlusher = null;
            gracefulStopCallback = null;
            closeLocked();
        });
    }

    /** 彻底释放所有后台执行器与监听器，仅在客户端 close 时调用。 */
    public void release() {
        if (released) {
            return;
        }
        released = true;
        stopHandler.removeCallbacks(stopPollTask);
        stopHandler.removeCallbacks(jpegTimeoutTask);
        statsListener = null;
        mediaSavedListener = null;
        pcmFrameListener = null;
        jpegFrameListener = null;
        latestJpegFrame = null;
        try {
            worker.execute(() -> {
                gracefulStopping = false;
                gracefulStopFlusher = null;
                gracefulStopCallback = null;
                closeLocked();
            });
        } catch (RuntimeException ignored) {
            // executor already terminated
        }
        worker.shutdown();
        mediaTapAudioExecutor.shutdownNow();
        mediaTapImageExecutor.shutdownNow();
    }

    private void submitWorker(@NonNull Runnable task) {
        if (released || worker.isShutdown()) {
            return;
        }
        try {
            worker.execute(task);
        } catch (RuntimeException ignored) {
            // shutdown race
        }
    }

    private void beginGracefulStopLocked(long quietMs, long minMs, long maxMs,
                                         @Nullable Supplier<List<MediaFrame>> pendingFrameFlusher,
                                         @Nullable Runnable onClosed) {
        if (!sessionActive) {
            if (onClosed != null) {
                try {
                    onClosed.run();
                } catch (RuntimeException e) {
                    RecordLog.w(TAG, "gracefulStop onClosed callback failed: " + e.getMessage());
                }
            }
            return;
        }
        long now = SystemClock.elapsedRealtime();
        stopQuietMs = Math.max(quietMs, STOP_POLL_MS);
        stopRequestedElapsedMs = now;
        stopMinElapsedMs = now + Math.max(0L, minMs);
        stopMaxElapsedMs = now + Math.max(minMs, maxMs);
        quietArmed = false;
        quietArmedElapsedMs = 0L;
        gracefulStopFlusher = pendingFrameFlusher;
        gracefulStopCallback = onClosed;
        gracefulStopping = true;
        RecordLog.i(TAG, "开始静默收尾 quietMs=" + stopQuietMs
                + " minMs=" + minMs
                + " maxMs=" + maxMs
                + " rxPackets=" + rxPackets);
        stopHandler.removeCallbacks(stopPollTask);
        stopHandler.postDelayed(stopPollTask, STOP_POLL_MS);
    }

    private void onGracefulStopPoll() {
        submitWorker(this::pollGracefulStopLocked);
    }

    private void pollGracefulStopLocked() {
        if (!sessionActive || !gracefulStopping) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        // 静默只盯 Opus：JPEG 未完成图关盘时直接丢弃，不能拖住收尾。
        long lastRx = lastOpusRxElapsedMs;
        long quietBase = Math.max(stopRequestedElapsedMs, lastRx);
        long quietFor = now - quietBase;
        boolean minDone = now >= stopMinElapsedMs;
        boolean quiet = quietFor >= stopQuietMs;
        boolean timedOut = now >= stopMaxElapsedMs;
        if (timedOut) {
            flushPendingBeforeCloseLocked();
            RecordLog.i(TAG, "静默收尾超时关盘 quietForMs=" + quietFor
                    + " rxPackets=" + rxPackets);
            gracefulStopping = false;
            closeLocked();
            return;
        }
        if (minDone && quiet) {
            if (!quietArmed) {
                quietArmed = true;
                quietArmedElapsedMs = now;
                RecordLog.i(TAG, "音频静默达标，再确认 " + stopQuietMs + "ms"
                        + " rxPackets=" + rxPackets);
            } else if (lastRx > quietArmedElapsedMs) {
                quietArmed = false;
                RecordLog.i(TAG, "确认期又收到音频，重新静默 rxPackets=" + rxPackets);
            } else if ((now - quietArmedElapsedMs) >= stopQuietMs) {
                flushPendingBeforeCloseLocked();
                RecordLog.i(TAG, "音频静默确认完成，关盘（未完成 JPEG 将丢弃）"
                        + " rxPackets=" + rxPackets);
                gracefulStopping = false;
                closeLocked();
                return;
            }
        } else {
            quietArmed = false;
        }
        stopHandler.postDelayed(stopPollTask, STOP_POLL_MS);
    }

    private void flushPendingBeforeCloseLocked() {
        Supplier<List<MediaFrame>> flusher = gracefulStopFlusher;
        gracefulStopFlusher = null;
        if (flusher == null) {
            return;
        }
        try {
            List<MediaFrame> pending = flusher.get();
            if (pending != null && !pending.isEmpty()) {
                ingestFrames(pending);
            }
        } catch (RuntimeException e) {
            RecordLog.w(TAG, "flushPendingBeforeClose failed: " + e.getMessage());
        }
    }

    private void openLocked(@NonNull File file) {
        // 仅结束上一会话；空闲 close 不再打「结束 packets=0」。
        closeLocked();
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            RecordLog.w(TAG, "无法创建目录 " + parent.getAbsolutePath());
            return;
        }
        // 先标记会话开始并清零，再开解码器，保证开盘前后的收包都计入 rxPackets。
        resetSessionCounters();
        streamOnly = false;
        sessionActive = true;
        try {
            decoder = codecs.createDecoder();
            writer = codecs.createPcmFileWriter(file);
        } catch (RuntimeException e) {
            RecordLog.w(TAG, "打开解码/落盘失败: " + e.getMessage());
            decoder = null;
            writer = null;
            // 会话仍保持 active，后续帧计入 beforeOpen/rx，直到 stop 打出总量。
            RecordLog.i(TAG, "Opus 统计开始(仅收包) packetBytes=由帧头len决定");
            return;
        }
        pcmFile = file;
        openOpusFile(file);
        jpeg.reset();
        imageIndex = 0;
        RecordLog.i(TAG, "PCM 文件 " + file.getAbsolutePath());
        RecordLog.i(TAG, "Opus 统计开始 packetBytes=由帧头len决定");
    }

    private void openStreamOnlyLocked() {
        closeLocked();
        resetSessionCounters();
        streamOnly = true;
        sessionActive = true;
        pcmFile = null;
        writer = null;
        opusOut = null;
        try {
            decoder = codecs.createDecoder();
        } catch (RuntimeException e) {
            RecordLog.w(TAG, "打开流式 Opus 解码失败: " + e.getMessage());
            decoder = null;
            return;
        }
        jpeg.reset();
        imageIndex = 0;
        RecordLog.i(TAG, "Opus 流式模式开始（不落盘）");
    }

    private void ingestFrames(@NonNull List<MediaFrame> parsed) {
        if (parsed.isEmpty()) {
            return;
        }
        // 收尾期间仍在收在途尾包 → 仅重置静默确认轮次，继续落盘并由 stopPollTask 按静默或最长等待正常关盘；
        // 绝不撤销 gracefulStopping，避免 AVStop / Hall 关盖后的在途尾包导致会话永不关闭。
        if (gracefulStopping && quietArmed) {
            quietArmed = false;
        }
        if (decoder == null || (!streamOnly && writer == null)) {
            long closedAt = lastClosedElapsedMs;
            long nowElapsed = SystemClock.elapsedRealtime();
            boolean recentlyClosed = !sessionActive
                    && closedAt > 0L
                    && (nowElapsed - closedAt) <= TRAILING_FRAME_GRACE_MS;
            int audio = 0;
            int jpegCount = 0;
            for (MediaFrame frame : parsed) {
                noteMediaSeq(frame);
                if (frame.type == MediaFrame.TYPE_OPUS) {
                    audio++;
                    noteRxPacket(Math.max(0, frame.payload.length - OPUS_TS_BYTES));
                } else if (frame.type == MediaFrame.TYPE_JPEG) {
                    jpegCount++;
                    noteJpegFrame();
                }
            }
            if (audio > 0 || jpegCount > 0) {
                if (recentlyClosed) {
                    RecordLog.d(TAG, "忽略停流后在途尾帧 count=" + parsed.size()
                            + " opus=" + audio
                            + " jpeg=" + jpegCount
                            + " sinceCloseMs=" + (nowElapsed - closedAt));
                    return;
                }
                opusBeforeOpen += audio;
                RecordLog.w(TAG, "收到媒体帧但未开流，丢弃 count=" + parsed.size()
                        + " opus=" + audio
                        + " jpeg=" + jpegCount
                        + " beforeOpen=" + opusBeforeOpen
                        + " rxPackets=" + rxPackets
                        + " jpegRxFrames=" + jpegRxFrames
                        + " sessionActive=" + sessionActive);
            }
            return;
        }
        for (MediaFrame frame : parsed) {
            // seq 由音频/图片各自独立计数，这里按 type 分别做缺帧统计。
            noteMediaSeq(frame);
            if (frame.type == MediaFrame.TYPE_OPUS) {
                writeOpus(frame);
            } else if (frame.type == MediaFrame.TYPE_JPEG) {
                // payload 长度 = 帧头 [6-7] len；flags 区分 start/data/end。
                noteJpegFrame();
                logJpegFrame(frame);
                JpegAssembler.JpegImage image = jpeg.feed(frame);
                if (image != null) {
                    saveJpeg(image);
                }
                armJpegTimeout();
            } else {
                RecordLog.w(TAG, "未知媒体类型 type=" + frame.type
                        + " seq=" + frame.seq + " payload=" + frame.payload.length);
            }
        }
    }

    /**
     * 按本类型独立 seq（u8 回绕）统计缺帧：音频、图片各用一条计数器，互不比较。
     * <p>JPEG 图片在设备侧按「每张图独立从 seq=0 起算」，因此在 {@link PendantMediaProtocol#FLAG_START}
     * 或图片 id 切换时重置图片 seq 基准，避免跨图误报缺帧/乱序。</p>
     */
    private void noteMediaSeq(@NonNull MediaFrame frame) {
        if (!sessionActive) {
            return;
        }
        int type = frame.type;
        int seq = frame.seq & 0xFF;
        SeqStats stats;
        String label;
        if (type == MediaFrame.TYPE_OPUS) {
            stats = audioSeq;
            label = "音频";
        } else if (type == MediaFrame.TYPE_JPEG) {
            stats = imageSeq;
            label = "图片";
            if (frame.flags == PendantMediaProtocol.FLAG_START || frame.id != imageSeqImageId) {
                imageSeqImageId = frame.id;
                stats.last = seq;
                return;
            }
        } else {
            return;
        }
        if (stats.last < 0) {
            stats.last = seq;
            return;
        }
        if (seq == stats.last) {
            return;
        }
        int expect = (stats.last + 1) & 0xFF;
        if (seq == expect) {
            stats.last = seq;
            return;
        }
        int miss = (seq - expect) & 0xFF;
        if (miss == 0 || miss > MAX_SEQ_GAP_TO_COUNT) {
            stats.reorder++;
            RecordLog.w(TAG, label + " seq 异常/乱序 seq=" + seq
                    + " last=" + stats.last
                    + " expect=" + expect
                    + " gap=" + miss
                    + " reorder=" + stats.reorder);
            stats.last = seq;
            return;
        }
        stats.missing += miss;
        for (int i = 0; i < miss; i++) {
            int lost = (expect + i) & 0xFF;
            if (stats.samples.size() < MAX_MISSING_SEQ_SAMPLES) {
                stats.samples.add(lost);
            }
        }
        RecordLog.w(TAG, label + " seq 缺帧 expect=" + expect
                + " got=" + seq
                + " miss=" + miss
                + " missingTotal=" + stats.missing
                + " lostSeq=[" + formatSeqRange(expect, miss) + "]");
        stats.last = seq;
    }

    @NonNull
    private static String formatSeqRange(int start, int miss) {
        if (miss <= 1) {
            return String.valueOf(start & 0xFF);
        }
        int end = (start + miss - 1) & 0xFF;
        return (start & 0xFF) + ".." + end;
    }

    private void noteRxPacket(int opusBytes) {
        if (!sessionActive) {
            return;
        }
        rxPackets++;
        rxBytes += Math.max(0, opusBytes);
        lastOpusRxElapsedMs = SystemClock.elapsedRealtime();
    }

    private void noteJpegFrame() {
        if (!sessionActive) {
            return;
        }
        jpegRxFrames++;
    }

    private void writeOpus(@NonNull MediaFrame frame) {
        byte[] opus = extractOpus(frame.payload);
        if (opus == null) {
            noteRxPacket(frame.payload.length);
            opusDropped++;
            RecordLog.w(TAG, "音频帧无法取出 240 字节 Opus payload=" + frame.payload.length
                    + " dropped=" + opusDropped
                    + " rxPackets=" + rxPackets);
            return;
        }
        noteRxPacket(opus.length);
        opusFrames++;
        logFrameCheck(frame, opus.length);
        writeOpusFile(opus);
        if (opusFrames == 1 || (opusFrames % STATS_LOG_EVERY_FRAMES) == 0) {
            emitOpusStats(false);
        }
        AudioDecoder current = decoder;
        AudioFileWriter sink = writer;
        if (current == null || (!streamOnly && sink == null)) {
            return;
        }
        int expectedOpusLen = Math.max(opus.length, frame.expectedPayloadLen - OPUS_TS_BYTES);
        byte[] pcm = decodeOpus(current, opus, expectedOpusLen);
        if (pcm == null || pcm.length == 0) {
            decodeFail++;
            if (decodeFail <= 5 || (decodeFail % 50) == 0) {
                RecordLog.w(TAG, "Opus 解码失败 count=" + decodeFail
                        + " opusLen=" + opus.length
                        + " payloadLen=" + frame.payload.length
                        + " seq=" + frame.seq);
            }
            return;
        }
        decodeOk++;
        if (sink != null) {
            sink.writePcm(pcm);
        }
        pcmBytes += pcm.length;
        PcmFrameListener pcmListener = pcmFrameListener;
        if (pcmListener != null && !released && !mediaTapAudioExecutor.isShutdown()) {
            byte[] mono = stereoToMonoPcm16(pcm);
            if (mono.length > 0) {
                try {
                    mediaTapAudioExecutor.execute(() -> {
                        try {
                            pcmListener.onPcmFrame(mono, 16_000);
                        } catch (RuntimeException e) {
                            RecordLog.w(TAG, "PCM tap listener failed: " + e.getMessage());
                        }
                    });
                } catch (RuntimeException ignored) {
                    // executor shut down during release
                }
            }
        }
        if (decodeOk == 1 || (decodeOk % 50) == 0) {
            RecordLog.i(TAG, (streamOnly ? "PCM 流式解码" : "PCM 写入")
                    + " ok=" + decodeOk
                    + " fail=" + decodeFail
                    + " pcmBytes=" + pcmBytes
                    + " lastPcm=" + pcm.length);
        }
    }

    /** 16-bit 小端立体声 PCM 下混为单声道（供 AI 语音上行管线消费）。 */
    @NonNull
    static byte[] stereoToMonoPcm16(@NonNull byte[] stereo) {
        int frames = stereo.length / 4;
        if (frames <= 0) {
            return new byte[0];
        }
        byte[] mono = new byte[frames * 2];
        for (int i = 0; i < frames; i++) {
            int o = i * 4;
            int left = (short) ((stereo[o] & 0xFF) | (stereo[o + 1] << 8));
            int right = (short) ((stereo[o + 2] & 0xFF) | (stereo[o + 3] << 8));
            int avg = (left + right) >> 1;
            int mo = i * 2;
            mono[mo] = (byte) (avg & 0xFF);
            mono[mo + 1] = (byte) ((avg >> 8) & 0xFF);
        }
        return mono;
    }

    /**
     * 音频 payload（ts_ms(8) + Opus(opusLen)）→ Opus 字节。
     *
     * <p>Opus 长度以协议帧头 [6-7] 的 len 为准（可能不是固定的 240，例如 225），
     * 它不含 8 字节 ts；整段协议 = 8 帧头 + 8 ts + opus。</p>
     */
    @Nullable
    private static byte[] extractOpus(@NonNull byte[] payload) {
        if (payload.length <= OPUS_TS_BYTES) {
            return null;
        }
        return Arrays.copyOfRange(payload, OPUS_TS_BYTES, payload.length);
    }

    private void logFrameCheck(@NonNull MediaFrame frame, int opusLen) {
        boolean badOpus = opusLen <= 0;
        boolean badId = frame.id != 0;
        boolean badFlags = frame.flags != MediaFrame.FLAG_DATA
                && frame.flags != MediaFrame.FLAG_START
                && frame.flags != MediaFrame.FLAG_END;
        if (opusFrames > 3 && !badOpus && !badId && !badFlags) {
            return;
        }
        StringBuilder reason = new StringBuilder();
        if (badOpus) {
            reason.append(" opus长度非法");
        }
        if (badId) {
            reason.append(" id应为0");
        }
        if (badFlags) {
            reason.append(" flags非法");
        }
        String level = reason.length() == 0 ? "ok" : "异常" + reason;
        RecordLog.w(TAG, "音频帧检查 " + level
                + " seq=" + frame.seq
                + " id=" + frame.id
                + " flags=0x" + Integer.toHexString(frame.flags)
                + " payload=" + frame.payload.length
                + " opus=" + opusLen
                + " head=" + hex(frame.payload, 16));
    }

    @NonNull
    private static String hex(@NonNull byte[] bytes, int count) {
        int n = Math.min(count, bytes.length);
        StringBuilder sb = new StringBuilder(n * 3);
        for (int i = 0; i < n; i++) {
            if (i > 0) {
                sb.append(' ');
            }
            int v = bytes[i] & 0xFF;
            if (v < 0x10) {
                sb.append('0');
            }
            sb.append(Integer.toHexString(v).toUpperCase());
        }
        return sb.toString();
    }

    @Nullable
    byte[] decodeOpus(@NonNull AudioDecoder liveDecoder, @NonNull byte[] opus) {
        return decodeOpus(liveDecoder, opus, opus.length);
    }

    @Nullable
    byte[] decodeOpus(@NonNull AudioDecoder liveDecoder, @NonNull byte[] opus, int expectedOpusLen) {
        if (opus.length == 0) {
            return null;
        }
        int lockedSlice = detectedOpusSliceBytes;
        if (lockedSlice > 0 && opus.length >= lockedSlice) {
            byte[] sliced = decodeSlicePrefix(liveDecoder, opus, lockedSlice);
            if (sliced != null && sliced.length > 0) {
                return sliced;
            }
            detectedOpusSliceBytes = 0;
        }
        byte[] pcm = liveDecoder.decode(opus);
        if (pcm != null && pcm.length > 0) {
            return pcm;
        }
        // BLE ATT MTU=251 截断 32kbps 60ms Code-3 CBR 3 帧包（240B -> 232B）时，
        // 尾补零还原至帧头声明长度（240B）可恢复 RFC 6716 M=3 对齐，避免 100% OPUS_INVALID_PACKET。
        if (expectedOpusLen > opus.length && expectedOpusLen <= OPUS_PACKET_BYTES) {
            byte[] padded = Arrays.copyOf(opus, expectedOpusLen);
            byte[] recovered = liveDecoder.decode(padded);
            if (recovered != null && recovered.length > 0) {
                return recovered;
            }
        }
        // 使用临时探针解码器探测 CBR 切片尺寸，绝不用失败的切片猜测污染 liveDecoder 状态。
        int detected = probeOpusSliceSize(opus);
        if (detected > 0) {
            detectedOpusSliceBytes = detected;
            int fullSlices = opus.length / detected;
            byte[] sliced = decodeSlicePrefix(liveDecoder, opus, detected);
            if (sliced != null && sliced.length > 0) {
                RecordLog.i(TAG, "Opus 按 " + detected + "B 切片解码成功 packets=" + fullSlices
                        + " tailBytes=" + (opus.length - fullSlices * detected));
                return sliced;
            }
        }
        return null;
    }

    private int probeOpusSliceSize(@NonNull byte[] opus) {
        for (int slice : OPUS_SLICE_CANDIDATES) {
            int fullSlices = opus.length / slice;
            if (fullSlices <= 0) {
                continue;
            }
            // 对截断负载（非整除）要求至少包含 2 个完整切片，避免把截断单包误判为大尺寸切片。
            if (opus.length % slice != 0 && fullSlices < 2) {
                continue;
            }
            if (verifySliceCandidate(opus, slice, fullSlices)) {
                return slice;
            }
        }
        return 0;
    }

    private boolean verifySliceCandidate(@NonNull byte[] opus, int slice, int fullSlices) {
        AudioDecoder probe;
        try {
            probe = codecs.createDecoder();
        } catch (RuntimeException e) {
            return false;
        }
        try {
            for (int i = 0; i < fullSlices; i++) {
                int offset = i * slice;
                byte[] part = probe.decode(Arrays.copyOfRange(opus, offset, offset + slice));
                if (part == null || part.length == 0) {
                    return false;
                }
            }
            return true;
        } catch (RuntimeException e) {
            return false;
        } finally {
            try {
                probe.release();
            } catch (RuntimeException ignored) {
                // ignore probe release errors
            }
        }
    }

    @Nullable
    private static byte[] decodeSlicePrefix(@NonNull AudioDecoder decoder, @NonNull byte[] opus, int slice) {
        int fullSlices = opus.length / slice;
        if (fullSlices <= 0) {
            return null;
        }
        ByteArrayOutputStream merged = new ByteArrayOutputStream(fullSlices * 640);
        for (int i = 0; i < fullSlices; i++) {
            int offset = i * slice;
            byte[] part = decoder.decode(Arrays.copyOfRange(opus, offset, offset + slice));
            if (part == null || part.length == 0) {
                return merged.size() > 0 ? merged.toByteArray() : null;
            }
            merged.write(part, 0, part.length);
        }
        return merged.size() > 0 ? merged.toByteArray() : null;
    }

    private void openOpusFile(@NonNull File pcm) {
        File opusFile = sibling(pcm, ".opus");
        try {
            opusOut = new BufferedOutputStream(new FileOutputStream(opusFile));
            opusBytes = 0L;
            RecordLog.i(TAG, "Opus 文件 " + opusFile.getAbsolutePath());
        } catch (IOException e) {
            opusOut = null;
            RecordLog.w(TAG, "Opus 打开失败 " + opusFile.getAbsolutePath());
        }
    }

    private void writeOpusFile(@NonNull byte[] opus) {
        BufferedOutputStream out = opusOut;
        if (out == null || opus.length == 0) {
            return;
        }
        try {
            out.write(opus);
            opusBytes += opus.length;
        } catch (IOException e) {
            RecordLog.w(TAG, "Opus 写入失败");
            opusOut = null;
        }
    }

    private void closeOpusFile() {
        BufferedOutputStream out = opusOut;
        opusOut = null;
        if (out == null) {
            return;
        }
        try {
            out.flush();
            out.close();
        } catch (IOException e) {
            RecordLog.w(TAG, "Opus 关闭失败");
        }
        RecordLog.i(TAG, "Opus 文件关闭 packets=" + rxPackets
                + " bytes=" + rxBytes
                + " written=" + opusFrames
                + " writtenBytes=" + opusBytes);
    }

    @NonNull
    private static File sibling(@NonNull File pcm, @NonNull String extension) {
        File parent = pcm.getParentFile();
        String name = pcm.getName();
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        return new File(parent, stem + extension);
    }

    /** 每收到一帧 JPEG（START/DATA）重新武装 10s 超时。 */
    private void armJpegTimeout() {
        stopHandler.removeCallbacks(jpegTimeoutTask);
        stopHandler.postDelayed(jpegTimeoutTask, JpegAssembler.IMAGE_TIMEOUT_MS);
    }

    private void checkJpegTimeout() {
        jpeg.checkTimeout();
    }

    private void logJpegFrame(@NonNull MediaFrame frame) {        boolean important = frame.flags == MediaFrame.FLAG_START
                || frame.flags == MediaFrame.FLAG_END;
        if (frame.flags == MediaFrame.FLAG_START) {
            jpegDataLogCount = 0;
        } else if (frame.flags == MediaFrame.FLAG_DATA) {
            jpegDataLogCount++;
        }
        if (!important && jpegDataLogCount > 2 && (jpegDataLogCount % 20) != 0) {
            return;
        }
        RecordLog.i(TAG, "RX JPEG flags=" + PendantMediaProtocol.flagsName(frame.flags)
                + " seq=" + frame.seq
                + " id=" + frame.id
                + " len=" + frame.payload.length
                + " (len=帧头[6-7])");
    }

    private void saveJpeg(@NonNull JpegAssembler.JpegImage image) {
        byte[] bytes = image.jpeg();
        if (bytes.length > 0 && image.crcOk()) {
            latestJpegFrame = new LatestJpegFrame(
                    bytes.clone(), image.timestampMs(), SystemClock.elapsedRealtime(), true);
        }
        JpegFrameListener frameListener = jpegFrameListener;
        if (frameListener != null && bytes.length > 0 && !released && !mediaTapImageExecutor.isShutdown()) {
            byte[] tapCopy = bytes.clone();
            long ts = image.timestampMs();
            boolean crcOk = image.crcOk();
            try {
                mediaTapImageExecutor.execute(() -> {
                    try {
                        frameListener.onJpegFrame(tapCopy, ts, crcOk);
                    } catch (RuntimeException e) {
                        RecordLog.w(TAG, "JPEG tap listener failed: " + e.getMessage());
                    }
                });
            } catch (RuntimeException ignored) {
                // executor shut down during release
            }
        }
        File audio = pcmFile;
        if (streamOnly || audio == null) {
            jpegSavedImages++;
            RecordLog.i(TAG, "JPEG 流式帧已缓存 ts=" + image.timestampMs()
                    + " bytes=" + bytes.length
                    + " crcOk=" + image.crcOk()
                    + " count=" + jpegSavedImages);
            return;
        }
        String suffix = image.crcOk()
                ? "_img_" + imageIndex + ".jpg"
                : "_img_" + imageIndex + "_crcfail.jpg";
        File out = sibling(audio, suffix);
        imageIndex++;
        try (FileOutputStream stream = new FileOutputStream(out)) {
            stream.write(image.jpeg());
        } catch (IOException e) {
            RecordLog.w(TAG, "JPEG 写入失败 " + out.getAbsolutePath());
            return;
        }
        jpegSavedImages++;
        RecordLog.i(TAG, "JPEG 已保存 ts=" + image.timestampMs()
                + " bytes=" + image.jpeg().length
                + " crcOk=" + image.crcOk()
                + " saved=" + jpegSavedImages
                + " file=" + out.getAbsolutePath());
        MediaSavedListener savedListener = mediaSavedListener;
        if (savedListener != null) {
            savedListener.onJpegSaved(out.getAbsolutePath(), image.timestampMs(),
                    image.jpeg().length, image.crcOk());
        }
    }

    private void closeLocked() {
        stopHandler.removeCallbacks(stopPollTask);
        stopHandler.removeCallbacks(jpegTimeoutTask);
        gracefulStopping = false;
        gracefulStopFlusher = null;
        Runnable onClosed = gracefulStopCallback;
        gracefulStopCallback = null;
        AudioFileWriter sink = writer;
        AudioDecoder current = decoder;
        boolean hadSession = sessionActive;
        writer = null;
        decoder = null;
        streamOnly = false;
        latestJpegFrame = null;
        closeOpusFile();
        if (sink != null) {
            sink.close();
            long stereoDurationMs = pcmBytes * 1000L / (16_000L * 2 * 2);
            RecordLog.i(TAG, "PCM 结束 packets=" + rxPackets
                    + " bytes=" + sink.getFileSizeBytes()
                    + " durationMs=" + stereoDurationMs
                    + " format=16kHz/2ch/16bit"
                    + " written=" + opusFrames
                    + " decodeOk=" + decodeOk
                    + " decodeFail=" + decodeFail
                    + " pcmBytes=" + pcmBytes);
        }
        if (current != null) {
            current.release();
        }
        // 停流时未完成 JPEG 直接丢弃，不等待 END。
        jpeg.discardIncompleteAndKeepStats();
        // 只在真正结束过一次会话时打总量；重复 stop / start 前的空 close 不再刷 packets=0。
        if (hadSession) {
            lastClosedElapsedMs = SystemClock.elapsedRealtime();
            emitOpusStats(true);
            emitSessionMediaSummary();
            sessionActive = false;
            resetSessionCounters();
        }
        jpeg.reset();
        if (onClosed != null) {
            try {
                onClosed.run();
            } catch (RuntimeException e) {
                RecordLog.w(TAG, "gracefulStop onClosed callback failed: " + e.getMessage());
            }
        }
    }

    private void resetSessionCounters() {
        rxPackets = 0;
        rxBytes = 0L;
        lastOpusRxElapsedMs = 0L;
        opusFrames = 0;
        opusDropped = 0;
        opusBeforeOpen = 0;
        decodeOk = 0;
        decodeFail = 0;
        pcmBytes = 0L;
        opusBytes = 0L;
        jpegRxFrames = 0;
        jpegSavedImages = 0;
        jpegDataLogCount = 0;
        detectedOpusSliceBytes = 0;
        audioSeq.reset();
        imageSeq.reset();
        imageSeqImageId = -1;
    }

    private void emitOpusStats(boolean finished) {
        // packets/bytes = 会话收包总量（对齐设备 CAP）；written = 实际落盘帧。
        int packets = rxPackets;
        long bytes = rxBytes;
        int written = opusFrames;
        int dropped = opusDropped;
        int beforeOpen = opusBeforeOpen;
        int missing = audioSeq.missing;
        String stage = finished ? "结束" : "进行中";
        RecordLog.i(TAG, "Opus 统计 " + stage
                + " packets=" + packets
                + " bytes=" + bytes
                + " frames=" + packets
                + " written=" + written
                + " writtenBytes=" + opusBytes
                + " packetBytes=由帧头len决定"
                + " dropped=" + dropped
                + " beforeOpen=" + beforeOpen
                + " audioSeqMissing=" + missing
                + " decodeOk=" + decodeOk
                + " decodeFail=" + decodeFail);
        OpusStatsListener listener = statsListener;
        if (listener != null) {
            listener.onOpusStats(bytes, packets, dropped, missing, finished);
        }
    }

    /** 关流最终汇总：音频帧 / 图片帧 / 落盘图片张数 / 分类型 seq 缺帧。 */
    private void emitSessionMediaSummary() {
        RecordLog.i(TAG, "媒体统计 结束"
                + " audioFrames=" + rxPackets
                + " jpegFrames=" + jpegRxFrames
                + " jpegImages=" + jpegSavedImages
                + " opusWritten=" + opusFrames
                + " opusBytes=" + rxBytes
                + " audioSeqMissing=" + audioSeq.missing
                + " audioSeqReorder=" + audioSeq.reorder
                + " audioSeqMissingSamples=" + formatMissingSeqSamples(audioSeq)
                + " jpegSeqMissing=" + imageSeq.missing
                + " jpegSeqReorder=" + imageSeq.reorder
                + " jpegSeqMissingSamples=" + formatMissingSeqSamples(imageSeq)
                + " | " + jpeg.summary());
    }

    @NonNull
    private String formatMissingSeqSamples(@NonNull SeqStats stats) {
        if (stats.samples.isEmpty()) {
            return "[]";
        }
        StringBuilder sb = new StringBuilder(stats.samples.size() * 4 + 8);
        sb.append('[');
        for (int i = 0; i < stats.samples.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(stats.samples.get(i));
        }
        if (stats.missing > stats.samples.size()) {
            sb.append(",...(+").append(stats.missing - stats.samples.size()).append(')');
        }
        sb.append(']');
        return sb.toString();
    }
}