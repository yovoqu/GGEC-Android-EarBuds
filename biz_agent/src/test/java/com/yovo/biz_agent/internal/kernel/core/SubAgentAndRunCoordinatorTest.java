package com.yovo.biz_agent.internal.kernel.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.ModelPoolPort;
import com.yovo.biz_agent.internal.kernel.model.EndpointCircuitBreaker;
import com.yovo.biz_agent.internal.kernel.model.ModelRouter;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.AgentRegistry;
import com.yovo.biz_agent.internal.port.AgentSessionRecord;
import com.yovo.biz_agent.internal.port.ContextPort;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.internal.port.SessionStore;
import com.yovo.biz_agent.internal.port.SubAgentPort;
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
import com.yovo.biz_agent.model.run.AgentRunState;
import com.yovo.biz_agent.model.run.RunBudget;
import com.yovo.biz_agent.model.run.RunHandle;
import com.yovo.biz_agent.model.run.RunRequest;
import com.yovo.biz_agent.model.run.RunResult;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentSessionSummary;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.session.ExecutionChannel;
import com.yovo.biz_agent.model.tool.ApprovalResolution;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.tool.ToolBatchDispatchResult;
import com.yovo.biz_agent.model.tool.ToolCallOutput;
import com.yovo.biz_agent.model.tool.ToolCallRequest;
import com.yovo.biz_agent.model.tool.ToolHealthSnapshot;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolPolicy;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.AgentPlugin;
import com.yovo.biz_agent.spi.AgentSpec;
import com.yovo.biz_agent.spi.SubAgentSpec;
import com.yovo.biz_agent.spi.ToolExecutor;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

public final class SubAgentAndRunCoordinatorTest {

    @Test
    public void runCoordinatorSerializesSameSessionAndRunsDifferentSessionsConcurrently() throws Exception {
        AtomicLong now = new AtomicLong(100_000L);
        InMemoryAgentRegistry registry = new InMemoryAgentRegistry();
        registry.register(simplePlugin("agent.worker"));
        InMemorySessionStore store = new InMemorySessionStore();
        TrackingContextPort contextPort = new TrackingContextPort();
        ModelRouter router = createSingleModelRouter(now);

        List<String> timeline = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch a1Started = new CountDownLatch(1);
        CountDownLatch releaseA1 = new CountDownLatch(1);
        CountDownLatch bothCrossSessionsStarted = new CountDownLatch(2);
        CountDownLatch releaseCrossSessions = new CountDownLatch(1);

        ModelGatewayPort gateway = new ModelGatewayPort() {
            @NonNull
            @Override
            public AgentSubscription streamChat(
                    @NonNull ResolvedModelEndpoint endpoint,
                    @NonNull ChatRequest request,
                    @NonNull ChatListener listener) {
                String prompt = latestUserText(request.messages());
                timeline.add(prompt + ":start");
                if ("A1".equals(prompt)) {
                    a1Started.countDown();
                    awaitQuietly(releaseA1);
                } else if ("B1".equals(prompt) || "C1".equals(prompt)) {
                    bothCrossSessionsStarted.countDown();
                    awaitQuietly(releaseCrossSessions);
                }
                timeline.add(prompt + ":end");
                listener.onTextDelta("ok:" + prompt);
                listener.onComplete(AgentMessage.FinishReason.STOP, new AgentUsage(10, 5, 15, 0));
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

        ReasoningLoop loop = new ReasoningLoop(
                contextPort, new NoOpToolPort(), gateway, router, registry, store,
                null, now::get, AgentLogger.SILENT, GuardrailEvaluator.PASS_THROUGH,
                null, HostPersonaOverride.NONE);

        ExecutorService pool = Executors.newFixedThreadPool(4);
        RunCoordinator coordinator = new RunCoordinator(loop, new NoOpToolPort(), now::get, AgentLogger.SILENT, pool);
        try {
            // 1. 同会话串行：A1 与 A2 排队，A2 必须严格等 A1 结束后启动；A3 在排队时被取消直接 CANCELLED
            RunHandle hA1 = coordinator.submitRun(RunRequest.ofText("sess-A", "agent.worker", "A1", now.get()));
            RunHandle hA2 = coordinator.submitRun(RunRequest.ofText("sess-A", "agent.worker", "A2", now.get()));
            RunHandle hA3 = coordinator.submitRun(RunRequest.ofText("sess-A", "agent.worker", "A3", now.get()));

            assertTrue(a1Started.await(3, TimeUnit.SECONDS));
            assertEquals(AgentRunState.QUEUED, hA2.state());
            assertTrue(coordinator.cancelRun(hA3.runId(), "skip_queued"));
            assertEquals(AgentRunState.CANCELLED, hA3.awaitCompletion().get(2, TimeUnit.SECONDS).finalState());

            releaseA1.countDown();
            RunResult rA1 = hA1.awaitCompletion().get(3, TimeUnit.SECONDS);
            RunResult rA2 = hA2.awaitCompletion().get(3, TimeUnit.SECONDS);
            assertEquals(AgentRunState.COMPLETED, rA1.finalState());
            assertEquals(AgentRunState.COMPLETED, rA2.finalState());

            int a1EndIdx = timeline.indexOf("A1:end");
            int a2StartIdx = timeline.indexOf("A2:start");
            assertTrue("Same-session runs must execute strictly serially", a1EndIdx >= 0 && a1EndIdx < a2StartIdx);

            // 2. 跨会话并发：sess-B 与 sess-C 必须同时进入执行，互不阻塞
            RunHandle hB1 = coordinator.submitRun(RunRequest.ofText("sess-B", "agent.worker", "B1", now.get()));
            RunHandle hC1 = coordinator.submitRun(RunRequest.ofText("sess-C", "agent.worker", "C1", now.get()));
            assertTrue("Different sessions must execute concurrently",
                    bothCrossSessionsStarted.await(3, TimeUnit.SECONDS));
            releaseCrossSessions.countDown();

            assertEquals(AgentRunState.COMPLETED, hB1.awaitCompletion().get(3, TimeUnit.SECONDS).finalState());
            assertEquals(AgentRunState.COMPLETED, hC1.awaitCompletion().get(3, TimeUnit.SECONDS).finalState());
            assertTrue(coordinator.listActiveRuns().isEmpty());
            assertNotNull(coordinator.getRunHandle(hB1.runId()));
        } finally {
            coordinator.shutdown("test_done");
            pool.shutdownNow();
        }
    }

    @Test
    public void subAgentRunnerUsesForkedIsolatedContextAndCascadesParentCancellation() throws Exception {
        AtomicLong now = new AtomicLong(200_000L);
        InMemoryAgentRegistry registry = new InMemoryAgentRegistry();
        registry.register(simplePlugin("agent.researcher"));
        TrackingContextPort contextPort = new TrackingContextPort();
        ModelRouter router = createSingleModelRouter(now);

        // 1. 隔离上下文正常执行 + SubAgentToolFactory 封装验证
        ModelGatewayPort fastGateway = new ModelGatewayPort() {
            @NonNull
            @Override
            public AgentSubscription streamChat(
                    @NonNull ResolvedModelEndpoint endpoint,
                    @NonNull ChatRequest request,
                    @NonNull ChatListener listener) {
                listener.onTextDelta("Compact research summary");
                listener.onComplete(AgentMessage.FinishReason.STOP, new AgentUsage(70, 20, 90, 0));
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

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            SubAgentRunner runner = new SubAgentRunner(
                    contextPort, new NoOpToolPort(), fastGateway, router, registry,
                    now::get, AgentLogger.SILENT, GuardrailEvaluator.PASS_THROUGH,
                    null, HostPersonaOverride.NONE, pool);

            SubAgentSpec spec = new SubAgentSpec(
                    "research_helper",
                    "agent.researcher",
                    "Runs isolated research tasks",
                    new RunBudget(4, 4, 1, 8_000, 15_000L),
                    true);

            CancellationScope parentScope = CancellationScope.root("parent-run");
            SubAgentPort.SubAgentResult subRes = runner
                    .delegate("parent_1", parentScope, spec, "Summarize Q4 metrics", "Excerpt: revenue +20%")
                    .get(3, TimeUnit.SECONDS);

            assertEquals(AgentRunState.COMPLETED, subRes.finalState());
            assertEquals("Compact research summary", subRes.summaryText());
            assertEquals(90, subRes.usage().totalTokens());
            assertNotNull(contextPort.lastForkRequest.get());
            assertEquals("Summarize Q4 metrics", contextPort.lastForkRequest.get().taskBrief());
            assertEquals("Excerpt: revenue +20%", contextPort.lastForkRequest.get().sharedContextExcerpt());
            assertTrue(contextPort.clearedSessions.contains(contextPort.lastForkRequest.get().childSessionId()));
            assertEquals(0, parentScope.activeChildCount());

            // 验证 SubAgentToolFactory Agent-as-Tool 封装
            ToolExecutor subTool = SubAgentToolFactory.createTool(spec, runner, ctx -> parentScope);
            assertEquals("subagent_research_helper", subTool.spec().name());
            CompletableFuture<ToolOutcome> toolFuture = new CompletableFuture<>();
            subTool.execute(
                    new ToolInvocationContext("trace_1", "parent_sess", "agent.main", "call_sub", "p:m"),
                    "{\"task_brief\":\"Check KPIs\"}",
                    toolFuture::complete);
            ToolOutcome toolOutcome = toolFuture.get(3, TimeUnit.SECONDS);
            assertTrue(toolOutcome instanceof ToolOutcome.Respond);
            assertTrue(((ToolOutcome.Respond) toolOutcome).resultJson().contains("Compact research summary"));

            // 2. 父取消同步级联中止正在运行的子代理并取消子模型流
            CountDownLatch childStreamStarted = new CountDownLatch(1);
            AtomicBoolean childStreamCancelled = new AtomicBoolean(false);
            ModelGatewayPort hangingGateway = new ModelGatewayPort() {
                @NonNull
                @Override
                public AgentSubscription streamChat(
                        @NonNull ResolvedModelEndpoint endpoint,
                        @NonNull ChatRequest request,
                        @NonNull ChatListener listener) {
                    childStreamStarted.countDown();
                    return () -> childStreamCancelled.set(true);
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

            SubAgentRunner cancelRunner = new SubAgentRunner(
                    contextPort, new NoOpToolPort(), hangingGateway, router, registry,
                    now::get, AgentLogger.SILENT, GuardrailEvaluator.PASS_THROUGH,
                    null, HostPersonaOverride.NONE, pool);

            CancellationScope cancelParent = CancellationScope.root("parent-cancel");
            CompletableFuture<SubAgentPort.SubAgentResult> childFuture = cancelRunner.delegate(
                    "parent_2", cancelParent, spec, "Long running task", null);

            assertTrue(childStreamStarted.await(3, TimeUnit.SECONDS));
            cancelParent.cancel("parent_aborted");

            SubAgentPort.SubAgentResult cancelledResult = childFuture.get(3, TimeUnit.SECONDS);
            assertEquals(AgentRunState.CANCELLED, cancelledResult.finalState());
            assertTrue("Parent cancellation must cascade and cancel child model stream",
                    childStreamCancelled.get());
            assertNull(cancelledResult.error());
        } finally {
            pool.shutdownNow();
        }
    }

    // ---- Test Fixtures ----

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private static String latestUserText(List<AgentMessage> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i).role() == AgentMessage.Role.USER) {
                return messages.get(i).plainText();
            }
        }
        return "";
    }

    private static AgentPlugin simplePlugin(String id) {
        ModelRequirement req = new ModelRequirement(
                ModelCapabilitySlot.DEFAULT_CHAT,
                Set.of(ModelCapability.TEXT_STREAM),
                Set.of(),
                ModelTier.BALANCED,
                0);
        AgentSpec spec = new AgentSpec(
                new AgentDescriptor(id, id, id, AgentArchetype.TURN_BASED,
                        ExecutionChannel.TEXT_CONCURRENT, 10, Set.of(Modality.TEXT), Set.of(Modality.TEXT), Set.of()),
                caps -> "System prompt for " + id,
                Map.of(ModelRole.PRIMARY, req),
                ToolPolicy.READ_ONLY_SAFE,
                List.of(),
                List.of(),
                MemoryPolicy.DISABLED,
                List.of());
        return () -> spec;
    }

    private static ModelRouter createSingleModelRouter(AtomicLong now) {
        ModelRef ref = new ModelRef("mock", "chat-1");
        ModelDescriptor desc = new ModelDescriptor(
                ref, "Mock", "chat-1", ModelTransportKind.HTTP_CHAT, ModelTier.BALANCED,
                Set.of(ModelCapability.TEXT_STREAM, ModelCapability.TOOL_CALLING), 32_000, 2048, true);
        ModelPoolPort pool = new ModelPoolPort() {
            @NonNull
            @Override
            public List<ModelDescriptor> listModels() {
                return List.of(desc);
            }

            @NonNull
            @Override
            public Map<ModelCapabilitySlot, ModelRef> globalDefaults() {
                return Map.of(ModelCapabilitySlot.DEFAULT_CHAT, ref);
            }

            @NonNull
            @Override
            public Map<String, ModelRef> perAgentBindings() {
                return Map.of();
            }

            @Nullable
            @Override
            public ResolvedModelEndpoint resolveEndpoint(@NonNull ModelRef r) {
                return ref.equals(r)
                        ? new ResolvedModelEndpoint(desc, "https://api.example.com", "sk-test", "openai", null)
                        : null;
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
        return new ModelRouter(pool, new EndpointCircuitBreaker(now::get));
    }

    private static final class InMemoryAgentRegistry implements AgentRegistry {
        private final Map<String, AgentPlugin> map = new ConcurrentHashMap<>();

        @Override
        public void register(@NonNull AgentPlugin plugin) {
            map.put(plugin.spec().descriptor().id(), plugin);
        }

        @Override
        public void unregister(@NonNull String agentId) {
            map.remove(agentId);
        }

        @Nullable
        @Override
        public AgentPlugin find(@NonNull String agentId) {
            return map.get(agentId);
        }

        @Nullable
        @Override
        public AgentPlugin findByCapability(@NonNull String capabilityTag) {
            return null;
        }

        @NonNull
        @Override
        public List<AgentDescriptor> listAll() {
            return map.values().stream().map(p -> p.spec().descriptor()).toList();
        }
    }

    private static final class InMemorySessionStore implements SessionStore {
        private final Map<String, AgentSessionRecord> map = new ConcurrentHashMap<>();

        @NonNull
        @Override
        public List<AgentSessionSummary> listSummaries() {
            return map.values().stream().map(AgentSessionRecord::toSummary).toList();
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

    private static final class TrackingContextPort implements ContextPort {
        final AtomicReference<SubAgentForkRequest> lastForkRequest = new AtomicReference<>();
        final List<String> clearedSessions = Collections.synchronizedList(new ArrayList<>());

        @NonNull
        @Override
        public AssembledPrompt assemble(@NonNull AssemblyRequest request) {
            return new AssembledPrompt(
                    List.of(new PromptBlock("sys", PromptZone.ZONE_A_STATIC, true,
                            request.agentSpec().instructions().resolve(Set.of()))),
                    request.fullHistory(),
                    new ContextBudgetReport(request.modelContextWindowTokens(), 16_000, 50, 50, 100,
                            0, false, false, false, ContextBudgetReport.PressureZone.HEALTHY_GREEN),
                    null,
                    null);
        }

        @NonNull
        @Override
        public AssembledPrompt forkForSubAgent(@NonNull SubAgentForkRequest request) {
            lastForkRequest.set(request);
            AgentMessage taskMsg = new AgentMessage(
                    "fork_task", AgentMessage.Role.USER,
                    List.of(new ContentPart.Text(request.taskBrief())),
                    AgentMessage.Status.COMPLETE, null, null, AgentUsage.EMPTY, null, null, 0L, 0L);
            return new AssembledPrompt(
                    List.of(new PromptBlock("sub.sys", PromptZone.ZONE_A_STATIC, true,
                            request.subAgentSpec().instructions().resolve(Set.of()))),
                    List.of(taskMsg),
                    new ContextBudgetReport(request.modelContextWindowTokens(), 8_000, 50, 50, 100,
                            0, false, false, false, ContextBudgetReport.PressureZone.HEALTHY_GREEN),
                    null,
                    null);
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
            clearedSessions.add(sessionId);
        }
    }

    private static final class NoOpToolPort implements ToolPort {
        @NonNull
        @Override
        public AgentSubscription registerSourceTools(
                @NonNull String sourceOwnerId,
                @NonNull ToolOrigin origin,
                @NonNull List<ToolExecutor> tools) {
            return AgentSubscription.NO_OP;
        }

        @Override
        public void detachSourceTools(@NonNull String sourceOwnerId) {
        }

        @NonNull
        @Override
        public AgentSubscription onToolCatalogChanged(@NonNull Runnable listener) {
            return AgentSubscription.NO_OP;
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
            return List.of();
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
    }
}
