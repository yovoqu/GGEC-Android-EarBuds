package com.yovo.biz_agent.internal.kernel.wakeup;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.model.wakeup.EndpointCapabilities;
import com.yovo.biz_agent.model.wakeup.EndpointTrigger;
import com.yovo.biz_agent.model.wakeup.ProactivityPolicy;
import com.yovo.biz_agent.model.wakeup.WakeupPolicy;
import com.yovo.biz_agent.model.wakeup.WakeupState;
import com.yovo.biz_agent.spi.WakeupDetector;

import org.junit.Test;

import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public final class WakeupAndProactivityEngineTest {

    @Test
    public void preRollRingBuffer_capsDurationAndDrainsCleanly() {
        PreRollAudioRingBuffer ring = new PreRollAudioRingBuffer(500);
        // 16kHz mono PCM16 => 32 bytes/ms => 100ms chunk = 3200 bytes
        byte[] chunk = new byte[3_200];
        for (int i = 0; i < 8; i++) {
            chunk[0] = (byte) i;
            ring.offer(chunk, 16_000);
        }
        assertTrue(ring.bufferedDurationMs() <= 500);
        byte[] drained = ring.drainAll();
        assertEquals(16_000, drained.length); // 500ms = 16,000 bytes
        assertEquals(0, ring.bufferedDurationMs());
    }

    @Test
    public void proactivityEngine_enforcesCooldownBudgetQuietHoursAndUrgentBypass() {
        long baseTime = ZonedDateTime.of(2026, 12, 25, 14, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli();
        AtomicLong now = new AtomicLong(baseTime);
        ProactivityEngine engine = new ProactivityEngine(now::get, ZoneOffset.UTC);
        engine.setPolicy(new ProactivityPolicy(true, 30_000L, 2, 8, true, 23, 7));

        // 首次允许
        assertTrue(engine.evaluate(5, false, true) instanceof ProactivityEngine.Decision.Allow);
        engine.recordProactiveUtterance();

        // 冷却期内普通紧急度被抑制
        now.addAndGet(10_000L);
        assertTrue(engine.evaluate(5, false, true) instanceof ProactivityEngine.Decision.Suppress);

        // 高紧急度穿透冷却
        assertTrue(engine.evaluate(9, false, true) instanceof ProactivityEngine.Decision.Allow);
        engine.recordProactiveUtterance();

        // 过冷却期后小时预算（2次）耗尽被抑制
        now.addAndGet(40_000L);
        assertTrue(engine.evaluate(5, false, true) instanceof ProactivityEngine.Decision.Suppress);

        // 1 小时后预算恢复，但进入免打扰时段（23:30 UTC）被抑制
        long quietTime = ZonedDateTime.of(2026, 12, 25, 23, 30, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli();
        now.set(quietTime);
        assertTrue(engine.evaluate(5, false, true) instanceof ProactivityEngine.Decision.Suppress);
        assertTrue(engine.evaluate(9, false, true) instanceof ProactivityEngine.Decision.Allow);
    }

    @Test
    public void wakeupEngine_explicitOnlyIgnoresAmbientAndStandbyVad() {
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
                    public void onAmbientStreamChanged(@NonNull String endpointId, boolean audioActive, boolean visualActive) {
                        ambientEvents.incrementAndGet();
                    }

                    @Override
                    public void onHybridWakeupAccepted(@NonNull String endpointId, @Nullable String keyword,
                                                       float confidence, @NonNull byte[] preRollPcm16, int sampleRateHz) {
                        hybridAccepts.incrementAndGet();
                    }
                });

        engine.registerEndpoint("endpoint.aiclip_hs",
                EndpointCapabilities.EXPLICIT_AUDIO_ENDPOINT, WakeupPolicy.EXPLICIT_ONLY);
        assertEquals(WakeupState.DORMANT, engine.state());

        // AIClip 不支持主动陪伴，忽略 AmbientStreamState
        engine.dispatch(new EndpointTrigger.AmbientStreamState("endpoint.aiclip_hs", true, false));
        assertEquals(0, ambientEvents.get());

        // AIClip 不走待机 VAD 漏斗
        engine.feedStandbyAudio("endpoint.aiclip_hs", loudPcm(3_200), 16_000);
        assertEquals(0, hybridAccepts.get());

        // AIClip 显式发起与结束会话
        engine.dispatch(new EndpointTrigger.SessionStart("endpoint.aiclip_hs", false, true));
        assertEquals(1, explicitStarts.get());
        assertEquals(WakeupState.ACTIVE_DIALOG, engine.state());

        engine.dispatch(new EndpointTrigger.SessionStop("endpoint.aiclip_hs", EndpointTrigger.StopReason.USER_REQUESTED));
        assertEquals(WakeupState.DORMANT, engine.state());
    }

    @Test
    public void wakeupEngine_twoStagePhysicalVadAndPluggableKwsFunnel() {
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
                new EndpointCapabilities(true, false, true, false, false),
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
                        ? new Verdict.Accept("lingmou", 0.96f)
                        : new Verdict.Reject("not_wake_word");
            }
        });

        assertEquals(WakeupState.ARMED_STANDBY, engine.state());

        // L1 物理 VAD 未触发 -> L2 检测器不会被调用（零功耗/零误判）
        engine.feedStandbyAudio("endpoint.wearable_vad", loudPcm(3_200), 16_000);
        assertEquals(0, detectorInvocations.get());

        // L1 物理 VAD 触发 -> L2 拒绝唤醒 -> 退回 ARMED_STANDBY
        engine.dispatch(new EndpointTrigger.PhysicalVadActive("endpoint.wearable_vad", true, 0.9f));
        engine.feedStandbyAudio("endpoint.wearable_vad", loudPcm(3_200), 16_000);
        assertEquals(1, detectorInvocations.get());
        assertTrue(acceptedKeywords.isEmpty());
        assertEquals(WakeupState.ARMED_STANDBY, engine.state());

        // L2 命中唤醒词 -> 携带 Pre-roll 进入 ACTIVE_DIALOG
        acceptNext.set(true);
        engine.feedStandbyAudio("endpoint.wearable_vad", loudPcm(3_200), 16_000);
        assertEquals(1, acceptedKeywords.size());
        assertEquals("lingmou", acceptedKeywords.get(0));
        assertTrue(preRollBytesCaptured.get() >= 3_200);
        assertEquals(WakeupState.ACTIVE_DIALOG, engine.state());
    }

    @Test
    public void wakeupEngine_routesProactiveEventsThroughProactivityEngine() {
        AtomicLong now = new AtomicLong(10_000L);
        ProactivityEngine proactivity = new ProactivityEngine(now::get, ZoneOffset.UTC);
        proactivity.setPolicy(new ProactivityPolicy(true, 60_000L, 5, 8, false, 23, 7));

        AtomicInteger allowed = new AtomicInteger();
        AtomicInteger suppressed = new AtomicInteger();
        WakeupEngine engine = new WakeupEngine(proactivity, now::get, AgentLogger.SILENT,
                new StubActions(true, false) {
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
        assertEquals(1, allowed.get());
        assertEquals(0, suppressed.get());

        // 冷却期内二次低优先级事件被抑制
        now.addAndGet(5_000L);
        engine.dispatch(new EndpointTrigger.ProactiveEvent("routine:summary", "{\"msg\":\"hi2\"}", 5));
        assertEquals(1, allowed.get());
        assertEquals(1, suppressed.get());
        assertFalse(engine.state() == WakeupState.ACTIVE_DIALOG);
    }

    @Test
    public void wakeupEngine_supportsSingleAndOrthogonalPhysicalVadInstantMessageModes() {
        AtomicLong now = new AtomicLong(20_000L);
        ProactivityEngine proactivity = new ProactivityEngine(now::get, ZoneOffset.UTC);
        List<String> events = new ArrayList<>();

        WakeupEngine engine = new WakeupEngine(proactivity, now::get, AgentLogger.SILENT,
                new StubActions(true, false) {
                    @Override
                    public void onAmbientStreamChanged(@NonNull String endpointId, boolean audioActive, boolean visualActive) {
                        events.add("ambient:" + endpointId + ":" + audioActive + ":" + visualActive);
                    }

                    @Override
                    public void onPhysicalVadInstantBegin(@NonNull String endpointId, boolean standaloneAudio, boolean allowEphemeral) {
                        events.add("im_begin:" + endpointId + ":" + standaloneAudio + ":" + allowEphemeral);
                    }

                    @Override
                    public void onPhysicalVadInstantCommit(@NonNull String endpointId, boolean standaloneAudio) {
                        events.add("im_commit:" + endpointId + ":" + standaloneAudio);
                    }
                });

        // 1. 正交组合：持续环境陪伴 + 物理 VAD 即时消息（PROACTIVE_WITH_PHYSICAL_VAD）
        engine.registerEndpoint("endpoint.av_wearable",
                new EndpointCapabilities(true, true, true, true, true),
                WakeupPolicy.PROACTIVE_WITH_PHYSICAL_VAD);
        engine.dispatch(new EndpointTrigger.AmbientStreamState("endpoint.av_wearable", true, true));
        engine.dispatch(new EndpointTrigger.PhysicalVadActive("endpoint.av_wearable", true, 1.0f, false));
        engine.dispatch(new EndpointTrigger.PhysicalVadActive("endpoint.av_wearable", false, 0f, false));
        assertTrue(events.contains("ambient:endpoint.av_wearable:true:true"));
        assertTrue(events.contains("im_begin:endpoint.av_wearable:false:true"));
        assertTrue(events.contains("im_commit:endpoint.av_wearable:false"));

        // 2. 单一模式：MODEL_VAD_ONLY 忽略物理 VAD 触发
        engine.registerEndpoint("endpoint.phone_only",
                new EndpointCapabilities(true, false, false, false, false),
                WakeupPolicy.MODEL_VAD_ONLY);
        int sizeBefore = events.size();
        engine.dispatch(new EndpointTrigger.PhysicalVadActive("endpoint.phone_only", true, 1.0f, true));
        assertEquals(sizeBefore, events.size());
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
        public void onPhysicalVadInstantBegin(@NonNull String endpointId, boolean standaloneAudio, boolean allowEphemeral) {
        }

        @Override
        public void onPhysicalVadInstantCommit(@NonNull String endpointId, boolean standaloneAudio) {
        }

        @Override
        public void onHybridWakeupAccepted(@NonNull String endpointId, @Nullable String keyword,
                                           float confidence, @NonNull byte[] preRollPcm16, int sampleRateHz) {
        }

        @Override
        public void onAmbientStreamChanged(@NonNull String endpointId, boolean audioActive, boolean visualActive) {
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
