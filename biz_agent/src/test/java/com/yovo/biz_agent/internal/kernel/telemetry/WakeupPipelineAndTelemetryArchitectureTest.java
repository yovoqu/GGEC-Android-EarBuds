package com.yovo.biz_agent.internal.kernel.telemetry;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.AudioInputStream;
import com.yovo.biz_agent.internal.kernel.background.BackgroundLoopRunner;
import com.yovo.biz_agent.internal.kernel.pipeline.AudioUplinkPipeline;
import com.yovo.biz_agent.internal.kernel.pipeline.PcmResampler;
import com.yovo.biz_agent.internal.kernel.runtime.DefaultAgentEventBus;
import com.yovo.biz_agent.internal.kernel.wakeup.ProactivityEngine;
import com.yovo.biz_agent.internal.kernel.wakeup.WakeupEngine;
import com.yovo.biz_agent.internal.port.AgentFaultEvent;
import com.yovo.biz_agent.internal.port.AgentFaultPort;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.model.background.BackgroundTask;
import com.yovo.biz_agent.model.background.RoutineSpec;
import com.yovo.biz_agent.model.media.AudioStreamDescriptor;
import com.yovo.biz_agent.model.media.MediaModality;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.telemetry.AgentSpan;
import com.yovo.biz_agent.model.telemetry.EventEnvelope;
import com.yovo.biz_agent.model.telemetry.TopicId;
import com.yovo.biz_agent.model.wakeup.CloudStreamBinding;
import com.yovo.biz_agent.model.wakeup.EndpointCapabilities;
import com.yovo.biz_agent.model.wakeup.EndpointTrigger;
import com.yovo.biz_agent.model.wakeup.ProactivityPolicy;
import com.yovo.biz_agent.model.wakeup.VadWakeupMode;
import com.yovo.biz_agent.model.wakeup.WakeupMode;
import com.yovo.biz_agent.model.wakeup.WakeupPolicy;
import com.yovo.biz_agent.spi.WakeupDetector;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

public final class WakeupPipelineAndTelemetryArchitectureTest {

    @Test
    public void wakeupOpeningSessionGuardExpiresAfterTimeoutAndClearsExplicitly() {
        AtomicLong clock = new AtomicLong(10_000L);
        ProactivityEngine proactivity = new ProactivityEngine(clock::get);
        AtomicInteger acceptedCount = new AtomicInteger(0);
        WakeupEngine engine = new WakeupEngine(proactivity, clock::get, AgentLogger.SILENT, new WakeupEngine.Actions() {
            @Override
            public boolean isGlobalEnabled() {
                return true;
            }

            @Override
            public boolean isRealtimeActive() {
                return false;
            }

            @Override
            public void onExplicitSessionRequested(@NonNull String endpointId, boolean singleTurn, boolean interactiveUi) {
            }

            @Override
            public void onExplicitSessionStopped(@NonNull String endpointId, @NonNull EndpointTrigger.StopReason reason) {
            }

            @Override
            public void onHybridWakeupAccepted(
                    @NonNull String endpointId,
                    @Nullable String keyword,
                    float confidence,
                    @NonNull byte[] preRollPcm16,
                    int sampleRateHz) {
                acceptedCount.incrementAndGet();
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
        });
        engine.registerEndpoint(
                "ep_1",
                new EndpointCapabilities(false, false, false, Set.of(MediaModality.AUDIO), false),
                new WakeupPolicy(
                        Set.of(WakeupMode.HYBRID_VAD_WAKEUP),
                        VadWakeupMode.HYBRID_CASCADE,
                        CloudStreamBinding.ON_DEMAND_EPHEMERAL,
                        false,
                        400,
                        15_000L,
                        false));
        engine.setDetector(new WakeupDetector() {
            @NonNull
            @Override
            public String id() {
                return "test_detector";
            }

            @NonNull
            @Override
            public Verdict evaluate(@NonNull AudioSegmentWithPreRoll segment, @NonNull WakeupContext context) {
                return new Verdict.Accept("hey", 0.99f);
            }

            @Override
            public void reset() {
            }
        });

        byte[] loud = loudPcm16(640);
        // 1st trigger accepted; openingSession guard now blocks duplicate triggers within 5s
        engine.feedStandbyAudio("ep_1", loud, 16_000);
        assertEquals(1, acceptedCount.get());

        clock.addAndGet(1_000L);
        engine.feedStandbyAudio("ep_1", loud, 16_000);
        assertEquals(1, acceptedCount.get());

        // After 5s guard auto-expires -> next wakeup succeeds without permanent wedging
        clock.addAndGet(5_000L);
        engine.feedStandbyAudio("ep_1", loud, 16_000);
        assertEquals(2, acceptedCount.get());

        // Explicit clearOpeningSessionGuard releases immediately
        engine.clearOpeningSessionGuard();
        engine.feedStandbyAudio("ep_1", loud, 16_000);
        assertEquals(3, acceptedCount.get());
    }

    @Test
    public void proactivityTryAcquireAtomicallyChecksAndDebitsCooldown() {
        AtomicLong clock = new AtomicLong(100_000L);
        ProactivityEngine engine = new ProactivityEngine(clock::get);
        engine.setPolicy(new ProactivityPolicy(true, 60_000L, 5, 9, false, 23, 7));

        assertTrue(engine.tryAcquire(5, false, true) instanceof ProactivityEngine.Decision.Allow);
        // Immediate second call hits cooldown atomically without needing a separate recordProactiveUtterance()
        ProactivityEngine.Decision second = engine.tryAcquire(5, false, true);
        assertTrue(second instanceof ProactivityEngine.Decision.Suppress);
        assertEquals("cooldown_active", ((ProactivityEngine.Decision.Suppress) second).reason());
    }

    @Test
    public void audioUplinkPipelineShortCircuitsWhenUplinkGatedAndResamplerReusesScratchBuffers() {
        AtomicLong clock = new AtomicLong(1_000L);
        AudioUplinkPipeline pipeline = new AudioUplinkPipeline(clock::get);
        AtomicReference<AudioInputStream.AudioFrameConsumer> consumerRef = new AtomicReference<>();
        AudioInputStream fakeStream = new AudioInputStream() {
            @NonNull
            @Override
            public AudioStreamDescriptor descriptor() {
                return new AudioStreamDescriptor("mic_test", 16_000, 1, true, false, false, false);
            }

            @NonNull
            @Override
            public AgentSubscription open(@NonNull AudioFrameConsumer consumer) {
                consumerRef.set(consumer);
                return () -> {
                };
            }
        };
        AtomicInteger framesDelivered = new AtomicInteger();
        AtomicInteger levelsDelivered = new AtomicInteger();
        pipeline.attach(fakeStream, 24_000, false, new AudioUplinkPipeline.OutputConsumer() {
            @Override
            public void onAudioFrame(@NonNull byte[] resampledPcm16) {
                framesDelivered.incrementAndGet();
            }

            @Override
            public void onAudioLevel(float normalizedLevel) {
                levelsDelivered.incrementAndGet();
            }

            @Override
            public void onStreamError(@NonNull AgentError error) {
            }
        });

        pipeline.setUplinkGated(true);
        assertTrue(pipeline.isUplinkGated());
        consumerRef.get().onPcm16(loudPcm16(640), 16_000, 1_000L);
        assertEquals(0, framesDelivered.get());
        assertEquals(0, levelsDelivered.get());

        pipeline.setUplinkGated(false);
        assertFalse(pipeline.isUplinkGated());
        consumerRef.get().onPcm16(loudPcm16(640), 16_000, 1_020L);
        assertEquals(1, framesDelivered.get());
        assertEquals(1, levelsDelivered.get());

        // Verify stateful PcmResampler produces identical results across reused scratch buffers
        PcmResampler resamplerA = new PcmResampler();
        PcmResampler resamplerB = new PcmResampler();
        byte[] f1 = loudPcm16(640);
        byte[] f2 = loudPcm16(1280);
        assertArrayEquals(resamplerA.process(f1, 16_000, 24_000), resamplerB.process(f1, 16_000, 24_000));
        assertArrayEquals(resamplerA.process(f2, 16_000, 24_000), resamplerB.process(f2, 16_000, 24_000));
    }

    @Test
    public void backgroundLoopRunnerRespectsProactivePushFlagForCallerAwaitedTasks() {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        AtomicInteger proactiveNotifications = new AtomicInteger();
        try {
            BackgroundLoopRunner loop = new BackgroundLoopRunner(
                    System::currentTimeMillis,
                    AgentLogger.SILENT,
                    Runnable::run,
                    timer,
                    new BackgroundLoopRunner.Listener() {
                        @Override
                        public void onTaskCompleted(@NonNull BackgroundTask task, int urgency) {
                            proactiveNotifications.incrementAndGet();
                        }

                        @Override
                        public void onRoutineTriggered(@NonNull RoutineSpec routine) {
                        }
                    });
            loop.submitTask("t_caller", "sess_1", "agent.chat", "Caller awaited", 5, false, () -> "answer");
            assertEquals("CALLER_AWAITED task must NOT fire proactive completion", 0, proactiveNotifications.get());

            loop.submitTask("t_proactive", "sess_1", "agent.chat", "Proactive push", 5, true, () -> "insight");
            assertEquals(1, proactiveNotifications.get());
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void telemetryAndFaultBridgePopulatesTracerAndFaultPortFromEventBus() {
        AtomicLong clock = new AtomicLong(50_000L);
        DefaultAgentEventBus bus = new DefaultAgentEventBus(AgentLogger.SILENT);
        AgentTracer tracer = new AgentTracer(clock::get, AgentLogger.SILENT);
        List<String> reportedCodes = new ArrayList<>();
        List<String> breadcrumbs = new ArrayList<>();
        AgentFaultPort fakeFaultPort = new AgentFaultPort() {
            @Override
            public void report(
                    @NonNull Severity severity,
                    @NonNull Domain domain,
                    @NonNull String code,
                    @NonNull String source,
                    @NonNull String message,
                    boolean retryable,
                    @Nullable String traceId,
                    @Nullable String sessionId,
                    @Nullable Throwable cause) {
                reportedCodes.add(severity.name() + ":" + domain.name() + ":" + code);
            }

            @Override
            public void breadcrumb(@NonNull Domain domain, @NonNull String category, @NonNull String message) {
                breadcrumbs.add(domain.name() + ":" + category + ":" + message);
            }
        };

        try (TelemetryAndFaultBridge ignored = new TelemetryAndFaultBridge(bus, tracer, fakeFaultPort)) {
            bus.publish(new EventEnvelope<>(
                    "evt_1", "trace_abc", TopicId.SESSION, "rt_1", "agent.rt",
                    clock.get(), "REALTIME_OPENED"));
            bus.publish(new EventEnvelope<>(
                    "evt_2", "trace_abc", TopicId.STREAM, "rt_1", "agent.rt",
                    clock.get(),
                    new AgentFaultEvent(
                            AgentFaultPort.Severity.ERROR,
                            AgentFaultPort.Domain.REALTIME,
                            "TRANSPORT_DROPPED",
                            "RealtimeRunner",
                            "socket dropped",
                            false,
                            null)));

            List<AgentSpan> spans = tracer.recentSpans();
            assertEquals(2, spans.size());
            assertEquals("TRANSPORT_DROPPED", spans.get(1).errorKind());
            assertEquals(1, breadcrumbs.size());
            assertEquals(1, reportedCodes.size());
            assertEquals("ERROR:REALTIME:TRANSPORT_DROPPED", reportedCodes.get(0));
        }
    }

    private static byte[] loudPcm16(int bytes) {
        byte[] pcm = new byte[bytes];
        for (int i = 0; i + 1 < bytes; i += 2) {
            short val = (short) ((i % 4 == 0) ? 4000 : -4000);
            pcm[i] = (byte) (val & 0xFF);
            pcm[i + 1] = (byte) ((val >> 8) & 0xFF);
        }
        return pcm;
    }
}
