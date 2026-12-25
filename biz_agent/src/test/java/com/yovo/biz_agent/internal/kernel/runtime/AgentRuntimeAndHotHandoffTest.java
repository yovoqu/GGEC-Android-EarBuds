package com.yovo.biz_agent.internal.kernel.runtime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.agents.chat.GeneralChatPlugin;
import com.yovo.biz_agent.agents.lingmou.LingmouAgentPlugin;
import com.yovo.biz_agent.agents.memory_curator.MemoryCuratorPlugin;
import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.AudioInputStream;
import com.yovo.biz_agent.api.AudioOutputSink;
import com.yovo.biz_agent.api.ModelPoolPort;
import com.yovo.biz_agent.api.RealtimeSessionRequest;
import com.yovo.biz_agent.api.SessionSignal;
import com.yovo.biz_agent.api.VisualInputStream;
import com.yovo.biz_agent.internal.kernel.context.DefaultSkillRegistry;
import com.yovo.biz_agent.internal.kernel.memory.DefaultMemoryService;
import com.yovo.biz_agent.internal.kernel.memory.DocumentVaultMemoryEngine;
import com.yovo.biz_agent.internal.kernel.model.EndpointCircuitBreaker;
import com.yovo.biz_agent.internal.kernel.model.ModelRouter;
import com.yovo.biz_agent.internal.kernel.pipeline.AdaptiveImageSampler;
import com.yovo.biz_agent.internal.kernel.pipeline.EnergySpeechGate;
import com.yovo.biz_agent.internal.kernel.security.GuardrailChain;
import com.yovo.biz_agent.internal.kernel.storage.FileCheckpointStore;
import com.yovo.biz_agent.internal.kernel.storage.FileSessionStore;
import com.yovo.biz_agent.internal.kernel.telemetry.AgentTracer;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.KeepAlivePort;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.model.agent.AgentArchetype;
import com.yovo.biz_agent.model.agent.AgentDescriptor;
import com.yovo.biz_agent.model.agent.Modality;
import com.yovo.biz_agent.model.media.AudioOutputProfile;
import com.yovo.biz_agent.model.media.AudioStreamDescriptor;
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
import com.yovo.biz_agent.model.session.AgentActivityState;
import com.yovo.biz_agent.model.session.AgentDuplex;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentLifecycleState;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.session.ExecutionChannel;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolPolicy;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.AgentPlugin;
import com.yovo.biz_agent.spi.AgentSpec;
import com.yovo.biz_agent.spi.RealtimeBehaviorHook;
import com.yovo.biz_agent.spi.ToolExecutor;
import com.yovo.biz_agent.spi.WorkflowGraph;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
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
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            File root = tempFolder.newFolder("agent_rt");
            FakeGateway gateway = new FakeGateway();
            DefaultAgentRegistry agents = new DefaultAgentRegistry();
            agents.register(new LingmouAgentPlugin());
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
                            ToolSpec.EMPTY_OBJECT_SCHEMA, Set.of("external"),
                            ToolRiskTier.TIER_2_CONSEQUENTIAL_HITL, 5_000L);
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
                    agents, tools, new DefaultResourceRegistry(), new DefaultSkillRegistry(),
                    pool, new ModelRouter(pool, new EndpointCircuitBreaker(clock::get)), gateway,
                    new FileSessionStore(root, clock::get, AgentLogger.SILENT),
                    new FileCheckpointStore(root, AgentLogger.SILENT),
                    mem, new GuardrailChain(), KeepAlivePort.NO_OP,
                    new DefaultAgentEventBus(AgentLogger.SILENT),
                    new AgentTracer(clock::get, AgentLogger.SILENT),
                    clock::get, AgentLogger.SILENT,
                    directExec, directExec, timer, directExec);

            // 1. Open ProactiveCompanionAgent while still CONNECTING; capture 200ms audio & release DirectTurn BEFORE Opened!
            FakeAudioSink sink = new FakeAudioSink();
            ControllableAudioStream audioStream = new ControllableAudioStream();
            String sid = core.realtime().open(new RealtimeSessionRequest(
                    LingmouAgentPlugin.AGENT_ID, null,
                    audioStream, null, sink,
                    AudioOutputProfile.MEDIA_STREAM, AgentDuplex.FULL_DUPLEX, null, false, true));
            assertEquals(1, gateway.openCount.get());
            assertEquals(AgentActivityState.CONNECTING, core.governance().snapshot().activeRealtimeSession().activity());

            core.realtime().sendSignal(sid, new SessionSignal.BeginExplicitTurn());
            // 200ms @ 16kHz PCM16 mono = 6400 bytes -> resamples to 9600 bytes @ 24kHz (>= 120ms floor)
            audioStream.emitPcm16(new byte[6400], 16_000, clock.get());
            core.realtime().sendSignal(sid, new SessionSignal.EndExplicitTurn(false));
            gateway.lastRealtimeListener.onOpened(24_000, 24_000, true);
            assertEquals(1, gateway.commitCount.get());
            assertEquals(1, gateway.createResponseCount.get());
            assertNotNull(gateway.lastCreateResponseInstructions);

            // 2. stay_silent tool call -> Silence outcome writes tool output with ZERO createResponse!
            int beforeCreate = gateway.createResponseCount.get();
            gateway.lastRealtimeListener.onToolCall("call_silent", "stay_silent", "{\"reason\":\"noise\"}");
            assertEquals(1, gateway.toolOutputCount.get());
            assertEquals(beforeCreate, gateway.createResponseCount.get());
            assertEquals(AgentActivityState.SILENT_LISTENING, core.governance().snapshot().activeRealtimeSession().activity());

            // 3. Single-track zero-reconnect Mode Switch on LingmouAgentPlugin (AMBIENT_COMPANION -> INTERACTIVE_CALL)!
            core.realtime().sendSignal(sid, new SessionSignal.SwitchMode(
                    RealtimeSessionMode.INTERACTIVE_CALL, AgentDuplex.FULL_DUPLEX));
            assertEquals(1, gateway.openCount.get());
            assertEquals(1, gateway.updateSessionCount.get());
            assertEquals(LingmouAgentPlugin.AGENT_ID, core.governance().snapshot().activeRealtimeSession().activeAgentId());
            assertEquals(RealtimeSessionMode.INTERACTIVE_CALL, core.governance().snapshot().activeRealtimeSession().mode());
            assertEquals(AgentActivityState.LISTENING, core.governance().snapshot().activeRealtimeSession().activity());
            assertTrue("Interactive call mode must exclude stay_silent from active tool list",
                    gateway.lastUpdatedTools != null
                            && gateway.lastUpdatedTools.stream().noneMatch(t -> "stay_silent".equals(t.name())));

            // 4. Network offline suspends session instead of hard-dropping; network online auto-reconnects!
            core.governance().setNetworkAvailable(false);
            assertEquals(AgentActivityState.SUSPENDED, core.governance().snapshot().activeRealtimeSession().activity());
            core.governance().setNetworkAvailable(true);
            assertEquals(2, gateway.openCount.get());
            gateway.lastRealtimeListener.onOpened(24_000, 24_000, true);
            assertEquals(AgentActivityState.LISTENING, core.governance().snapshot().activeRealtimeSession().activity());

            // 5. Text ConversationApi + HITL approval + SecretRedactor + real deleteMessage!
            String chatSid = core.conversations().create(GeneralChatPlugin.AGENT_ID);
            gateway.nextChatTriggersDangerTool = true;
            core.conversations().sendUserMessage(chatSid, List.of(new ContentPart.Text("Run danger tool")), null);
            assertFalse("HITL tool must NOT run before approval", dangerousExecuted.get());
            assertEquals(1, core.governance().snapshot().pendingApprovals().size());

            String approvalId = core.governance().snapshot().pendingApprovals().get(0).approvalId();
            core.workflows().resolveToolApproval(approvalId, true, null);
            assertTrue("HITL tool must execute after approval", dangerousExecuted.get());
            assertTrue(core.governance().snapshot().pendingApprovals().isEmpty());

            List<AgentMessage> msgs = core.governance().snapshot().activeTextSession().messages();
            AgentMessage lastAssistant = msgs.get(msgs.size() - 1);
            assertFalse(lastAssistant.plainText().contains("sk-secret1234567890abcd"));
            assertTrue(lastAssistant.plainText().contains("sk-***REDACTED***"));

            int countBeforeDelete = msgs.size();
            core.conversations().deleteMessage(chatSid, lastAssistant.id());
            assertEquals(countBeforeDelete - 1,
                    core.governance().snapshot().activeTextSession().messages().size());

            // 6. WorkflowApi checkpoint pause + resume!
            String wfRunId = core.workflows().launch("agent.test.approval_wf", Map.of("step", "start"));
            assertFalse(workflowResumedAndFinished.get());
            core.workflows().resume(wfRunId, Map.of("approved", true));
            assertTrue("Workflow must resume from persisted checkpoint", workflowResumedAndFinished.get());

            // 7. MemoryCuratorPlugin 3-stage consolidation workflow!
            mem.recordEpisode(new MemoryEpisode(
                    "ep_pref_1", chatSid, GeneralChatPlugin.AGENT_ID,
                    Modality.TEXT, "user", "我喜欢喝美式咖啡，不加糖", 0.8, false, clock.get()));
            core.workflows().launch(MemoryCuratorPlugin.AGENT_ID, Map.of());
            assertFalse("Curator must consolidate durable preference facts",
                    mem.listActiveFacts(null).isEmpty());

            core.realtime().close(sid);
            assertNull(core.governance().snapshot().activeRealtimeSession());
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void speechGateAndAdaptiveImageSamplerWorkCorrectly() {
        EnergySpeechGate gate = new EnergySpeechGate();
        byte[] silence = new byte[640];
        byte[] loud = new byte[640];
        for (int i = 0; i < loud.length; i += 2) {
            short val = 4000;
            loud[i] = (byte) (val & 0xFF);
            loud[i + 1] = (byte) ((val >> 8) & 0xFF);
        }
        assertTrue(gate.process(silence, 16_000, 100L).isEmpty());
        assertTrue(gate.process(silence, 16_000, 120L).isEmpty());
        List<byte[]> flushed = gate.process(loud, 16_000, 140L);
        assertEquals(3, flushed.size());
        gate.setBypass(true);
        assertEquals(1, gate.process(silence, 16_000, 3_000L).size());

        AtomicLong clock = new AtomicLong(10_000L);
        AdaptiveImageSampler sampler = new AdaptiveImageSampler(clock::get);
        List<Long> emittedTimestamps = new ArrayList<>();
        List<VisualInputStream.VisualFrameConsumer> holders = new ArrayList<>();
        sampler.attach(new VisualInputStream() {
            @NonNull
            @Override
            public String streamId() {
                return "cam";
            }

            @NonNull
            @Override
            public AgentSubscription open(@NonNull VisualFrameConsumer consumer) {
                holders.add(consumer);
                return () -> holders.remove(consumer);
            }
        }, true, (data, mime, ts) -> emittedTimestamps.add(ts));

        holders.get(0).onImageFrame(new byte[]{1, 2, 3}, "image/jpeg", 10_000L);
        holders.get(0).onImageFrame(new byte[]{1, 2, 3}, "image/jpeg", 11_000L);
        holders.get(0).onImageFrame(new byte[]{1, 2, 3}, "image/jpeg", 13_500L);
        assertEquals(2, emittedTimestamps.size());

        sampler.setModelSpeaking(true);
        clock.set(17_000L);
        holders.get(0).onImageFrame(new byte[]{9, 9}, "image/jpeg", 17_000L);
        assertEquals(2, emittedTimestamps.size());
        sampler.setModelSpeaking(false);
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
            agents.register(new LingmouAgentPlugin());

            ModelPoolPort pool = fakePool();
            DocumentVaultMemoryEngine vault = new DocumentVaultMemoryEngine(root, clock::get, AgentLogger.SILENT);
            DefaultMemoryService mem = new DefaultMemoryService(vault, clock::get, false);
            AgentRuntimeCore core = new AgentRuntimeCore(
                    agents, new DefaultToolRegistry(), new DefaultResourceRegistry(), new DefaultSkillRegistry(),
                    pool, new ModelRouter(pool, new EndpointCircuitBreaker(clock::get)), gateway,
                    new FileSessionStore(root, clock::get, AgentLogger.SILENT),
                    new FileCheckpointStore(root, AgentLogger.SILENT),
                    mem, new GuardrailChain(), KeepAlivePort.NO_OP,
                    new DefaultAgentEventBus(AgentLogger.SILENT),
                    new AgentTracer(clock::get, AgentLogger.SILENT),
                    clock::get, AgentLogger.SILENT,
                    directExec, directExec, timer, directExec);

            ControllableAudioStream audioStream = new ControllableAudioStream();
            String sid = core.realtime().open(new RealtimeSessionRequest(
                    LingmouAgentPlugin.AGENT_ID, null,
                    audioStream, null, new FakeAudioSink(),
                    AudioOutputProfile.MEDIA_STREAM, AgentDuplex.FULL_DUPLEX, null, false, true));
            gateway.lastRealtimeListener.onOpened(24_000, 24_000, true);
            assertEquals(AgentActivityState.SILENT_LISTENING, core.governance().snapshot().activeRealtimeSession().activity());

            // 1. Explicit turn with <120ms audio MUST NOT send invalid empty commitAudio()
            core.realtime().sendSignal(sid, new SessionSignal.BeginExplicitTurn());
            audioStream.emitPcm16(new byte[640], 16_000, clock.get()); // only 20ms
            core.realtime().sendSignal(sid, new SessionSignal.EndExplicitTurn(false));
            assertEquals(0, gateway.commitCount.get());
            assertEquals(0, gateway.createResponseCount.get());
            assertEquals(AgentActivityState.SILENT_LISTENING, core.governance().snapshot().activeRealtimeSession().activity());

            // 2. Explicit turn where server VAD already committed & started response -> skip duplicate commit
            core.realtime().sendSignal(sid, new SessionSignal.BeginExplicitTurn());
            audioStream.emitPcm16(new byte[6400], 16_000, clock.get());
            gateway.lastRealtimeListener.onInputCommitted();
            gateway.lastRealtimeListener.onResponseCreated();
            core.realtime().sendSignal(sid, new SessionSignal.EndExplicitTurn(false));
            assertEquals(0, gateway.commitCount.get());
            assertEquals(0, gateway.createResponseCount.get());
            gateway.lastRealtimeListener.onResponseDone(AgentUsage.EMPTY);

            // 3. Explicit turn where server VAD committed & stayed silent -> skip empty commit, still trigger reply!
            core.realtime().sendSignal(sid, new SessionSignal.BeginExplicitTurn());
            audioStream.emitPcm16(new byte[6400], 16_000, clock.get());
            gateway.lastRealtimeListener.onInputCommitted();
            core.realtime().sendSignal(sid, new SessionSignal.EndExplicitTurn(false));
            assertEquals(0, gateway.commitCount.get());
            assertEquals(1, gateway.createResponseCount.get());

            // 4. Recoverable server TURN_REJECTED error MUST NOT close the live WebSocket!
            gateway.lastRealtimeListener.onError(AgentError.of(
                    AgentError.Kind.TURN_REJECTED,
                    "Error committing input audio buffer: buffer too small. Expected at least 100ms of audio, but buffer only has 0.00ms of audio."));
            assertEquals("Channel must remain open on TURN_REJECTED", 0, gateway.closeCount.get());
            assertEquals(AgentLifecycleState.ACTIVE, core.governance().snapshot().activeRealtimeSession().lifecycle());
            assertEquals(AgentActivityState.SILENT_LISTENING, core.governance().snapshot().activeRealtimeSession().activity());

            // 5. Normal explicit turn with >=120ms audio commits & requests response cleanly
            core.realtime().sendSignal(sid, new SessionSignal.BeginExplicitTurn());
            audioStream.emitPcm16(new byte[6400], 16_000, clock.get());
            core.realtime().sendSignal(sid, new SessionSignal.EndExplicitTurn(false));
            assertEquals(1, gateway.commitCount.get());
            assertEquals(2, gateway.createResponseCount.get());

            // 5b. Finalized turns move cleanly into sessionMessages and clear liveUserText/liveAssistantText (zero duplicate bubbles!)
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
            assertEquals(AgentActivityState.SPEAKING, core.governance().snapshot().activeRealtimeSession().activity());

            // Second EndExplicitTurn while response already started MUST NOT trigger duplicate commit/create
            core.realtime().sendSignal(sid, new SessionSignal.EndExplicitTurn(false));
            assertEquals(1, gateway.commitCount.get());
            assertEquals(2, gateway.createResponseCount.get());

            // MEDIA_STREAM (no hardware AEC) speech_started during playback MUST NOT self-interrupt!
            gateway.lastRealtimeListener.onSpeechStarted();
            assertEquals("Speaker echo in MEDIA_STREAM must keep SPEAKING state intact",
                    AgentActivityState.SPEAKING, core.governance().snapshot().activeRealtimeSession().activity());

            // Pressing BeginExplicitTurn again MUST immediately wipe any in-flight live text
            core.realtime().sendSignal(sid, new SessionSignal.BeginExplicitTurn());
            assertNull("BeginExplicitTurn must clear stale liveUserText",
                    core.governance().snapshot().activeRealtimeSession().liveUserText());
            assertNull("BeginExplicitTurn must clear stale liveAssistantText",
                    core.governance().snapshot().activeRealtimeSession().liveAssistantText());

            core.realtime().close(sid);
            assertEquals(1, gateway.closeCount.get());

            // 6. Idle Q&A (SINGLE_TURN_QA) on unified LingmouAgentPlugin where EndExplicitTurn fires BEFORE onOpened:
            // lifecycle transitions to DRAINING, yet pendingCommit MUST still be queued and flushed onOpened!
            ControllableAudioStream idleAudio = new ControllableAudioStream();
            String idleSid = core.realtime().open(new RealtimeSessionRequest(
                    LingmouAgentPlugin.AGENT_ID, null,
                    idleAudio, null, new FakeAudioSink(),
                    AudioOutputProfile.MEDIA_STREAM, AgentDuplex.HALF_DUPLEX, null, true, false));
            idleAudio.emitPcm16(new byte[6400], 16_000, clock.get());
            core.realtime().sendSignal(idleSid, new SessionSignal.EndExplicitTurn(true));
            int commitsBeforeOpen = gateway.commitCount.get();
            int responsesBeforeOpen = gateway.createResponseCount.get();
            gateway.lastRealtimeListener.onOpened(24_000, 24_000, true);
            assertEquals("Queued commit must fire onOpened even when lifecycle already transitioned to DRAINING",
                    commitsBeforeOpen + 1, gateway.commitCount.get());
            assertEquals(responsesBeforeOpen + 1, gateway.createResponseCount.get());
            core.realtime().close(idleSid);

            // And if idle Q&A releases before onOpened with 0ms audio, onOpened must cleanly auto-close without hanging!
            String emptyIdleSid = core.realtime().open(new RealtimeSessionRequest(
                    LingmouAgentPlugin.AGENT_ID, null,
                    new ControllableAudioStream(), null, new FakeAudioSink(),
                    AudioOutputProfile.MEDIA_STREAM, AgentDuplex.HALF_DUPLEX, null, true, false));
            core.realtime().sendSignal(emptyIdleSid, new SessionSignal.EndExplicitTurn(true));
            gateway.lastRealtimeListener.onOpened(24_000, 24_000, true);
            assertNull("Empty idle Q&A turn must auto-close cleanly onOpened instead of hanging FGS",
                    core.governance().snapshot().activeRealtimeSession());
        } finally {
            timer.shutdownNow();
        }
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
        WorkflowGraph graph = new WorkflowGraph() {
            @NonNull
            @Override
            public String startNodeId() {
                return "step1";
            }

            @NonNull
            @Override
            public Node findNode(@NonNull String nodeId) {
                if ("step1".equals(nodeId)) {
                    return new Node() {
                        @NonNull
                        @Override
                        public String id() {
                            return "step1";
                        }

                        @NonNull
                        @Override
                        public StepResult execute(@NonNull Map<String, Object> state, @NonNull WorkflowContext ctx) {
                            return new StepResult.AwaitApproval("Confirm action", "step2", Map.of("step1Done", "yes"));
                        }
                    };
                }
                return new Node() {
                    @NonNull
                    @Override
                    public String id() {
                        return "step2";
                    }

                    @NonNull
                    @Override
                    public StepResult execute(@NonNull Map<String, Object> state, @NonNull WorkflowContext ctx) {
                        if (Boolean.TRUE.equals(state.get("approved")) && "yes".equals(state.get("step1Done"))) {
                            finishedFlag.set(true);
                        }
                        return new StepResult.Complete(Map.of("ok", true));
                    }
                };
            }
        };
        return new AgentPlugin() {
            @NonNull
            @Override
            public AgentSpec spec() {
                return spec;
            }

            @NonNull
            @Override
            public WorkflowGraph workflowGraph() {
                return graph;
            }
        };
    }

    private static final class ControllableAudioStream implements AudioInputStream {
        @Nullable
        private volatile AudioFrameConsumer consumer;

        @NonNull
        @Override
        public AudioStreamDescriptor descriptor() {
            return new AudioStreamDescriptor("test_audio", 16_000, 1, false);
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
                return new AudioStreamDescriptor("test_audio", 16_000, 1, false);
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
