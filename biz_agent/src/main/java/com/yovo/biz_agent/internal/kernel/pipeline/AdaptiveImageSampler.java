package com.yovo.biz_agent.internal.kernel.pipeline;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.spi.ResourceProvider;
import com.yovo.biz_agent.api.VisualInputStream;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.tool.ResourceDescriptor;

import java.util.List;
import java.util.Objects;

/**
 * 事件驱动自适应视觉帧采样器：
 * - 不做任何固定帧率假设
 * - 动态节流：前 15 帧最小间隔 3s，之后放宽至 8s（省电模式放宽至 15s）
 * - 播报期间退避：只覆盖保留最新 1 帧（O(1) 内存），播完回空闲立即刷出
 * - 同时作为 MCP ResourceProvider 暴露 resource://media/latest_frame 供工具 0ms 命中
 */
public final class AdaptiveImageSampler implements ResourceProvider {

    public static final String RESOURCE_URI_LATEST_FRAME = "resource://media/latest_frame";

    private static final int WARMUP_FRAME_COUNT = 15;
    private static final long WARMUP_INTERVAL_MS = 3_000L;
    private static final long STEADY_INTERVAL_MS = 8_000L;
    private static final long LOW_POWER_INTERVAL_MS = 15_000L;

    public interface ImageConsumer {
        void onSampledImage(@NonNull byte[] data, @NonNull String mimeType, long timestampMs);
    }

    public record Snapshot(@NonNull byte[] data, @NonNull String mimeType, long capturedAtMs) {
    }

    private final AgentClock clock;
    @Nullable
    private AgentSubscription streamSub;
    @Nullable
    private ImageConsumer output;
    private volatile boolean modelSpeaking;
    private volatile boolean lowPowerMode;
    private volatile boolean visualSupported = true;
    private int injectedCount;
    private long lastInjectedAtMs;
    @Nullable
    private Snapshot pendingWhileSpeaking;
    @Nullable
    private Snapshot latestFrame;

    public AdaptiveImageSampler(@NonNull AgentClock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public synchronized void attach(
            @NonNull VisualInputStream stream,
            boolean visualSupported,
            @NonNull ImageConsumer consumer) {
        detach();
        this.visualSupported = visualSupported;
        this.output = Objects.requireNonNull(consumer, "consumer");
        this.injectedCount = 0;
        this.lastInjectedAtMs = 0L;
        this.pendingWhileSpeaking = null;
        this.streamSub = stream.open(this::onIncomingFrame);
    }

    public synchronized void setVisualSupported(boolean supported) {
        this.visualSupported = supported;
    }

    public synchronized void setLowPowerMode(boolean lowPower) {
        this.lowPowerMode = lowPower;
    }

    public synchronized void setModelSpeaking(boolean speaking) {
        this.modelSpeaking = speaking;
        if (!speaking && pendingWhileSpeaking != null && visualSupported && output != null) {
            long now = clock.nowMs();
            if (canInjectNow(now)) {
                Snapshot snap = pendingWhileSpeaking;
                pendingWhileSpeaking = null;
                emit(snap, now);
            }
        }
    }

    @Nullable
    public synchronized Snapshot latestFrame() {
        return latestFrame;
    }

    public synchronized boolean isAttached() {
        return streamSub != null;
    }

    public synchronized void detach() {
        if (streamSub != null) {
            streamSub.cancel();
            streamSub = null;
        }
        output = null;
        pendingWhileSpeaking = null;
    }

    private synchronized void onIncomingFrame(
            @NonNull byte[] data,
            @NonNull String mimeType,
            long timestampMs) {
        if (data.length == 0) {
            return;
        }
        long now = timestampMs > 0 ? timestampMs : clock.nowMs();
        Snapshot snap = new Snapshot(data.clone(), mimeType, now);
        latestFrame = snap;
        if (!visualSupported || output == null) {
            return;
        }
        if (modelSpeaking) {
            pendingWhileSpeaking = snap;
            return;
        }
        if (canInjectNow(now)) {
            pendingWhileSpeaking = null;
            emit(snap, now);
        }
    }

    private boolean canInjectNow(long nowMs) {
        if (lastInjectedAtMs == 0L) {
            return true;
        }
        long minInterval = lowPowerMode
                ? LOW_POWER_INTERVAL_MS
                : (injectedCount < WARMUP_FRAME_COUNT ? WARMUP_INTERVAL_MS : STEADY_INTERVAL_MS);
        return nowMs - lastInjectedAtMs >= minInterval;
    }

    private void emit(@NonNull Snapshot snap, long nowMs) {
        ImageConsumer consumer = output;
        if (consumer == null) {
            return;
        }
        injectedCount++;
        lastInjectedAtMs = nowMs;
        consumer.onSampledImage(snap.data(), snap.mimeType(), snap.capturedAtMs());
    }

    @NonNull
    @Override
    public List<ResourceDescriptor> listResources() {
        return List.of(new ResourceDescriptor(
                RESOURCE_URI_LATEST_FRAME,
                "Latest Visual Frame",
                "Most recently sampled image frame from active visual input stream.",
                "image/jpeg"));
    }

    @Override
    public void read(@NonNull String uri, @NonNull ResourceCallback callback) {
        if (!RESOURCE_URI_LATEST_FRAME.equals(uri)) {
            callback.onError("Unsupported resource URI: " + uri);
            return;
        }
        Snapshot snap = latestFrame();
        if (snap == null) {
            callback.onError("No visual frame available");
            return;
        }
        long ageSec = Math.max(0L, (clock.nowMs() - snap.capturedAtMs()) / 1000L);
        callback.onResult(List.of(
                new ContentPart.Text("{\"available\":true,\"age_sec\":" + ageSec + "}"),
                new ContentPart.Image(snap.data(), snap.mimeType(), snap.capturedAtMs())));
    }
}
