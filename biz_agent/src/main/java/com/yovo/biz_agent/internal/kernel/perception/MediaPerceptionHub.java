package com.yovo.biz_agent.internal.kernel.perception;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.MediaInputSource;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.model.media.MediaFrame;
import com.yovo.biz_agent.model.media.MediaModality;
import com.yovo.biz_agent.model.media.MediaPerceptionPolicy;
import com.yovo.biz_agent.model.media.MediaPerceptionSnapshot;
import com.yovo.biz_agent.model.media.PerceivedMediaFrame;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.tool.ResourceDescriptor;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * 统一媒体感知中枢（纯 Java 21，模态无关、严格解耦数据源与消费端）：
 * <ul>
 *   <li>管理任意数量与模态的 {@link MediaInputSource} 生命周期（图像、视频、文档、传感遥测等）；</li>
 *   <li>按模态分派至可插拔 {@link MediaProcessor} 完成节流、背压与功耗控制；</li>
 *   <li>作为标准 MCP {@code ResourceProvider} 统一暴露 {@code perception://media/latest/{modality}}。</li>
 * </ul>
 */
public final class MediaPerceptionHub implements MediaPerceptionPort {

    public static final String URI_PREFIX_LATEST = "perception://media/latest/";
    public static final String URI_LATEST_IMAGE = URI_PREFIX_LATEST + "image";
    public static final String URI_LATEST_VIDEO = URI_PREFIX_LATEST + "video";
    public static final String URI_LATEST_DOCUMENT = URI_PREFIX_LATEST + "document";
    public static final String URI_LATEST_TELEMETRY = URI_PREFIX_LATEST + "telemetry";

    private record SourceBinding(
            @NonNull String sourceId,
            @NonNull MediaModality modality,
            @NonNull AgentSubscription subscription,
            @NonNull Consumer<PerceivedMediaFrame> consumer) {
    }

    private final AgentClock clock;
    private final Map<MediaModality, MediaProcessor> processors = new EnumMap<>(MediaModality.class);
    private final Map<String, SourceBinding> activeSources = new LinkedHashMap<>();
    private final Map<MediaModality, Long> lastFrameAtMs = new EnumMap<>(MediaModality.class);

    private Set<MediaModality> supportedModalities = EnumSet.of(
            MediaModality.IMAGE, MediaModality.VIDEO, MediaModality.DOCUMENT, MediaModality.TELEMETRY);
    private boolean assistantSpeaking;
    private boolean userCapturing;
    private boolean lowPowerMode;
    @Nullable
    private Consumer<PerceivedMediaFrame> primaryObserverHook;
    private final CopyOnWriteArrayList<Consumer<PerceivedMediaFrame>> observerHooks =
            new CopyOnWriteArrayList<>();

    public MediaPerceptionHub(@NonNull AgentClock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
        registerProcessor(new AdaptiveCadenceMediaProcessor(MediaModality.IMAGE, MediaPerceptionPolicy.DEFAULT_IMAGE));
        registerProcessor(new AdaptiveCadenceMediaProcessor(MediaModality.VIDEO, MediaPerceptionPolicy.DEFAULT_VIDEO));
        registerProcessor(new AdaptiveCadenceMediaProcessor(MediaModality.DOCUMENT, MediaPerceptionPolicy.IMMEDIATE));
        registerProcessor(new AdaptiveCadenceMediaProcessor(MediaModality.TELEMETRY, MediaPerceptionPolicy.IMMEDIATE));
    }

    public synchronized void registerProcessor(@NonNull MediaProcessor processor) {
        Objects.requireNonNull(processor, "processor");
        processors.put(processor.modality(), processor);
    }

    public synchronized void setObserverHook(@Nullable Consumer<PerceivedMediaFrame> observerHook) {
        if (this.primaryObserverHook != null) {
            observerHooks.remove(this.primaryObserverHook);
        }
        this.primaryObserverHook = observerHook;
        if (observerHook != null) {
            observerHooks.addIfAbsent(observerHook);
        }
    }

    @NonNull
    public AgentSubscription addObserverHook(@NonNull Consumer<PerceivedMediaFrame> observerHook) {
        Objects.requireNonNull(observerHook, "observerHook");
        observerHooks.addIfAbsent(observerHook);
        return () -> {
            synchronized (MediaPerceptionHub.this) {
                if (primaryObserverHook == observerHook) {
                    primaryObserverHook = null;
                }
            }
            observerHooks.remove(observerHook);
        };
    }

    @Override
    public synchronized void attachSource(
            @NonNull MediaInputSource source,
            @NonNull Consumer<PerceivedMediaFrame> uplinkConsumer) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(uplinkConsumer, "uplinkConsumer");
        String sourceId = source.descriptor().sourceId();
        MediaModality modality = source.descriptor().modality();
        detachSource(sourceId);
        AgentSubscription sub = source.open(
                frame -> onIncomingFrame(sourceId, frame, uplinkConsumer),
                error -> {
                    // 非致命单帧采集错误不撕毁感知中枢与其他健康模态源
                });
        activeSources.put(sourceId, new SourceBinding(sourceId, modality, sub, uplinkConsumer));
    }

    @Override
    public synchronized void detachSource(@NonNull String sourceId) {
        SourceBinding removed = activeSources.remove(sourceId);
        if (removed != null) {
            removed.subscription().cancel();
        }
    }

    @Override
    public synchronized void detachSources(@NonNull Collection<String> sourceIds) {
        Objects.requireNonNull(sourceIds, "sourceIds");
        for (String sourceId : sourceIds) {
            if (sourceId != null) {
                detachSource(sourceId);
            }
        }
        if (activeSources.isEmpty()) {
            assistantSpeaking = false;
            userCapturing = false;
        }
    }

    @Override
    public synchronized void detachAll() {
        for (SourceBinding binding : new ArrayList<>(activeSources.values())) {
            binding.subscription().cancel();
        }
        activeSources.clear();
        for (MediaProcessor processor : processors.values()) {
            processor.reset();
        }
        lastFrameAtMs.clear();
        assistantSpeaking = false;
        userCapturing = false;
    }

    @Override
    public synchronized void updateModelCapabilities(@NonNull Set<ModelCapability> capabilities) {
        EnumSet<MediaModality> next = EnumSet.of(MediaModality.DOCUMENT, MediaModality.TELEMETRY);
        if (capabilities.contains(ModelCapability.VISION_IMAGE)) {
            next.add(MediaModality.IMAGE);
            next.add(MediaModality.VIDEO);
        }
        if (capabilities.contains(ModelCapability.AUDIO_BIDI)) {
            next.add(MediaModality.AUDIO);
        }
        this.supportedModalities = next;
    }

    @Override
    public synchronized void onAssistantSpeakingChanged(boolean speaking) {
        boolean wasPaused = assistantSpeaking || userCapturing;
        this.assistantSpeaking = speaking;
        boolean nowPaused = assistantSpeaking || userCapturing;
        if (wasPaused && !nowPaused) {
            releaseBackpressureLocked();
        }
    }

    @Override
    public synchronized void onUserCaptureActiveChanged(boolean capturing) {
        boolean wasPaused = assistantSpeaking || userCapturing;
        this.userCapturing = capturing;
        boolean nowPaused = assistantSpeaking || userCapturing;
        if (wasPaused && !nowPaused) {
            releaseBackpressureLocked();
        }
    }

    @Override
    public synchronized void onLowPowerChanged(boolean lowPower) {
        this.lowPowerMode = lowPower;
    }

    @NonNull
    @Override
    public synchronized MediaPerceptionSnapshot snapshot() {
        EnumSet<MediaModality> active = EnumSet.noneOf(MediaModality.class);
        for (SourceBinding binding : activeSources.values()) {
            active.add(binding.modality());
        }
        return new MediaPerceptionSnapshot(active, supportedModalities, lastFrameAtMs, lowPowerMode);
    }

    @Nullable
    @Override
    public synchronized PerceivedMediaFrame latest(@NonNull MediaModality modality) {
        MediaProcessor processor = processors.get(modality);
        return processor != null ? processor.latest() : null;
    }

    /**
     * Ingests a standalone ambient media frame even when no realtime WebSocket session or
     * {@link MediaInputSource} uplink consumer is attached. Updates {@link #latest(MediaModality)}
     * (and MCP {@code perception://media/latest/{modality}}) and notifies {@code observerHook}
     * immediately on every non-empty frame.
     */
    public void ingestStandaloneFrame(@NonNull MediaFrame frame) {
        Objects.requireNonNull(frame, "frame");
        if (frame.payload().length == 0) {
            return;
        }
        MediaProcessor processor;
        boolean lowPower;
        long now;
        long ts;
        synchronized (this) {
            processor = processors.get(frame.modality());
            if (processor == null) {
                return;
            }
            now = clock.nowMs();
            ts = frame.timestampMs() > 0L ? frame.timestampMs() : now;
            lastFrameAtMs.put(frame.modality(), ts);
            lowPower = lowPowerMode;
        }
        PerceivedMediaFrame perceived = AdaptiveCadenceMediaProcessor.toPerceived(frame, ts);
        processor.onFrame(frame, false, false, false, lowPower, now, ignored -> {
        });
        notifyObserverHooks(perceived);
    }

    private void onIncomingFrame(
            @NonNull String sourceId,
            @NonNull MediaFrame frame,
            @NonNull Consumer<PerceivedMediaFrame> uplinkConsumer) {
        if (frame.payload().length == 0) {
            return;
        }
        MediaProcessor processor;
        boolean supported;
        boolean speaking;
        boolean capturing;
        boolean lowPower;
        long now;
        long ts;
        synchronized (this) {
            if (!activeSources.containsKey(sourceId)) {
                return;
            }
            processor = processors.get(frame.modality());
            if (processor == null) {
                return;
            }
            now = clock.nowMs();
            ts = frame.timestampMs() > 0L ? frame.timestampMs() : now;
            lastFrameAtMs.put(frame.modality(), ts);
            supported = supportedModalities.contains(frame.modality());
            speaking = assistantSpeaking;
            capturing = userCapturing;
            lowPower = lowPowerMode;
        }
        if (!observerHooks.isEmpty()) {
            notifyObserverHooks(AdaptiveCadenceMediaProcessor.toPerceived(frame, ts));
        }
        processor.onFrame(frame, supported, speaking, capturing, lowPower, now, uplinkConsumer);
    }

    private void notifyObserverHooks(@NonNull PerceivedMediaFrame perceived) {
        for (Consumer<PerceivedMediaFrame> hook : observerHooks) {
            hook.accept(perceived);
        }
    }

    private void releaseBackpressureLocked() {
        long now = clock.nowMs();
        for (SourceBinding binding : new ArrayList<>(activeSources.values())) {
            MediaProcessor processor = processors.get(binding.modality());
            if (processor == null) {
                continue;
            }
            boolean supported = supportedModalities.contains(binding.modality());
            processor.onBackpressureReleased(supported, lowPowerMode, now, binding.consumer());
        }
    }

    @NonNull
    @Override
    public List<ResourceDescriptor> listResources() {
        return List.of(
                new ResourceDescriptor(URI_LATEST_IMAGE, "Latest Perceived Image",
                        "Most recent sampled image frame from active media perception sources.", "image/jpeg"),
                new ResourceDescriptor(URI_LATEST_VIDEO, "Latest Perceived Video Frame",
                        "Most recent video keyframe or clip sample from active media perception sources.", "video/mp4"),
                new ResourceDescriptor(URI_LATEST_DOCUMENT, "Latest Perceived Document",
                        "Most recent document page or capture from active media perception sources.", "application/octet-stream"),
                new ResourceDescriptor(URI_LATEST_TELEMETRY, "Latest Perceived Telemetry",
                        "Most recent structured telemetry snapshot from active media perception sources.", "application/json"));
    }

    @Override
    public void read(@NonNull String uri, @NonNull ResourceCallback callback) {
        if (!uri.startsWith(URI_PREFIX_LATEST)) {
            callback.onError("Unsupported perception resource URI: " + uri);
            return;
        }
        String suffix = uri.substring(URI_PREFIX_LATEST.length()).trim().toUpperCase(Locale.ROOT);
        MediaModality modality;
        try {
            modality = MediaModality.valueOf(suffix);
        } catch (IllegalArgumentException ex) {
            callback.onError("Unknown media modality URI: " + uri);
            return;
        }
        PerceivedMediaFrame snap = latest(modality);
        if (snap == null) {
            callback.onError("No perceived frame available for modality: " + modality.name().toLowerCase(Locale.ROOT));
            return;
        }
        long ageSec = Math.max(0L, (clock.nowMs() - snap.capturedAtMs()) / 1_000L);
        List<ContentPart> parts = new ArrayList<>(2);
        parts.add(new ContentPart.Text(
                "{\"available\":true,\"modality\":\"" + modality.name().toLowerCase(Locale.ROOT)
                        + "\",\"age_sec\":" + ageSec + "}"));
        if (modality == MediaModality.IMAGE || snap.mimeType().startsWith("image/")) {
            parts.add(new ContentPart.Image(snap.payload(), snap.mimeType(), snap.capturedAtMs()));
        } else if (snap.textSummary() != null && !snap.textSummary().isBlank()) {
            parts.add(new ContentPart.Text(snap.textSummary()));
        }
        callback.onResult(parts);
    }
}
