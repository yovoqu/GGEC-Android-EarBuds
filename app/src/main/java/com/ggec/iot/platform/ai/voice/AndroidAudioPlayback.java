package com.ggec.iot.platform.ai.voice;

import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioTrack;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.port.AiAudioOutputRoute;
import com.ggec.iot.domain.ai.port.AiAudioPlayback;
import com.ggec.iot.platform.ai.voice.AudioRouteStateMachine.PlaybackProfile;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;

/**
 * {@link AiAudioPlayback} 的 Android 实现：一条 {@link AudioTrack} 流式写入，加一条排空线程。
 *
 * <p>音频输出路由（AudioManager 模式、通信设备锁定、蓝牙热插拔重锚定与释放）全部委托给
 * {@link AndroidAudioRouter} 与 {@link AudioRouteStateMachine}；本类专注轨道生命周期、
 * 队列排空与已播进度记账：</p>
 * <ul>
 *   <li>构建 {@link AudioTrack} 时严格按当前 {@link PlaybackProfile} 选择
 *       {@code USAGE_VOICE_COMMUNICATION}（扬声器/听筒）或 {@code USAGE_MEDIA}（蓝牙），
 *       并在 {@code play()} 之前绑定 {@code setPreferredDevice} 与音量；</li>
 *   <li>支持运行期采样率变更或跨路由档位切换时平滑重建 {@link AudioTrack}，不丢未播队列与进度。</li>
 * </ul>
 */
public final class AndroidAudioPlayback implements AiAudioPlayback {

    /** 队列上限 1MB ≈ 16kHz/16bit 单声道 32 秒：超过就丢最旧的，音频不许越播越延迟。 */
    private static final int MAX_QUEUED_BYTES = 1 << 20;

    private static final long STOP_JOIN_MILLIS = 500L;
    private static final int DEFAULT_SAMPLE_RATE_HZ = 24_000;

    private final Object lock = new Object();
    private final Deque<Chunk> queue = new ArrayDeque<>();
    private final AndroidAudioRouter router;

    /** 排队的一段音频：除了字节，还要记住它属于哪一条回答，截断才能落到正确的 item 上。 */
    private record Chunk(byte[] pcm16, String itemId, int contentIndex) {
    }

    // 以下字段由 lock 保护。
    @Nullable
    private AudioTrack track;
    @Nullable
    private PlaybackProfile trackProfile;
    /** 播放进度：只记真正写进 AudioTrack 的字节，用来算打断时的截断毫秒。 */
    @Nullable
    private String playedItemId;
    private int playedContentIndex;
    private long playedBytes;
    private int playedSampleRateHz = DEFAULT_SAMPLE_RATE_HZ;
    @Nullable
    private Thread writer;
    private int queuedBytes;
    private boolean playbackOpen;
    private boolean running;

    public AndroidAudioPlayback(@NonNull Context context) {
        Objects.requireNonNull(context, "context");
        this.router = new AndroidAudioRouter(context, new RouterBridge());
    }

    @Override
    public void start(int sampleRateHz) {
        int rate = sampleRateHz > 0 ? sampleRateHz : DEFAULT_SAMPLE_RATE_HZ;
        // 确保系统路由已按当前期望档位激活，再按对应 AudioAttributes 创建 AudioTrack。
        router.activate(router.desiredRoute());
        PlaybackProfile profile = router.activeProfile();
        openOrRebuildTrack(rate, profile, true);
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
            while (queuedBytes > MAX_QUEUED_BYTES && !queue.isEmpty()) {
                queuedBytes -= queue.removeFirst().pcm16().length;
            }
            lock.notifyAll();
        }
    }

    @Override
    public void flush() {
        AudioTrack active;
        synchronized (lock) {
            queue.clear();
            queuedBytes = 0;
            active = track;
        }
        if (active == null || active.getState() != AudioTrack.STATE_INITIALIZED) {
            return;
        }
        try {
            active.pause();
            active.flush();
            active.play();
        } catch (RuntimeException ignored) {
        }
    }

    @Override
    public Heard captureHeard() {
        synchronized (lock) {
            if (playedItemId == null || playedBytes <= 0) {
                playedItemId = null;
                playedBytes = 0;
                return null;
            }
            int elapsedMs = (int) Math.min(Integer.MAX_VALUE,
                    playedBytes / 2L * 1000L / Math.max(1, playedSampleRateHz));
            Heard heard = new Heard(playedItemId, playedContentIndex, elapsedMs);
            playedItemId = null;
            playedBytes = 0;
            return heard;
        }
    }

    @Override
    public void setOutputRoute(@NonNull AiAudioOutputRoute route) {
        Objects.requireNonNull(route, "route");
        router.applyRoute(route);
    }

    @Override
    public void stop() {
        AudioTrack stopping;
        Thread working;
        synchronized (lock) {
            playbackOpen = false;
            running = false;
            queue.clear();
            queuedBytes = 0;
            stopping = track;
            track = null;
            trackProfile = null;
            working = writer;
            writer = null;
            lock.notifyAll();
        }
        releaseTrack(stopping, working);
        router.release();
    }

    /**
     * 打开或重建 {@link AudioTrack}。
     *
     * @param clearQueueOnRebuild 采样率变更时清空旧采样率残留队列；仅路由档位切换时保留队列无缝续播。
     */
    private void openOrRebuildTrack(int rate, @NonNull PlaybackProfile profile, boolean clearQueueOnRebuild) {
        AudioTrack previousTrack = null;
        Thread previousWriter = null;
        synchronized (lock) {
            playbackOpen = true;
            if (track != null && playedSampleRateHz == rate && trackProfile == profile) {
                return;
            }
            if (track != null) {
                running = false;
                if (clearQueueOnRebuild) {
                    queue.clear();
                    queuedBytes = 0;
                }
                previousTrack = track;
                track = null;
                trackProfile = null;
                previousWriter = writer;
                writer = null;
                lock.notifyAll();
            }
        }
        if (previousTrack != null) {
            releaseTrack(previousTrack, previousWriter);
        }

        AudioDeviceInfo preferredDevice = router.resolvePreferredOutputDevice(profile);
        float volume = router.currentVolume();

        synchronized (lock) {
            if (!playbackOpen) {
                return;
            }
            AudioTrack created = buildTrack(rate, profile, preferredDevice, volume);
            track = created;
            trackProfile = profile;
            playedSampleRateHz = rate;
            running = true;
            writer = new Thread(this::drainQueue, "ai-voice-playback");
            writer.setDaemon(true);
            writer.start();
            lock.notifyAll();
        }
    }

    @NonNull
    private static AudioTrack buildTrack(
            int rate,
            @NonNull PlaybackProfile profile,
            @Nullable AudioDeviceInfo preferredDevice,
            float volume) {
        int minBufferBytes = AudioTrack.getMinBufferSize(
                rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        int bufferBytes = Math.max(minBufferBytes > 0 ? minBufferBytes : rate, 4096) * 2;
        AudioTrack created = new AudioTrack.Builder()
                .setAudioAttributes(AndroidAudioRouter.buildAudioAttributes(profile))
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
            throw new IllegalStateException("AudioTrack init failed");
        }
        // 在 play() 之前绑定首选输出设备与音量，避免首帧被系统错误路由到蓝牙。
        try {
            created.setPreferredDevice(preferredDevice);
        } catch (RuntimeException ignored) {
        }
        created.setVolume(volume);
        created.play();
        return created;
    }

    private static void releaseTrack(@Nullable AudioTrack stopping, @Nullable Thread working) {
        if (working != null && working != Thread.currentThread()) {
            try {
                working.join(STOP_JOIN_MILLIS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        if (stopping != null) {
            try {
                if (stopping.getState() == AudioTrack.STATE_INITIALIZED) {
                    stopping.pause();
                    stopping.flush();
                }
                stopping.stop();
            } catch (RuntimeException ignored) {
            }
            try {
                stopping.release();
            } catch (RuntimeException ignored) {
            }
        }
    }

    /** 排空线程：队列空就等，有数据就阻塞写。写失败说明设备没了，直接退出，不空转。 */
    private void drainQueue() {
        while (true) {
            Chunk chunk;
            AudioTrack active;
            synchronized (lock) {
                while (running && queue.isEmpty()) {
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
                chunk = queue.removeFirst();
                queuedBytes -= chunk.pcm16().length;
                active = track;
            }
            if (active == null) {
                return;
            }
            int written = active.write(chunk.pcm16(), 0, chunk.pcm16().length);
            if (written < 0) {
                return;
            }
            synchronized (lock) {
                String id = chunk.itemId();
                if (id != null && !id.equals(playedItemId)) {
                    playedItemId = id;
                    playedContentIndex = chunk.contentIndex();
                    playedBytes = 0;
                }
                if (id != null) {
                    playedBytes += written;
                }
            }
        }
    }

    private final class RouterBridge implements AndroidAudioRouter.TrackBridge {

        @Override
        public void onUpdatePreferredDevice(@Nullable AudioDeviceInfo device) {
            AudioTrack active;
            synchronized (lock) {
                active = track;
            }
            if (active != null && active.getState() == AudioTrack.STATE_INITIALIZED) {
                try {
                    active.setPreferredDevice(device);
                } catch (RuntimeException ignored) {
                }
            }
        }

        @Override
        public void onRebuildTrack(@NonNull PlaybackProfile profile) {
            int rate;
            synchronized (lock) {
                if (!playbackOpen || track == null || trackProfile == profile) {
                    return;
                }
                rate = playedSampleRateHz;
            }
            try {
                openOrRebuildTrack(rate, profile, false);
            } catch (RuntimeException ignored) {
            }
        }

        @Override
        public void onSetVolume(float volume) {
            AudioTrack active;
            synchronized (lock) {
                active = track;
            }
            if (active != null && active.getState() == AudioTrack.STATE_INITIALIZED) {
                try {
                    active.setVolume(volume);
                } catch (RuntimeException ignored) {
                }
            }
        }
    }
}
