package com.ggec.iot.debug;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.port.AudioStreamInterceptor;
import com.ggec.iot.domain.ai.port.VisualFrameInterceptor;
import com.ggec.iot.domain.diagnostics.AppLog;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Debug-only instance-scoped media stream hub implementing both {@link AudioStreamInterceptor}
 * and {@link VisualFrameInterceptor}.
 *
 * <p>Registered into {@link #ACTIVE_INSTANCE} on {@link #start()} and cleanly released (including
 * daemon executor shutdown) on {@link #release()}. Never imported by {@code src/main} or
 * {@code src/release}, and carries zero dependencies on {@code com.ggec.iot.provider.**}.</p>
 */
public final class DebugMediaStreamHub implements AudioStreamInterceptor, VisualFrameInterceptor {

    private static final String TAG = "DebugMediaStreamHub";
    private static final int TARGET_SAMPLE_RATE = 16_000;
    private static final int FRAME_MS = 120;
    private static final int FRAME_BYTES = TARGET_SAMPLE_RATE * 2 * FRAME_MS / 1000; // 3840 B
    private static final int LEAD_SILENCE_FRAMES = 2;  // 240ms leading silence
    private static final int TRAIL_SILENCE_FRAMES = 6; // 720ms trailing silence for clean VAD end

    private static final AtomicReference<DebugMediaStreamHub> ACTIVE_INSTANCE = new AtomicReference<>();

    private static final class AttachedAudioSink {
        final String streamId;
        final AudioStreamInterceptor.FrameSink downstream;
        final AtomicBoolean suppressed = new AtomicBoolean(false);

        AttachedAudioSink(@NonNull String streamId, @NonNull AudioStreamInterceptor.FrameSink downstream) {
            this.streamId = streamId;
            this.downstream = downstream;
        }
    }

    private static final class AttachedVisualSink {
        final String sourceId;
        final VisualFrameInterceptor.FrameSink downstream;
        final AtomicBoolean suppressed = new AtomicBoolean(false);

        AttachedVisualSink(@NonNull String sourceId, @NonNull VisualFrameInterceptor.FrameSink downstream) {
            this.sourceId = sourceId;
            this.downstream = downstream;
        }
    }

    private final CopyOnWriteArrayList<AttachedAudioSink> audioSinks = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<AttachedVisualSink> visualSinks = new CopyOnWriteArrayList<>();
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "debug-media-stream-hub");
        thread.setDaemon(true);
        return thread;
    });
    private volatile boolean released;

    public void start() {
        released = false;
        ACTIVE_INSTANCE.set(this);
    }

    public void release() {
        released = true;
        ACTIVE_INSTANCE.compareAndSet(this, null);
        audioSinks.clear();
        visualSinks.clear();
        executor.shutdownNow();
    }

    public static void injectWavToActiveHub(@NonNull String wavPath, @Nullable String targetStreamId) {
        Objects.requireNonNull(wavPath, "wavPath");
        DebugMediaStreamHub active = ACTIVE_INSTANCE.get();
        if (active == null) {
            AppLog.w(TAG, "No active DebugMediaStreamHub instance; cannot inject " + wavPath);
            return;
        }
        active.injectWavAsync(wavPath, targetStreamId);
    }

    public static void injectJpegToActiveHub(@NonNull String imagePath, @Nullable String targetSourceId) {
        Objects.requireNonNull(imagePath, "imagePath");
        DebugMediaStreamHub active = ACTIVE_INSTANCE.get();
        if (active == null) {
            AppLog.w(TAG, "No active DebugMediaStreamHub instance; cannot inject " + imagePath);
            return;
        }
        active.injectJpegAsync(imagePath, targetSourceId);
    }

    @NonNull
    @Override
    public AudioStreamInterceptor.InterceptedSink attach(
            @NonNull String streamId,
            @NonNull AudioStreamInterceptor.FrameSink downstream) {
        Objects.requireNonNull(streamId, "streamId");
        Objects.requireNonNull(downstream, "downstream");
        if (released) {
            return downstream::onPcm16;
        }
        AttachedAudioSink entry = new AttachedAudioSink(streamId, downstream);
        audioSinks.add(entry);
        return new AudioStreamInterceptor.InterceptedSink() {
            @Override
            public void onPcm16(@NonNull byte[] pcm16, int sampleRateHz, long timestampMs) {
                if (released || entry.suppressed.get()) {
                    return;
                }
                entry.downstream.onPcm16(pcm16, sampleRateHz, timestampMs);
            }

            @Override
            public void close() {
                audioSinks.remove(entry);
            }
        };
    }

    @NonNull
    @Override
    public VisualFrameInterceptor.InterceptedSink attach(
            @NonNull String sourceId,
            @NonNull VisualFrameInterceptor.FrameSink downstream) {
        Objects.requireNonNull(sourceId, "sourceId");
        Objects.requireNonNull(downstream, "downstream");
        if (released) {
            return downstream::onJpeg;
        }
        AttachedVisualSink entry = new AttachedVisualSink(sourceId, downstream);
        visualSinks.add(entry);
        return new VisualFrameInterceptor.InterceptedSink() {
            @Override
            public void onJpeg(@NonNull byte[] jpegBytes, long timestampMs) {
                if (released || entry.suppressed.get()) {
                    return;
                }
                entry.downstream.onJpeg(jpegBytes, timestampMs);
            }

            @Override
            public void close() {
                visualSinks.remove(entry);
            }
        };
    }

    public void injectWavAsync(@NonNull String wavPath, @Nullable String targetStreamId) {
        Objects.requireNonNull(wavPath, "wavPath");
        if (released) {
            return;
        }
        String normalizedTarget = normalizeTarget(targetStreamId);
        try {
            executor.execute(() -> injectWavBlocking(new File(wavPath), normalizedTarget));
        } catch (RejectedExecutionException ex) {
            AppLog.w(TAG, "DebugMediaStreamHub executor rejected WAV injection", ex);
        }
    }

    public void injectJpegAsync(@NonNull String imagePath, @Nullable String targetSourceId) {
        Objects.requireNonNull(imagePath, "imagePath");
        if (released) {
            return;
        }
        String normalizedTarget = normalizeTarget(targetSourceId);
        try {
            executor.execute(() -> injectJpegBlocking(new File(imagePath), normalizedTarget));
        } catch (RejectedExecutionException ex) {
            AppLog.w(TAG, "DebugMediaStreamHub executor rejected JPEG injection", ex);
        }
    }

    private void injectWavBlocking(@NonNull File file, @Nullable String targetStreamId) {
        if (released) {
            return;
        }
        if (!file.exists() || !file.isFile()) {
            AppLog.w(TAG, "WAV file not found: " + file.getAbsolutePath());
            return;
        }
        List<AttachedAudioSink> targets = selectAudioTargets(targetStreamId);
        if (targets.isEmpty()) {
            AppLog.w(TAG, "No active audio stream consumer to inject into; targetStreamId="
                    + targetStreamId + " open AI session first");
            return;
        }
        byte[] pcmData;
        int sampleRate;
        try {
            WavPayload wav = readPcm16MonoWav(file);
            pcmData = wav.pcm16;
            sampleRate = wav.sampleRateHz;
        } catch (IOException ex) {
            AppLog.w(TAG, "Failed to decode WAV: " + file.getAbsolutePath(), ex);
            return;
        }

        int frameBytes = sampleRate * 2 * FRAME_MS / 1000;
        if (frameBytes <= 0) {
            frameBytes = FRAME_BYTES;
        }
        AppLog.i(TAG, "Start direct audio stream injection file=" + file.getName()
                + " pcmBytes=" + pcmData.length + " rate=" + sampleRate
                + " targets=" + targets.size() + " streamId=" + targetStreamId);
        setAudioSuppressed(targets, true);
        try {
            byte[] silence = new byte[frameBytes];
            for (int i = 0; i < LEAD_SILENCE_FRAMES && !released; i++) {
                dispatchAudioFrame(targets, silence, sampleRate);
                Thread.sleep(FRAME_MS);
            }
            int offset = 0;
            while (offset < pcmData.length && !released) {
                int len = Math.min(frameBytes, pcmData.length - offset);
                byte[] chunk = new byte[frameBytes];
                System.arraycopy(pcmData, offset, chunk, 0, len);
                dispatchAudioFrame(targets, chunk, sampleRate);
                offset += len;
                Thread.sleep(FRAME_MS);
            }
            for (int i = 0; i < TRAIL_SILENCE_FRAMES && !released; i++) {
                dispatchAudioFrame(targets, silence, sampleRate);
                Thread.sleep(FRAME_MS);
            }
            AppLog.i(TAG, "Completed direct audio stream injection file=" + file.getName());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } finally {
            setAudioSuppressed(targets, false);
        }
    }

    private void injectJpegBlocking(@NonNull File file, @Nullable String targetSourceId) {
        if (released) {
            return;
        }
        if (!file.exists() || !file.isFile()) {
            AppLog.w(TAG, "Image file not found: " + file.getAbsolutePath());
            return;
        }
        List<AttachedVisualSink> targets = selectVisualTargets(targetSourceId);
        if (targets.isEmpty()) {
            AppLog.w(TAG, "No active visual stream consumer to inject into; targetSourceId=" + targetSourceId);
            return;
        }
        byte[] jpegBytes;
        try {
            jpegBytes = readAllBytes(file);
        } catch (IOException ex) {
            AppLog.w(TAG, "Failed to read image file: " + file.getAbsolutePath(), ex);
            return;
        }
        long now = System.currentTimeMillis();
        for (AttachedVisualSink sink : targets) {
            try {
                sink.downstream.onJpeg(jpegBytes, now);
            } catch (RuntimeException ex) {
                AppLog.w(TAG, "Visual consumer rejected injected JPEG frame sourceId=" + sink.sourceId, ex);
            }
        }
    }

    @NonNull
    private List<AttachedAudioSink> selectAudioTargets(@Nullable String targetStreamId) {
        List<AttachedAudioSink> matched = new ArrayList<>();
        for (AttachedAudioSink sink : audioSinks) {
            if (targetStreamId == null || targetStreamId.equals(sink.streamId)) {
                matched.add(sink);
            }
        }
        return matched;
    }

    @NonNull
    private List<AttachedVisualSink> selectVisualTargets(@Nullable String targetSourceId) {
        List<AttachedVisualSink> matched = new ArrayList<>();
        for (AttachedVisualSink sink : visualSinks) {
            if (targetSourceId == null || targetSourceId.equals(sink.sourceId)) {
                matched.add(sink);
            }
        }
        return matched;
    }

    private static void setAudioSuppressed(@NonNull List<AttachedAudioSink> targets, boolean suppressed) {
        for (AttachedAudioSink sink : targets) {
            sink.suppressed.set(suppressed);
        }
    }

    private void dispatchAudioFrame(
            @NonNull List<AttachedAudioSink> targets,
            @NonNull byte[] pcm16,
            int sampleRateHz) {
        long now = System.currentTimeMillis();
        for (AttachedAudioSink sink : targets) {
            if (released || !audioSinks.contains(sink)) {
                continue;
            }
            try {
                sink.downstream.onPcm16(pcm16, sampleRateHz, now);
            } catch (RuntimeException ex) {
                AppLog.w(TAG, "Consumer rejected injected PCM frame streamId=" + sink.streamId, ex);
            }
        }
    }

    @Nullable
    private static String normalizeTarget(@Nullable String targetId) {
        if (targetId == null) {
            return null;
        }
        String trimmed = targetId.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private record WavPayload(byte[] pcm16, int sampleRateHz) {
    }

    @NonNull
    private static WavPayload readPcm16MonoWav(@NonNull File file) throws IOException {
        byte[] raw = readAllBytes(file);
        if (raw.length < 44 || raw[0] != 'R' || raw[1] != 'I' || raw[2] != 'F' || raw[3] != 'F') {
            return new WavPayload(raw, TARGET_SAMPLE_RATE);
        }
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        int sampleRate = TARGET_SAMPLE_RATE;
        int pos = 12;
        while (pos + 8 <= raw.length) {
            String chunkId = new String(raw, pos, 4, StandardCharsets.US_ASCII);
            int chunkSize = bb.getInt(pos + 4);
            int bodyStart = pos + 8;
            if ("fmt ".equals(chunkId) && bodyStart + 16 <= raw.length) {
                sampleRate = bb.getInt(bodyStart + 4);
            } else if ("data".equals(chunkId)) {
                int end = Math.min(raw.length, bodyStart + Math.max(0, chunkSize));
                return new WavPayload(Arrays.copyOfRange(raw, bodyStart, end), sampleRate);
            }
            pos = bodyStart + Math.max(0, chunkSize) + (chunkSize & 1);
        }
        return new WavPayload(Arrays.copyOfRange(raw, 44, raw.length), sampleRate);
    }

    @NonNull
    private static byte[] readAllBytes(@NonNull File file) throws IOException {
        byte[] raw = new byte[(int) file.length()];
        try (FileInputStream in = new FileInputStream(file)) {
            int pos = 0;
            while (pos < raw.length) {
                int n = in.read(raw, pos, raw.length - pos);
                if (n < 0) {
                    break;
                }
                pos += n;
            }
        }
        return raw;
    }
}
