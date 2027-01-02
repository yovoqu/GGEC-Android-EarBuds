package com.yovo.biz_agent.internal.kernel.pipeline;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.AudioInputStream;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.model.session.AgentError;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 上行音频帧管线：
 * AudioInputStream -&gt; PcmLevelMeter -&gt; EnergySpeechGate（始终调用以保证 bypass 切换刷出预缓冲）-&gt; 有状态 PcmResampler -&gt; 输出消费者。
 */
public final class AudioUplinkPipeline {

    public interface OutputConsumer {
        void onAudioFrame(@NonNull byte[] resampledPcm16);

        void onAudioLevel(float normalizedLevel);

        void onStreamError(@NonNull AgentError error);
    }

    private final AgentClock clock;
    private final Object pipelineLock = new Object();
    private final PcmLevelMeter levelMeter = new PcmLevelMeter();
    private final EnergySpeechGate speechGate = new EnergySpeechGate();
    private final PcmResampler resampler = new PcmResampler();

    @Nullable
    private AudioInputStream currentStream;
    @Nullable
    private AgentSubscription streamSub;
    private volatile int targetSampleRateHz = 24_000;
    private volatile boolean localGateEnabled;
    private volatile boolean muted;
    private volatile boolean paused;
    private volatile boolean uplinkGated;

    public AudioUplinkPipeline(@NonNull AgentClock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public synchronized void attach(
            @NonNull AudioInputStream stream,
            int targetSampleRateHz,
            boolean enableLocalGate,
            @NonNull OutputConsumer output) {
        detach();
        Objects.requireNonNull(stream, "stream");
        Objects.requireNonNull(output, "output");
        this.currentStream = stream;
        synchronized (pipelineLock) {
            this.targetSampleRateHz = targetSampleRateHz > 0 ? targetSampleRateHz : 24_000;
            this.localGateEnabled = enableLocalGate;
            this.levelMeter.reset();
            this.speechGate.reset();
            this.speechGate.setBypass(!enableLocalGate);
            this.resampler.reset();
        }

        this.streamSub = stream.open(new AudioInputStream.AudioFrameConsumer() {
            @Override
            public void onPcm16(@NonNull byte[] pcm16, int sampleRateHz, long timestampMs) {
                if (pcm16.length < 2) {
                    return;
                }
                float level;
                List<byte[]> resampledFrames;
                synchronized (pipelineLock) {
                    if (muted || paused || uplinkGated) {
                        return;
                    }
                    level = levelMeter.update(pcm16);
                    long ts = timestampMs > 0 ? timestampMs : clock.nowMs();
                    boolean bypassGate = !localGateEnabled;
                    List<byte[]> frames = speechGate.process(pcm16, sampleRateHz, ts, bypassGate);
                    int outRate = targetSampleRateHz;
                    if (frames.isEmpty()) {
                        resampledFrames = List.of();
                    } else {
                        resampledFrames = new ArrayList<>(frames.size());
                        for (byte[] f : frames) {
                            byte[] resampled = resampler.process(f, sampleRateHz, outRate);
                            if (resampled.length > 0) {
                                resampledFrames.add(resampled);
                            }
                        }
                    }
                }
                output.onAudioLevel(level);
                for (byte[] resampled : resampledFrames) {
                    output.onAudioFrame(resampled);
                }
            }

            @Override
            public void onError(@NonNull AgentError error) {
                output.onStreamError(error);
            }
        });
    }

    public void setTargetSampleRateHz(int sampleRateHz) {
        if (sampleRateHz <= 0) {
            return;
        }
        synchronized (pipelineLock) {
            if (sampleRateHz != this.targetSampleRateHz) {
                this.targetSampleRateHz = sampleRateHz;
                this.resampler.reset();
            }
        }
    }

    public int targetSampleRateHz() {
        return targetSampleRateHz;
    }

    public void setLocalGateEnabled(boolean enabled) {
        synchronized (pipelineLock) {
            this.localGateEnabled = enabled;
            this.speechGate.setBypass(!enabled);
        }
    }

    public void setMuted(boolean muted) {
        synchronized (pipelineLock) {
            this.muted = muted;
            if (muted) {
                levelMeter.reset();
            }
        }
    }

    public void setPaused(boolean paused) {
        synchronized (pipelineLock) {
            this.paused = paused;
            if (paused) {
                resampler.reset();
            }
        }
    }

    /** 实时内核将音频门控状态（MUTED/GATED）下推至采集线程，实现 O(1) 零分配短路丢弃。 */
    public void setUplinkGated(boolean gated) {
        synchronized (pipelineLock) {
            boolean wasGated = this.uplinkGated;
            this.uplinkGated = gated;
            if (gated && !wasGated) {
                resampler.reset();
            }
        }
    }

    public boolean isUplinkGated() {
        return uplinkGated;
    }

    public boolean isLocalGateEnabled() {
        return localGateEnabled;
    }

    public boolean isPaused() {
        return paused;
    }

    @Nullable
    public synchronized AudioInputStream currentStream() {
        return currentStream;
    }

    public synchronized void detach() {
        if (streamSub != null) {
            streamSub.cancel();
            streamSub = null;
        }
        currentStream = null;
        synchronized (pipelineLock) {
            levelMeter.reset();
            speechGate.reset();
            resampler.reset();
        }
    }
}
