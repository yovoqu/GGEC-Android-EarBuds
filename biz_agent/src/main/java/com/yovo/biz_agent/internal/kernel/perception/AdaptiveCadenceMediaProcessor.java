package com.yovo.biz_agent.internal.kernel.perception;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.media.MediaFrame;
import com.yovo.biz_agent.model.media.MediaModality;
import com.yovo.biz_agent.model.media.MediaPerceptionPolicy;
import com.yovo.biz_agent.model.media.PerceivedMediaFrame;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * 通用自适应节流与背压退避模态处理器：
 * <ul>
 *   <li>热身/稳态/省电三级动态采样间隔，杜绝固定帧率假设；</li>
 *   <li>助手播报或用户显式按压采集期间 O(1) 仅覆盖暂存最新 1 帧，退出背压后立即刷出；</li>
 *   <li>无论当前模型是否支持该模态，均持续更新 {@link #latest()} 供 MCP Resource 0ms 命中。</li>
 * </ul>
 */
public final class AdaptiveCadenceMediaProcessor implements MediaProcessor {

    private final MediaModality modality;
    private final MediaPerceptionPolicy policy;

    private int injectedCount;
    private long lastInjectedAtMs;
    @Nullable
    private PerceivedMediaFrame pendingWhilePaused;
    @Nullable
    private PerceivedMediaFrame latestPerceived;

    public AdaptiveCadenceMediaProcessor(
            @NonNull MediaModality modality,
            @NonNull MediaPerceptionPolicy policy) {
        this.modality = Objects.requireNonNull(modality, "modality");
        this.policy = Objects.requireNonNull(policy, "policy");
    }

    @NonNull
    @Override
    public MediaModality modality() {
        return modality;
    }

    @Override
    public synchronized void onFrame(
            @NonNull MediaFrame frame,
            boolean modelSupported,
            boolean assistantSpeaking,
            boolean userCapturing,
            boolean lowPower,
            long nowMs,
            @NonNull Consumer<PerceivedMediaFrame> emitter) {
        if (frame.payload().length == 0) {
            return;
        }
        long ts = frame.timestampMs() > 0L ? frame.timestampMs() : nowMs;
        PerceivedMediaFrame perceived = toPerceived(frame, ts);
        latestPerceived = perceived;
        if (!modelSupported) {
            return;
        }
        boolean paused = (assistantSpeaking && policy.pauseDuringAssistantSpeech())
                || (userCapturing && policy.pauseDuringUserCapture());
        if (paused) {
            pendingWhilePaused = perceived;
            return;
        }
        if (canEmitNow(nowMs, lowPower)) {
            pendingWhilePaused = null;
            emit(perceived, nowMs, emitter);
        }
    }

    @Override
    public synchronized void onBackpressureReleased(
            boolean modelSupported,
            boolean lowPower,
            long nowMs,
            @NonNull Consumer<PerceivedMediaFrame> emitter) {
        if (!modelSupported || pendingWhilePaused == null) {
            return;
        }
        if (canEmitNow(nowMs, lowPower)) {
            PerceivedMediaFrame snap = pendingWhilePaused;
            pendingWhilePaused = null;
            emit(snap, nowMs, emitter);
        }
    }

    @Nullable
    @Override
    public synchronized PerceivedMediaFrame latest() {
        return latestPerceived;
    }

    @Override
    public synchronized void reset() {
        injectedCount = 0;
        lastInjectedAtMs = 0L;
        pendingWhilePaused = null;
        latestPerceived = null;
    }

    private boolean canEmitNow(long nowMs, boolean lowPower) {
        if (lastInjectedAtMs == 0L) {
            return true;
        }
        long minInterval = lowPower
                ? policy.lowPowerIntervalMs()
                : (injectedCount < policy.warmupFrameCount()
                        ? policy.warmupIntervalMs()
                        : policy.steadyIntervalMs());
        return nowMs - lastInjectedAtMs >= minInterval;
    }

    private void emit(
            @NonNull PerceivedMediaFrame frame,
            long nowMs,
            @NonNull Consumer<PerceivedMediaFrame> emitter) {
        injectedCount++;
        lastInjectedAtMs = nowMs;
        emitter.accept(frame);
    }

    @NonNull
    private static PerceivedMediaFrame toPerceived(@NonNull MediaFrame frame, long capturedAtMs) {
        Map<String, String> attrs = new LinkedHashMap<>(frame.metadata());
        if (frame.width() > 0 && frame.height() > 0) {
            attrs.put("width", String.valueOf(frame.width()));
            attrs.put("height", String.valueOf(frame.height()));
        }
        if (frame.durationMs() > 0L) {
            attrs.put("duration_ms", String.valueOf(frame.durationMs()));
        }
        String summary = null;
        if (frame.modality() == MediaModality.TELEMETRY
                || (frame.modality() == MediaModality.DOCUMENT && frame.mimeType().startsWith("text/"))) {
            String raw = new String(frame.payload(), StandardCharsets.UTF_8).trim();
            summary = raw.length() > 512 ? raw.substring(0, 512) : raw;
        }
        return new PerceivedMediaFrame(
                frame.sourceId(),
                frame.modality(),
                frame.mimeType(),
                frame.payload(),
                capturedAtMs,
                summary,
                attrs);
    }
}
