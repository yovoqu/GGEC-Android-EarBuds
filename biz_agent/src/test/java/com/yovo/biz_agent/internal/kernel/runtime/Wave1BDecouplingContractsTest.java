package com.yovo.biz_agent.internal.kernel.runtime;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.agents.chat.GeneralChatPlugin;
import com.yovo.biz_agent.agents.memory_curator.MemoryCuratorPlugin;
import com.yovo.biz_agent.agents.yobot.YoBotAgentPlugin;
import com.yovo.biz_agent.api.AgentCatalogApi;
import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.AudioInputStream;
import com.yovo.biz_agent.api.MediaInputSource;
import com.yovo.biz_agent.api.ModelPoolPort;
import com.yovo.biz_agent.api.SessionSignal;
import com.yovo.biz_agent.internal.kernel.memory.DefaultMemoryService;
import com.yovo.biz_agent.internal.kernel.memory.NoOpMemoryStore;
import com.yovo.biz_agent.internal.kernel.model.EndpointCircuitBreaker;
import com.yovo.biz_agent.internal.kernel.model.ModelRouter;
import com.yovo.biz_agent.internal.kernel.perception.MediaPerceptionHub;
import com.yovo.biz_agent.internal.kernel.pipeline.AudioUplinkPipeline;
import com.yovo.biz_agent.internal.kernel.security.GuardrailChain;
import com.yovo.biz_agent.internal.kernel.storage.FileSessionStore;
import com.yovo.biz_agent.internal.kernel.telemetry.AgentTracer;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.AgentSessionRecord;
import com.yovo.biz_agent.internal.port.KeepAlivePort;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.model.agent.HostPersonaOverride;
import com.yovo.biz_agent.model.media.AudioStreamDescriptor;
import com.yovo.biz_agent.model.media.MediaFrame;
import com.yovo.biz_agent.model.media.MediaModality;
import com.yovo.biz_agent.model.media.MediaSourceDescriptor;
import com.yovo.biz_agent.model.media.PerceivedMediaFrame;
import com.yovo.biz_agent.model.model.ModelCapabilitySlot;
import com.yovo.biz_agent.model.model.ModelDescriptor;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.wakeup.ProactiveHelpDomain;
import com.yovo.biz_agent.spi.AgentCapabilities;
import com.yovo.biz_agent.spi.AmbientPolicySpi;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Verifies Wave 1B decoupling contracts:
 * - ContentPart.Image value equality & defensive immutability;
 * - AgentMessage.MessageOrigin defaults & FileSessionStore persistence round-trip;
 * - SessionSignal.DeliverProactiveCompanion defensive byte copying & equality;
 * - MediaPerceptionHub multi-listener observer hooks & selective detachSources();
 * - AgentCatalogApi capability lookup & default personal agent resolution;
 * - AudioUplinkPipeline thread safety under concurrent config mutation and PCM streaming.
 */
public final class Wave1BDecouplingContractsTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void contentPartImageHasValueEqualityAndDefensiveImmutability() {
        byte[] raw = new byte[]{1, 2, 3, 4};
        ContentPart.Image img1 = new ContentPart.Image(raw, "image/jpeg", 100L);
        raw[0] = 99;
        ContentPart.Image img2 = new ContentPart.Image(new byte[]{1, 2, 3, 4}, "image/jpeg", 100L);
        ContentPart.Image imgDifferent = new ContentPart.Image(new byte[]{1, 2, 3, 5}, "image/jpeg", 100L);

        assertEquals(img1, img2);
        assertEquals(img1.hashCode(), img2.hashCode());
        assertNotEquals(img1, imgDifferent);

        byte[] readBack = img1.data();
        assertArrayEquals(new byte[]{1, 2, 3, 4}, readBack);
        readBack[1] = 77;
        assertArrayEquals(new byte[]{1, 2, 3, 4}, img1.data());
    }

    @Test
    public void deliverProactiveCompanionCopiesBytesDefensivelyAndComparesByValue() {
        byte[] trigger = "FRAME_BYTES".getBytes(StandardCharsets.UTF_8);
        SessionSignal.DeliverProactiveCompanion sig1 = new SessionSignal.DeliverProactiveCompanion(
                "evt_1", ProactiveHelpDomain.SAFETY_ERROR, "小心前方湿滑。", 9, trigger, "image/jpeg");
        trigger[0] = 'X';
        SessionSignal.DeliverProactiveCompanion sig2 = new SessionSignal.DeliverProactiveCompanion(
                "evt_1", ProactiveHelpDomain.SAFETY_ERROR, "小心前方湿滑。", 9,
                "FRAME_BYTES".getBytes(StandardCharsets.UTF_8), "image/jpeg");

        assertEquals(sig1, sig2);
        assertEquals(sig1.hashCode(), sig2.hashCode());
        byte[] copy = sig1.triggerImageBytes();
        assertNotNull(copy);
        assertArrayEquals("FRAME_BYTES".getBytes(StandardCharsets.UTF_8), copy);
        copy[0] = 'Z';
        assertArrayEquals("FRAME_BYTES".getBytes(StandardCharsets.UTF_8), sig1.triggerImageBytes());

        SessionSignal.DeliverProactiveCompanion emptyImg = new SessionSignal.DeliverProactiveCompanion(
                "evt_2", ProactiveHelpDomain.LIFE_EFFICIENCY, "提示", 6, new byte[0], "image/jpeg");
        assertNull(emptyImg.triggerImageBytes());
        assertNull(emptyImg.triggerImageMimeType());
    }

    @Test
    public void messageOriginDefaultsAndPersistsAcrossFileSessionStore() throws Exception {
        AgentMessage userDefault = new AgentMessage(
                "m_u", AgentMessage.Role.USER, List.of(new ContentPart.Text("hi")),
                AgentMessage.Status.COMPLETE, null, null, AgentUsage.EMPTY, null, null, 1L, 1L);
        AgentMessage toolDefault = new AgentMessage(
                "m_t", AgentMessage.Role.TOOL, List.of(new ContentPart.ToolOutput("c1", "t", "{}", false)),
                AgentMessage.Status.COMPLETE, null, null, AgentUsage.EMPTY, null, null, 2L, 2L);
        AgentMessage proactive = new AgentMessage(
                "m_p", AgentMessage.Role.ASSISTANT, List.of(new ContentPart.Text("提醒一下")),
                AgentMessage.Status.COMPLETE, "agent.yobot", null, AgentUsage.EMPTY, null,
                AgentMessage.FinishReason.STOP, 3L, 3L, AgentMessage.MessageOrigin.PROACTIVE_COMPANION);
        AgentMessage system2 = new AgentMessage(
                "m_s2", AgentMessage.Role.ASSISTANT, List.of(new ContentPart.Text("深度分析结果")),
                AgentMessage.Status.COMPLETE, "agent.yobot", null, AgentUsage.EMPTY, null,
                AgentMessage.FinishReason.STOP, 4L, 4L, AgentMessage.MessageOrigin.SYSTEM2_INSIGHT);

        assertEquals(AgentMessage.MessageOrigin.CONVERSATION, userDefault.origin());
        assertEquals(AgentMessage.MessageOrigin.TOOL_EXECUTION, toolDefault.origin());
        assertEquals(AgentMessage.MessageOrigin.PROACTIVE_COMPANION, proactive.origin());
        assertEquals(AgentMessage.MessageOrigin.SYSTEM2_INSIGHT, system2.origin());

        AgentMessage updatedProactive = proactive.withPartsAndStatus(
                proactive.parts(), AgentMessage.Status.COMPLETE, AgentUsage.EMPTY, null,
                AgentMessage.FinishReason.STOP, 5L);
        assertEquals(AgentMessage.MessageOrigin.PROACTIVE_COMPANION, updatedProactive.origin());

        FileSessionStore store = new FileSessionStore(
                tempFolder.newFolder("origin_store"), () -> 10L, AgentLogger.SILENT);
        store.save(new AgentSessionRecord(
                "sess_origin", "agent.yobot", "Origin Test",
                List.of(userDefault, toolDefault, proactive, system2),
                Map.of(), 1L, 10L, false));

        AgentSessionRecord reloaded = store.load("sess_origin");
        assertNotNull(reloaded);
        assertEquals(4, reloaded.messages().size());
        assertEquals(AgentMessage.MessageOrigin.CONVERSATION, reloaded.messages().get(0).origin());
        assertEquals(AgentMessage.MessageOrigin.TOOL_EXECUTION, reloaded.messages().get(1).origin());
        assertEquals(AgentMessage.MessageOrigin.PROACTIVE_COMPANION, reloaded.messages().get(2).origin());
        assertEquals(AgentMessage.MessageOrigin.SYSTEM2_INSIGHT, reloaded.messages().get(3).origin());
    }

    @Test
    public void mediaPerceptionHubSupportsMultiObserverAndSelectiveDetachSourcesWithoutWipingAmbientCache() {
        AtomicLong now = new AtomicLong(10_000L);
        MediaPerceptionHub hub = new MediaPerceptionHub(now::get);
        List<PerceivedMediaFrame> primarySeen = new ArrayList<>();
        List<PerceivedMediaFrame> extraSeen = new ArrayList<>();

        hub.setObserverHook(primarySeen::add);
        AgentSubscription extraSub = hub.addObserverHook(extraSeen::add);

        // Standalone ambient frame cached before realtime session opens
        hub.ingestStandaloneFrame(MediaFrame.image(
                "ambient_cam", new byte[]{10, 20, 30}, "image/jpeg", 10_000L));
        assertEquals(1, primarySeen.size());
        assertEquals(1, extraSeen.size());
        assertNotNull(hub.latest(MediaModality.IMAGE));

        AtomicBoolean rtClosed = new AtomicBoolean(false);
        AtomicBoolean otherClosed = new AtomicBoolean(false);
        hub.attachSource(stubSource("rt_cam", MediaModality.IMAGE, rtClosed), f -> {
        });
        hub.attachSource(stubSource("other_tel", MediaModality.TELEMETRY, otherClosed), f -> {
        });

        // Selective detachSources only detaches realtime session's sources; preserves other sources & ambient cache
        hub.detachSources(List.of("rt_cam"));
        assertTrue(rtClosed.get());
        assertFalse(otherClosed.get());
        assertNotNull("detachSources must NOT wipe standalone ambient latest frame", hub.latest(MediaModality.IMAGE));
        assertArrayEquals(new byte[]{10, 20, 30}, hub.latest(MediaModality.IMAGE).payload());

        // Replacing primary observer hook via setObserverHook must NOT remove extra addObserverHook listener
        List<PerceivedMediaFrame> replacedPrimarySeen = new ArrayList<>();
        hub.setObserverHook(replacedPrimarySeen::add);
        hub.ingestStandaloneFrame(MediaFrame.image(
                "ambient_cam", new byte[]{40, 50}, "image/jpeg", 12_000L));
        assertEquals(1, primarySeen.size());
        assertEquals(1, replacedPrimarySeen.size());
        assertEquals(2, extraSeen.size());

        extraSub.cancel();
        hub.ingestStandaloneFrame(MediaFrame.image(
                "ambient_cam", new byte[]{60, 70}, "image/jpeg", 13_000L));
        assertEquals(2, replacedPrimarySeen.size());
        assertEquals(2, extraSeen.size());
    }

    @Test
    public void agentCatalogApiResolvesAgentsByCapabilityWithoutConcretePluginImports() throws Exception {
        AtomicLong clock = new AtomicLong(1_000L);
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            DefaultAgentRegistry registry = new DefaultAgentRegistry();
            registry.register(new GeneralChatPlugin());
            registry.register(new YoBotAgentPlugin());
            registry.register(new MemoryCuratorPlugin());

            ModelPoolPort emptyPool = new ModelPoolPort() {
                @NonNull
                @Override
                public List<ModelDescriptor> listModels() {
                    return List.of();
                }

                @NonNull
                @Override
                public Map<ModelCapabilitySlot, ModelRef> globalDefaults() {
                    return Map.of();
                }

                @NonNull
                @Override
                public Map<String, ModelRef> perAgentBindings() {
                    return Map.of();
                }

                @Nullable
                @Override
                public ResolvedModelEndpoint resolveEndpoint(@NonNull ModelRef ref) {
                    return null;
                }

                @Nullable
                @Override
                public String userCustomInstructions() {
                    return null;
                }

                @Override
                public boolean isMemoryEnabled() {
                    return false;
                }
            };

            ModelGatewayPort noopGateway = new ModelGatewayPort() {
                @NonNull
                @Override
                public AgentSubscription streamChat(
                        @NonNull ResolvedModelEndpoint endpoint,
                        @NonNull ChatRequest request,
                        @NonNull ChatListener listener) {
                    return AgentSubscription.NO_OP;
                }

                @NonNull
                @Override
                public RealtimeChannel openRealtime(
                        @NonNull ResolvedModelEndpoint endpoint,
                        @NonNull RealtimeOpenRequest request,
                        @NonNull RealtimeListener listener) {
                    throw new UnsupportedOperationException();
                }
            };

            File root = tempFolder.newFolder("catalog_core");
            AgentRuntimeCore core = new AgentRuntimeCore(
                    registry,
                    new DefaultToolRegistry(),
                    new DefaultResourceRegistry(),
                    emptyPool,
                    new ModelRouter(emptyPool, new EndpointCircuitBreaker(clock::get)),
                    noopGateway,
                    new FileSessionStore(root, clock::get, AgentLogger.SILENT),
                    new DefaultMemoryService(new NoOpMemoryStore(), clock::get, false),
                    new GuardrailChain(),
                    KeepAlivePort.NO_OP,
                    new DefaultAgentEventBus(AgentLogger.SILENT),
                    new AgentTracer(clock::get, AgentLogger.SILENT),
                    clock::get,
                    AgentLogger.SILENT,
                    PlatformExecutors.wrapShared(Runnable::run, Runnable::run, timer),
                    Runnable::run,
                    HostPersonaOverride.NONE,
                    AmbientPolicySpi.DEFAULT,
                    root,
                    null);

            AgentCatalogApi catalog = core.agents();
            assertEquals(3, catalog.listAgents().size());
            assertEquals(YoBotAgentPlugin.AGENT_ID, catalog.resolveDefaultPersonalAgentId());
            assertEquals(YoBotAgentPlugin.AGENT_ID,
                    catalog.findAgentIdByCapability(AgentCapabilities.PERSONAL_AGENT));
            assertEquals(YoBotAgentPlugin.AGENT_ID,
                    catalog.findAgentIdByCapability(AgentCapabilities.AMBIENT_COMPANION));
            assertEquals(MemoryCuratorPlugin.AGENT_ID,
                    catalog.findAgentIdByCapability(AgentCapabilities.MEMORY_CONSOLIDATION));
            assertNotNull(catalog.findAgent(GeneralChatPlugin.AGENT_ID));
            assertNull(catalog.findAgentIdByCapability("non_existent_capability"));

            core.shutdown();
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void audioUplinkPipelineIsThreadSafeUnderConcurrentConfigMutationAndPcmStreaming() throws Exception {
        AtomicLong clock = new AtomicLong(1_000L);
        AudioUplinkPipeline pipeline = new AudioUplinkPipeline(clock::get);
        AtomicReference<AudioInputStream.AudioFrameConsumer> consumerRef = new AtomicReference<>();
        AudioInputStream stream = new AudioInputStream() {
            @NonNull
            @Override
            public AudioStreamDescriptor descriptor() {
                return new AudioStreamDescriptor("mic_conc", 16_000, 1, true, false, false, false);
            }

            @NonNull
            @Override
            public AgentSubscription open(@NonNull AudioFrameConsumer consumer) {
                consumerRef.set(consumer);
                return () -> {
                };
            }
        };

        List<Throwable> errors = new CopyOnWriteArrayList<>();
        pipeline.attach(stream, 24_000, false, new AudioUplinkPipeline.OutputConsumer() {
            @Override
            public void onAudioFrame(@NonNull byte[] resampledPcm16) {
                // Re-entrant read/toggle from callback must never deadlock
                pipeline.isUplinkGated();
            }

            @Override
            public void onAudioLevel(float normalizedLevel) {
            }

            @Override
            public void onStreamError(@NonNull AgentError error) {
            }
        });

        byte[] pcm = new byte[640];
        for (int i = 0; i + 1 < pcm.length; i += 2) {
            short sample = (short) ((i % 4 == 0) ? 2000 : -2000);
            pcm[i] = (byte) (sample & 0xFF);
            pcm[i + 1] = (byte) ((sample >> 8) & 0xFF);
        }

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(2);
        try {
            pool.execute(() -> {
                try {
                    start.await();
                    for (int i = 0; i < 600; i++) {
                        consumerRef.get().onPcm16(pcm, 16_000, clock.addAndGet(20L));
                    }
                } catch (Throwable t) {
                    errors.add(t);
                } finally {
                    done.countDown();
                }
            });
            pool.execute(() -> {
                try {
                    start.await();
                    for (int i = 0; i < 600; i++) {
                        pipeline.setTargetSampleRateHz((i % 2 == 0) ? 24_000 : 16_000);
                        pipeline.setLocalGateEnabled(i % 3 == 0);
                        pipeline.setMuted(i % 5 == 0);
                        pipeline.setPaused(i % 7 == 0);
                        pipeline.setUplinkGated(i % 4 == 0);
                    }
                } catch (Throwable t) {
                    errors.add(t);
                } finally {
                    done.countDown();
                }
            });
            start.countDown();
            assertTrue("Concurrent audio pipeline stress test timed out (possible deadlock)",
                    done.await(10L, TimeUnit.SECONDS));
            assertTrue("Unexpected concurrency errors: " + errors, errors.isEmpty());
        } finally {
            pipeline.detach();
            pool.shutdownNow();
        }
    }

    private static MediaInputSource stubSource(
            String id,
            MediaModality modality,
            AtomicBoolean closedFlag) {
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
                return () -> closedFlag.set(true);
            }
        };
    }
}
