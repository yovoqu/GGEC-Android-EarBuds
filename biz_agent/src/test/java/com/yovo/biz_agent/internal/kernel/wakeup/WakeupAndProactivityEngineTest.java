package com.yovo.biz_agent.internal.kernel.wakeup;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.model.media.MediaModality;
import com.yovo.biz_agent.model.wakeup.EndpointCapabilities;
import com.yovo.biz_agent.model.wakeup.EndpointTrigger;
import com.yovo.biz_agent.model.wakeup.ProactivityPolicy;
import com.yovo.biz_agent.model.wakeup.WakeupPolicy;
import com.yovo.biz_agent.model.wakeup.WakeupStandbyStatus;
import com.yovo.biz_agent.spi.WakeupDetector;

import org.junit.Test;

import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public final class WakeupAndProactivityEngineTest {

    @Test
    public void preRollRingBuffer_capsDurationAndDrainsCleanly() {
        PreRollAudioRingBuffer ring = new PreRollAudioRingBuffer(500);
        byte[] chunk = new byte[3_200];
        for (int i = 0; i < 8; i++) {
            chunk[0] = (byte) i;
            ring.offer(chunk, 16_000);
        }
        assertTrue(ring.bufferedDurationMs() <= 500);
        byte[] peeked = ring.peekAll();
        assertEquals(16_000, peeked.length);
        assertEquals(500, ring.bufferedDurationMs());
        byte[] drained = ring.drainAll();
        assertEquals(16_000, drained.length);
        assertEquals(0, ring.bufferedDurationMs());
    }

    @Test
    public void proactivityEngine_pausedSuppressesEvenUrgentEvents() {
        long baseTime = ZonedDateTime.of(2026, 12, 25, 14, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli();
        AtomicLong now = new AtomicLong(baseTime);
        ProactivityEngine engine = new ProactivityEngine(now::get);
        engine.setPolicy(new ProactivityPolicy(true, 30_000L, 2, 8, false, 23, 7));

        engine.setPaused(true);
        assertTrue(engine.isPaused());
        ProactivityEngine.Decision urgentSuppressed = engine.evaluate(10, false, true);
        assertTrue(urgentSuppressed instanceof ProactivityEngine.Decision.Suppress);
        assertEquals("session_paused", ((ProactivityEngine.Decision.Suppress) urgentSuppressed).reason());

        engine.setPaused(false);
        assertTrue(engine.evaluate(10, false, true) instanceof ProactivityEngine.Decision.Allow);
    }

    @Test
    public void wakeupRouter_globalDisableMovesToDormantAndDoubleTriggerGuardBlocksReentry() {
        AtomicLong now = new AtomicLong(5_000L);
        ProactivityEngine proactivity = new ProactivityEngine(now::get, ZoneOffset.UTC);
        AtomicInteger acceptCount = new AtomicInteger();
        AtomicBoolean heldLockInDetector = new AtomicBoolean(false);
        AtomicReferenceHolder engineHolder = new AtomicReferenceHolder();

        WakeupEngine engine = new WakeupEngine(proactivity, now::get, AgentLogger.SILENT,
                new StubActions(true, false) {
                    @Override
                    public void onHybridWakeupAccepted(@NonNull String endpointId, @Nullable String keyword,
                                                       float confidence, @NonNull byte[] preRollPcm16, int sampleRateHz) {
                        acceptCount.incrementAndGet();
                    }
                });
        engineHolder.engine = engine;
        engine.registerEndpoint("ep.mic",
                new EndpointCapabilities(false, false, false, Set.of(MediaModality.AUDIO), false),
                WakeupPolicy.HYBRID_VAD_DEFAULT);
        engine.setDetector(new WakeupDetector() {
            @NonNull
            @Override
            public String id() {
                return "test.guard";
            }

            @NonNull
            @Override
            public Verdict evaluate(@NonNull AudioSegmentWithPreRoll segment, @NonNull WakeupContext context) {
                heldLockInDetector.set(Thread.holdsLock(engineHolder.engine));
                return new Verdict.Accept("wake", 0.99f);
            }
        });

        assertEquals(WakeupStandbyStatus.ARMED, engine.standbyStatus());
        engine.feedStandbyAudio("ep.mic", loudPcm(3_200), 16_000);
        // Second call before session opens must be blocked by openingSession atomic guard
        engine.feedStandbyAudio("ep.mic", loudPcm(3_200), 16_000);
        assertEquals(1, acceptCount.get());
        assertTrue("Detector must run outside WakeupEngine monitor lock", !heldLockInDetector.get());

        // Global disable immediately moves to DORMANT and clears guard
        engine.onGlobalEnabledChanged(false);
        assertEquals(WakeupStandbyStatus.DORMANT, engine.standbyStatus());
        engine.onGlobalEnabledChanged(true);
        assertEquals(WakeupStandbyStatus.ARMED, engine.standbyStatus());
        engine.clearOpeningSessionGuard();
        engine.feedStandbyAudio("ep.mic", loudPcm(3_200), 16_000);
        assertEquals(2, acceptCount.get());
    }

    private static final class AtomicReferenceHolder {
        WakeupEngine engine;
    }

    @Test
    public void proactivityEngine_enforcesCooldownBudgetQuietHoursAndUrgentBypass() {
        long baseTime = ZonedDateTime.of(2026, 12, 25, 14, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli();
        AtomicLong now = new AtomicLong(baseTime);
        ProactivityEngine engine = new ProactivityEngine(now::get, ZoneOffset.UTC);
        engine.setPolicy(new ProactivityPolicy(true, 30_000L, 2, 8, true, 23, 7));

        assertTrue(engine.evaluate(5, false, true) instanceof ProactivityEngine.Decision.Allow);
        engine.recordProactiveUtterance();

        now.addAndGet(10_000L);
        assertTrue(engine.evaluate(5, false, true) instanceof ProactivityEngine.Decision.Suppress);

        assertTrue(engine.evaluate(9, false, true) instanceof ProactivityEngine.Decision.Allow);
        engine.recordProactiveUtterance();

        now.addAndGet(40_000L);
        assertTrue(engine.evaluate(5, false, true) instanceof ProactivityEngine.Decision.Suppress);

        long quietTime = ZonedDateTime.of(2026, 12, 25, 23, 30, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli();
        now.set(quietTime);
        assertTrue(engine.evaluate(5, false, true) instanceof ProactivityEngine.Decision.Suppress);
        assertTrue(engine.evaluate(9, false, true) instanceof ProactivityEngine.Decision.Allow);
    }

    @Test
    public void wakeupRouter_explicitOnlyIgnoresAmbientAndStandbyVad() {
        AtomicLong now = new AtomicLong(1_000L);
        ProactivityEngine proactivity = new ProactivityEngine(now::get, ZoneOffset.UTC);
        AtomicInteger explicitStarts = new AtomicInteger();
        AtomicInteger ambientEvents = new AtomicInteger();
        AtomicInteger hybridAccepts = new AtomicInteger();

        WakeupEngine engine = new WakeupEngine(proactivity, now::get, AgentLogger.SILENT,
                new StubActions(true, false) {
                    @Override
                    public void onExplicitSessionRequested(@NonNull String endpointId, boolean singleTurn, boolean interactiveUi) {
                        explicitStarts.incrementAndGet();
                    }

                    @Override
                    public void onAmbientStreamChanged(@NonNull String endpointId, @NonNull Set<MediaModality> activeModalities) {
                        ambientEvents.incrementAndGet();
                    }

                    @Override
                    public void onHybridWakeupAccepted(@NonNull String endpointId, @Nullable String keyword,
                                                       float confidence, @NonNull byte[] preRollPcm16, int sampleRateHz) {
                        hybridAccepts.incrementAndGet();
                    }
                });

        engine.registerEndpoint("endpoint.audio_clip",
                EndpointCapabilities.EXPLICIT_AUDIO_ENDPOINT, WakeupPolicy.EXPLICIT_ONLY);
        assertEquals(WakeupStandbyStatus.DORMANT, engine.standbyStatus());

        engine.dispatch(new EndpointTrigger.AmbientStreamState("endpoint.audio_clip", Set.of(MediaModality.AUDIO)));
        assertEquals(0, ambientEvents.get());

        engine.feedStandbyAudio("endpoint.audio_clip", loudPcm(3_200), 16_000);
        assertEquals(0, hybridAccepts.get());

        engine.dispatch(new EndpointTrigger.SessionStart("endpoint.audio_clip", false, true));
        assertEquals(1, explicitStarts.get());
        assertEquals(WakeupStandbyStatus.DORMANT, engine.standbyStatus());
    }

    @Test
    public void wakeupRouter_twoStagePhysicalVadAndPluggableKwsFunnel() {
        AtomicLong now = new AtomicLong(5_000L);
        ProactivityEngine proactivity = new ProactivityEngine(now::get, ZoneOffset.UTC);
        List<String> acceptedKeywords = new ArrayList<>();
        AtomicInteger preRollBytesCaptured = new AtomicInteger();
        AtomicInteger detectorInvocations = new AtomicInteger();
        AtomicBoolean acceptNext = new AtomicBoolean(false);

        WakeupEngine engine = new WakeupEngine(proactivity, now::get, AgentLogger.SILENT,
                new StubActions(true, false) {
                    @Override
                    public void onHybridWakeupAccepted(@NonNull String endpointId, @Nullable String keyword,
                                                       float confidence, @NonNull byte[] preRollPcm16, int sampleRateHz) {
                        acceptedKeywords.add(keyword);
                        preRollBytesCaptured.set(preRollPcm16.length);
                    }
                });

        engine.registerEndpoint("endpoint.wearable_vad",
                new EndpointCapabilities(true, false, true, Set.of(MediaModality.AUDIO), false),
                WakeupPolicy.HYBRID_VAD_DEFAULT);
        engine.setDetector(new WakeupDetector() {
            @NonNull
            @Override
            public String id() {
                return "test.kws";
            }

            @NonNull
            @Override
            public Verdict evaluate(@NonNull AudioSegmentWithPreRoll segment, @NonNull WakeupContext context) {
                detectorInvocations.incrementAndGet();
                return acceptNext.get()
                        ? new Verdict.Accept("yobot", 0.96f)
                        : new Verdict.Reject("not_wake_word");
            }
        });

        assertEquals(WakeupStandbyStatus.ARMED, engine.standbyStatus());

        // L1 未触发 -> 不调用 L2
        engine.feedStandbyAudio("endpoint.wearable_vad", loudPcm(3_200), 16_000);
        assertEquals(0, detectorInvocations.get());

        // L1 触发 -> L2 拒绝 -> 回到 ARMED
        engine.dispatch(new EndpointTrigger.PhysicalVadActive("endpoint.wearable_vad", true, 0.9f));
        assertEquals(WakeupStandbyStatus.VERIFYING, engine.standbyStatus());
        engine.feedStandbyAudio("endpoint.wearable_vad", loudPcm(3_200), 16_000);
        assertEquals(1, detectorInvocations.get());
        assertTrue(acceptedKeywords.isEmpty());
        assertEquals(WakeupStandbyStatus.ARMED, engine.standbyStatus());

        // L2 命中 -> 回调 onHybridWakeupAccepted 且 standbyStatus 干净复位为 ARMED（绝不镜像会话态）
        acceptNext.set(true);
        engine.feedStandbyAudio("endpoint.wearable_vad", loudPcm(3_200), 16_000);
        assertEquals(1, acceptedKeywords.size());
        assertEquals("yobot", acceptedKeywords.get(0));
        assertTrue(preRollBytesCaptured.get() >= 3_200);
        assertEquals(WakeupStandbyStatus.ARMED, engine.standbyStatus());
    }

    @Test
    public void wakeupRouter_routesProactiveEventsAndPhysicalActivityTokensCleanly() {
        AtomicLong now = new AtomicLong(20_000L);
        ProactivityEngine proactivity = new ProactivityEngine(now::get, ZoneOffset.UTC);
        proactivity.setPolicy(new ProactivityPolicy(true, 60_000L, 5, 8, false, 23, 7));

        AtomicInteger allowed = new AtomicInteger();
        AtomicInteger suppressed = new AtomicInteger();
        List<String> events = new ArrayList<>();

        WakeupEngine engine = new WakeupEngine(proactivity, now::get, AgentLogger.SILENT,
                new StubActions(true, false) {
                    @Override
                    public void onAmbientStreamChanged(@NonNull String endpointId, @NonNull Set<MediaModality> activeModalities) {
                        events.add("ambient:" + endpointId + ":" + activeModalities.contains(MediaModality.AUDIO)
                                + ":" + activeModalities.contains(MediaModality.IMAGE));
                    }

                    @Override
                    public void onPhysicalActivityStart(
                            @NonNull String endpointId,
                            boolean standaloneAudio,
                            boolean allowEphemeral,
                            @Nullable String turnToken) {
                        events.add("act_start:" + endpointId + ":" + turnToken);
                    }

                    @Override
                    public void onPhysicalActivityEnd(
                            @NonNull String endpointId,
                            boolean standaloneAudio,
                            @Nullable String turnToken) {
                        events.add("act_end:" + endpointId + ":" + turnToken);
                    }

                    @Override
                    public void onProactiveEventAllowed(@NonNull String source, @NonNull String payloadJson, int urgency) {
                        allowed.incrementAndGet();
                    }

                    @Override
                    public void onProactiveEventSuppressed(@NonNull String source, @NonNull String payloadJson, @NonNull String reason) {
                        suppressed.incrementAndGet();
                    }
                });

        engine.dispatch(new EndpointTrigger.ProactiveEvent("routine:summary", "{\"msg\":\"hi\"}", 5));
        now.addAndGet(5_000L);
        engine.dispatch(new EndpointTrigger.ProactiveEvent("routine:summary", "{\"msg\":\"hi2\"}", 5));
        assertEquals(1, allowed.get());
        assertEquals(1, suppressed.get());

        engine.registerEndpoint("endpoint.av_wearable",
                new EndpointCapabilities(true, true, true, Set.of(MediaModality.AUDIO, MediaModality.IMAGE), true),
                WakeupPolicy.PROACTIVE_WITH_PHYSICAL_VAD);
        engine.dispatch(new EndpointTrigger.AmbientStreamState(
                "endpoint.av_wearable", Set.of(MediaModality.AUDIO, MediaModality.IMAGE)));
        // 孤立 Stop 忽略
        engine.dispatch(new EndpointTrigger.PhysicalVadActive("endpoint.av_wearable", false, 0f, false, "tok:1"));
        // 启动 tok:2 -> 忽略旧 tok:1 Stop -> 匹配 tok:2 Stop
        engine.dispatch(new EndpointTrigger.PhysicalVadActive("endpoint.av_wearable", true, 1f, false, "tok:2"));
        engine.dispatch(new EndpointTrigger.PhysicalVadActive("endpoint.av_wearable", false, 0f, false, "tok:1"));
        engine.dispatch(new EndpointTrigger.PhysicalVadActive("endpoint.av_wearable", false, 0f, false, "tok:2"));

        assertTrue(events.contains("ambient:endpoint.av_wearable:true:true"));
        assertTrue(events.contains("act_start:endpoint.av_wearable:tok:2"));
        assertTrue(events.contains("act_end:endpoint.av_wearable:tok:2"));
    }

    private static byte[] loudPcm(int bytes) {
        byte[] out = new byte[bytes];
        for (int i = 0; i < bytes; i += 2) {
            short sample = 8000;
            out[i] = (byte) (sample & 0xFF);
            out[i + 1] = (byte) ((sample >> 8) & 0xFF);
        }
        return out;
    }

    private static class StubActions implements WakeupEngine.Actions {
        private final boolean globalEnabled;
        private final boolean realtimeActive;

        StubActions(boolean globalEnabled, boolean realtimeActive) {
            this.globalEnabled = globalEnabled;
            this.realtimeActive = realtimeActive;
        }

        @Override
        public boolean isGlobalEnabled() {
            return globalEnabled;
        }

        @Override
        public boolean isRealtimeActive() {
            return realtimeActive;
        }

        @Override
        public void onExplicitSessionRequested(@NonNull String endpointId, boolean singleTurn, boolean interactiveUi) {
        }

        @Override
        public void onExplicitSessionStopped(@NonNull String endpointId, @NonNull EndpointTrigger.StopReason reason) {
        }

        @Override
        public void onHybridWakeupAccepted(@NonNull String endpointId, @Nullable String keyword,
                                           float confidence, @NonNull byte[] preRollPcm16, int sampleRateHz) {
        }

        @Override
        public void onAmbientStreamChanged(@NonNull String endpointId, @NonNull Set<MediaModality> activeModalities) {
        }

        @Override
        public void onProactiveEventAllowed(@NonNull String source, @NonNull String payloadJson, int urgency) {
        }

        @Override
        public void onProactiveEventSuppressed(@NonNull String source, @NonNull String payloadJson, @NonNull String reason) {
        }

        @Override
        public void onEndpointDisconnected(@NonNull String endpointId) {
        }
    }
}
