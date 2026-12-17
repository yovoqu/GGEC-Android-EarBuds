package com.ggec.iot.data.ai.voice;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.model.AiFailureKind;
import com.ggec.iot.domain.ai.port.AiAudioCapture;
import com.ggec.iot.domain.ai.port.AiClock;
import com.ggec.iot.domain.ai.port.AiRealtimeInput;
import com.ggec.iot.domain.ai.port.AiRealtimeLink;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 音频上行处理管线：连接 {@link AiAudioCapture} 与 {@link AiRealtimeLink}。
 *
 * <p>核心职责：</p>
 * <ul>
 *   <li><b>代际令牌（Generation Token）</b>：每次启停递增代数，旧采集线程的残余帧按代数 O(1) 丢弃；</li>
 *   <li><b>闸门闭合零开销快路径</b>：静音或半双工助手发言期间 {@code uplinkEnabled == false}，
 *       采集回调直接返回，不做重采样、不做 dBFS 运算、不写网络、不派发电平事件；</li>
 *   <li><b>速率全自动适配</b>：按采集每帧实际采样率自适应重采样到协商线速率；</li>
 *   <li><b>电平节流聚合</b>：在采集线程算好 dBFS 后仅按节流间隔通知一次浮点值。</li>
 * </ul>
 */
final class AudioUplinkPipeline {

    private static final long LEVEL_INTERVAL_MS = 45L;
    private static final float LEVEL_DELTA_THRESHOLD = 0.02f;

    @FunctionalInterface
    interface LevelConsumer {
        void onLevel(float level);
    }

    @FunctionalInterface
    interface FailureConsumer {
        void onFailure(@NonNull AiFailureKind kind, @NonNull String detail);
    }

    private final AiAudioCapture capture;
    private final AiRealtimeLink link;
    private final AiClock clock;
    private final LevelConsumer levelConsumer;
    private final FailureConsumer failureConsumer;

    private final Object controlLock = new Object();
    private final Object resampleLock = new Object();
    private final Object meterLock = new Object();
    private final AtomicLong generation = new AtomicLong();
    private final PcmResampler resampler = new PcmResampler();

    private volatile int wireSampleRateHz;
    private volatile boolean active;
    private volatile boolean uplinkEnabled;

    private long lastLevelAtMs;
    private float lastEmittedLevel;

    AudioUplinkPipeline(
            @NonNull AiAudioCapture capture,
            @NonNull AiRealtimeLink link,
            @NonNull AiClock clock,
            @NonNull LevelConsumer levelConsumer,
            @NonNull FailureConsumer failureConsumer) {
        this.capture = Objects.requireNonNull(capture, "capture");
        this.link = Objects.requireNonNull(link, "link");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.levelConsumer = Objects.requireNonNull(levelConsumer, "levelConsumer");
        this.failureConsumer = Objects.requireNonNull(failureConsumer, "failureConsumer");
    }

    /** 启动上行管线并绑定目标协议线速率。 */
    void start(int wireSampleRateHz) {
        if (wireSampleRateHz <= 0) {
            throw new IllegalArgumentException("wireSampleRateHz must be positive");
        }
        boolean wasActive;
        long gen;
        synchronized (controlLock) {
            wasActive = active;
            active = true;
            this.wireSampleRateHz = wireSampleRateHz;
            gen = generation.incrementAndGet();
        }
        if (wasActive) {
            stopQuietly();
        }
        resetProcessingState();
        startCapture(gen);
    }

    /** 开关上行闸门；关闭时采集帧在入口直接短路跳过。 */
    void setEnabled(boolean enabled) {
        this.uplinkEnabled = enabled;
        if (!enabled) {
            synchronized (meterLock) {
                lastEmittedLevel = 0f;
            }
        }
    }

    /** 停止管线与采集器并重置处理状态，保证幂等。 */
    void stop() {
        boolean wasActive;
        synchronized (controlLock) {
            generation.incrementAndGet();
            wasActive = active;
            active = false;
            wireSampleRateHz = 0;
            uplinkEnabled = false;
        }
        if (wasActive) {
            stopQuietly();
        }
        resetProcessingState();
    }

    private void startCapture(long gen) {
        if (generation.get() != gen) {
            return;
        }
        try {
            capture.start(new AiAudioCapture.Listener() {
                @Override
                public void onPcm(@NonNull byte[] pcm16, int sampleRateHz) {
                    onCapturePcm(gen, pcm16, sampleRateHz);
                }

                @Override
                public void onFailure(@NonNull AiFailureKind kind, @NonNull String detail) {
                    if (generation.get() == gen) {
                        failureConsumer.onFailure(kind, detail);
                    }
                }
            });
        } catch (RuntimeException broken) {
            if (generation.get() == gen) {
                String message = broken.getMessage();
                failureConsumer.onFailure(AiFailureKind.UNKNOWN,
                        message == null || message.isBlank()
                                ? broken.getClass().getSimpleName()
                                : message);
            }
            return;
        }
        if (generation.get() != gen) {
            stopQuietly();
        }
    }

    private void onCapturePcm(long gen, @Nullable byte[] pcm16, int sampleRateHz) {
        if (generation.get() != gen || !uplinkEnabled) {
            return;
        }
        if (pcm16 == null || pcm16.length < 2 || sampleRateHz <= 0) {
            return;
        }
        int targetRate = wireSampleRateHz;
        if (targetRate <= 0) {
            return;
        }

        float level = PcmLevelMeter.levelOf(pcm16);
        emitLevelIfDue(gen, level);

        byte[] payload;
        synchronized (resampleLock) {
            if (generation.get() != gen || !uplinkEnabled) {
                return;
            }
            payload = resampler.resample(pcm16, sampleRateHz, targetRate);
        }
        if (payload.length == 0 || generation.get() != gen || !uplinkEnabled) {
            return;
        }
        try {
            link.send(new AiRealtimeInput.Audio(payload, targetRate));
        } catch (RuntimeException ignored) {
            // 上行失败由链路错误事件上报，不中断采集线程。
        }
    }

    private void emitLevelIfDue(long gen, float level) {
        long now = clock.now();
        boolean emit = false;
        synchronized (meterLock) {
            if (now - lastLevelAtMs >= LEVEL_INTERVAL_MS
                    || Math.abs(level - lastEmittedLevel) >= LEVEL_DELTA_THRESHOLD) {
                lastLevelAtMs = now;
                lastEmittedLevel = level;
                emit = true;
            }
        }
        if (emit && generation.get() == gen && uplinkEnabled) {
            levelConsumer.onLevel(level);
        }
    }

    private void resetProcessingState() {
        synchronized (resampleLock) {
            resampler.reset();
        }
        synchronized (meterLock) {
            lastLevelAtMs = 0L;
            lastEmittedLevel = 0f;
        }
    }

    private void stopQuietly() {
        try {
            capture.stop();
        } catch (RuntimeException ignored) {
        }
    }
}
