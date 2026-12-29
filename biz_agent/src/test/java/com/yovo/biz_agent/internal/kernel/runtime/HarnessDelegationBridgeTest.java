package com.yovo.biz_agent.internal.kernel.runtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.internal.kernel.cognition.WorkingBeliefState;
import com.yovo.biz_agent.internal.kernel.context.ContextAssembler;
import com.yovo.biz_agent.internal.kernel.core.ReasoningLoop;
import com.yovo.biz_agent.internal.kernel.core.RunCoordinator;
import com.yovo.biz_agent.internal.kernel.memory.DefaultMemoryService;
import com.yovo.biz_agent.internal.kernel.memory.DocumentVaultMemoryEngine;
import com.yovo.biz_agent.internal.kernel.policy.DefaultPolicyEngine;
import com.yovo.biz_agent.internal.kernel.security.GuardrailChain;
import com.yovo.biz_agent.internal.kernel.tool.HitlPolicyEngine;
import com.yovo.biz_agent.internal.kernel.tool.InMemoryArtifactSpillStore;
import com.yovo.biz_agent.internal.kernel.tool.ToolBatchScheduler;
import com.yovo.biz_agent.internal.kernel.tool.ToolCircuitBreaker;
import com.yovo.biz_agent.internal.kernel.tool.ToolEngineImpl;
import com.yovo.biz_agent.internal.kernel.tool.ToolNamespaceResolver;
import com.yovo.biz_agent.internal.kernel.tool.ToolRateLimiter;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.AgentRegistry;
import com.yovo.biz_agent.internal.port.AgentSessionRecord;
import com.yovo.biz_agent.internal.port.MemoryService;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.internal.port.ModelRoutingPort;
import com.yovo.biz_agent.internal.port.RealtimeDelegationPort;
import com.yovo.biz_agent.internal.port.ResourceRegistry;
import com.yovo.biz_agent.internal.port.SessionStore;
import com.yovo.biz_agent.model.agent.AgentArchetype;
import com.yovo.biz_agent.model.agent.AgentDescriptor;
import com.yovo.biz_agent.model.agent.HostPersonaOverride;
import com.yovo.biz_agent.model.agent.Modality;
import com.yovo.biz_agent.model.media.MediaModality;
import com.yovo.biz_agent.model.media.PerceivedMediaFrame;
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
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentSessionSummary;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.session.ExecutionChannel;
import com.yovo.biz_agent.model.tool.ApprovalResolution;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.tool.ResourceDescriptor;
import com.yovo.biz_agent.model.tool.ToolAnnotations;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolExecutionClass;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolPolicy;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.model.wakeup.WakeupPolicy;
import com.yovo.biz_agent.spi.AgentPlugin;
import com.yovo.biz_agent.spi.AgentSpec;
import com.yovo.biz_agent.spi.InstructionProvider;
import com.yovo.biz_agent.spi.ResourceProvider;
import com.yovo.biz_agent.spi.ToolExecutor;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * 端到端集成测试：验证 {@link HarnessDelegationBridge} 将全双工客户端委派接通真实
 * {@link RunCoordinator} + {@link ReasoningLoop} + {@link ToolEngineImpl} + {@link DefaultPolicyEngine}：
 * <ul>
 *   <li>自动附带视觉感知帧到多模态慢脑请求；</li>
 *   <li>支持 {@code TIER_2_CONSEQUENTIAL_HITL} 写工具审批：发出审批语音引导 → 人工放行 → 工具执行 → 返回精炼结论；</li>
 *   <li>执行结束后彻底清理临时委派会话，不污染用户聊天列表。</li>
 * </ul>
 */
public final class HarnessDelegationBridgeTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    private ExecutorService workerPool;
    private ScheduledExecutorService timer;

    @Before
    public void setUp() {
        workerPool = Executors.newFixedThreadPool(4);
        timer = Executors.newSingleThreadScheduledExecutor();
    }

    @After
    public void tearDown() {
        workerPool.shutdownNow();
        timer.shutdownNow();
    }

    @Test
    public void clientDelegationRunsFullHarnessWithVisionToolAndHitlAndCleansUpSession() throws Exception {
        DefaultToolRegistry toolRegistry = new DefaultToolRegistry();
        DefaultAgentEventBus eventBus = new DefaultAgentEventBus(AgentLogger.SILENT);
        GuardrailChain guardrailChain = new GuardrailChain();
        HitlPolicyEngine hitl = new HitlPolicyEngine(System::currentTimeMillis, timer);
        DefaultPolicyEngine policyEngine = new DefaultPolicyEngine(
                guardrailChain, hitl, () -> true, () -> true, eventBus, System::currentTimeMillis, AgentLogger.SILENT);
        ToolEngineImpl toolEngine = new ToolEngineImpl(
                toolRegistry,
                new ToolNamespaceResolver(),
                new ToolCircuitBreaker(System::currentTimeMillis),
                new ToolRateLimiter(System::currentTimeMillis),
                hitl,
                new ToolBatchScheduler(workerPool),
                policyEngine,
                new InMemoryArtifactSpillStore(),
                eventBus,
                System::currentTimeMillis,
                AgentLogger.SILENT,
                workerPool,
                timer,
                ToolEngineImpl.Config.defaults());

        AtomicInteger alertExecuted = new AtomicInteger();
        ToolSpec alertSpec = new ToolSpec(
                "send_external_alert",
                "Send external alert to user contact",
                "{\"type\":\"object\"}",
                ToolCategory.EXTERNAL_SERVICE,
                ToolExecutionClass.INTERACTIVE_TURN,
                ToolAnnotations.ACTION_OPEN_WORLD,
                ToolOrigin.HOST_ENDPOINT,
                ToolRiskTier.TIER_2_CONSEQUENTIAL_HITL,
                10_000L,
                Set.of());
        toolEngine.registerSourceTools("demo.host", ToolOrigin.HOST_ENDPOINT, List.of(new ToolExecutor() {
            @NonNull
            @Override
            public ToolSpec spec() {
                return alertSpec;
            }

            @Override
            public void execute(
                    @NonNull ToolInvocationContext context,
                    @NonNull String argumentsJson,
                    @NonNull Consumer<ToolOutcome> onOutcome) {
                alertExecuted.incrementAndGet();
                onOutcome.accept(ToolOutcome.Respond.json("{\"sent\":true,\"recipient\":\"Alice\"}"));
            }
        }));

        SimpleAgentRegistry agentRegistry = new SimpleAgentRegistry();
        AgentDescriptor desc = new AgentDescriptor(
                "agent.live_test", "LiveTestPA", "Test PA",
                AgentArchetype.REALTIME_STREAM, ExecutionChannel.AUDIO_REALTIME, 80,
                Set.of(Modality.AUDIO, Modality.IMAGE, Modality.TEXT),
                Set.of(Modality.AUDIO, Modality.TEXT),
                Set.of("test"));
        ModelRequirement primaryReq = new ModelRequirement(
                ModelCapabilitySlot.DEFAULT_REALTIME,
                Set.of(ModelCapability.AUDIO_BIDI),
                Set.of(),
                ModelTier.REALTIME_OMNI,
                0);
        ModelRequirement reasonerReq = new ModelRequirement(
                ModelCapabilitySlot.DEFAULT_REASONER,
                Set.of(ModelCapability.TEXT_STREAM),
                Set.of(ModelCapability.TOOL_CALLING, ModelCapability.VISION_IMAGE),
                ModelTier.REASONING,
                0);
        AgentSpec agentSpec = new AgentSpec(
                desc,
                (InstructionProvider) ctx -> "You are a personal assistant.",
                Map.of(ModelRole.PRIMARY, primaryReq, ModelRole.REASONER, reasonerReq),
                ToolPolicy.PERSONAL_AGENT_FULL,
                List.of(),
                List.of(),
                MemoryPolicy.DISABLED,
                List.of(),
                WakeupPolicy.EXPLICIT_ONLY);
        agentRegistry.register(() -> agentSpec);

        ModelDescriptor reasonerDesc = new ModelDescriptor(
                new ModelRef("openai", "gpt-4o"),
                "GPT-4o Multimodal Reasoner",
                "gpt-4o",
                ModelTransportKind.HTTP_CHAT,
                ModelTier.REASONING,
                Set.of(ModelCapability.TEXT_STREAM, ModelCapability.TOOL_CALLING, ModelCapability.VISION_IMAGE),
                128_000,
                4_096,
                true);
        ResolvedModelEndpoint reasonerEndpoint = new ResolvedModelEndpoint(
                reasonerDesc, "https://api.openai.com/v1", "sk-test", "openai|chat_completions", null);

        AtomicBoolean sawAttachedImage = new AtomicBoolean(false);
        AtomicInteger step = new AtomicInteger(0);
        ModelGatewayPort fakeGateway = new ModelGatewayPort() {
            @NonNull
            @Override
            public AgentSubscription streamChat(
                    @NonNull ResolvedModelEndpoint endpoint,
                    @NonNull ChatRequest request,
                    @NonNull ChatListener listener) {
                int s = step.incrementAndGet();
                if (s == 1) {
                    for (AgentMessage m : request.messages()) {
                        for (ContentPart part : m.parts()) {
                            if (part instanceof ContentPart.Image img && img.data().length > 0) {
                                sawAttachedImage.set(true);
                            }
                        }
                    }
                    String wireToolName = request.tools().stream()
                            .map(ToolSpec::name)
                            .filter(n -> n.endsWith("send_external_alert"))
                            .findFirst()
                            .orElse("send_external_alert");
                    listener.onToolCall("call_del_hitl", wireToolName, "{}");
                    listener.onComplete(AgentMessage.FinishReason.TOOL_CALLS, AgentUsage.EMPTY);
                } else {
                    listener.onTextDelta("Alert sent to Alice after verifying the desk photo.");
                    listener.onComplete(AgentMessage.FinishReason.STOP, AgentUsage.EMPTY);
                }
                return () -> {
                };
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

        ModelRoutingPort fakeRouter = new ModelRoutingPort() {
            @NonNull
            @Override
            public ModelResolution resolve(
                    @NonNull String agentId,
                    @NonNull ModelRequirement requirement,
                    @Nullable ModelRef override) {
                return new ModelResolution.Resolved(
                        reasonerEndpoint, ModelResolution.ResolutionSource.L3_GLOBAL_DEFAULT);
            }

            @NonNull
            @Override
            public ModelResolution resolveForRole(@NonNull ModelRole role, @NonNull ModelRequirement requirement) {
                return new ModelResolution.Resolved(
                        reasonerEndpoint, ModelResolution.ResolutionSource.L3_GLOBAL_DEFAULT);
            }

            @NonNull
            @Override
            public ModelResolution resolveForRole(
                    @NonNull String agentId,
                    @NonNull ModelRole role,
                    @NonNull ModelRequirement requirement,
                    @Nullable ModelRef override) {
                return new ModelResolution.Resolved(
                        reasonerEndpoint, ModelResolution.ResolutionSource.L3_GLOBAL_DEFAULT);
            }

            @NonNull
            @Override
            public List<ResolvedModelEndpoint> resolveCandidates(@NonNull ModelRequirement requirement) {
                return List.of(reasonerEndpoint);
            }

            @NonNull
            @Override
            public List<ResolvedModelEndpoint> resolveCandidates(
                    @Nullable String agentId,
                    @Nullable ModelRole role,
                    @NonNull ModelRequirement requirement,
                    @Nullable ModelRef override) {
                return List.of(reasonerEndpoint);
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

        SimpleSessionStore sessionStore = new SimpleSessionStore();
        ResourceRegistry emptyResources = new ResourceRegistry() {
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
        MemoryService disabledMemory = new DefaultMemoryService(
                new DocumentVaultMemoryEngine(tempFolder.newFolder("vault_del"), System::currentTimeMillis, AgentLogger.SILENT),
                System::currentTimeMillis,
                false);
        ContextAssembler contextAssembler = ContextAssembler.builder(disabledMemory, emptyResources)
                .clock(System::currentTimeMillis)
                .build();
        ReasoningLoop loop = new ReasoningLoop(
                contextAssembler,
                toolEngine,
                fakeGateway,
                fakeRouter,
                agentRegistry,
                sessionStore,
                null,
                System::currentTimeMillis,
                AgentLogger.SILENT,
                guardrailChain::evaluateChain,
                null,
                HostPersonaOverride.NONE,
                () -> new ReasoningLoop.RuntimeFlags(true, true),
                s -> s,
                policyEngine,
                null);
        RunCoordinator coordinator = new RunCoordinator(
                loop, toolEngine, System::currentTimeMillis, AgentLogger.SILENT, workerPool);

        WorkingBeliefState beliefState = new WorkingBeliefState(System::currentTimeMillis);
        HarnessDelegationBridge bridge = new HarnessDelegationBridge(
                coordinator, fakeRouter, sessionStore, beliefState, System::currentTimeMillis, AgentLogger.SILENT);

        List<String> silentProgress = new CopyOnWriteArrayList<>();
        CountDownLatch approvalLatch = new CountDownLatch(1);
        CountDownLatch completedLatch = new CountDownLatch(1);
        AtomicReference<PendingApproval> observedApproval = new AtomicReference<>();
        AtomicReference<String> observedFinalText = new AtomicReference<>();

        PerceivedMediaFrame visualFrame = new PerceivedMediaFrame(
                "cam_pendant", MediaModality.IMAGE, "image/jpeg",
                new byte[]{(byte) 0xFF, (byte) 0xD8, 0x09, 0x0A},
                System.currentTimeMillis(), "desk snapshot", Map.of());
        AgentMessage transcriptTurn = new AgentMessage(
                "u1", AgentMessage.Role.USER,
                List.of(new ContentPart.Text("Check my desk photo and send an alert to Alice.")),
                AgentMessage.Status.COMPLETE,
                null, null, AgentUsage.EMPTY, null, null, 1_000L, 1_000L);

        RealtimeDelegationPort.DelegationRequest req = new RealtimeDelegationPort.DelegationRequest(
                "item_del_99",
                "rt_sess_1",
                "agent.live_test",
                "delegation",
                "client",
                "{\"offset_ms\":1500}",
                List.of(transcriptTurn),
                null,
                visualFrame,
                toolEngine.listVisibleTools(
                        ToolPolicy.PERSONAL_AGENT_FULL, List.of(),
                        Set.of(ModelCapability.TEXT_STREAM, ModelCapability.TOOL_CALLING)));

        bridge.execute(req, new RealtimeDelegationPort.ProgressSink() {
            @Override
            public void onSilentProgress(@NonNull String delegationId, @NonNull String statusText) {
                silentProgress.add(statusText);
            }

            @Override
            public void onApprovalPrompt(@NonNull String delegationId, @NonNull PendingApproval approval) {
                observedApproval.set(approval);
                approvalLatch.countDown();
            }

            @Override
            public void onCompleted(@NonNull String delegationId, @NonNull String speakableResult) {
                observedFinalText.set(speakableResult);
                completedLatch.countDown();
            }

            @Override
            public void onFailed(@NonNull String delegationId, @NonNull String errorSummary) {
                completedLatch.countDown();
            }
        });

        assertTrue("Expected HITL approval prompt from delegated Harness run",
                approvalLatch.await(10, TimeUnit.SECONDS));
        PendingApproval pending = observedApproval.get();
        assertNotNull(pending);
        assertTrue(pending.toolName().endsWith("send_external_alert"));

        boolean approved = coordinator.resolveApprovalAny(ApprovalResolution.allowOnce(pending.approvalId()));
        assertTrue("Approval resolution must succeed", approved);

        assertTrue("Delegation must complete cleanly after approval",
                completedLatch.await(10, TimeUnit.SECONDS));
        assertTrue("Multimodal vision frame must be forwarded to Reasoner", sawAttachedImage.get());
        assertEquals(1, alertExecuted.get());
        assertTrue("Silent tool progress must have been reported", !silentProgress.isEmpty());
        assertEquals("Alert sent to Alice after verifying the desk photo.", observedFinalText.get());
        assertTrue("Ephemeral delegation session must be cleaned up from SessionStore",
                sessionStore.listSummaries().isEmpty());

        coordinator.shutdown("test_done");
    }

    private static final class SimpleAgentRegistry implements AgentRegistry {
        private final Map<String, AgentPlugin> plugins = new ConcurrentHashMap<>();

        @Override
        public void register(@NonNull AgentPlugin plugin) {
            plugins.put(plugin.spec().descriptor().id(), plugin);
        }

        @Override
        public void unregister(@NonNull String agentId) {
            plugins.remove(agentId);
        }

        @Nullable
        @Override
        public AgentPlugin find(@NonNull String agentId) {
            return plugins.get(agentId);
        }

        @Nullable
        @Override
        public AgentPlugin findByCapability(@NonNull String capability) {
            for (AgentPlugin p : plugins.values()) {
                if (p.spec().descriptor().capabilityTags().contains(capability)) {
                    return p;
                }
            }
            return null;
        }

        @NonNull
        @Override
        public List<AgentDescriptor> listAll() {
            List<AgentDescriptor> out = new ArrayList<>();
            for (AgentPlugin p : plugins.values()) {
                out.add(p.spec().descriptor());
            }
            return List.copyOf(out);
        }
    }

    private static final class SimpleSessionStore implements SessionStore {
        private final Map<String, AgentSessionRecord> map = new ConcurrentHashMap<>();

        @NonNull
        @Override
        public List<AgentSessionSummary> listSummaries() {
            List<AgentSessionSummary> out = new ArrayList<>();
            for (AgentSessionRecord r : map.values()) {
                out.add(r.toSummary());
            }
            return List.copyOf(out);
        }

        @Nullable
        @Override
        public AgentSessionRecord load(@NonNull String sessionId) {
            return map.get(sessionId);
        }

        @Override
        public void save(@NonNull AgentSessionRecord record) {
            map.put(record.sessionId(), record);
        }

        @Override
        public void delete(@NonNull String sessionId) {
            map.remove(sessionId);
        }
    }
}
