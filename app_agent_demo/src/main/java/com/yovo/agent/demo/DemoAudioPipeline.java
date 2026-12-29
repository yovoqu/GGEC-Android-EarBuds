package com.yovo.agent.demo;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.AudioInputStream;
import com.yovo.biz_agent.api.AudioOutputSink;
import com.yovo.biz_agent.api.MediaInputSource;
import com.yovo.biz_agent.model.media.AudioOutputProfile;
import com.yovo.biz_agent.model.media.AudioStreamDescriptor;
import com.yovo.biz_agent.model.media.MediaFrame;
import com.yovo.biz_agent.model.media.MediaModality;
import com.yovo.biz_agent.model.media.MediaSourceDescriptor;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.lib_common.log.YoLog;

import java.io.ByteArrayOutputStream;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * 独立测试 Demo 的音视频媒体管线：
 * <ul>
 *   <li>{@link DemoAudioInput}：支持真机麦克风采集（有 RECORD_AUDIO 权限时）与确定性合成 PCM16 帧注入（便于安静环境下 ADB 自动化测试）；</li>
 *   <li>{@link DemoAudioOutput}：真机 {@link AudioTrack} 实时播报，精确统计硬件输出字节数与已播毫秒数；</li>
 *   <li>{@link DemoVisionInput}：按需生成带彩色几何图形与文字标签的测试 JPEG 图像帧，验证多模态视觉链路。</li>
 * </ul>
 */
public final class DemoAudioPipeline {

    private static final String TAG = "DemoMediaPipeline";
    public static final int INPUT_SAMPLE_RATE_HZ = 16_000;
    public static final int OUTPUT_SAMPLE_RATE_HZ = 24_000;

    private DemoAudioPipeline() {
    }

    public static final class DemoAudioInput implements AudioInputStream {

        private final Context appContext;
        private final boolean enableLiveMic;
        private volatile AudioFrameConsumer activeConsumer;
        private final AtomicBoolean running = new AtomicBoolean(false);
        private final AtomicLong totalFramesSent = new AtomicLong(0L);
        private volatile Thread captureThread;

        public DemoAudioInput(@NonNull Context context, boolean enableLiveMic) {
            this.appContext = context.getApplicationContext();
            this.enableLiveMic = enableLiveMic;
        }

        @NonNull
        @Override
        public AudioStreamDescriptor descriptor() {
            return new AudioStreamDescriptor(
                    "demo.mic.pcm16",
                    INPUT_SAMPLE_RATE_HZ,
                    1,
                    true,
                    false,
                    true,
                    false);
        }

        @NonNull
        @Override
        public AgentSubscription open(@NonNull AudioFrameConsumer consumer) {
            this.activeConsumer = consumer;
            this.running.set(true);
            if (enableLiveMic && hasRecordPermission()) {
                startMicThread(consumer);
            } else {
                YoLog.i(TAG, "DemoAudioInput opened in synthetic-ready mode (liveMic="
                        + enableLiveMic + ", perm=" + hasRecordPermission() + ")");
            }
            return () -> {
                running.set(false);
                activeConsumer = null;
                Thread t = captureThread;
                if (t != null) {
                    t.interrupt();
                }
                YoLog.i(TAG, "DemoAudioInput closed, totalFramesSent=" + totalFramesSent.get());
            };
        }

        /** 注入一段合成语音频段正弦波 + 尾随静音帧，触发云端 VAD / 流式链路测试。 */
        public int injectSyntheticSpeechBurst(int speechMs, int trailingSilenceMs) {
            AudioFrameConsumer consumer = activeConsumer;
            if (consumer == null || !running.get()) {
                YoLog.w(TAG, "injectSyntheticSpeechBurst skipped: audio stream not open");
                return 0;
            }
            int frameMs = 20;
            int samplesPerFrame = INPUT_SAMPLE_RATE_HZ * frameMs / 1000;
            int speechFrames = Math.max(1, speechMs / frameMs);
            int silenceFrames = Math.max(0, trailingSilenceMs / frameMs);
            int total = 0;
            double phase = 0.0;
            for (int f = 0; f < speechFrames && running.get(); f++) {
                byte[] pcm = new byte[samplesPerFrame * 2];
                double freq = 260.0 + (f % 10) * 35.0;
                for (int i = 0; i < samplesPerFrame; i++) {
                    short sample = (short) (Math.sin(phase) * 7000.0);
                    phase += 2.0 * Math.PI * freq / INPUT_SAMPLE_RATE_HZ;
                    pcm[i * 2] = (byte) (sample & 0xFF);
                    pcm[i * 2 + 1] = (byte) ((sample >> 8) & 0xFF);
                }
                consumer.onPcm16(pcm, INPUT_SAMPLE_RATE_HZ, System.currentTimeMillis());
                totalFramesSent.incrementAndGet();
                total++;
                sleepQuietly(frameMs);
            }
            byte[] silence = new byte[samplesPerFrame * 2];
            for (int f = 0; f < silenceFrames && running.get(); f++) {
                consumer.onPcm16(silence, INPUT_SAMPLE_RATE_HZ, System.currentTimeMillis());
                totalFramesSent.incrementAndGet();
                total++;
                sleepQuietly(frameMs);
            }
            YoLog.i(TAG, "Injected synthetic PCM burst: speechMs=" + speechMs
                    + " silenceMs=" + trailingSilenceMs + " frames=" + total);
            return total;
        }

        public long totalFramesSent() {
            return totalFramesSent.get();
        }

        private boolean hasRecordPermission() {
            return ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO)
                    == PackageManager.PERMISSION_GRANTED;
        }

        private void startMicThread(@NonNull AudioFrameConsumer consumer) {
            Thread t = new Thread(() -> {
                int minBuf = AudioRecord.getMinBufferSize(
                        INPUT_SAMPLE_RATE_HZ,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT);
                int bufSize = Math.max(minBuf * 2, INPUT_SAMPLE_RATE_HZ / 10 * 2);
                AudioRecord recorder = null;
                try {
                    recorder = new AudioRecord(
                            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                            INPUT_SAMPLE_RATE_HZ,
                            AudioFormat.CHANNEL_IN_MONO,
                            AudioFormat.ENCODING_PCM_16BIT,
                            bufSize);
                    if (recorder.getState() != AudioRecord.STATE_INITIALIZED) {
                        YoLog.w(TAG, "AudioRecord failed to initialize; staying in synthetic mode");
                        return;
                    }
                    recorder.startRecording();
                    YoLog.i(TAG, "AudioRecord live microphone capture started @ " + INPUT_SAMPLE_RATE_HZ + "Hz");
                    byte[] chunk = new byte[640]; // 20ms @ 16kHz PCM16
                    while (running.get() && !Thread.currentThread().isInterrupted()) {
                        int read = recorder.read(chunk, 0, chunk.length);
                        if (read > 0) {
                            byte[] copy = new byte[read];
                            System.arraycopy(chunk, 0, copy, 0, read);
                            consumer.onPcm16(copy, INPUT_SAMPLE_RATE_HZ, System.currentTimeMillis());
                            totalFramesSent.incrementAndGet();
                        }
                    }
                } catch (SecurityException sec) {
                    YoLog.w(TAG, "AudioRecord permission denied: " + sec.getMessage());
                } catch (Throwable err) {
                    YoLog.e(TAG, "AudioRecord loop failed", err);
                    consumer.onError(AgentError.of(AgentError.Kind.INTERNAL, "AudioRecord error: " + err.getMessage()));
                } finally {
                    if (recorder != null) {
                        try {
                            recorder.stop();
                        } catch (Exception ignored) {
                        }
                        try {
                            recorder.release();
                        } catch (Exception ignored) {
                        }
                    }
                }
            }, "demo-mic-capture");
            captureThread = t;
            t.start();
        }

        private static void sleepQuietly(long ms) {
            try {
                Thread.sleep(ms);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
    }

    public static final class DemoAudioOutput implements AudioOutputSink {

        private final Object lock = new Object();
        @Nullable
        private AudioTrack track;
        private int sampleRateHz = OUTPUT_SAMPLE_RATE_HZ;
        private long totalWrittenBytes = 0L;
        private long turnWrittenBytes = 0L;
        private long lastWriteAtMs = 0L;
        private final AtomicLong chunksReceived = new AtomicLong(0L);

        @Override
        public void start(int sampleRateHz, @NonNull AudioOutputProfile profile) {
            synchronized (lock) {
                stopLocked();
                this.sampleRateHz = sampleRateHz > 0 ? sampleRateHz : OUTPUT_SAMPLE_RATE_HZ;
                int minBuf = AudioTrack.getMinBufferSize(
                        this.sampleRateHz,
                        AudioFormat.CHANNEL_OUT_MONO,
                        AudioFormat.ENCODING_PCM_16BIT);
                int bufSize = Math.max(minBuf * 2, this.sampleRateHz / 5 * 2);
                int usage = profile == AudioOutputProfile.VOICE_COMMUNICATION
                        ? AudioAttributes.USAGE_VOICE_COMMUNICATION
                        : AudioAttributes.USAGE_MEDIA;
                int contentType = profile == AudioOutputProfile.VOICE_COMMUNICATION
                        ? AudioAttributes.CONTENT_TYPE_SPEECH
                        : AudioAttributes.CONTENT_TYPE_MUSIC;
                try {
                    track = new AudioTrack.Builder()
                            .setAudioAttributes(new AudioAttributes.Builder()
                                    .setUsage(usage)
                                    .setContentType(contentType)
                                    .build())
                            .setAudioFormat(new AudioFormat.Builder()
                                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                    .setSampleRate(this.sampleRateHz)
                                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                                    .build())
                            .setBufferSizeInBytes(bufSize)
                            .setTransferMode(AudioTrack.MODE_STREAM)
                            .build();
                    track.play();
                    YoLog.i(TAG, "DemoAudioOutput started rate=" + this.sampleRateHz + " profile=" + profile);
                } catch (Throwable err) {
                    YoLog.w(TAG, "AudioTrack init degraded to metrics-only sink: " + err.getMessage());
                    track = null;
                }
            }
        }

        @Override
        public void writePcm16(@NonNull byte[] pcm16) {
            if (pcm16.length == 0) {
                return;
            }
            synchronized (lock) {
                totalWrittenBytes += pcm16.length;
                turnWrittenBytes += pcm16.length;
                lastWriteAtMs = System.currentTimeMillis();
                long count = chunksReceived.incrementAndGet();
                if (count == 1 || count % 50 == 0) {
                    YoLog.d(TAG, "DemoAudioOutput rx chunk#" + count
                            + " bytes=" + pcm16.length + " totalBytes=" + totalWrittenBytes);
                }
                if (track != null) {
                    try {
                        track.write(pcm16, 0, pcm16.length);
                    } catch (Throwable err) {
                        YoLog.w(TAG, "AudioTrack write error: " + err.getMessage());
                    }
                }
            }
        }

        @Override
        public int playedDurationMs() {
            synchronized (lock) {
                if (sampleRateHz <= 0) {
                    return 0;
                }
                long bytesPerSecond = (long) sampleRateHz * 2L;
                return (int) Math.min(Integer.MAX_VALUE, (turnWrittenBytes * 1000L) / bytesPerSecond);
            }
        }

        @Override
        public void clearBuffer() {
            synchronized (lock) {
                turnWrittenBytes = 0L;
                if (track != null) {
                    try {
                        track.pause();
                        track.flush();
                        track.play();
                    } catch (Throwable ignored) {
                    }
                }
                YoLog.d(TAG, "DemoAudioOutput buffer cleared");
            }
        }

        @Override
        public boolean isPlaying() {
            synchronized (lock) {
                return turnWrittenBytes > 0L && (System.currentTimeMillis() - lastWriteAtMs) < 350L;
            }
        }

        @Override
        public void stop() {
            synchronized (lock) {
                stopLocked();
            }
        }

        public long totalWrittenBytes() {
            synchronized (lock) {
                return totalWrittenBytes;
            }
        }

        public long chunksReceived() {
            return chunksReceived.get();
        }

        public void resetMetrics() {
            synchronized (lock) {
                totalWrittenBytes = 0L;
                turnWrittenBytes = 0L;
                chunksReceived.set(0L);
            }
        }

        private void stopLocked() {
            if (track != null) {
                try {
                    track.pause();
                    track.flush();
                    track.stop();
                    track.release();
                } catch (Throwable ignored) {
                }
                track = null;
            }
            turnWrittenBytes = 0L;
        }
    }

    public static final class DemoVisionInput implements MediaInputSource {

        private volatile Consumer<MediaFrame> frameSink;
        private final AtomicInteger seq = new AtomicInteger(0);

        @NonNull
        @Override
        public MediaSourceDescriptor descriptor() {
            return new MediaSourceDescriptor("demo.camera.synthetic", MediaModality.IMAGE, false, false);
        }

        @NonNull
        @Override
        public AgentSubscription open(
                @NonNull Consumer<MediaFrame> onFrame,
                @NonNull Consumer<AgentError> onError) {
            this.frameSink = onFrame;
            YoLog.i(TAG, "DemoVisionInput opened");
            return () -> {
                this.frameSink = null;
                YoLog.i(TAG, "DemoVisionInput closed");
            };
        }

        public boolean injectTestCard(@NonNull String label) {
            Consumer<MediaFrame> sink = frameSink;
            if (sink == null) {
                YoLog.w(TAG, "injectTestCard skipped: vision source not open");
                return false;
            }
            int frameNum = seq.incrementAndGet();
            byte[] jpeg = renderTestCardJpeg(label, frameNum);
            MediaFrame frame = new MediaFrame(
                    "demo.camera.synthetic",
                    MediaModality.IMAGE,
                    "image/jpeg",
                    jpeg,
                    System.currentTimeMillis(),
                    640,
                    360,
                    0L,
                    Map.of("label", label, "seq", String.valueOf(frameNum)));
            sink.accept(frame);
            YoLog.i(TAG, "Injected synthetic JPEG vision frame #" + frameNum
                    + " bytes=" + jpeg.length + " label=" + label);
            return true;
        }

        @NonNull
        public static byte[] renderTestCardJpeg(@NonNull String label, int seq) {
            Bitmap bmp = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bmp);
            canvas.drawColor(Color.rgb(20, 30, 50));

            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setColor(Color.rgb(235, 75, 65));
            canvas.drawCircle(160f, 180f, 80f, paint);

            paint.setColor(Color.rgb(65, 190, 120));
            canvas.drawRect(280f, 100f, 440f, 260f, paint);

            paint.setColor(Color.rgb(250, 210, 60));
            canvas.drawRect(470f, 120f, 590f, 240f, paint);

            paint.setColor(Color.WHITE);
            paint.setTextSize(34f);
            canvas.drawText("YOAGENT TEST #" + seq, 40f, 60f, paint);
            paint.setTextSize(26f);
            canvas.drawText(label, 40f, 325f, paint);

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.JPEG, 78, out);
            bmp.recycle();
            return out.toByteArray();
        }
    }
}
