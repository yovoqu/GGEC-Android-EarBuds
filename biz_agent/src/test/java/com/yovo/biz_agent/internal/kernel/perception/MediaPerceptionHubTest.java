package com.yovo.biz_agent.internal.kernel.perception;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.MediaInputSource;
import com.yovo.biz_agent.model.media.MediaFrame;
import com.yovo.biz_agent.model.media.MediaModality;
import com.yovo.biz_agent.model.media.MediaPerceptionSnapshot;
import com.yovo.biz_agent.model.media.MediaSourceDescriptor;
import com.yovo.biz_agent.model.media.PerceivedMediaFrame;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.spi.ResourceProvider;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

public final class MediaPerceptionHubTest {

    @Test
    public void multiModalityCadenceBackpressureCapabilityGateAndMcpResourceWorkEndToEnd() {
        AtomicLong now = new AtomicLong(10_000L);
        MediaPerceptionHub hub = new MediaPerceptionHub(now::get);
        List<PerceivedMediaFrame> emitted = new ArrayList<>();

        AtomicReference<Consumer<MediaFrame>> imgSink = new AtomicReference<>();
        AtomicReference<Consumer<MediaFrame>> telSink = new AtomicReference<>();

        hub.attachSource(fakeSource("src:img", MediaModality.IMAGE, imgSink), emitted::add);
        hub.attachSource(fakeSource("src:tel", MediaModality.TELEMETRY, telSink), emitted::add);

        MediaPerceptionSnapshot snap = hub.snapshot();
        assertTrue(snap.hasActiveModality(MediaModality.IMAGE));
        assertTrue(snap.hasActiveModality(MediaModality.TELEMETRY));
        assertFalse(snap.hasActiveModality(MediaModality.VIDEO));

        // 1. IMAGE 热身节流 3s：t=10s 放行，t=11s 节流，t=13.5s 放行
        imgSink.get().accept(MediaFrame.image("src:img", new byte[]{1, 2}, "image/jpeg", 10_000L));
        now.set(11_000L);
        imgSink.get().accept(MediaFrame.image("src:img", new byte[]{3, 4}, "image/jpeg", 11_000L));
        now.set(13_500L);
        imgSink.get().accept(MediaFrame.image("src:img", new byte[]{5, 6}, "image/jpeg", 13_500L));
        assertEquals(2, emitted.size());

        // 2. TELEMETRY 立即透传（IMMEDIATE 策略），不受图像节流影响
        telSink.get().accept(MediaFrame.telemetry(
                "src:tel", "{\"battery\":88}".getBytes(StandardCharsets.UTF_8), 13_600L, Map.of()));
        assertEquals(3, emitted.size());
        assertEquals("{\"battery\":88}", emitted.get(2).textSummary());

        // 3. 播报/用户按压背压期间 O(1) 仅覆盖暂存最新 1 帧，退出背压即使未满 minInterval 也立即刷出
        hub.onUserCaptureActiveChanged(true);
        now.set(14_000L);
        imgSink.get().accept(MediaFrame.image("src:img", new byte[]{7}, "image/jpeg", 14_000L));
        now.set(14_500L);
        imgSink.get().accept(MediaFrame.image("src:img", new byte[]{8, 9}, "image/jpeg", 14_500L));
        assertEquals(3, emitted.size());
        hub.onUserCaptureActiveChanged(false);
        assertEquals(4, emitted.size());
        assertEquals(2, emitted.get(3).payload().length);

        // 4. 切换至不支持 VISION_IMAGE 的模型：停止图像上行，但本地 MCP Resource 仍持续刷新最新帧！
        hub.updateModelCapabilities(Set.of(ModelCapability.AUDIO_BIDI));
        now.set(30_000L);
        imgSink.get().accept(MediaFrame.image("src:img", new byte[]{10, 11, 12}, "image/jpeg", 30_000L));
        assertEquals(4, emitted.size());
        assertNotNull(hub.latest(MediaModality.IMAGE));
        assertEquals(3, hub.latest(MediaModality.IMAGE).payload().length);

        // 5. MCP ResourceProvider 暴露 perception://media/latest/image
        AtomicReference<List<ContentPart>> readParts = new AtomicReference<>();
        hub.read(MediaPerceptionHub.URI_LATEST_IMAGE, new ResourceProvider.ResourceCallback() {
            @Override
            public void onResult(@NonNull List<ContentPart> parts) {
                readParts.set(parts);
            }

            @Override
            public void onError(@NonNull String reason) {
            }
        });
        assertNotNull(readParts.get());
        assertEquals(2, readParts.get().size());
        assertTrue(readParts.get().get(1) instanceof ContentPart.Image);

        // 6. 单独卸载图像源不影响遥测源
        hub.detachSource("src:img");
        assertFalse(hub.snapshot().hasActiveModality(MediaModality.IMAGE));
        assertTrue(hub.snapshot().hasActiveModality(MediaModality.TELEMETRY));
    }

    @Test
    public void observerHookDecoupledFromUplinkThrottleBackpressureAndSupportsStandaloneAmbientIngest() {
        AtomicLong now = new AtomicLong(50_000L);
        MediaPerceptionHub hub = new MediaPerceptionHub(now::get);
        List<PerceivedMediaFrame> observed = new ArrayList<>();
        List<PerceivedMediaFrame> uplinked = new ArrayList<>();
        hub.setObserverHook(observed::add);

        // 1. Standalone ambient visual ingest works with ZERO attached MediaInputSource / realtime session
        MediaFrame ambient1 = new MediaFrame(
                "wearable_cam",
                MediaModality.IMAGE,
                "image/jpeg",
                new byte[]{11, 22, 33, 44},
                50_000L,
                640,
                480,
                0L,
                Map.of(MediaFrame.META_VISUAL_DHASH64, "0123456789abcdef"));
        hub.ingestStandaloneFrame(ambient1);
        assertEquals(1, observed.size());
        assertEquals("0123456789abcdef", observed.get(0).attributes().get(MediaFrame.META_VISUAL_DHASH64));
        assertNotNull(hub.latest(MediaModality.IMAGE));
        assertEquals(4, hub.latest(MediaModality.IMAGE).payload().length);

        // 2. Attached source fires observerHook on EVERY valid frame even when model lacks VISION_IMAGE,
        //    assistant is speaking, user is capturing, or cadence throttle suppresses uplink
        AtomicReference<Consumer<MediaFrame>> imgSink = new AtomicReference<>();
        hub.attachSource(fakeSource("src:img", MediaModality.IMAGE, imgSink), uplinked::add);
        hub.updateModelCapabilities(Set.of(ModelCapability.AUDIO_BIDI)); // No VISION_IMAGE
        hub.onAssistantSpeakingChanged(true);
        hub.onUserCaptureActiveChanged(true);

        now.set(50_500L);
        imgSink.get().accept(MediaFrame.image("src:img", new byte[]{1, 2, 3}, "image/jpeg", 50_500L));
        now.set(50_900L);
        imgSink.get().accept(MediaFrame.image("src:img", new byte[]{4, 5, 6}, "image/jpeg", 50_900L));

        assertEquals("Uplink must remain suppressed when model lacks VISION_IMAGE & paused", 0, uplinked.size());
        assertEquals("Observer hook must fire on every valid incoming frame regardless of uplink gating",
                3, observed.size());

        // 3. Releasing backpressure must NOT duplicate observerHook callbacks
        hub.updateModelCapabilities(Set.of(ModelCapability.AUDIO_BIDI, ModelCapability.VISION_IMAGE));
        hub.onAssistantSpeakingChanged(false);
        hub.onUserCaptureActiveChanged(false);
        assertEquals("Releasing backpressure must not double-notify observerHook", 3, observed.size());
    }

    private static MediaInputSource fakeSource(
            String id,
            MediaModality modality,
            AtomicReference<Consumer<MediaFrame>> sinkRef) {
        MediaSourceDescriptor desc = new MediaSourceDescriptor(id, modality, true, false);
        return new MediaInputSource() {
            @NonNull
            @Override
            public MediaSourceDescriptor descriptor() {
                return desc;
            }

            @NonNull
            @Override
            public AgentSubscription open(
                    @NonNull Consumer<MediaFrame> onFrame,
                    @NonNull Consumer<AgentError> onError) {
                sinkRef.set(onFrame);
                return () -> sinkRef.set(null);
            }
        };
    }
}
