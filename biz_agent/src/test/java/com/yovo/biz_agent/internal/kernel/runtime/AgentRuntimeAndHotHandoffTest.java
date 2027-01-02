package com.yovo.biz_agent.internal.kernel.runtime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.agents.chat.GeneralChatPlugin;
import com.yovo.biz_agent.agents.memory_curator.MemoryCuratorPlugin;
import com.yovo.biz_agent.agents.yobot.YoBotAgentPlugin;
import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.AudioInputStream;
import com.yovo.biz_agent.api.AudioOutputSink;
import com.yovo.biz_agent.api.MediaInputSource;
import com.yovo.biz_agent.api.ModelPoolPort;
import com.yovo.biz_agent.api.RealtimeSessionRequest;
import com.yovo.biz_agent.api.SessionSignal;
import com.yovo.biz_agent.internal.kernel.memory.DefaultMemoryService;
import com.yovo.biz_agent.internal.kernel.memory.DocumentVaultMemoryEngine;
import com.yovo.biz_agent.internal.kernel.model.EndpointCircuitBreaker;
import com.yovo.biz_agent.internal.kernel.model.ModelRouter;
import com.yovo.biz_agent.internal.kernel.perception.MediaPerceptionHub;
import com.yovo.biz_agent.internal.kernel.pipeline.EnergySpeechGate;
import com.yovo.biz_agent.internal.kernel.security.GuardrailChain;
import com.yovo.biz_agent.internal.kernel.storage.FileSessionStore;
import com.yovo.biz_agent.internal.kernel.telemetry.AgentTracer;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.KeepAlivePort;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.model.agent.AgentArchetype;
import com.yovo.biz_agent.model.agent.AgentDescriptor;
import com.yovo.biz_agent.model.agent.HostPersonaOverride;
import com.yovo.biz_agent.model.agent.Modality;
import com.yovo.biz_agent.model.context.PromptBlock;
import com.yovo.biz_agent.model.media.AudioOutputProfile;
import com.yovo.biz_agent.model.media.AudioStreamDescriptor;
import com.yovo.biz_agent.model.media.MediaFrame;
import com.yovo.biz_agent.model.media.MediaModality;
import com.yovo.biz_agent.model.media.MediaSourceDescriptor;
import com.yovo.biz_agent.model.memory.MemoryEpisode;
import com.yovo.biz_agent.model.memory.MemoryPolicy;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelCapabilitySlot;
import com.yovo.biz_agent.model.model.ModelDescriptor;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ModelRequirement;
import com.yovo.biz_agent.model.model.ModelRole;
import com.yovo.biz_agent.model.model.ModelTier;
import com.yovo.biz_agent.model.model.ModelTransportKind;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.perception.ProactiveCandidate;
import com.yovo.biz_agent.model.perception.RollingSceneSnapshot;
import com.yovo.biz_agent.model.perception.SceneObservation;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentTurnPolicy;
import com.yovo.biz_agent.model.session.AgentTurnState;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.session.ExecutionChannel;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;
import com.yovo.biz_agent.model.session.SessionPhase;
import com.yovo.biz_agent.model.session.TransportState;
import com.yovo.biz_agent.model.tool.ToolAnnotations;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolExecutionClass;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolPolicy;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.model.wakeup.CompanionPreferences;
import com.yovo.biz_agent.model.wakeup.ProactiveDeliveryChannel;
import com.yovo.biz_agent.model.wakeup.ProactiveDeliveryEvent;
import com.yovo.biz_agent.model.wakeup.ProactiveHelpDomain;
import com.yovo.biz_agent.model.wakeup.ProactiveSensitivityLevel;
import com.yovo.biz_agent.model.workflow.WorkflowCommand;
import com.yovo.biz_agent.spi.AgentPlugin;
import com.yovo.biz_agent.spi.AgentSpec;
import com.yovo.biz_agent.spi.AmbientPolicySpi;
import com.yovo.biz_agent.spi.RealtimeBehaviorHook;
import com.yovo.biz_agent.spi.ToolExecutor;
import com.yovo.biz_agent.spi.VisualUnderstandingStrategy;
import com.yovo.biz_agent.spi.WorkflowDefinition;
import com.yovo.biz_agent.spi.WorkflowNode;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

public final class AgentRuntimeAndHotHandoffTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void hotHandoffNetworkSuspendDeleteMessageWorkflowResumeAndCuratorWorkEndToEnd() throws Exception {
        AtomicLong clock = new AtomicLong(1_000_000L);
        Executor directExec = Runnable::run;
        ExecutorService orchExec = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "test-orch-lane");
            t.setDaemon(true);
            return t;
        });
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            File root = tempFolder.newFolder("agent_rt");
            FakeGateway gateway = new FakeGateway();
            DefaultAgentRegistry agents = new DefaultAgentRegistry();
            agents.register(new YoBotAgentPlugin());
            agents.register(new GeneralChatPlugin());
            agents.register(new MemoryCuratorPlugin());

            AtomicBoolean workflowResumedAndFinished = new AtomicBoolean(false);
            agents.register(approvalTestWorkflowPlugin(workflowResumedAndFinished));

            DefaultToolRegistry tools = new DefaultToolRegistry();
            AtomicBoolean dangerousExecuted = new AtomicBoolean(false);
            tools.register(new ToolExecutor() {
                @NonNull
                @Override
                public ToolSpec spec() {
                    return new ToolSpec("danger_reset", "Dangerous action",
                            ToolSpec.EMPTY_OBJECT_SCHEMA,
                            ToolCategory.EXTERNAL_SERVICE,
                            ToolExecutionClass.INTERACTIVE_TURN,
                            ToolAnnotations.DESTRUCTIVE_LOCAL,
                            ToolOrigin.EXTERNAL_MCP,
                            ToolRiskTier.TIER_2_CONSEQUENTIAL_HITL,
                            5_000L,
                            Set.of(ModelCapability.TOOL_CALLING));
                }

                @Override
                public void execute(@NonNull ToolInvocationContext context,
                                    @NonNull String argumentsJson,
                                    @NonNull Consumer<ToolOutcome> callback) {
                    dangerousExecuted.set(true);
                    callback.accept(ToolOutcome.Respond.json("{\"done\":true}"));
                }
            });

            ModelPoolPort pool = fakePool();
            DocumentVaultMemoryEngine vault = new DocumentVaultMemoryEngine(root, clock::get, AgentLogger.SILENT);
            DefaultMemoryService mem = new DefaultMemoryService(vault, clock::get, true);
            AgentRuntimeCore core = new AgentRuntimeCore(
                    agents, tools, new DefaultResourceRegistry(),
                    pool, new ModelRouter(pool, new EndpointCircuitBreaker(clock::get)), gateway,
                    new FileSessionStore(root, clock::get, AgentLogger.SILENT),
                    mem, new GuardrailChain(), KeepAlivePort.NO_OP,
                    new DefaultAgentEventBus(AgentLogger.SILENT),
                    new AgentTracer(clock::get, AgentLogger.SILENT),
                    clock::get, AgentLogger.SILENT,
                    PlatformExecutors.wrapWithOrchestration(directExec, directExec, orchExec, timer),
                    directExec, HostPersonaOverride.NONE, AmbientPolicySpi.DEFAULT, root, null);

            // 1. Open ProactiveCompanionAgent while still CONNECTING; capture 200ms audio & release DirectTurn BEFORE Opened!
            FakeAudioSink sink = new FakeAudioSink();
            ControllableAudioStream audioStream = new ControllableAudioStream();
            String sid = core.realtime().open(new RealtimeSessionRequest(
                    YoBotAgentPlugin.AGENT_ID, null,
                    audioStream, List.of(), sink,
                    AudioOutputProfile.MEDIA_STREAM, AgentTurnPolicy.BARGE_IN, null,
                    RealtimeSessionMode.AMBIENT_COMPANION, null, 16_000));
            assertEquals(1, gateway.openCount.get());
            assertEquals(TransportState.CONNECTING, core.governance().snapshot().activeRealtimeSession().transportState());

            core.realtime().sendSignal(sid, new SessionSignal.ActivityStart("test", null, true));
            audioStream.emitPcm16(new byte[6400], 16_000, clock.get());
            core.realtime().sendSignal(sid, new SessionSignal.ActivityEnd("test", null, null, false));
            gateway.lastRealtimeListener.onOpened(24_000, 24_000, true);
            assertEquals(1, gateway.commitCount.get());
            assertEquals(1, gateway.createResponseCount.get());
            assertNotNull(gateway.lastCreateResponseInstructions);

            // 2. stay_silent tool call -> Silence outcome writes tool output with ZERO createResponse!
            int beforeCreate = gateway.createResponseCount.get();
            gateway.lastRealtimeListener.onToolCall("call_silent", "stay_silent", "{\"reason\":\"noise\"}");
            assertEquals(1, gateway.toolOutputCount.get());
            assertEquals(beforeCreate, gateway.createResponseCount.get());
            assertEquals(AgentTurnState.IDLE, core.governance().snapshot().activeRealtimeSession().turnState());

            // 3. Single-track zero-reconnect Mode Switch on YoBotAgentPlugin (AMBIENT_COMPANION -> INTERACTIVE_CALL)!
            core.realtime().sendSignal(sid, new SessionSignal.SwitchMode(
                    RealtimeSessionMode.INTERACTIVE_CALL, AgentTurnPolicy.BARGE_IN));
            assertEquals(1, gateway.openCount.get());
            assertEquals(1, gateway.updateSessionCount.get());
            assertEquals(YoBotAgentPlugin.AGENT_ID, core.governance().snapshot().activeRealtimeSession().activeAgentId());
            assertEquals(RealtimeSessionMode.INTERACTIVE_CALL, core.governance().snapshot().activeRealtimeSession().mode());
            assertEquals(AgentTurnState.IDLE, core.governance().snapshot().activeRealtimeSession().turnState());
            assertTrue("Interactive call mode must exclude stay_silent from active tool list",
                    gateway.lastUpdatedTools != null
                            && gateway.lastUpdatedTools.stream().noneMatch(t -> "stay_silent".equals(t.name())));

            // 4. Network offline suspends transport instead of hard-dropping logical session; network online auto-reconnects!
            core.governance().setNetworkAvailable(false);
            assertEquals(TransportState.RECONNECTING, core.governance().snapshot().activeRealtimeSession().transportState());
            core.governance().setNetworkAvailable(true);
            assertEquals(2, gateway.openCount.get());
            gateway.lastRealtimeListener.onOpened(24_000, 24_000, true);
            assertEquals(TransportState.CONNECTED, core.governance().snapshot().activeRealtimeSession().transportState());

            // 5. Text ConversationApi + HITL approval + SecretRedactor + real deleteMessage!
            // GeneralChatPlugin uses CONVERSATIONAL_STANDARD (max TIER_1), so test HITL with YoBot or register a TIER_2-allowing text plugin?
            // Let's register a lightweight test HITL text agent that allows PERSONAL_AGENT_FULL!
            agents.register(hitlChatTestPlugin());
            String chatSid = core.conversations().create("agent.test.hitl_chat");
            gateway.nextChatTriggersDangerTool = true;
            core.conversations().sendUserMessage(chatSid, List.of(new ContentPart.Text("Run danger tool")), null);
            assertTrue("HITL approval ticket must appear while run awaits human decision",
                    awaitCondition(() -> core.governance().snapshot().pendingApprovals().size() == 1, 3_000L));
            assertFalse("HITL tool must NOT run before approval", dangerousExecuted.get());

            String approvalId = core.governance().snapshot().pendingApprovals().get(0).approvalId();
            core.workflows().resolveToolApproval(approvalId, true, null);
            assertTrue("HITL tool must execute and finish run after approval",
                    awaitCondition(() -> dangerousExecuted.get()
                            && core.governance().snapshot().pendingApprovals().isEmpty()
                            && core.governance().snapshot().activeTextSession() != null
                            && core.governance().snapshot().activeTextSession().turnState() == AgentTurnState.IDLE,
                            3_000L));

            List<AgentMessage> msgs = core.governance().snapshot().activeTextSession().messages();
            AgentMessage lastAssistant = msgs.get(msgs.size() - 1);
            assertFalse(lastAssistant.plainText().contains("sk-secret1234567890abcd"));
            assertTrue(lastAssistant.plainText().contains("sk-***REDACTED***"));

            int countBeforeDelete = msgs.size();
            core.conversations().deleteMessage(chatSid, lastAssistant.id());
            assertEquals(countBeforeDelete - 1,
                    core.governance().snapshot().activeTextSession().messages().size());

            // 6. WorkflowApi Superstep checkpoint interrupt + resume!
            String wfRunId = core.workflows().startGraph("wf.test.approval", Map.of("step", "start"));
            assertFalse(workflowResumedAndFinished.get());
            assertTrue("Workflow interrupt must publish PendingApproval to governance snapshot",
                    awaitCondition(() -> core.governance().snapshot().pendingApprovals().size() == 1, 3_000L));
            String interruptId = core.governance().snapshot().pendingApprovals().get(0).approvalId();
            core.workflows().resumeGraph(wfRunId, new WorkflowCommand.Resume(interruptId, Boolean.TRUE));
            assertTrue("Workflow must resume from persisted checkpoint",
                    awaitCondition(workflowResumedAndFinished::get, 3_000L));
            assertTrue("Resolved workflow interrupt must be cleared from pendingApprovals",
                    awaitCondition(() -> core.governance().snapshot().pendingApprovals().isEmpty(), 3_000L));

            // 7. MemoryCuratorPlugin delegates to SleepTimeConsolidator!
            mem.recordEpisode(new MemoryEpisode(
                    "ep_pref_1", chatSid, GeneralChatPlugin.AGENT_ID,
                    Modality.TEXT, "user", "我喜欢喝美式咖啡，不加糖", 0.8, false, clock.get()));
            core.memory().triggerSleepConsolidation();
            assertTrue("Curator must consolidate durable preference facts",
                    awaitCondition(() -> !mem.listActiveFacts(null).isEmpty(), 3_000L));

            core.realtime().close(sid);
            assertNull(core.governance().snapshot().activeRealtimeSession());
        } finally {
            orchExec.shutdownNow();
            timer.shutdownNow();
        }
    }

    @Test
    public void standaloneAmbientVisualIngestComposesMessageRoutesChatCardAndFormatsConsolidationEpisodes() throws Exception {
        // 1. Verify Sleep-Time consolidation episode formatting preserves id, modality, createdAtMs, role, content
        String formatted = AgentRuntimeCore.formatEpisodesForConsolidation(List.of(
                new MemoryEpisode("ep_vis_42", "s1", "visual_observer", Modality.IMAGE,
                        "observer", "[Visual Scene] cafe | reading menu", 0.65, false, 1_700_000_000L)));
        assertTrue(formatted.contains("id=ep_vis_42"));
        assertTrue(formatted.contains("modality=IMAGE"));
        assertTrue(formatted.contains("ts=1700000000"));
        assertTrue(formatted.contains("role=observer"));
        assertTrue(formatted.contains("reading menu"));

        // 2. End-to-end standalone ambient visual ingest with ZERO open realtime WebSocket session
        AtomicLong clock = new AtomicLong(2_000_000L);
        Executor directExec = Runnable::run;
        ExecutorService orchExec = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "test-ambient-orch");
            t.setDaemon(true);
            return t;
        });
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            File root = tempFolder.newFolder("agent_ambient");
            FakeGateway gateway = new FakeGateway();
            DefaultAgentRegistry agents = new DefaultAgentRegistry();
            agents.register(new YoBotAgentPlugin());
            agents.register(new GeneralChatPlugin());
            agents.register(new MemoryCuratorPlugin());

            ModelPoolPort pool = fakePool();
            DocumentVaultMemoryEngine vault = new DocumentVaultMemoryEngine(root, clock::get, AgentLogger.SILENT);
            DefaultMemoryService mem = new DefaultMemoryService(vault, clock::get, true);
            AgentRuntimeCore core = new AgentRuntimeCore(
                    agents, new DefaultToolRegistry(), new DefaultResourceRegistry(),
                    pool, new ModelRouter(pool, new EndpointCircuitBreaker(clock::get)), gateway,
                    new FileSessionStore(root, clock::get, AgentLogger.SILENT),
                    mem, new GuardrailChain(), KeepAlivePort.NO_OP,
                    new DefaultAgentEventBus(AgentLogger.SILENT),
                    new AgentTracer(clock::get, AgentLogger.SILENT),
                    clock::get, AgentLogger.SILENT,
                    PlatformExecutors.wrapWithOrchestration(directExec, directExec, orchExec, timer),
                    directExec, HostPersonaOverride.named("YoBot"), AmbientPolicySpi.DEFAULT, root, null);

            String chatSid = core.conversations().create(YoBotAgentPlugin.AGENT_ID);
            core.wakeup().setCompanionPreferences(new CompanionPreferences(
                    ProactiveSensitivityLevel.BALANCED,
                    false,
                    23,
                    7,
                    ProactiveHelpDomain.allActive(),
                    Set.of(ProactiveDeliveryChannel.CHAT_TIMELINE_CARD, ProactiveDeliveryChannel.AMBIENT_MICRO_BUBBLE)));

            core.wakeup().setVisualUnderstandingStrategy(new VisualUnderstandingStrategy() {
                @NonNull
                @Override
                public Mode mode() {
                    return Mode.ASYNC_VLM_OBSERVER;
                }

                @Override
                public void onCandidateFrame(
                        @NonNull com.yovo.biz_agent.model.media.PerceivedMediaFrame frame,
                        float deltaScore,
                        @NonNull RollingSceneSnapshot sceneContext,
                        @NonNull CompanionPreferences preferences,
                        @NonNull Consumer<SceneObservation> sink) {
                    sink.accept(new SceneObservation(
                            frame.capturedAtMs(),
                            "kitchen",
                            "making_coffee",
                            List.of("oat_milk"),
                            List.of("Best Before 2026-12-01"),
                            "major",
                            false,
                            "Expired oat milk carton on kitchen counter.",
                            new ProactiveCandidate(
                                    true,
                                    ProactiveHelpDomain.SAFETY_ERROR,
                                    8,
                                    "expired_milk",
                                    "Expired milk carton",
                                    "Remind user to check expiration date.")));
                }
            });

            List<ProactiveDeliveryEvent> delivered = new java.util.concurrent.CopyOnWriteArrayList<>();
            core.wakeup().observeProactiveDeliveries(delivered::add);

            byte[] frameBytes = new byte[256];
            for (int i = 0; i < frameBytes.length; i++) {
                frameBytes[i] = (byte) ((i * 29 + 7) & 0xFF);
            }
            core.wakeup().ingestAmbientVisualFrame(new MediaFrame(
                    "endpoint_cam",
                    MediaModality.IMAGE,
                    "image/jpeg",
                    frameBytes,
                    clock.get(),
                    640,
                    480,
                    0L,
                    Map.of(MediaFrame.META_VISUAL_LUMA_MEAN, "120.0",
                            MediaFrame.META_VISUAL_LUMA_STD, "30.0",
                            MediaFrame.META_VISUAL_DHASH64, "1234567890abcdef")));

            assertTrue("Async proactive composition must deliver event and persist card",
                    awaitCondition(() -> delivered.size() == 1
                            && core.governance().snapshot().activeTextSession() != null
                            && core.governance().snapshot().activeTextSession().messages().size() == 1,
                            3_000L));
            assertEquals("Ambient frame must trigger proactive delivery even with no realtime session open",
                    1, delivered.size());
            ProactiveDeliveryEvent ev = delivered.get(0);
            assertFalse("Composed message must be localized, never raw English helpIntent",
                    ev.composedMessage().contains("Remind user to check"));
            assertTrue(core.governance().snapshot().activeTextSession() != null);
            List<AgentMessage> textMsgs = core.governance().snapshot().activeTextSession().messages();
            assertEquals(1, textMsgs.size());
            assertEquals("Proactive chat card must be Role.ASSISTANT, never Role.USER",
                    AgentMessage.Role.ASSISTANT, textMsgs.get(0).role());
            assertEquals(AgentMessage.MessageOrigin.PROACTIVE_COMPANION, textMsgs.get(0).origin());
            assertEquals(null, textMsgs.get(0).modelLabel());
            assertEquals(ev.composedMessage(), textMsgs.get(0).plainText());
            assertEquals(chatSid, core.governance().snapshot().activeTextSession().sessionId());

            core.shutdown();
        } finally {
            orchExec.shutdownNow();
            timer.shutdownNow();
        }
    }

    private static boolean awaitCondition(
            java.util.function.BooleanSupplier condition,
            long timeoutMs) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            Thread.sleep(10L);
        }
        return condition.getAsBoolean();
    }

    @Test
    public void speechGateAndMediaPerceptionHubWorkCorrectly() {
        EnergySpeechGate gate = new EnergySpeechGate();
        byte[] silence = new byte[640];
        byte[] speechTone = new byte[640];
        for (int i = 0; i < speechTone.length / 2; i++) {
            short val = (short) Math.round(3500 * Math.sin(2.0 * Math.PI * 440.0 * i / 16_000.0));
            speechTone[i * 2] = (byte) (val & 0xFF);
            speechTone[i * 2 + 1] = (byte) ((val >> 8) & 0xFF);
        }
        assertTrue(gate.process(silence, 16_000, 100L).isEmpty());
        assertTrue(gate.process(silence, 16_000, 120L).isEmpty());
        // 单帧短促声不会误开闸，需满足持续人声起振时长（>=220ms）后连同 pre-roll 一起放行
        assertTrue(gate.process(speechTone, 16_000, 140L).isEmpty());
        List<byte[]> flushed = List.of();
        for (int i = 1; i <= 12; i++) {
            List<byte[]> out = gate.process(speechTone, 16_000, 140L + i * 20L);
            if (!out.isEmpty()) {
                flushed = out;
                break;
            }
        }
        assertTrue("Sustained human-band speech must flush pre-roll + attack frames", flushed.size() >= 12);
        gate.setBypass(true);
        assertEquals(1, gate.process(silence, 16_000, 3_000L).size());

        AtomicLong clock = new AtomicLong(10_000L);
        MediaPerceptionHub hub = new MediaPerceptionHub(clock::get);
        List<Long> emittedTimestamps = new ArrayList<>();
        List<Consumer<MediaFrame>> holders = new ArrayList<>();
        hub.attachSource(new MediaInputSource() {
            @NonNull
            @Override
            public MediaSourceDescriptor descriptor() {
                return new MediaSourceDescriptor("cam", MediaModality.IMAGE, true, false);
            }

            @NonNull
            @Override
            public AgentSubscription open(
                    @NonNull Consumer<MediaFrame> onFrame,
                    @NonNull Consumer<AgentError> onError) {
                holders.add(onFrame);
                return () -> holders.remove(onFrame);
            }
        }, perceived -> emittedTimestamps.add(perceived.capturedAtMs()));

        holders.get(0).accept(MediaFrame.image("cam", new byte[]{1, 2, 3}, "image/jpeg", 10_000L));
        clock.set(11_000L);
        holders.get(0).accept(MediaFrame.image("cam", new byte[]{1, 2, 3}, "image/jpeg", 11_000L));
        clock.set(13_500L);
        holders.get(0).accept(MediaFrame.image("cam", new byte[]{1, 2, 3}, "image/jpeg", 13_500L));
        assertEquals(2, emittedTimestamps.size());

        hub.onAssistantSpeakingChanged(true);
        clock.set(17_000L);
        holders.get(0).accept(MediaFrame.image("cam", new byte[]{9, 9}, "image/jpeg", 17_000L));
        assertEquals(2, emittedTimestamps.size());
        hub.onAssistantSpeakingChanged(false);
        assertEquals(3, emittedTimestamps.size());
    }

    @Test
    public void turnCommitGuardAndRecoverableTurnErrorKeepAmbientSessionAlive() throws Exception {
        AtomicLong clock = new AtomicLong(2_000_000L);
        Executor directExec = Runnable::run;
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            File root = tempFolder.newFolder("agent_rt_resilience");
            FakeGateway gateway = new FakeGateway();
            DefaultAgentRegistry agents = new DefaultAgentRegistry();
            agents.register(new YoBotAgentPlugin());

            ModelPoolPort pool = fakePool();
            DocumentVaultMemoryEngine vault = new DocumentVaultMemoryEngine(root, clock::get, AgentLogger.SILENT);
            DefaultMemoryService mem = new DefaultMemoryService(vault, clock::get, false);
            AgentRuntimeCore core = new AgentRuntimeCore(
                    agents, new DefaultToolRegistry(), new DefaultResourceRegistry(),
                    pool, new ModelRouter(pool, new EndpointCircuitBreaker(clock::get)), gateway,
                    new FileSessionStore(root, clock::get, AgentLogger.SILENT),
                    mem, new GuardrailChain(), KeepAlivePort.NO_OP,
                    new DefaultAgentEventBus(AgentLogger.SILENT),
                    new AgentTracer(clock::get, AgentLogger.SILENT),
                    clock::get, AgentLogger.SILENT,
                    PlatformExecutors.wrapShared(directExec, directExec, timer),
                    directExec, HostPersonaOverride.NONE, AmbientPolicySpi.DEFAULT, root, null);

            ControllableAudioStream audioStream = new ControllableAudioStream();
            String sid = core.realtime().open(new RealtimeSessionRequest(
                    YoBotAgentPlugin.AGENT_ID, null,
                    audioStream, List.of(), new FakeAudioSink(),
                    AudioOutputProfile.MEDIA_STREAM, AgentTurnPolicy.BARGE_IN, null,
                    RealtimeSessionMode.AMBIENT_COMPANION, null, 16_000));
            gateway.lastRealtimeListener.onOpened(24_000, 24_000, true);
            assertEquals(AgentTurnState.IDLE, core.governance().snapshot().activeRealtimeSession().turnState());

            // 1. Explicit turn with <120ms audio MUST NOT send invalid empty commitAudio()
            core.realtime().sendSignal(sid, new SessionSignal.ActivityStart("test", null, true));
            audioStream.emitPcm16(new byte[640], 16_000, clock.get()); // only 20ms
            core.realtime().sendSignal(sid, new SessionSignal.ActivityEnd("test", null, null, false));
            assertEquals(0, gateway.commitCount.get());
            assertEquals(0, gateway.createResponseCount.get());
            assertEquals(AgentTurnState.IDLE, core.governance().snapshot().activeRealtimeSession().turnState());

            // 2. Explicit turn where server VAD already committed & started response -> skip duplicate commit
            core.realtime().sendSignal(sid, new SessionSignal.ActivityStart("test", null, true));
            audioStream.emitPcm16(new byte[6400], 16_000, clock.get());
            gateway.lastRealtimeListener.onInputCommitted();
            gateway.lastRealtimeListener.onResponseCreated();
            core.realtime().sendSignal(sid, new SessionSignal.ActivityEnd("test", null, null, false));
            assertEquals(0, gateway.commitCount.get());
            assertEquals(0, gateway.createResponseCount.get());
            gateway.lastRealtimeListener.onResponseDone(AgentUsage.EMPTY);

            // 3. Explicit turn where server VAD committed & stayed silent -> skip empty commit, still trigger reply!
            core.realtime().sendSignal(sid, new SessionSignal.ActivityStart("test", null, true));
            audioStream.emitPcm16(new byte[6400], 16_000, clock.get());
            gateway.lastRealtimeListener.onInputCommitted();
            core.realtime().sendSignal(sid, new SessionSignal.ActivityEnd("test", null, null, false));
            assertEquals(0, gateway.commitCount.get());
            assertEquals(1, gateway.createResponseCount.get());

            // 4. Recoverable server TURN_REJECTED error MUST NOT close the live WebSocket!
            gateway.lastRealtimeListener.onError(AgentError.of(
                    AgentError.Kind.TURN_REJECTED,
                    "Error committing input audio buffer: buffer too small. Expected at least 100ms of audio, but buffer only has 0.00ms of audio."));
            assertEquals("Channel must remain open on TURN_REJECTED", 0, gateway.closeCount.get());
            assertEquals(SessionPhase.RUNNING, core.governance().snapshot().activeRealtimeSession().sessionPhase());
            assertEquals(AgentTurnState.IDLE, core.governance().snapshot().activeRealtimeSession().turnState());
            assertNull("Recoverable TURN_REJECTED must not pollute session-level error",
                    core.governance().snapshot().activeRealtimeSession().error());

            // 5. Normal explicit turn with >=120ms audio commits & requests response cleanly
            core.realtime().sendSignal(sid, new SessionSignal.ActivityStart("test", null, true));
            audioStream.emitPcm16(new byte[6400], 16_000, clock.get());
            core.realtime().sendSignal(sid, new SessionSignal.ActivityEnd("test", null, null, false));
            assertEquals(1, gateway.commitCount.get());
            assertEquals(2, gateway.createResponseCount.get());

            // 5b. Finalized turns move cleanly into sessionMessages and clear liveUserText/liveAssistantText
            gateway.lastRealtimeListener.onUserTranscriptDone("What is the weather?");
            gateway.lastRealtimeListener.onResponseCreated();
            gateway.lastRealtimeListener.onAudioDelta("item_1", 0, new byte[640]);
            gateway.lastRealtimeListener.onAssistantTranscriptDelta("It is sunny");
            assertEquals("It is sunny", core.governance().snapshot().activeRealtimeSession().liveAssistantText());
            gateway.lastRealtimeListener.onAssistantTranscriptDone("It is sunny today.");
            assertNull("Finalized user transcript must clear liveUserText",
                    core.governance().snapshot().activeRealtimeSession().liveUserText());
            assertNull("Finalized assistant transcript must clear liveAssistantText",
                    core.governance().snapshot().activeRealtimeSession().liveAssistantText());
            List<AgentMessage> rtMsgs = core.governance().snapshot().activeRealtimeSession().messages();
            assertEquals(2, rtMsgs.size());
            assertEquals("What is the weather?", rtMsgs.get(0).plainText());
            assertEquals("It is sunny today.", rtMsgs.get(1).plainText());
            assertEquals(AgentTurnState.SPEAKING, core.governance().snapshot().activeRealtimeSession().turnState());

            // Second ActivityEnd while response already started MUST NOT trigger duplicate commit/create
            core.realtime().sendSignal(sid, new SessionSignal.ActivityEnd("test", null, null, false));
            assertEquals(1, gateway.commitCount.get());
            assertEquals(2, gateway.createResponseCount.get());

            // MEDIA_STREAM (no hardware AEC) speech_started during playback MUST NOT self-interrupt!
            gateway.lastRealtimeListener.onSpeechStarted();
            assertEquals("Speaker echo in MEDIA_STREAM must keep SPEAKING state intact",
                    AgentTurnState.SPEAKING, core.governance().snapshot().activeRealtimeSession().turnState());

            // Pressing ActivityStart again MUST immediately wipe any in-flight live text
            core.realtime().sendSignal(sid, new SessionSignal.ActivityStart("test", null, true));
            assertNull("ActivityStart must clear stale liveUserText",
                    core.governance().snapshot().activeRealtimeSession().liveUserText());
            assertNull("ActivityStart must clear stale liveAssistantText",
                    core.governance().snapshot().activeRealtimeSession().liveAssistantText());

            core.realtime().close(sid);
            assertEquals(1, gateway.closeCount.get());

            // 6. Idle Q&A (SINGLE_TURN_QA) where ActivityEnd fires BEFORE onOpened
            ControllableAudioStream idleAudio = new ControllableAudioStream();
            String idleSid = core.realtime().open(new RealtimeSessionRequest(
                    YoBotAgentPlugin.AGENT_ID, null,
                    idleAudio, List.of(), new FakeAudioSink(),
                    AudioOutputProfile.MEDIA_STREAM, AgentTurnPolicy.TURN_BY_TURN, null,
                    RealtimeSessionMode.SINGLE_TURN_QA, null, 16_000));
            idleAudio.emitPcm16(new byte[6400], 16_000, clock.get());
            core.realtime().sendSignal(idleSid, new SessionSignal.ActivityEnd("test", null, null, true));
            int commitsBeforeOpen = gateway.commitCount.get();
            int responsesBeforeOpen = gateway.createResponseCount.get();
            gateway.lastRealtimeListener.onOpened(24_000, 24_000, true);
            assertEquals("Queued commit must fire onOpened even when drainClose is already armed",
                    commitsBeforeOpen + 1, gateway.commitCount.get());
            assertEquals(responsesBeforeOpen + 1, gateway.createResponseCount.get());
            core.realtime().close(idleSid);

            // Empty idle Q&A turn releases before onOpened -> auto-closes cleanly onOpened
            String emptyIdleSid = core.realtime().open(new RealtimeSessionRequest(
                    YoBotAgentPlugin.AGENT_ID, null,
                    new ControllableAudioStream(), List.of(), new FakeAudioSink(),
                    AudioOutputProfile.MEDIA_STREAM, AgentTurnPolicy.TURN_BY_TURN, null,
                    RealtimeSessionMode.SINGLE_TURN_QA, null, 16_000));
            core.realtime().sendSignal(emptyIdleSid, new SessionSignal.ActivityEnd("test", null, null, true));
            gateway.lastRealtimeListener.onOpened(24_000, 24_000, true);
            assertNull("Empty idle Q&A turn must auto-close cleanly onOpened instead of hanging FGS",
                    core.governance().snapshot().activeRealtimeSession());
        } finally {
            timer.shutdownNow();
        }
    }

    private static AgentPlugin hitlChatTestPlugin() {
        AgentDescriptor desc = new AgentDescriptor(
                "agent.test.hitl_chat", "HITL Chat", "Test HITL tool approval",
                AgentArchetype.TURN_BASED, ExecutionChannel.TEXT_CONCURRENT, 50,
                Set.of(Modality.TEXT), Set.of(Modality.TEXT), Set.of("hitl_chat"));
        AgentSpec spec = new AgentSpec(
                desc, caps -> "Test HITL",
                Map.of(ModelRole.PRIMARY, new ModelRequirement(
                        ModelCapabilitySlot.DEFAULT_CHAT, Set.of(ModelCapability.TEXT_STREAM),
                        Set.of(ModelCapability.TOOL_CALLING), ModelTier.BALANCED, 0)),
                ToolPolicy.PERSONAL_AGENT_FULL, List.of(), List.of(), MemoryPolicy.DEFAULT_CONVERSATIONAL, List.of());
        return () -> spec;
    }

    private static AgentPlugin approvalTestWorkflowPlugin(AtomicBoolean finishedFlag) {
        AgentDescriptor desc = new AgentDescriptor(
                "agent.test.approval_wf", "Approval Test WF", "Test checkpoint resume",
                AgentArchetype.BACKGROUND_WORKFLOW, ExecutionChannel.BACKGROUND_WORKFLOW, 10,
                Set.of(Modality.TEXT), Set.of(Modality.STRUCTURED), Set.of("test_wf"));
        AgentSpec spec = new AgentSpec(
                desc, caps -> "",
                Map.of(ModelRole.PRIMARY, new ModelRequirement(
                        ModelCapabilitySlot.DEFAULT_FAST_UTILITY, Set.of(ModelCapability.TEXT_STREAM),
                        Set.of(), ModelTier.FAST, 0)),
                ToolPolicy.NONE, List.of(), List.of(), MemoryPolicy.DISABLED, List.of());
        WorkflowDefinition def = WorkflowDefinition.builder("wf.test.approval")
                .addNode("step1", ctx -> {
                    Object approved = ctx.interrupt("Confirm action");
                    return WorkflowNode.StatePatch.of(Map.of(
                            "step1Done", "yes",
                            "approved", Boolean.TRUE.equals(approved)));
                })
                .addNode("step2", ctx -> {
                    if (Boolean.TRUE.equals(ctx.state().get("approved"))
                            && "yes".equals(ctx.state().get("step1Done"))) {
                        finishedFlag.set(true);
                    }
                    return WorkflowNode.StatePatch.of("ok", true);
                })
                .setEntry("step1")
                .addEdge("step1", "step2")
                .addEdge("step2", WorkflowDefinition.END)
                .build();
        return new AgentPlugin() {
            @NonNull
            @Override
            public AgentSpec spec() {
                return spec;
            }

            @NonNull
            @Override
            public WorkflowDefinition workflowDefinition() {
                return def;
            }
        };
    }

    private static final class ControllableAudioStream implements AudioInputStream {
        @Nullable
        private volatile AudioFrameConsumer consumer;

        @NonNull
        @Override
        public AudioStreamDescriptor descriptor() {
            return new AudioStreamDescriptor("test_audio", 16_000, 1, false, false, false, false);
        }

        @NonNull
        @Override
        public AgentSubscription open(@NonNull AudioFrameConsumer consumer) {
            this.consumer = consumer;
            return () -> this.consumer = null;
        }

        void emitPcm16(@NonNull byte[] pcm16, int sampleRateHz, long tsMs) {
            AudioFrameConsumer c = this.consumer;
            if (c != null) {
                c.onPcm16(pcm16, sampleRateHz, tsMs);
            }
        }
    }

    private static AudioInputStream fakeAudioStream() {
        return new AudioInputStream() {
            @NonNull
            @Override
            public AudioStreamDescriptor descriptor() {
                return new AudioStreamDescriptor("test_audio", 16_000, 1, false, false, false, false);
            }

            @NonNull
            @Override
            public AgentSubscription open(@NonNull AudioFrameConsumer consumer) {
                return AgentSubscription.NO_OP;
            }
        };
    }

    private static ModelPoolPort fakePool() {
        ModelRef rtRef = new ModelRef("openai", "gpt-realtime");
        ModelRef chatRef = new ModelRef("openai", "gpt-4o");
        ModelDescriptor rtDesc = new ModelDescriptor(
                rtRef, "ChatGPT Realtime", null, ModelTransportKind.WEBSOCKET_REALTIME,
                ModelTier.REALTIME_OMNI,
                Set.of(ModelCapability.AUDIO_BIDI, ModelCapability.VISION_IMAGE,
                        ModelCapability.TOOL_CALLING, ModelCapability.SEMANTIC_VAD,
                        ModelCapability.PER_TURN_INSTRUCTION_OVERRIDE),
                null, null, true);
        ModelDescriptor chatDesc = new ModelDescriptor(
                chatRef, "GPT-4o", null, ModelTransportKind.HTTP_CHAT,
                ModelTier.BALANCED,
                Set.of(ModelCapability.TEXT_STREAM, ModelCapability.TOOL_CALLING),
                128_000, 4096, true);
        return new ModelPoolPort() {
            @NonNull
            @Override
            public List<ModelDescriptor> listModels() {
                return List.of(rtDesc, chatDesc);
            }

            @NonNull
            @Override
            public Map<ModelCapabilitySlot, ModelRef> globalDefaults() {
                return Map.of(
                        ModelCapabilitySlot.DEFAULT_REALTIME, rtRef,
                        ModelCapabilitySlot.DEFAULT_CHAT, chatRef);
            }

            @NonNull
            @Override
            public Map<String, ModelRef> perAgentBindings() {
                return Map.of();
            }

            @Nullable
            @Override
            public ResolvedModelEndpoint resolveEndpoint(@NonNull ModelRef ref) {
                ModelDescriptor d = ref.equals(rtRef) ? rtDesc : chatDesc;
                return new ResolvedModelEndpoint(d, "https://api.openai.com", "sk-test", "openai|OPENAI_CHAT", null);
            }

            @Nullable
            @Override
            public String userCustomInstructions() {
                return null;
            }

            @Override
            public boolean isMemoryEnabled() {
                return true;
            }
        };
    }

    private static final class FakeAudioSink implements AudioOutputSink {
        @Override
        public void start(int sampleRateHz, @NonNull AudioOutputProfile profile) {
        }

        @Override
        public void writePcm16(@NonNull byte[] pcm16) {
        }

        @Override
        public int playedDurationMs() {
            return 320;
        }

        @Override
        public void clearBuffer() {
        }

        @Override
        public boolean isPlaying() {
            return false;
        }

        @Override
        public void stop() {
        }
    }

    private static final class FakeGateway implements ModelGatewayPort {
        final AtomicInteger openCount = new AtomicInteger();
        final AtomicInteger closeCount = new AtomicInteger();
        final AtomicInteger commitCount = new AtomicInteger();
        final AtomicInteger createResponseCount = new AtomicInteger();
        final AtomicInteger toolOutputCount = new AtomicInteger();
        final AtomicInteger updateSessionCount = new AtomicInteger();
        volatile String lastCreateResponseInstructions;
        volatile RealtimeListener lastRealtimeListener;
        volatile boolean nextChatTriggersDangerTool;
        volatile List<ToolSpec> lastUpdatedTools;

        @NonNull
        @Override
        public AgentSubscription streamChat(
                @NonNull ResolvedModelEndpoint endpoint,
                @NonNull ChatRequest request,
                @NonNull ChatListener listener) {
            for (PromptBlock block : request.systemBlocks()) {
                if ("sleep.system".equals(block.blockId())) {
                    listener.onTextDelta("{\"facts\":[{\"title\":\"咖啡偏好\",\"content\":\"用户喜欢喝美式咖啡，不加糖\","
                            + "\"category\":\"PREFERENCE\",\"subject\":\"user\",\"predicate\":\"coffee_preference\","
                            + "\"objectValue\":\"美式咖啡，不加糖\",\"confidence\":0.9,\"importance\":0.85}]}");
                    listener.onComplete(AgentMessage.FinishReason.STOP, new AgentUsage(10, 15, 25, 0));
                    return AgentSubscription.NO_OP;
                }
            }
            if (nextChatTriggersDangerTool) {
                nextChatTriggersDangerTool = false;
                listener.onToolCall("c1", "danger_reset", "{}");
                listener.onComplete(AgentMessage.FinishReason.TOOL_CALLS, AgentUsage.EMPTY);
            } else {
                listener.onTextDelta("Completed safely, leaked key sk-secret1234567890abcd must be hidden.");
                listener.onComplete(AgentMessage.FinishReason.STOP, new AgentUsage(10, 12, 22, 0));
            }
            return AgentSubscription.NO_OP;
        }

        @NonNull
        @Override
        public RealtimeChannel openRealtime(
                @NonNull ResolvedModelEndpoint endpoint,
                @NonNull RealtimeOpenRequest request,
                @NonNull RealtimeListener listener) {
            openCount.incrementAndGet();
            lastRealtimeListener = listener;
            return new RealtimeChannel() {
                @Override
                public void sendAudio(@NonNull byte[] pcm16) {
                }

                @Override
                public void sendImage(@NonNull byte[] data, @NonNull String mimeType) {
                }

                @Override
                public void sendText(@NonNull String role, @NonNull String text) {
                }

                @Override
                public void commitAudio() {
                    commitCount.incrementAndGet();
                }

                @Override
                public void clearAudio() {
                }

                @Override
                public void createResponse(@Nullable String instructionsOverride) {
                    createResponseCount.incrementAndGet();
                    lastCreateResponseInstructions = instructionsOverride;
                }

                @Override
                public void cancelResponse() {
                }

                @Override
                public void truncateItem(@NonNull String itemId, int contentIndex, int audioEndMs) {
                }

                @Override
                public void sendToolOutput(@NonNull String callId, @NonNull String outputJson) {
                    toolOutputCount.incrementAndGet();
                }

                @Override
                public void updateSession(
                        @Nullable RealtimeBehaviorHook.TurnDetectionPreference turnDetection,
                        @Nullable String instructions,
                        @Nullable List<ToolSpec> tools) {
                    updateSessionCount.incrementAndGet();
                    lastUpdatedTools = tools;
                }

                @Override
                public void muteInput(boolean muted) {
                }

                @Override
                public void close() {
                    closeCount.incrementAndGet();
                }
            };
        }
    }
}
