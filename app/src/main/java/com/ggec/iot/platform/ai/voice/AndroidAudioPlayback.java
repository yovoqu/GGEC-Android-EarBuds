package com.ggec.iot.platform.ai.voice;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.port.AiAudioPlayback;
import com.ggec.iot.domain.diagnostics.AppFault;
import com.ggec.iot.domain.diagnostics.AppLog;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;

/**
 * {@link AiAudioPlayback} 的 Android 实现：一条 {@link AudioTrack} 流式写入，加一条排空线程。
 *
 * <p>严格单一职责：仅负责以 {@code USAGE_VOICE_COMMUNICATION} 构建并管理 {@link AudioTrack}、
 * 队列排空、音量更新与已播进度记账；系统通信设备路由与模式生命周期完全由 {@link AndroidAudioRouter} 持有。</p>
 */
public final class AndroidAudioPlayback implements AiAudioPlayback {

    private static final String TAG = "AndroidAudioPlayback";
    /** 队列上限 1MB ≈ 16kHz/16bit 单声道 32 秒：超过就丢最旧的，音频不许越播越延迟。 */
    private static final int MAX_QUEUED_BYTES = 1 << 20;

    private static final long STOP_JOIN_MILLIS = 500L;
    private static final long WRITE_BACKOFF_MILLIS = 10L;
    private static final int DEFAULT_SAMPLE_RATE_HZ = 24_000;

    /** 仅保护内存队列与状态字段，绝不在持有此锁时构造 AudioTrack 或执行原生阻塞写入。 */
    private final Object lock = new Object();
    /** 串行化对原生 AudioTrack 的 write / flush / setVolume / release 调用，绝不与 lock 嵌套。 */
    private final Object trackOpLock = new Object();
    private final Deque<Chunk> queue = new ArrayDeque<>();
    private final AndroidAudioRouter router;
    private final boolean mediaUsage;
    private final AndroidAudioRouter.VolumeListener volumeListener = this::applyVolume;

    /** 排队的一段音频：除了字节，还要记住它属于哪一条回答，截断才能落到正确的 item 上。 */
    private record Chunk(byte[] pcm16, String itemId, int contentIndex) {
    }

    // 以下字段由 lock 保护。
    @Nullable
    private AudioTrack track;
    /** 播放进度：结合硬件 PlaybackHeadPosition 与写入字节数，精准计算打断时的已听毫秒。 */
    @Nullable
    private String playedItemId;
    private int playedContentIndex;
    private long playedBytes;
    private long totalWrittenFrames;
    private long lastEnqueuedAtMs;
    private long itemStartHeadFrames = -1L;
    private long flushGeneration;
    private long pendingFlushGeneration;
    private long appliedFlushGeneration;
    private int playedSampleRateHz = DEFAULT_SAMPLE_RATE_HZ;
    @Nullable
    private Thread writer;
    private int queuedBytes;
    private boolean playbackOpen;
    private boolean running;
    private boolean volumeListenerRegistered;

    public AndroidAudioPlayback(@NonNull AndroidAudioRouter router) {
        this(router, false);
    }

    /**
     * @param mediaUsage true 时使用 {@code USAGE_MEDIA}（A2DP 高音质播放，如 AI 吊坠私有协议流模式）；
     *                   false 时使用 {@code USAGE_VOICE_COMMUNICATION}（系统 HFP/通话模式）。
     */
    public AndroidAudioPlayback(@NonNull AndroidAudioRouter router, boolean mediaUsage) {
        this.router = Objects.requireNonNull(router, "router");
        this.mediaUsage = mediaUsage;
    }

    @Override
    public void start(int sampleRateHz) {
        int rate = sampleRateHz > 0 ? sampleRateHz : DEFAULT_SAMPLE_RATE_HZ;
        boolean ready = openOrRebuildTrack(rate);
        if (ready) {
            boolean shouldRegister;
            synchronized (lock) {
                shouldRegister = playbackOpen && track != null && !volumeListenerRegistered;
                if (shouldRegister) {
                    volumeListenerRegistered = true;
                }
            }
            if (shouldRegister) {
                router.addVolumeListener(volumeListener);
            }
        }
    }

    @Override
    public void write(byte[] pcm16, String itemId, int contentIndex) {
        if (pcm16 == null || pcm16.length == 0) {
            return;
        }
        synchronized (lock) {
            if (!playbackOpen) {
                return;
            }
            queue.addLast(new Chunk(pcm16.clone(), itemId, contentIndex));
            queuedBytes += pcm16.length;
            lastEnqueuedAtMs = System.currentTimeMillis();
            while (queuedBytes > MAX_QUEUED_BYTES && !queue.isEmpty()) {
                queuedBytes -= queue.removeFirst().pcm16().length;
            }
            lock.notifyAll();
        }
    }

    @Override
    public void flush() {
        synchronized (lock) {
            long gen = ++flushGeneration;
            pendingFlushGeneration = gen;
            queue.clear();
            queuedBytes = 0;
            lastEnqueuedAtMs = 0L;
            totalWrittenFrames = 0L;
            playedItemId = null;
            playedBytes = 0L;
            itemStartHeadFrames = -1L;
            lock.notifyAll();
        }
    }

    @Override
    public int currentPlayedDurationMs() {
        synchronized (lock) {
            return computePlayedDurationMsLocked();
        }
    }

    @Override
    public Heard captureHeard() {
        synchronized (lock) {
            if (playedItemId == null || playedBytes <= 0) {
                playedItemId = null;
                playedBytes = 0;
                itemStartHeadFrames = -1L;
                return null;
            }
            int elapsedMs = computePlayedDurationMsLocked();
            Heard heard = new Heard(playedItemId, playedContentIndex, elapsedMs);
            playedItemId = null;
            playedBytes = 0;
            itemStartHeadFrames = -1L;
            return heard;
        }
    }

    private int computePlayedDurationMsLocked() {
        if (playedItemId == null || playedBytes <= 0) {
            return 0;
        }
        long writtenFrames = playedBytes / 2L;
        long heardFrames = writtenFrames;
        AudioTrack active = track;
        if (active != null
                && active.getState() == AudioTrack.STATE_INITIALIZED
                && itemStartHeadFrames >= 0L) {
            long head = active.getPlaybackHeadPosition() & 0xFFFFFFFFL;
            if (head >= itemStartHeadFrames) {
                heardFrames = Math.min(writtenFrames, head - itemStartHeadFrames);
            }
        }
        return (int) Math.min(Integer.MAX_VALUE,
                heardFrames * 1000L / Math.max(1, playedSampleRateHz));
    }

    @Override
    public boolean isPlaying() {
        synchronized (lock) {
            if (!playbackOpen) {
                return false;
            }
            if (!queue.isEmpty()) {
                return true;
            }
            AudioTrack active = track;
            if (active == null || active.getState() != AudioTrack.STATE_INITIALIZED) {
                return false;
            }
            if (totalWrittenFrames <= 0L) {
                return false;
            }
            long head = active.getPlaybackHeadPosition() & 0xFFFFFFFFL;
            if (head < totalWrittenFrames) {
                return true;
            }
            // 留出 250ms 蓝牙 A2DP/音频 HAL 尾音缓冲窗，避免末尾半个字被过早收起气泡。
            return lastEnqueuedAtMs > 0L && (System.currentTimeMillis() - lastEnqueuedAtMs) < 250L;
        }
    }

    @Override
    public void stop() {
        boolean shouldUnregister;
        AudioTrack stopping;
        Thread working;
        synchronized (lock) {
            shouldUnregister = volumeListenerRegistered;
            volumeListenerRegistered = false;
            playbackOpen = false;
            running = false;
            queue.clear();
            queuedBytes = 0;
            totalWrittenFrames = 0L;
            lastEnqueuedAtMs = 0L;
            stopping = track;
            track = null;
            working = writer;
            writer = null;
            lock.notifyAll();
        }
        if (shouldUnregister) {
            router.removeVolumeListener(volumeListener);
        }
        releaseTrack(stopping, working);
    }

    private boolean openOrRebuildTrack(int rate) {
        AudioTrack previousTrack = null;
        Thread previousWriter = null;
        synchronized (lock) {
            playbackOpen = true;
            if (track != null && playedSampleRateHz == rate) {
                return true;
            }
            if (track != null) {
                running = false;
                queue.clear();
                queuedBytes = 0;
                previousTrack = track;
                track = null;
                previousWriter = writer;
                writer = null;
                lock.notifyAll();
            }
        }
        if (previousTrack != null) {
            releaseTrack(previousTrack, previousWriter);
        }

        // 在锁外执行 AudioTrack Binder IPC 构造，避免持锁阻塞写入或生命周期线程。
        float volume = router.currentVolume();
        AudioTrack created = buildTrack(rate, volume, mediaUsage);

        boolean installed = false;
        synchronized (lock) {
            if (playbackOpen && track == null) {
                track = created;
                playedSampleRateHz = rate;
                totalWrittenFrames = 0L;
                lastEnqueuedAtMs = 0L;
                pendingFlushGeneration = flushGeneration;
                appliedFlushGeneration = flushGeneration;
                running = true;
                writer = new Thread(this::drainQueue, "ai-voice-playback");
                writer.setDaemon(true);
                writer.start();
                lock.notifyAll();
                installed = true;
            }
        }
        if (!installed) {
            releaseTrack(created, null);
            return false;
        }
        return true;
    }

    @NonNull
    private static AudioTrack buildTrack(int rate, float volume, boolean mediaUsage) {
        int minBufferBytes = AudioTrack.getMinBufferSize(
                rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        int bufferBytes = Math.max(minBufferBytes > 0 ? minBufferBytes : rate, 4096) * 2;
        AudioAttributes attributes = mediaUsage
                ? new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                : AndroidAudioRouter.buildVoiceAudioAttributes();
        AudioTrack created = new AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(new AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(rate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build())
                .setBufferSizeInBytes(bufferBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build();
        if (created.getState() != AudioTrack.STATE_INITIALIZED) {
            created.release();
            AppFault.report(AppFault.Domain.MEDIA, "AUDIO_TRACK_INIT_FAILED", TAG,
                    "AudioTrack init failed rate=" + rate + " mediaUsage=" + mediaUsage, true, null);
            throw new IllegalStateException("AudioTrack init failed");
        }
        created.setVolume(volume);
        created.play();
        return created;
    }

    private void applyVolume(float volume) {
        AudioTrack active;
        synchronized (lock) {
            active = track;
        }
        if (active == null) {
            return;
        }
        synchronized (trackOpLock) {
            if (active.getState() == AudioTrack.STATE_INITIALIZED) {
                try {
                    active.setVolume(volume);
                } catch (RuntimeException ex) {
                    AppLog.w(TAG, "AudioTrack.setVolume failed", ex);
                }
            }
        }
    }

    private void releaseTrack(@Nullable AudioTrack stopping, @Nullable Thread working) {
        if (working != null && working != Thread.currentThread()) {
            try {
                working.join(STOP_JOIN_MILLIS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        if (stopping != null) {
            synchronized (trackOpLock) {
                try {
                    if (stopping.getState() == AudioTrack.STATE_INITIALIZED) {
                        stopping.pause();
                        stopping.flush();
                    }
                    stopping.stop();
                } catch (RuntimeException ex) {
                    AppLog.w(TAG, "AudioTrack stop/flush failed during release", ex);
                }
                try {
                    stopping.release();
                } catch (RuntimeException ex) {
                    AppLog.w(TAG, "AudioTrack.release failed", ex);
                }
            }
        }
    }

    /** 排空线程：统一串行执行挂起的 flush 与非阻塞切片写入，杜绝与 flush/release 竞态。 */
    private void drainQueue() {
        while (true) {
            Chunk chunk = null;
            AudioTrack active;
            long writeGen;
            long flushGenToApply = -1L;

            synchronized (lock) {
                while (running && queue.isEmpty() && pendingFlushGeneration == appliedFlushGeneration) {
                    try {
                        lock.wait();
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
                if (!running) {
                    return;
                }
                active = track;
                if (active == null) {
                    return;
                }
                if (pendingFlushGeneration != appliedFlushGeneration) {
                    flushGenToApply = pendingFlushGeneration;
                    writeGen = flushGenToApply;
                } else {
                    chunk = queue.removeFirst();
                    queuedBytes -= chunk.pcm16().length;
                    writeGen = flushGeneration;
                }
            }

            if (flushGenToApply >= 0L) {
                long headAfterFlush = 0L;
                synchronized (trackOpLock) {
                    if (active.getState() == AudioTrack.STATE_INITIALIZED) {
                        try {
                            active.pause();
                            active.flush();
                            active.play();
                            headAfterFlush = active.getPlaybackHeadPosition() & 0xFFFFFFFFL;
                        } catch (RuntimeException ex) {
                            AppLog.w(TAG, "AudioTrack flush failed", ex);
                        }
                    }
                }
                // AudioTrack.flush() 会把硬件 PlaybackHeadPosition 复位到 0；必须在 flush 之后对齐 totalWrittenFrames，
                // 避免 head(0) < oldTotalWrittenFrames 导致 isPlaying() 永久返回 true。
                synchronized (lock) {
                    appliedFlushGeneration = flushGenToApply;
                    if (track == active && flushGeneration == flushGenToApply && queue.isEmpty()) {
                        totalWrittenFrames = headAfterFlush;
                    }
                }
                continue;
            }

            if (chunk == null) {
                continue;
            }
            byte[] pcm = chunk.pcm16();
            int offset = 0;
            int totalChunkWritten = 0;
            while (offset < pcm.length) {
                synchronized (lock) {
                    if (!running || writeGen != flushGeneration || active != track) {
                        break;
                    }
                }
                int written;
                synchronized (trackOpLock) {
                    if (active.getState() != AudioTrack.STATE_INITIALIZED) {
                        return;
                    }
                    try {
                        written = active.write(pcm, offset, pcm.length - offset, AudioTrack.WRITE_NON_BLOCKING);
                    } catch (RuntimeException ex) {
                        AppLog.w(TAG, "AudioTrack.write threw exception", ex);
                        return;
                    }
                }
                if (written < 0) {
                    AppLog.w(TAG, "AudioTrack.write returned error=" + written);
                    return;
                }
                if (written == 0) {
                    synchronized (lock) {
                        if (!running || writeGen != flushGeneration || active != track) {
                            break;
                        }
                        try {
                            lock.wait(WRITE_BACKOFF_MILLIS);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                    }
                    continue;
                }
                offset += written;
                totalChunkWritten += written;
            }

            if (totalChunkWritten <= 0) {
                continue;
            }
            synchronized (lock) {
                if (writeGen != flushGeneration || active != track) {
                    continue;
                }
                String id = chunk.itemId();
                if (id != null && !id.equals(playedItemId)) {
                    playedItemId = id;
                    playedContentIndex = chunk.contentIndex();
                    playedBytes = 0;
                    itemStartHeadFrames = active.getState() == AudioTrack.STATE_INITIALIZED
                            ? (active.getPlaybackHeadPosition() & 0xFFFFFFFFL)
                            : -1L;
                }
                if (id != null) {
                    playedBytes += totalChunkWritten;
                }
                totalWrittenFrames += totalChunkWritten / 2L;
            }
        }
    }
}
