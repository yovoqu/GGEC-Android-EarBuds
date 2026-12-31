package com.yovo.biz_agent.internal.kernel.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.AudioOutputSink;
import com.yovo.biz_agent.api.MediaInputSource;
import com.yovo.biz_agent.api.RealtimeSessionRequest;
import com.yovo.biz_agent.api.SessionSignal;
import com.yovo.biz_agent.internal.kernel.memory.DefaultMemoryService;
import com.yovo.biz_agent.internal.kernel.memory.DocumentVaultMemoryEngine;
import com.yovo.biz_agent.internal.kernel.perception.MediaPerceptionHub;
import com.yovo.biz_agent.internal.kernel.security.GuardrailChain;
import com.yovo.biz_agent.internal.kernel.telemetry.AgentTracer;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.ContextPort;
import com.yovo.biz_agent.internal.port.KeepAlivePort;
import com.yovo.biz_agent.internal.port.MemoryService;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.internal.port.ModelRoutingPort;
import com.yovo.biz_agent.internal.port.RealtimeDelegationPort;
import com.yovo.biz_agent.internal.port.ResourceRegistry;
import com.yovo.biz_agent.internal.port.ToolPort;
import com.yovo.biz_agent.model.agent.AgentArchetype;
import com.yovo.biz_agent.model.agent.AgentDescriptor;
import com.yovo.biz_agent.model.agent.HostPersonaOverride;
import com.yovo.biz_agent.model.agent.Modality;
import com.yovo.biz_agent.model.context.AssembledPrompt;
import com.yovo.biz_agent.model.context.CompactionCheckpoint;
import com.yovo.biz_agent.model.context.ContextBudgetReport;
import com.yovo.biz_agent.model.context.PromptBlock;
import com.yovo.biz_agent.model.context.PromptZone;
import com.yovo.biz_agent.model.media.AudioOutputProfile;
import com.yovo.biz_agent.model.media.MediaFrame;
import com.yovo.biz_agent.model.media.MediaModality;
import com.yovo.biz_agent.model.media.MediaSourceDescriptor;
import com.yovo.biz_agent.model.memory.MemoryPolicy;
import com.yovo.biz_agent.model.model.ModelCandidate;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelCapabilitySlot;
import com.yovo.biz_agent.model.model.ModelDescriptor;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ModelRequirement;
import com.yovo.biz_agent.model.model.ModelResolution;
import com.yovo.biz_agent.model.model.ModelRole;
import com.yovo.biz_agent.model.model.ModelTier;
import com.yovo.biz_agent.model.model.ModelTransportKind;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentSessionSnapshot;
import com.yovo.biz_agent.model.session.AgentTurnPolicy;
import com.yovo.biz_agent.model.session.AgentTurnState;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.session.ExecutionChannel;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;
import com.yovo.biz_agent.model.tool.ApprovalResolution;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.tool.ResourceDescriptor;
import com.yovo.biz_agent.model.tool.ToolAnnotations;
import com.yovo.biz_agent.model.tool.ToolBatchDispatchResult;
import com.yovo.biz_agent.model.tool.ToolCallOutput;
import com.yovo.biz_agent.model.tool.ToolCallRequest;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolExecutionClass;
import com.yovo.biz_agent.model.tool.ToolHealthSnapshot;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolPolicy;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.model.wakeup.WakeupPolicy;
import com.yovo.biz_agent.spi.AgentPlugin;
import com.yovo.biz_agent.spi.AgentSpec;
import com.yovo.biz_agent.spi.AmbientPolicySpi;
import com.yovo.biz_agent.spi.InstructionProvider;
import com.yovo.biz_agent.spi.RealtimeBehaviorHook;
import com.yovo.biz_agent.spi.ResourceProvider;
import com.yovo.biz_agent.spi.ToolExecutor;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * 端到端验证原生全双工 Live（{@code NATIVE_FULL_DUPLEX + CLIENT_DELEGATION + LIVE_CONTEXT_INJECTION}）
 * 与 YoAgent 内核的解耦协同契约。
 */
public final class LiveFullDuplexDelegationTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    private ScheduledExecutorService timer;
    private AtomicLong fakeNowMs;

    @Before
    public void setUp() {
        timer = Executors.newSingleThreadScheduledExecutor();
        fakeNowMs = new AtomicLong(100_000L);
    }

    @After
    public void tearDown() {
        timer.shutdownNow();
    }

    @Test
    public void liveFullDuplexClientDelegationVisionInterruptAndControlPrimitives() throws Exception {
        ToolSpec lampTool = new ToolSpec(
                "control_lamp",
                "Adjust smart lamp brightness and color",
                "{\"type\":\"object\"}",
                ToolCategory.ENDPOINT_CONTROL,
                ToolExecutionClass.INTERACTIVE_TURN,
                ToolAnnotations.STATE_MUTATING_LOCAL,
                ToolOrigin.HOST_ENDPOINT,
                ToolRiskTier.TIER_1_STATE_MUTATING,
                5_000L,
                Set.of());

        RecordingLiveChannel liveChannel = new RecordingLiveChannel();
        AtomicReference<ModelGatewayPort.RealtimeOpenRequest> capturedOpenReq = new AtomicReference<>();
        AtomicReference<ModelGatewayPort.RealtimeListener> capturedListener = new AtomicReference<>();
        AtomicReference<RealtimeDelegationPort.DelegationRequest> capturedDelegation = new AtomicReference<>();
        AtomicReference<RealtimeDelegationPort.ProgressSink> capturedSink = new AtomicReference<>();
        AtomicReference<AgentSessionSnapshot> latestSnapshot = new AtomicReference<>();
        AtomicInteger delegationCancels = new AtomicInteger(0);

        ModelDescriptor liveDesc = new ModelDescriptor(
                new ModelRef("openai", "gpt-live-1.2"),
                "ChatGPT Live",
                "gpt-live-1.2",
                ModelTransportKind.WEBSOCKET_REALTIME,
                ModelTier.REALTIME_OMNI,
                Set.of(
                        ModelCapability.AUDIO_BIDI,
                        ModelCapability.NATIVE_FULL_DUPLEX,
                        ModelCapability.CLIENT_DELEGATION,
                        ModelCapability.LIVE_CONTEXT_INJECTION),
                128_000,
                4_096,
                true);
        ResolvedModelEndpoint liveEndpoint = new ResolvedModelEndpoint(
                liveDesc, "https://api.openai.com", "sk-test", "openai|live", "marin");

        ModelRoutingPort router = stubRouter(liveEndpoint);
        ModelGatewayPort gateway = stubGateway(liveChannel, capturedOpenReq, capturedListener);
        ToolPort toolPort = stubToolPort(List.of(lampTool));
        MediaPerceptionHub perceptionHub = new MediaPerceptionHub(fakeNowMs::get);
        MemoryService disabledMemory = new DefaultMemoryService(
                new DocumentVaultMemoryEngine(tempFolder.newFolder("vault_live"), fakeNowMs::get, AgentLogger.SILENT),
                fakeNowMs::get,
                false);

        RealtimeDelegationPort delegationPort = (req, sink) -> {
            capturedDelegation.set(req);
            capturedSink.set(sink);
            return delegationCancels::incrementAndGet;
        };

        FakeAudioSink audioSink = new FakeAudioSink();
        FakeCameraSource cameraSource = new FakeCameraSource();

        RealtimeRunner runner = new RealtimeRunner(
                router,
                gateway,
                toolPort,
                stubResourceRegistry(),
                perceptionHub,
                stubContextPort(),
                new GuardrailChain(),
                null,
                delegationPort,
                disabledMemory,
                stubKeepAlive(),
                HostPersonaOverride.NONE,
                AmbientPolicySpi.DEFAULT,
                null,
                null,
                null,
                new AgentTracer(fakeNowMs::get, AgentLogger.SILENT),
                fakeNowMs::get,
                AgentLogger.SILENT,
                Runnable::run,
                timer,
                new RealtimeRunner.Callback() {
                    @Override
                    public void onRealtimeSnapshot(@Nullable AgentSessionSnapshot snapshot) {
                        latestSnapshot.set(snapshot);
                    }

                    @Override
                    public void onFinalizedTurns(@NonNull String agentId, @NonNull List<AgentMessage> messages) {
                    }

                    @Override
                    public void onHandoffRequested(@NonNull String sessionId, @NonNull String target) {
                    }
                });

        AgentMessage seedMsg = new AgentMessage(
                "seed_1",
                AgentMessage.Role.USER,
                List.of(new ContentPart.Text("Earlier we talked about bedroom lighting.")),
                AgentMessage.Status.COMPLETE,
                null, null, AgentUsage.EMPTY, null, null, 90_000L, 90_000L);

        RealtimeSessionRequest openReq = new RealtimeSessionRequest(
                "agent.test",
                null,
                null,
                List.of(cameraSource),
                audioSink,
                AudioOutputProfile.MEDIA_STREAM,
                AgentTurnPolicy.BARGE_IN,
                null,
                RealtimeSessionMode.INTERACTIVE_CALL,
                null,
                0);

        runner.open(stubPlugin(), openReq, List.of(seedMsg));

        // 1) Verify session.start instructions advertise delegatable backend capabilities, while wire tools stay empty
        assertNotNull(capturedOpenReq.get());
        assertTrue("Wire function tools must be empty for non-TOOL_CALLING Live model",
                capturedOpenReq.get().tools().isEmpty());
        assertTrue("Instructions must guide Live model about delegatable backend tools",
                capturedOpenReq.get().instructions().contains("control_lamp"));
        assertTrue(capturedOpenReq.get().instructions().contains("client delegation"));

        ModelGatewayPort.RealtimeListener listener = capturedListener.get();
        assertNotNull(listener);
        listener.onOpened(24_000, 24_000, true);

        // 2) Inject camera JPEG frame -> non-vision Live channel must NOT send silent primer audio or sendImage
        cameraSource.emitJpeg(new byte[]{(byte) 0xFF, (byte) 0xD8, 0x01, 0x02}, fakeNowMs.get());
        assertEquals("Non-vision Live channel must not send silent audio primer on camera frame",
                0, liveChannel.audioFramesSent.get());
        assertEquals("Non-vision Live channel must not sendImage directly",
                0, liveChannel.imagesSent.get());

        // 3) User speaks & server triggers client delegation (target="client")
        listener.onUserTranscriptDone("Turn the bedroom lamp to warm emerald and check what is on my desk.", "u_1");
        listener.onDelegationCreated(
                "item_del_77",
                "delegation",
                "client",
                "{\"offset_ms\":3100,\"delegation\":{\"id\":\"item_del_77\",\"target\":\"client\"}}");

        // Verify immediate silent thinking ack with delegation_id
        assertEquals(1, liveChannel.thinkingAppends.size());
        assertEquals("item_del_77", liveChannel.thinkingAppends.get(0).delegationId());

        // Verify delegation request carried recent transcript, fresh visual frame, and delegatable tools
        RealtimeDelegationPort.DelegationRequest delReq = capturedDelegation.get();
        assertNotNull(delReq);
        assertEquals("item_del_77", delReq.delegationId());
        assertNotNull("Fresh camera frame must be forwarded to multimodal backend delegation",
                delReq.latestVisualFrame());
        assertEquals(1, delReq.delegatableTools().size());
        assertEquals("control_lamp", delReq.delegatableTools().get(0).name());
        assertTrue(delReq.recentTranscripts().stream().anyMatch(m -> m.plainText().contains("warm emerald")));

        // 4) Backend emits silent progress, HITL approval prompt, and final completion
        RealtimeDelegationPort.ProgressSink sink = capturedSink.get();
        sink.onSilentProgress("item_del_77", "Running backend tool(s): control_lamp");
        assertEquals(2, liveChannel.thinkingAppends.size());
        assertTrue(liveChannel.thinkingAppends.get(1).content().contains("control_lamp"));

        PendingApproval approval = new PendingApproval(
                "apr_live_1", "run_live_1", "live_del_1", "agent.test", "call_1",
                "control_lamp", "{}", ToolRiskTier.TIER_2_CONSEQUENTIAL_HITL, fakeNowMs.get());
        sink.onApprovalPrompt("item_del_77", approval);
        assertEquals(1, liveChannel.commentaryAppends.size());
        assertEquals("item_del_77", liveChannel.commentaryAppends.get(0).delegationId());
        assertTrue(liveChannel.commentaryAppends.get(0).content().contains("control_lamp"));

        sink.onCompleted("item_del_77", "Done! Your desk lamp is now set to warm emerald.");
        assertEquals(2, liveChannel.commentaryAppends.size());
        assertEquals("item_del_77", liveChannel.commentaryAppends.get(1).delegationId());
        assertTrue(liveChannel.commentaryAppends.get(1).content().contains("warm emerald"));

        // 5) Dynamic SwitchMode & onToolsChanged use instructions.append (not silently dropped!)
        runner.handleSignal(new SessionSignal.SwitchMode(RealtimeSessionMode.AMBIENT_COMPANION, null));
        runner.onToolsChanged();
        assertTrue("Mode switch and tool changes must append instructions on Live channel",
                liveChannel.instructionAppends.size() >= 2);

        // 6) System 2 insight delivery uses commentary.append (NOT instructions.append!)
        runner.handleSignal(new SessionSignal.SwitchMode(RealtimeSessionMode.INTERACTIVE_CALL, null));
        int instrBeforeInsight = liveChannel.instructionAppends.size();
        int commentaryBeforeInsight = liveChannel.commentaryAppends.size();
        runner.handleSignal(new SessionSignal.DeliverSystem2Insight(
                "s2_42", "reasoner", "Your 3 PM meeting moved to 4 PM.", 7));
        assertEquals("System 2 insight on Live must NOT use instructions.append",
                instrBeforeInsight, liveChannel.instructionAppends.size());
        assertEquals("System 2 insight on Live must use commentary.append",
                commentaryBeforeInsight + 1, liveChannel.commentaryAppends.size());
        assertTrue(liveChannel.commentaryAppends.get(commentaryBeforeInsight).content().contains("4 PM"));

        // 7) Live manual Interrupt arms suppression window -> stale audio frames are dropped, new user speech clears it
        listener.onAudioDelta(null, "live", 0, new byte[]{1, 2, 3, 4});
        assertEquals(AgentTurnState.SPEAKING, latestSnapshot.get().turnState());
        int writesBeforeInterrupt = audioSink.writeCount.get();

        runner.handleSignal(new SessionSignal.Interrupt());
        assertEquals(AgentTurnState.IDLE, latestSnapshot.get().turnState());

        // 200ms later: stale server audio frame arrives -> MUST be suppressed
        fakeNowMs.addAndGet(200L);
        listener.onAudioDelta(null, "live", 0, new byte[]{5, 6, 7, 8});
        assertEquals("Stale Live audio during post-interrupt suppression window must be dropped",
                writesBeforeInterrupt, audioSink.writeCount.get());
        assertEquals(AgentTurnState.IDLE, latestSnapshot.get().turnState());

        // New user transcript clears suppression immediately -> subsequent audio plays cleanly
        listener.onUserTranscriptDelta("Wait, actually");
        listener.onAudioDelta(null, "live", 0, new byte[]{9, 10, 11, 12});
        assertEquals(writesBeforeInterrupt + 1, audioSink.writeCount.get());
        assertEquals(AgentTurnState.SPEAKING, latestSnapshot.get().turnState());

        // Second interrupt: natural expiry (>1800ms) also releases suppression without permanent deaf state
        runner.handleSignal(new SessionSignal.Interrupt());
        assertEquals(AgentTurnState.IDLE, latestSnapshot.get().turnState());
        fakeNowMs.addAndGet(ActiveResponseLedger.LIVE_INTERRUPT_SUPPRESS_WINDOW_MS + 100L);
        listener.onAudioDelta(null, "live", 0, new byte[]{13, 14, 15, 16});
        assertEquals(writesBeforeInterrupt + 2, audioSink.writeCount.get());
        assertEquals(AgentTurnState.SPEAKING, latestSnapshot.get().turnState());

        // 8) Usage update on Live does NOT terminate active SPEAKING turn
        listener.onUsageUpdated(new AgentUsage(100, 40, 140, 0, 0, 0));
        assertEquals("Periodic Live usage update must not kill active SPEAKING turn",
                AgentTurnState.SPEAKING, latestSnapshot.get().turnState());

        // 9) Reconnect history replay uses silent thinking (NEVER commentary or sendText)
        int thinkingBeforeReconnect = liveChannel.thinkingAppends.size();
        int commentaryBeforeReconnect = liveChannel.commentaryAppends.size();
        int textBeforeReconnect = liveChannel.textSent.get();
        runner.handleSignal(new SessionSignal.SwitchModel(liveDesc.ref()));
        capturedListener.get().onOpened(24_000, 24_000, true);
        assertEquals("Reconnect replay on Live must use silent thinking.append",
                thinkingBeforeReconnect + 1, liveChannel.thinkingAppends.size());
        assertEquals("Reconnect replay on Live must NOT use commentary.append",
                commentaryBeforeReconnect, liveChannel.commentaryAppends.size());
        assertEquals("Reconnect replay on Live must NOT call sendText",
                textBeforeReconnect, liveChannel.textSent.get());

        runner.close();
    }

    // ---- Test Doubles ----

    private record AppendCall(@NonNull String content, @Nullable String delegationId) {
    }

    private static final class RecordingLiveChannel implements ModelGatewayPort.RealtimeChannel {
        final AtomicInteger audioFramesSent = new AtomicInteger();
        final AtomicInteger imagesSent = new AtomicInteger();
        final AtomicInteger textSent = new AtomicInteger();
        final List<AppendCall> thinkingAppends = new CopyOnWriteArrayList<>();
        final List<AppendCall> commentaryAppends = new CopyOnWriteArrayList<>();
        final List<AppendCall> instructionAppends = new CopyOnWriteArrayList<>();

        @Override
        public boolean supportsManualTurnControl() {
            return false;
        }

        @Override
        public boolean supportsDynamicSessionUpdate() {
            return false;
        }

        @Override
        public boolean nativeFullDuplex() {
            return true;
        }

        @Override
        public boolean supportsClientDelegation() {
            return true;
        }

        @Override
        public boolean supportsLiveContextInjection() {
            return true;
        }

        @Override
        public void appendThinking(@NonNull String content, @Nullable String delegationId) {
            thinkingAppends.add(new AppendCall(content, delegationId));
        }

        @Override
        public void appendCommentary(@NonNull String content, @Nullable String delegationId) {
            commentaryAppends.add(new AppendCall(content, delegationId));
        }

        @Override
        public void appendInstructions(@NonNull String content, @Nullable String delegationId) {
            instructionAppends.add(new AppendCall(content, delegationId));
        }

        @Override
        public void sendAudio(@NonNull byte[] pcm16) {
            audioFramesSent.incrementAndGet();
        }

        @Override
        public void sendImage(@NonNull byte[] data, @NonNull String mimeType) {
            imagesSent.incrementAndGet();
        }

        @Override
        public void sendText(@NonNull String role, @NonNull String text) {
            textSent.incrementAndGet();
        }

        @Override
        public void commitAudio() {
        }

        @Override
        public void clearAudio() {
        }

        @Override
        public void createResponse(@Nullable String instructionsOverride) {
        }

        @Override
        public void cancelResponse() {
        }

        @Override
        public void truncateItem(@NonNull String itemId, int contentIndex, int audioEndMs) {
        }

        @Override
        public void sendToolOutput(@NonNull String callId, @NonNull String outputJson) {
        }

        @Override
        public void updateSession(
                @Nullable RealtimeBehaviorHook.TurnDetectionPreference turnDetection,
                @Nullable String instructions,
                @Nullable List<ToolSpec> tools) {
        }

        @Override
        public void muteInput(boolean muted) {
        }

        @Override
        public void close() {
        }
    }

    private static final class FakeAudioSink implements AudioOutputSink {
        final AtomicInteger writeCount = new AtomicInteger();

        @Override
        public void start(int sampleRateHz, @NonNull AudioOutputProfile profile) {
        }

        @Override
        public void writePcm16(@NonNull byte[] pcm16) {
            writeCount.incrementAndGet();
        }

        @Override
        public void clearBuffer() {
        }

        @Override
        public void stop() {
        }

        @Override
        public boolean isPlaying() {
            return false;
        }

        @Override
        public int playedDurationMs() {
            return 0;
        }
    }

    private static final class FakeCameraSource implements MediaInputSource {
        @Nullable
        private Consumer<MediaFrame> onFrame;

        void emitJpeg(@NonNull byte[] bytes, long tsMs) {
            if (onFrame != null) {
                onFrame.accept(new MediaFrame(
                        "cam_1", MediaModality.IMAGE, "image/jpeg", bytes, tsMs, 0, 0, 0L, Map.of()));
            }
        }

        @NonNull
        @Override
        public MediaSourceDescriptor descriptor() {
            return new MediaSourceDescriptor("cam_1", MediaModality.IMAGE, false, false);
        }

        @NonNull
        @Override
        public AgentSubscription open(
                @NonNull Consumer<MediaFrame> onFrame,
                @NonNull Consumer<AgentError> onError) {
            this.onFrame = onFrame;
            return () -> this.onFrame = null;
        }
    }

    @NonNull
    private static ModelRoutingPort stubRouter(@NonNull ResolvedModelEndpoint endpoint) {
        return new ModelRoutingPort() {
            @NonNull
            @Override
            public ModelResolution resolve(
                    @NonNull String agentId,
                    @NonNull ModelRequirement requirement,
                    @Nullable ModelRef override) {
                return new ModelResolution.Resolved(endpoint, ModelResolution.ResolutionSource.L3_GLOBAL_DEFAULT);
            }

            @NonNull
            @Override
            public ModelResolution resolveForRole(@NonNull ModelRole role, @NonNull ModelRequirement requirement) {
                return new ModelResolution.Resolved(endpoint, ModelResolution.ResolutionSource.L3_GLOBAL_DEFAULT);
            }

            @NonNull
            @Override
            public ModelResolution resolveForRole(
                    @NonNull String agentId,
                    @NonNull ModelRole role,
                    @NonNull ModelRequirement requirement,
                    @Nullable ModelRef override) {
                return new ModelResolution.Resolved(endpoint, ModelResolution.ResolutionSource.L3_GLOBAL_DEFAULT);
            }

            @NonNull
            @Override
            public List<ResolvedModelEndpoint> resolveCandidates(@NonNull ModelRequirement requirement) {
                return List.of(endpoint);
            }

            @NonNull
            @Override
            public List<ResolvedModelEndpoint> resolveCandidates(
                    @Nullable String agentId,
                    @Nullable ModelRole role,
                    @NonNull ModelRequirement requirement,
                    @Nullable ModelRef override) {
                return List.of(endpoint);
            }

            @NonNull
            @Override
            public List<ModelCandidate> compatibleModelsFor(
                    @NonNull String agentId,
                    @NonNull ModelRequirement requirement) {
                return List.of();
            }

            @Override
            public void recordSuccess(@NonNull ModelRef ref) {
            }

            @Override
            public void recordFailure(@NonNull ModelRef ref) {
            }

            @Override
            public void recordRateLimit(@NonNull ModelRef ref, long retryAfterMs) {
            }
        };
    }

    @NonNull
    private static ModelGatewayPort stubGateway(
            @NonNull RecordingLiveChannel channel,
            @NonNull AtomicReference<ModelGatewayPort.RealtimeOpenRequest> openReqRef,
            @NonNull AtomicReference<ModelGatewayPort.RealtimeListener> listenerRef) {
        return new ModelGatewayPort() {
            @NonNull
            @Override
            public AgentSubscription streamChat(
                    @NonNull ResolvedModelEndpoint endpoint,
                    @NonNull ChatRequest request,
                    @NonNull ChatListener listener) {
                return () -> {
                };
            }

            @NonNull
            @Override
            public RealtimeChannel openRealtime(
                    @NonNull ResolvedModelEndpoint endpoint,
                    @NonNull RealtimeOpenRequest request,
                    @NonNull RealtimeListener listener) {
                openReqRef.set(request);
                listenerRef.set(listener);
                return channel;
            }
        };
    }

    @NonNull
    private static ToolPort stubToolPort(@NonNull List<ToolSpec> tools) {
        return new ToolPort() {
            @NonNull
            @Override
            public AgentSubscription registerSourceTools(
                    @NonNull String sourceOwnerId,
                    @NonNull ToolOrigin origin,
                    @NonNull List<ToolExecutor> t) {
                return () -> {
                };
            }

            @Override
            public void detachSourceTools(@NonNull String sourceOwnerId) {
            }

            @NonNull
            @Override
            public AgentSubscription onToolCatalogChanged(@NonNull Runnable listener) {
                return () -> {
                };
            }

            @Nullable
            @Override
            public ToolSourceMapping resolveToolSource(@NonNull String exposedToolName) {
                return null;
            }

            @NonNull
            @Override
            public List<ToolSpec> listVisibleTools(
                    @NonNull ToolPolicy policy,
                    @NonNull List<ToolExecutor> privateTools,
                    @Nullable Set<ModelCapability> modelCapabilities) {
                if (modelCapabilities != null && !modelCapabilities.contains(ModelCapability.TOOL_CALLING)) {
                    return List.of();
                }
                return tools;
            }

            @Override
            public void executeBatch(
                    @NonNull List<ToolCallRequest> calls,
                    @NonNull ExecutionContext context,
                    @NonNull Consumer<ToolBatchDispatchResult> callback) {
                callback.accept(new ToolBatchDispatchResult.Completed(List.of()));
            }

            @Override
            public void executeSingle(
                    @NonNull ToolCallRequest request,
                    @NonNull ExecutionContext context,
                    @NonNull Consumer<ToolCallOutput> callback) {
            }

            @Override
            public boolean resolveApproval(
                    @NonNull ApprovalResolution resolution,
                    @Nullable Consumer<ToolCallOutput> onResolved) {
                return false;
            }

            @NonNull
            @Override
            public List<PendingApproval> listPendingApprovals() {
                return List.of();
            }

            @NonNull
            @Override
            public List<PendingApproval> listPendingApprovals(@NonNull String sessionId) {
                return List.of();
            }

            @Override
            public void clearSessionPolicies(@NonNull String sessionId) {
            }

            @NonNull
            @Override
            public List<ToolHealthSnapshot> getHealthSnapshots() {
                return List.of();
            }

            @Override
            public int cancelPendingForSession(@NonNull String sessionId) {
                return 0;
            }
        };
    }

    @NonNull
    private static ContextPort stubContextPort() {
        return new ContextPort() {
            @NonNull
            @Override
            public AssembledPrompt assemble(@NonNull AssemblyRequest request) {
                return new AssembledPrompt(
                        List.of(new PromptBlock("a", PromptZone.ZONE_A_STATIC, true, "Base agent prompt")),
                        request.fullHistory(),
                        new ContextBudgetReport(32_000, 24_000, 100, 100, 200, 0, false, false, false,
                                ContextBudgetReport.PressureZone.HEALTHY_GREEN),
                        null,
                        "pk_test");
            }

            @NonNull
            @Override
            public AssembledPrompt forkForSubAgent(@NonNull SubAgentForkRequest request) {
                return new AssembledPrompt(
                        List.of(new PromptBlock("a", PromptZone.ZONE_A_STATIC, true, "Sub prompt")),
                        List.of(),
                        new ContextBudgetReport(32_000, 24_000, 100, 100, 200, 0, false, false, false,
                                ContextBudgetReport.PressureZone.HEALTHY_GREEN),
                        null,
                        "pk_sub");
            }

            @Override
            public void recordActualUsage(int estimatedInputTokens, @NonNull AgentUsage actualUsage) {
            }

            @Nullable
            @Override
            public CompactionCheckpoint getCheckpoint(@NonNull String sessionId) {
                return null;
            }

            @Override
            public void clearSession(@NonNull String sessionId) {
            }
        };
    }

    @NonNull
    private static ResourceRegistry stubResourceRegistry() {
        return new ResourceRegistry() {
            @NonNull
            @Override
            public AgentSubscription register(@NonNull ResourceProvider provider) {
                return () -> {
                };
            }

            @NonNull
            @Override
            public List<ResourceDescriptor> listAll() {
                return List.of();
            }

            @Override
            public void read(@NonNull String uri, @NonNull ResourceProvider.ResourceCallback callback) {
            }
        };
    }

    @NonNull
    private static KeepAlivePort stubKeepAlive() {
        return new KeepAlivePort() {
            @Override
            public void acquire(@NonNull String sessionId, @NonNull String title, boolean micActive) {
            }

            @Override
            public void update(@NonNull String sessionId, @NonNull String title) {
            }

            @Override
            public void release(@NonNull String sessionId) {
            }
        };
    }

    @NonNull
    private static AgentPlugin stubPlugin() {
        AgentDescriptor desc = new AgentDescriptor(
                "agent.test", "TestLiveAgent", "Test Live Agent",
                AgentArchetype.REALTIME_STREAM, ExecutionChannel.AUDIO_REALTIME, 50,
                Set.of(Modality.AUDIO, Modality.IMAGE, Modality.TEXT),
                Set.of(Modality.AUDIO, Modality.TEXT),
                Set.of("test"));
        ModelRequirement req = new ModelRequirement(
                ModelCapabilitySlot.DEFAULT_REALTIME,
                Set.of(ModelCapability.AUDIO_BIDI),
                Set.of(),
                ModelTier.REALTIME_OMNI,
                0);
        AgentSpec spec = new AgentSpec(
                desc,
                (InstructionProvider) ctx -> "System persona",
                Map.of(ModelRole.PRIMARY, req),
                ToolPolicy.PERSONAL_AGENT_FULL,
                List.of(),
                List.of(),
                MemoryPolicy.DISABLED,
                List.of(),
                WakeupPolicy.EXPLICIT_ONLY);
        return new AgentPlugin() {
            @NonNull
            @Override
            public AgentSpec spec() {
                return spec;
            }

            @NonNull
            @Override
            public RealtimeBehaviorHook realtimeBehavior() {
                return new RealtimeBehaviorHook() {
                    @Nullable
                    @Override
                    public String modeInstructionDirective(
                            @NonNull RealtimeSessionMode mode,
                            @NonNull Set<ModelCapability> modelCapabilities) {
                        return "Mode=" + mode.name();
                    }
                };
            }
        };
    }
}
