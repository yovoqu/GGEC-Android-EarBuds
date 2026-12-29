package com.ggec.iot.platform.device;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.device.model.PlaybackOutput;
import com.ggec.iot.domain.device.port.PcmPlaybackPort;
import com.ggec.iot.domain.diagnostics.AppFault;
import com.ggec.iot.domain.diagnostics.AppLog;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 16kHz / 16-bit / Mono PCM 音频播放器 Android 平台实现。
 *
 * <p>在原始播放能力之上补齐两件事：</p>
 * <ul>
 *   <li><b>进度</b>：用 {@link AudioTrack#getPlaybackHeadPosition()} 上报真实出声位置，总时长由文件字节数换算；</li>
 *   <li><b>播放源</b>：枚举系统输出设备（耳机 / 手机扬声器 / 有线 / USB…），
 *       用 {@link AudioTrack#setPreferredDevice(AudioDeviceInfo)} 把播放路由到用户选定的物理播放器。</li>
 * </ul>
 *
 * <p><b>并发所有权模型</b>：每次 {@link #play} 创建独立的 {@link PlaybackSession}，
 * 持有不可变的 {@link AudioTrack} 实例；{@link #stop()} 仅标记取消、唤醒阻塞写/排空等待，
 * 严禁跨线程直接 {@code release()}，由播放线程在 {@code finally} 中单点释放，
 * 彻底杜绝 {@code AudioTrack} 空指针、use-after-release 与新旧会话串扰。</p>
 */
public final class AndroidPcmPlayback implements PcmPlaybackPort {

    private static final int SAMPLE_RATE = 16000;
    private static final int CHANNEL_CONFIG = AudioFormat.CHANNEL_OUT_MONO;
    private static final int AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT;

    private final Context context;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private AudioManager audioManager;
    @Nullable
    private volatile PlaybackSession activeSession;

    /** 用户最近一次选择的输出设备 id：新建音轨时优先路由，跨曲目保持选择。 */
    @Nullable
    private String preferredOutputId;

    public AndroidPcmPlayback(@NonNull Context context) {
        this.context = Objects.requireNonNull(context, "context").getApplicationContext();
    }

    @Override
    public void play(@NonNull String filePath, @NonNull Runnable onCompletion) {
        play(filePath, SAMPLE_RATE, 1, onCompletion);
    }

    /**
     * 按指定采样率和声道播放 16-bit 小端 PCM。{@code channelCount} 为 2 时按交错立体声播放。
     */
    public void play(@NonNull String filePath,
                     int sampleRateHz,
                     int channelCount,
                     @NonNull Runnable onCompletion) {
        Objects.requireNonNull(filePath, "filePath");
        Objects.requireNonNull(onCompletion, "onCompletion");
        stop();

        int channels = channelCount >= 2 ? 2 : 1;
        int rate = sampleRateHz > 0 ? sampleRateHz : SAMPLE_RATE;
        int channelMask = channels == 2 ? AudioFormat.CHANNEL_OUT_STEREO : CHANNEL_CONFIG;
        int bytesPerFrame = 2 * channels;

        File file = new File(filePath);
        if (!file.exists() || !file.canRead() || file.length() == 0) {
            mainHandler.post(onCompletion);
            return;
        }

        int minBufferSize = AudioTrack.getMinBufferSize(rate, channelMask, AUDIO_FORMAT);
        int bufferSize = Math.max(minBufferSize, 4096);

        AudioAttributes attributes = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build();

        AudioFormat format = new AudioFormat.Builder()
                .setSampleRate(rate)
                .setChannelMask(channelMask)
                .setEncoding(AUDIO_FORMAT)
                .build();

        AudioTrack track = new AudioTrack(
                attributes,
                format,
                bufferSize,
                AudioTrack.MODE_STREAM,
                AudioManager.AUDIO_SESSION_ID_GENERATE
        );

        if (track.getState() != AudioTrack.STATE_INITIALIZED) {
            track.release();
            mainHandler.post(onCompletion);
            return;
        }

        long durationMs = file.length() / bytesPerFrame * 1000L / rate;
        PlaybackSession session = new PlaybackSession(
                track, filePath, rate, bytesPerFrame, durationMs, onCompletion);
        Thread worker = new Thread(() -> runPlayback(session, file, bufferSize), "PcmPlaybackThread");
        session.attachWorker(worker);

        synchronized (this) {
            // 用户选过播放源：新音轨创建后立刻把路由钉到该物理设备。
            AudioDeviceInfo preferred = findOutputDevice(preferredOutputId);
            if (preferred != null) {
                track.setPreferredDevice(preferred);
            }
            try {
                track.play();
            } catch (RuntimeException playFailure) {
                AppLog.w("PcmPlayback", "track.play failed", playFailure);
                AppFault.report(AppFault.Domain.AUDIO, "PCM_TRACK_PLAY_FAILED", "AndroidPcmPlayback",
                        "track.play failed: " + playFailure.getMessage(), false, playFailure);
                session.releaseTrack();
                mainHandler.post(onCompletion);
                return;
            }
            activeSession = session;
        }

        try {
            worker.start();
        } catch (RuntimeException startFailure) {
            AppLog.w("PcmPlayback", "play thread start failed", startFailure);
            AppFault.report(AppFault.Domain.AUDIO, "PCM_WORKER_START_FAILED", "AndroidPcmPlayback",
                    "play thread start failed: " + startFailure.getMessage(), false, startFailure);
            clearActiveSessionIfSame(session);
            session.releaseTrack();
            mainHandler.post(onCompletion);
        }
    }

    private void runPlayback(@NonNull PlaybackSession session, @NonNull File file, int bufferSize) {
        long framesWritten = 0L;
        try (FileInputStream fis = new FileInputStream(file)) {
            byte[] buffer = new byte[bufferSize];
            int bytesRead;
            while (!session.stopped && !Thread.currentThread().isInterrupted()
                    && (bytesRead = fis.read(buffer)) != -1) {
                int written = session.track.write(buffer, 0, bytesRead);
                if (written <= 0 || session.stopped) {
                    break;
                }
                framesWritten += written / session.bytesPerFrame;
            }
            // 仅在自然读完文件且未被外部取消时，等待 AudioTrack 把缓冲区末尾 PCM 帧播完。
            if (!session.stopped && !Thread.currentThread().isInterrupted() && framesWritten > 0L) {
                if (session.armDrainMarker(framesWritten, mainHandler)) {
                    try {
                        session.drainLatch.await(3L, TimeUnit.SECONDS);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                }
            }
        } catch (IOException readFailure) {
            AppLog.w("PcmPlayback", "pcm read failed", readFailure);
            AppFault.report(AppFault.Domain.AUDIO, "PCM_READ_FAILED", "AndroidPcmPlayback",
                    "pcm read failed: " + readFailure.getMessage(), false, readFailure);
        } catch (RuntimeException playbackFailure) {
            if (!session.stopped) {
                AppLog.w("PcmPlayback", "pcm playback failed", playbackFailure);
                AppFault.report(AppFault.Domain.AUDIO, "PCM_PLAYBACK_FAILED", "AndroidPcmPlayback",
                        "pcm playback failed: " + playbackFailure.getMessage(), false, playbackFailure);
            }
        } finally {
            session.releaseTrack();
            clearActiveSessionIfSame(session);
            if (!session.stopped) {
                mainHandler.post(session.onCompletion);
            }
        }
    }

    private synchronized void clearActiveSessionIfSame(@NonNull PlaybackSession session) {
        if (activeSession == session) {
            activeSession = null;
        }
    }

    @Override
    public void stop() {
        PlaybackSession toStop;
        synchronized (this) {
            toStop = activeSession;
            activeSession = null;
        }
        if (toStop != null) {
            toStop.cancel();
        }
    }

    @Override
    public boolean isPlaying() {
        PlaybackSession session = activeSession;
        return session != null && !session.stopped;
    }

    @Nullable
    @Override
    public String playingFilePath() {
        PlaybackSession session = activeSession;
        return (session != null && !session.stopped) ? session.filePath : null;
    }

    @Override
    public long positionMs() {
        PlaybackSession session = activeSession;
        return session == null ? 0L : session.positionMs();
    }

    @Override
    public long durationMs() {
        PlaybackSession session = activeSession;
        return (session != null && !session.stopped) ? session.durationMs : 0L;
    }

    @NonNull
    @Override
    public List<PlaybackOutput> availableOutputs() {
        AudioManager manager = manager();
        if (manager == null) {
            return List.of();
        }
        AudioDeviceInfo[] devices = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
        List<PlaybackOutput> outputs = new ArrayList<>(devices.length);
        for (AudioDeviceInfo device : devices) {
            if (!device.isSink()) {
                continue;
            }
            PlaybackOutput output = toOutput(device);
            if (output != null && !containsEquivalent(outputs, output)) {
                outputs.add(output);
            }
        }
        return outputs;
    }

    @Nullable
    @Override
    public PlaybackOutput currentOutput() {
        String selectedId;
        PlaybackSession session;
        synchronized (this) {
            selectedId = preferredOutputId;
            session = activeSession;
        }
        // 用户显式选过播放源：以该选择为准（切换即时生效，不必等系统异步回报路由）。
        if (selectedId != null) {
            AudioDeviceInfo preferred = findOutputDevice(selectedId);
            if (preferred != null) {
                PlaybackOutput output = toOutput(preferred);
                if (output != null) {
                    return output;
                }
            }
        }
        if (session == null) {
            return null;
        }
        AudioDeviceInfo routed = session.routedDevice();
        if (routed == null) {
            return null;
        }
        return toOutput(routed);
    }

    @Override
    public boolean selectOutput(@NonNull String outputId) {
        PlaybackSession session;
        synchronized (this) {
            preferredOutputId = outputId;
            session = activeSession;
        }
        AudioDeviceInfo device = findOutputDevice(outputId);
        if (device == null) {
            return false;
        }
        if (session == null) {
            // 没有活动音轨：记住选择，下一首播放时生效。
            return true;
        }
        return session.setPreferredDevice(device);
    }

    @Override
    public void release() {
        stop();
    }

    /**
     * 单次播放会话：独占一个 {@link AudioTrack} 的生命周期。
     * 外部线程只通过 {@link #cancel()} 发出取消信号并唤醒阻塞写；
     * 底层 {@code release()} 仅由工作线程在退出时单点执行，并用 {@code trackLock}
     * 保护所有短耗时控制/查询调用，彻底消除释放竞态与 NPE。
     */
    private static final class PlaybackSession {
        final AudioTrack track;
        final String filePath;
        final int sampleRate;
        final int bytesPerFrame;
        final long durationMs;
        final Runnable onCompletion;
        final CountDownLatch drainLatch = new CountDownLatch(1);
        final Object trackLock = new Object();

        volatile boolean stopped;
        private boolean released;
        @Nullable
        private volatile Thread worker;

        PlaybackSession(@NonNull AudioTrack track,
                        @NonNull String filePath,
                        int sampleRate,
                        int bytesPerFrame,
                        long durationMs,
                        @NonNull Runnable onCompletion) {
            this.track = track;
            this.filePath = filePath;
            this.sampleRate = sampleRate;
            this.bytesPerFrame = bytesPerFrame;
            this.durationMs = durationMs;
            this.onCompletion = onCompletion;
        }

        void attachWorker(@NonNull Thread thread) {
            this.worker = thread;
        }

        boolean armDrainMarker(long framesWritten, @NonNull Handler callbackHandler) {
            synchronized (trackLock) {
                if (stopped || released) {
                    return false;
                }
                track.setPlaybackPositionUpdateListener(
                        new AudioTrack.OnPlaybackPositionUpdateListener() {
                            @Override
                            public void onMarkerReached(AudioTrack ignored) {
                                drainLatch.countDown();
                            }

                            @Override
                            public void onPeriodicNotification(AudioTrack ignored) {
                            }
                        }, callbackHandler);
                int status = track.setNotificationMarkerPosition(
                        (int) Math.min(framesWritten, Integer.MAX_VALUE));
                return status == AudioTrack.SUCCESS;
            }
        }

        void cancel() {
            stopped = true;
            drainLatch.countDown();
            Thread thread = worker;
            if (thread != null) {
                thread.interrupt();
            }
            synchronized (trackLock) {
                if (released) {
                    return;
                }
                try {
                    track.pause();
                    track.flush();
                    track.stop();
                } catch (RuntimeException ignored) {
                    // 音轨可能已停止或未进入播放态，忽略即可；真正释放由工作线程 finally 完成。
                }
            }
        }

        void releaseTrack() {
            synchronized (trackLock) {
                if (released) {
                    return;
                }
                released = true;
                try {
                    track.setPlaybackPositionUpdateListener(null);
                } catch (RuntimeException ignored) {
                }
                try {
                    track.stop();
                } catch (RuntimeException ignored) {
                }
                try {
                    track.release();
                } catch (RuntimeException releaseFailure) {
                    AppLog.w("PcmPlayback", "release after playback failed", releaseFailure);
                }
            }
        }

        long positionMs() {
            synchronized (trackLock) {
                if (stopped || released) {
                    return 0L;
                }
                try {
                    long frames = track.getPlaybackHeadPosition() & 0xFFFFFFFFL;
                    if (frames <= 0L) {
                        return 0L;
                    }
                    return frames * 1000L / sampleRate;
                } catch (RuntimeException ignored) {
                    return 0L;
                }
            }
        }

        @Nullable
        AudioDeviceInfo routedDevice() {
            synchronized (trackLock) {
                if (stopped || released) {
                    return null;
                }
                try {
                    return track.getRoutedDevice();
                } catch (RuntimeException ignored) {
                    return null;
                }
            }
        }

        boolean setPreferredDevice(@NonNull AudioDeviceInfo device) {
            synchronized (trackLock) {
                if (stopped || released) {
                    return false;
                }
                try {
                    return track.setPreferredDevice(device);
                } catch (RuntimeException ignored) {
                    return false;
                }
            }
        }
    }

    private AudioManager manager() {
        if (audioManager == null) {
            audioManager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        }
        return audioManager;
    }

    @Nullable
    private AudioDeviceInfo findOutputDevice(@Nullable String outputId) {
        if (outputId == null) {
            return null;
        }
        AudioManager manager = manager();
        if (manager == null) {
            return null;
        }
        for (AudioDeviceInfo device : manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            if (device.isSink() && outputId.equals(String.valueOf(device.getId()))) {
                return device;
            }
        }
        return null;
    }

    @Nullable
    private static PlaybackOutput toOutput(@NonNull AudioDeviceInfo device) {
        PlaybackOutput.Kind kind = kindOf(device.getType());
        if (kind == null) {
            return null;
        }
        CharSequence product = device.getProductName();
        String label = product == null ? "" : product.toString();
        return new PlaybackOutput(String.valueOf(device.getId()), kind, label);
    }

    @Nullable
    private static PlaybackOutput.Kind kindOf(int type) {
        return switch (type) {
            case AudioDeviceInfo.TYPE_BLE_HEADSET,
                 AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                 AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> PlaybackOutput.Kind.EARBUDS;
            case AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> PlaybackOutput.Kind.PHONE_SPEAKER;
            case AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> PlaybackOutput.Kind.EARPIECE;
            case AudioDeviceInfo.TYPE_WIRED_HEADSET,
                 AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> PlaybackOutput.Kind.WIRED;
            case AudioDeviceInfo.TYPE_USB_HEADSET,
                 AudioDeviceInfo.TYPE_USB_DEVICE,
                 AudioDeviceInfo.TYPE_USB_ACCESSORY -> PlaybackOutput.Kind.USB;
            default -> null;
        };
    }

    private static boolean containsEquivalent(@NonNull List<PlaybackOutput> outputs,
                                              @NonNull PlaybackOutput candidate) {
        for (PlaybackOutput output : outputs) {
            if (output.kind() == candidate.kind() && output.label().equals(candidate.label())) {
                return true;
            }
        }
        return false;
    }
}
