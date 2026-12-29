package com.yovo.biz_agent.internal.kernel.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.ModelPoolPort;
import com.yovo.biz_agent.internal.kernel.model.EndpointCircuitBreaker;
import com.yovo.biz_agent.internal.kernel.model.ModelRouter;
import com.yovo.biz_agent.internal.kernel.security.SecretRedactor;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.AgentRegistry;
import com.yovo.biz_agent.internal.port.AgentSessionRecord;
import com.yovo.biz_agent.internal.port.ContextPort;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.internal.port.SessionStore;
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
import com.yovo.biz_agent.model.run.ReasoningConfig;
import com.yovo.biz_agent.model.run.RunBudget;
import com.yovo.biz_agent.model.run.RunCheckpoint;
import com.yovo.biz_agent.model.run.RunEvent;
import com.yovo.biz_agent.model.run.RunHandle;
import com.yovo.biz_agent.model.run.RunRequest;
import com.yovo.biz_agent.model.run.RunResult;
import com.yovo.biz_agent.model.session.AgentError;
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
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolExecutionClass;
import com.yovo.biz_agent.model.tool.ToolHealthSnapshot;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolInvocationState;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolPolicy;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.AgentPlugin;
import com.yovo.biz_agent.spi.AgentSpec;
import com.yovo.biz_agent.spi.SubAgentSpec;
import com.yovo.biz_agent.spi.ToolExecutor;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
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
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * 覆盖 12 态 Agent Harness 生命周期、检查点暂停/恢复、步超时与退避重试、CONTEXT_LENGTH 紧急压缩自愈、
 * 运行期 STEER 纠偏、maxToolRoundsPerTurn 硬约束、HITL 墙钟冻结与 Sub-Agent 跨线程显式深度守卫。
 */
public final class AgentHarnessLifecycleTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void pauseRunPersistsCheckpointFreezesWallClockAndResumesToCompleted() throws Exception {
        AtomicLong now = new AtomicLong(100_000L);
        File checkpointDir = tempFolder.newFolder("run_checkpoints");
        FileRunCheckpointStore checkpointStore = new FileRunCheckpointStore(checkpointDir, AgentLogger.SILENT);

        InMemoryAgentRegistry registry = new InMemoryAgentRegistry();
        registry.register(pluginWithPolicy("agent.worker", ToolPolicy.PERSONAL_AGENT_FULL, List.of()));
        InMemorySessionStore sessionStore = new InMemorySessionStore();
        CapturingContextPort contextPort = new CapturingContextPort();
        ModelRouter router = createSingleModelRouter(now);

        CountDownLatch step1ToolStarted = new CountDownLatch(1);
        CountDownLatch releaseStep1Tool = new CountDownLatch(1);
        CountDownLatch pausedObserved = new CountDownLatch(1);
        AtomicInteger modelSteps = new AtomicInteger(0);

        ToolPort toolPort = new StubToolPort((calls, ctx, cb) -> {
            step1ToolStarted.countDown();
            awaitQuietly(releaseStep1Tool);
            List<ToolCallOutput> outputs = new ArrayList<>();
            for (ToolCallRequest call : calls) {
                outputs.add(new ToolCallOutput(
                        call.callId(), call.toolName(), ToolInvocationState.SUCCEEDED,
                        ToolOutcome.Respond.json("{\"ok\":true}"), "{\"ok\":true}", null, 5L, 0));
            }
            cb.accept(new ToolBatchDispatchResult.Completed(outputs));
        });

        ModelGatewayPort gateway = new ScriptedGateway((ep, req, listener) -> {
            int step = modelSteps.incrementAndGet();
            if (step == 1) {
                listener.onToolCall("c1", "fetch_info", "{}");
                listener.onComplete(AgentMessage.FinishReason.TOOL_CALLS, new AgentUsage(40, 10, 50, 0));
            } else {
                listener.onTextDelta("Resumed and finished cleanly");
                listener.onComplete(AgentMessage.FinishReason.STOP, new AgentUsage(30, 15, 45, 0));
            }
        });

        ReasoningLoop loop = new ReasoningLoop(
                contextPort, toolPort, gateway, router, registry, sessionStore,
                null, now::get, AgentLogger.SILENT, GuardrailEvaluator.PASS_THROUGH,
                null, HostPersonaOverride.NONE, () -> ReasoningLoop.RuntimeFlags.ALL_ONLINE,
                SecretRedactor::redact, null, checkpointStore);
        ExecutorService exec = Executors.newCachedThreadPool();
        RunCoordinator coordinator = new RunCoordinator(loop, toolPort, now::get, AgentLogger.SILENT, exec);

        try {
            RunBudget tightBudget = new RunBudget(10, 10, 2, 16_000, 10_000L);
            RunHandle handle = coordinator.submitRun(
                    RunRequest.ofText("sess_pause", "agent.worker", "Do work", tightBudget, now.get()));

            List<AgentRunState> transitions = Collections.synchronizedList(new ArrayList<>());
            handle.subscribe(ev -> {
                if (ev instanceof RunEvent.StateChanged sc) {
                    transitions.add(sc.currentState());
                    if (sc.currentState() == AgentRunState.PAUSED) {
                        pausedObserved.countDown();
                    }
                }
            });

            assertTrue("Step 1 tool should start", step1ToolStarted.await(5, TimeUnit.SECONDS));
            assertTrue("pauseRun must succeed", coordinator.pauseRun(handle.runId(), "User paused for review"));
            releaseStep1Tool.countDown();

            assertTrue("Run must transition to PAUSED", pausedObserved.await(5, TimeUnit.SECONDS));
            assertEquals(AgentRunState.PAUSED, handle.state());

            // 验证磁盘检查点原子落盘且字段完整
            RunCheckpoint persisted = checkpointStore.load(handle.runId());
            assertNotNull("Checkpoint must be persisted while PAUSED", persisted);
            assertEquals(AgentRunState.PAUSED, persisted.state());
            assertEquals("User paused for review", persisted.pausedReason());
            assertEquals(1, persisted.stepCount());
            assertEquals(1, persisted.toolCallsUsed());

            // 暂停期间推进时钟超过 maxWallTimeMs (10s -> +60s)，验证墙钟冻结不会误杀任务
            now.addAndGet(60_000L);
            assertTrue("resumeRun must succeed", coordinator.resumeRun(handle.runId(), "Continue with concise answer"));

            RunResult result = handle.awaitCompletion().get(5, TimeUnit.SECONDS);
            assertEquals(AgentRunState.COMPLETED, result.finalState());
            assertNotNull(result.finalAssistantMessage());
            assertEquals("Resumed and finished cleanly", result.finalAssistantMessage().plainText());
            assertTrue("Paused time must not consume wall clock budget", result.durationMs() < 10_000L);
            assertTrue("Must contain PAUSED and PREPARING transitions",
                    transitions.contains(AgentRunState.PAUSED) && transitions.contains(AgentRunState.PREPARING));
            assertNull("Checkpoint must be cleaned up on terminal state", checkpointStore.load(handle.runId()));
            assertTrue("Resume note must be injected into next reasoning step",
                    contextPort.recordedNotes.stream().anyMatch(n -> n != null && n.contains("Continue with concise answer")));
        } finally {
            coordinator.shutdown("test done");
            exec.shutdownNow();
        }
    }

    @Test
    public void stepTimeoutAndPreFirstToken429TriggerRetryBackoffAndRecover() throws Exception {
        AtomicLong now = new AtomicLong(200_000L);
        InMemoryAgentRegistry registry = new InMemoryAgentRegistry();
        registry.register(pluginWithPolicy("agent.retry", ToolPolicy.PERSONAL_AGENT_FULL, List.of()));
        InMemorySessionStore sessionStore = new InMemorySessionStore();
        CapturingContextPort contextPort = new CapturingContextPort();
        ModelRouter router = createSingleModelRouter(now);

        AtomicInteger attempts = new AtomicInteger(0);
        ModelGatewayPort gateway = new ScriptedGateway((endpoint, request, listener) -> {
                int attempt = attempts.incrementAndGet();
                if (attempt == 1) {
                    // 模拟首字前挂死触发步超时（stepTimeoutMs=80ms）
                    return;
                }
                if (attempt == 2) {
                    // 模拟首字前 429 + retryAfterMs=30ms
                    listener.onError(AgentError.rateLimited("HTTP 429", 30L));
                    return;
                }
                listener.onTextDelta("Recovered after timeout and 429");
                listener.onComplete(AgentMessage.FinishReason.STOP, new AgentUsage(25, 10, 35, 0));
        });

        ReasoningLoop loop = new ReasoningLoop(
                contextPort, new StubToolPort((c, ctx, cb) -> cb.accept(new ToolBatchDispatchResult.Completed(List.of()))),
                gateway, router, registry, sessionStore, null, now::get, AgentLogger.SILENT,
                GuardrailEvaluator.PASS_THROUGH, null, HostPersonaOverride.NONE);

        List<AgentRunState> states = new ArrayList<>();
        RunBudget retryBudget = new RunBudget(6, 6, 2, 16_000, 10_000L, 80L, 2, 20L, 60L);
        RunResult result = loop.execute(
                "run_retry_backoff",
                RunRequest.ofText("sess_retry", "agent.retry", "Hi", retryBudget, now.get()),
                CancellationScope.root("retry"),
                new ReasoningLoop.ApprovalBridge(new StubToolPort((c, ctx, cb) -> {})),
                new ReasoningLoop.RunSink() {
                    @Override
                    public void onStateChanged(
                            @NonNull AgentRunState previous,
                            @NonNull AgentRunState current,
                            @Nullable String reason) {
                        states.add(current);
                    }

                    @Override
                    public void onEvent(@NonNull RunEvent event) {
                    }
                });

        assertEquals(AgentRunState.COMPLETED, result.finalState());
        assertEquals(3, attempts.get());
        assertEquals("Recovered after timeout and 429", result.finalAssistantMessage().plainText());
        long backoffTransitions = states.stream().filter(s -> s == AgentRunState.RETRY_BACKOFF).count();
        assertEquals("Expected two RETRY_BACKOFF transitions (timeout + 429)", 2L, backoffTransitions);
    }

    @Test
    public void contextLengthErrorTriggersEmergencyCompactionRecoveryOnce() {
        AtomicLong now = new AtomicLong(300_000L);
        InMemoryAgentRegistry registry = new InMemoryAgentRegistry();
        registry.register(pluginWithPolicy("agent.ctx", ToolPolicy.PERSONAL_AGENT_FULL, List.of()));
        InMemorySessionStore sessionStore = new InMemorySessionStore();

        // 预置多条历史消息以便验证紧急压缩时上下文窗口减半且历史被安全裁剪
        List<AgentMessage> history = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            history.add(new AgentMessage(
                    "m_" + i,
                    i % 2 == 0 ? AgentMessage.Role.USER : AgentMessage.Role.ASSISTANT,
                    List.of(new ContentPart.Text("Historical turn " + i)),
                    AgentMessage.Status.COMPLETE,
                    "agent.ctx", null, AgentUsage.EMPTY, null, null, now.get(), now.get()));
        }
        sessionStore.save(new AgentSessionRecord(
                "sess_ctx", "agent.ctx", "Long chat", history, Map.of(), now.get(), now.get(), false));

        CapturingContextPort contextPort = new CapturingContextPort();
        ModelRouter router = createSingleModelRouter(now);

        AtomicInteger calls = new AtomicInteger(0);
        ModelGatewayPort gateway = new ScriptedGateway((ep, req, listener) -> {
            if (calls.incrementAndGet() == 1) {
                listener.onError(AgentError.of(AgentError.Kind.CONTEXT_LENGTH, "maximum context length exceeded"));
            } else {
                listener.onTextDelta("Recovered after emergency compaction");
                listener.onComplete(AgentMessage.FinishReason.STOP, new AgentUsage(120, 20, 140, 0));
            }
        });

        ReasoningLoop loop = new ReasoningLoop(
                contextPort, new StubToolPort((c, ctx, cb) -> cb.accept(new ToolBatchDispatchResult.Completed(List.of()))),
                gateway, router, registry, sessionStore, null, now::get, AgentLogger.SILENT,
                GuardrailEvaluator.PASS_THROUGH, null, HostPersonaOverride.NONE);

        RunResult result = loop.execute(
                "run_ctx_recover",
                RunRequest.ofText("sess_ctx", "agent.ctx", "Latest question", now.get()),
                CancellationScope.root("ctx"),
                new ReasoningLoop.ApprovalBridge(new StubToolPort((c, ctx, cb) -> {})),
                NO_OP_SINK);

        assertEquals(AgentRunState.COMPLETED, result.finalState());
        assertEquals(2, calls.get());
        assertEquals("Recovered after emergency compaction", result.finalAssistantMessage().plainText());
        assertEquals(2, contextPort.recordedContextWindows.size());
        assertTrue("Emergency compaction must halve model context window",
                contextPort.recordedContextWindows.get(1) < contextPort.recordedContextWindows.get(0));
        assertTrue("Emergency compaction must trim history size",
                contextPort.recordedHistorySizes.get(1) < contextPort.recordedHistorySizes.get(0));
    }

    @Test
    public void steerInstructionIsDeliveredOnNextReasoningStep() throws Exception {
        AtomicLong now = new AtomicLong(400_000L);
        InMemoryAgentRegistry registry = new InMemoryAgentRegistry();
        registry.register(pluginWithPolicy("agent.steer", ToolPolicy.PERSONAL_AGENT_FULL, List.of()));
        InMemorySessionStore sessionStore = new InMemorySessionStore();
        CapturingContextPort contextPort = new CapturingContextPort();
        ModelRouter router = createSingleModelRouter(now);

        CountDownLatch toolInFlight = new CountDownLatch(1);
        CountDownLatch releaseTool = new CountDownLatch(1);
        AtomicInteger step = new AtomicInteger(0);

        ToolPort toolPort = new StubToolPort((calls, ctx, cb) -> {
            toolInFlight.countDown();
            awaitQuietly(releaseTool);
            cb.accept(new ToolBatchDispatchResult.Completed(List.of(
                    new ToolCallOutput("c_steer", "lookup", ToolInvocationState.SUCCEEDED,
                            ToolOutcome.Respond.json("{\"v\":1}"), "{\"v\":1}", null, 2L, 0))));
        });

        ModelGatewayPort gateway = new ScriptedGateway((ep, req, listener) -> {
            if (step.incrementAndGet() == 1) {
                listener.onToolCall("c_steer", "lookup", "{}");
                listener.onComplete(AgentMessage.FinishReason.TOOL_CALLS, new AgentUsage(20, 5, 25, 0));
            } else {
                listener.onTextDelta("Steered final answer");
                listener.onComplete(AgentMessage.FinishReason.STOP, new AgentUsage(30, 10, 40, 0));
            }
        });

        ReasoningLoop loop = new ReasoningLoop(
                contextPort, toolPort, gateway, router, registry, sessionStore,
                null, now::get, AgentLogger.SILENT, GuardrailEvaluator.PASS_THROUGH,
                null, HostPersonaOverride.NONE);
        ExecutorService exec = Executors.newCachedThreadPool();
        RunCoordinator coordinator = new RunCoordinator(loop, toolPort, now::get, AgentLogger.SILENT, exec);

        try {
            RunHandle handle = coordinator.submitRun(
                    RunRequest.ofText("sess_steer", "agent.steer", "Initial goal", now.get()));
            assertTrue(toolInFlight.await(5, TimeUnit.SECONDS));

            // 通过 LanePolicy.STEER 注入纠偏指令，零取消活跃任务
            RunHandle steeredHandle = coordinator.submitRun(
                    RunRequest.ofText("sess_steer", "agent.steer", "Switch output format to bullet points", now.get()),
                    SessionLaneQueue.LanePolicy.STEER);
            assertEquals("STEER must attach to active run without spawning new run",
                    handle.runId(), steeredHandle.runId());
            releaseTool.countDown();

            RunResult result = handle.awaitCompletion().get(5, TimeUnit.SECONDS);
            assertEquals(AgentRunState.COMPLETED, result.finalState());
            assertEquals(2, contextPort.recordedNotes.size());
            assertNotNull(contextPort.recordedNotes.get(1));
            assertTrue("Step 2 must receive STEER instruction in dynamicContextNote",
                    contextPort.recordedNotes.get(1).contains("Switch output format to bullet points"));
        } finally {
            coordinator.shutdown("test done");
            exec.shutdownNow();
        }
    }

    @Test
    public void enforcesMaxToolRoundsPerTurnAndFreezesWallClockDuringHitlApproval() throws Exception {
        // Part A: maxToolRoundsPerTurn = 1 -> 第二轮工具调用直接以 BUDGET_EXCEEDED 终止
        AtomicLong now = new AtomicLong(500_000L);
        ToolPolicy oneRoundPolicy = new ToolPolicy(
                EnumSet.allOf(ToolCategory.class),
                EnumSet.allOf(ToolExecutionClass.class),
                ToolRiskTier.TIER_2_CONSEQUENTIAL_HITL,
                Set.of(),
                1);
        InMemoryAgentRegistry registry = new InMemoryAgentRegistry();
        registry.register(pluginWithPolicy("agent.rounds", oneRoundPolicy, List.of()));
        InMemorySessionStore sessionStore = new InMemorySessionStore();
        CapturingContextPort contextPort = new CapturingContextPort();
        ModelRouter router = createSingleModelRouter(now);

        AtomicInteger roundCall = new AtomicInteger(0);
        ModelGatewayPort alwaysToolGateway = new ScriptedGateway((ep, req, listener) -> {
            int n = roundCall.incrementAndGet();
            listener.onToolCall("call_" + n, "tool_" + n, "{\"i\":" + n + "}");
            listener.onComplete(AgentMessage.FinishReason.TOOL_CALLS, new AgentUsage(15, 5, 20, 0));
        });
        ToolPort okTools = new StubToolPort((calls, ctx, cb) -> {
            List<ToolCallOutput> outs = new ArrayList<>();
            for (ToolCallRequest c : calls) {
                outs.add(new ToolCallOutput(c.callId(), c.toolName(), ToolInvocationState.SUCCEEDED,
                        ToolOutcome.Respond.json("{\"ok\":true}"), "{\"ok\":true}", null, 1L, 0));
            }
            cb.accept(new ToolBatchDispatchResult.Completed(outs));
        });
        ReasoningLoop roundsLoop = new ReasoningLoop(
                contextPort, okTools, alwaysToolGateway, router, registry, sessionStore,
                null, now::get, AgentLogger.SILENT, GuardrailEvaluator.PASS_THROUGH,
                null, HostPersonaOverride.NONE);

        RunResult roundsRes = roundsLoop.execute(
                "run_max_rounds",
                RunRequest.ofText("sess_rounds", "agent.rounds", "Keep calling tools", now.get()),
                CancellationScope.root("rounds"),
                new ReasoningLoop.ApprovalBridge(okTools),
                NO_OP_SINK);
        assertEquals(AgentRunState.FAILED, roundsRes.finalState());
        assertNotNull(roundsRes.error());
        assertEquals(AgentError.Kind.BUDGET_EXCEEDED, roundsRes.error().kind());
        assertTrue(roundsRes.error().detail().contains("Max tool rounds per turn exceeded"));

        // Part B: HITL 审批挂起期间冻结墙钟，即使推进 300s (> maxWallTimeMs=5s) 审批通过后仍成功完成
        CountDownLatch approvalRequested = new CountDownLatch(1);
        AtomicReference<String> ticketIdRef = new AtomicReference<>();
        AtomicInteger hitlStep = new AtomicInteger(0);

        StubToolPort hitlToolPort = new StubToolPort((calls, ctx, cb) -> {
            ToolCallRequest call = calls.get(0);
            PendingApproval ticket = new PendingApproval(
                    "ticket_hitl_1", ctx.runId(), ctx.sessionId(), ctx.agentId(),
                    call.callId(), call.toolName(), call.rawArgumentsJson(),
                    ToolRiskTier.TIER_2_CONSEQUENTIAL_HITL, now.get());
            cb.accept(new ToolBatchDispatchResult.SuspendedForApproval(List.of(ticket), List.of()));
        });

        ModelGatewayPort hitlGateway = new ScriptedGateway((ep, req, listener) -> {
            if (hitlStep.incrementAndGet() == 1) {
                listener.onToolCall("c_hitl", "risky_action", "{}");
                listener.onComplete(AgentMessage.FinishReason.TOOL_CALLS, new AgentUsage(20, 10, 30, 0));
            } else {
                listener.onTextDelta("Approved action completed");
                listener.onComplete(AgentMessage.FinishReason.STOP, new AgentUsage(20, 10, 30, 0));
            }
        });

        ReasoningLoop hitlLoop = new ReasoningLoop(
                contextPort, hitlToolPort, hitlGateway, router, registry, sessionStore,
                null, now::get, AgentLogger.SILENT, GuardrailEvaluator.PASS_THROUGH,
                null, HostPersonaOverride.NONE);
        ExecutorService exec = Executors.newCachedThreadPool();
        RunCoordinator coordinator = new RunCoordinator(hitlLoop, hitlToolPort, now::get, AgentLogger.SILENT, exec);

        try {
            RunBudget shortWallBudget = new RunBudget(6, 6, 2, 16_000, 5_000L);
            RunHandle handle = coordinator.submitRun(
                    RunRequest.ofText("sess_hitl", "agent.rounds", "Run risky action", shortWallBudget, now.get()));
            handle.subscribe(ev -> {
                if (ev instanceof RunEvent.ApprovalRequested ar && !ar.approvals().isEmpty()) {
                    ticketIdRef.set(ar.approvals().get(0).approvalId());
                    approvalRequested.countDown();
                }
            });

            assertTrue("Approval must be requested", approvalRequested.await(5, TimeUnit.SECONDS));
            // 推进时钟 300s，远超 maxWallTimeMs (5s)
            now.addAndGet(300_000L);
            assertTrue(coordinator.resolveApproval(
                    handle.runId(), ApprovalResolution.allowOnce(ticketIdRef.get())));

            RunResult hitlResult = handle.awaitCompletion().get(5, TimeUnit.SECONDS);
            assertEquals(AgentRunState.COMPLETED, hitlResult.finalState());
            assertEquals("Approved action completed", hitlResult.finalAssistantMessage().plainText());
            assertTrue("HITL wait must not consume maxWallTimeMs", hitlResult.durationMs() < 5_000L);
        } finally {
            coordinator.shutdown("test done");
            exec.shutdownNow();
        }
    }

    @Test
    public void subAgentExplicitDepthGuardBlocksRecursionAcrossToolExecutorThreads() throws Exception {
        AtomicLong now = new AtomicLong(600_000L);
        ExecutorService toolPool = Executors.newFixedThreadPool(4);
        ExecutorService orchPool = Executors.newFixedThreadPool(4);
        try {
            InMemoryAgentRegistry registry = new InMemoryAgentRegistry();
            InMemorySessionStore sessionStore = new InMemorySessionStore();
            CapturingContextPort contextPort = new CapturingContextPort();
            ModelRouter router = createSingleModelRouter(now);

            SubAgentSpec recursiveSpec = new SubAgentSpec(
                    "nested_worker",
                    "agent.recursive",
                    "Recursive sub-agent",
                    null,
                    false);

            AtomicInteger maxObservedDepthCall = new AtomicInteger(0);
            AtomicReference<ToolExecutor> subAgentToolRef = new AtomicReference<>();
            List<RunEvent> forwardedParentEvents = Collections.synchronizedList(new ArrayList<>());

            // 工具总是在独立 toolPool 线程上异步执行（模拟 ToolEngineImpl 的跨线程调度，故意传 callDepth=0）
            ToolPort asyncToolPort = new StubToolPort((calls, ctx, cb) -> toolPool.execute(() -> {
                ToolCallRequest req = calls.get(0);
                ToolExecutor tool = subAgentToolRef.get();
                ToolInvocationContext invCtx = new ToolInvocationContext(
                        ctx.traceId(), ctx.sessionId(), ctx.agentId(), req.callId(), ctx.activeModelRef(), 0, null);
                tool.execute(invCtx, req.rawArgumentsJson(), outcome -> {
                    String json = outcome instanceof ToolOutcome.Respond r
                            ? r.resultJson()
                            : (outcome instanceof ToolOutcome.Failure f
                            ? "{\"ok\":false,\"error\":\"" + f.errorCode() + "\",\"message\":\"" + f.message() + "\"}"
                            : "{}");
                    ToolInvocationState st = outcome instanceof ToolOutcome.Failure
                            ? ToolInvocationState.EXEC_FAILED : ToolInvocationState.SUCCEEDED;
                    cb.accept(new ToolBatchDispatchResult.Completed(List.of(
                            new ToolCallOutput(req.callId(), req.toolName(), st, outcome, json, null, 1L, 0))));
                });
            }));

            ModelGatewayPort gateway = new ScriptedGateway((ep, req, listener) -> {
                boolean hasToolOutput = req.messages().stream().anyMatch(m -> m.role() == AgentMessage.Role.TOOL);
                if (!hasToolOutput) {
                    int callNum = maxObservedDepthCall.incrementAndGet();
                    listener.onToolCall("sub_call_" + callNum, "subagent_nested_worker",
                            "{\"task_brief\":\"recurse " + callNum + "\"}");
                    listener.onComplete(AgentMessage.FinishReason.TOOL_CALLS, new AgentUsage(10, 5, 15, 0));
                } else {
                    String toolOutputText = req.messages().stream()
                            .filter(m -> m.role() == AgentMessage.Role.TOOL)
                            .flatMap(m -> m.parts().stream())
                            .filter(p -> p instanceof ContentPart.ToolOutput)
                            .map(p -> ((ContentPart.ToolOutput) p).resultJson())
                            .findFirst()
                            .orElse("");
                    listener.onTextDelta("Bubble:" + toolOutputText);
                    listener.onComplete(AgentMessage.FinishReason.STOP, new AgentUsage(10, 5, 15, 0));
                }
            });

            SubAgentRunner subAgentRunner = new SubAgentRunner(
                    contextPort, asyncToolPort, gateway, router, registry, now::get, AgentLogger.SILENT,
                    GuardrailEvaluator.PASS_THROUGH, null, HostPersonaOverride.NONE, orchPool,
                    SubAgentRunner.DEFAULT_MAX_SUB_AGENT_DEPTH,
                    () -> ReasoningLoop.RuntimeFlags.ALL_ONLINE, null, null);
            ToolExecutor subAgentTool = SubAgentToolFactory.createTool(recursiveSpec, subAgentRunner, null);
            subAgentToolRef.set(subAgentTool);
            registry.register(pluginWithPolicy("agent.recursive", ToolPolicy.PERSONAL_AGENT_FULL, List.of(subAgentTool)));

            ReasoningLoop rootLoop = new ReasoningLoop(
                    contextPort, asyncToolPort, gateway, router, registry, sessionStore,
                    subAgentRunner, now::get, AgentLogger.SILENT, GuardrailEvaluator.PASS_THROUGH,
                    null, HostPersonaOverride.NONE);

            RunResult rootResult = rootLoop.execute(
                    "run_depth_root",
                    RunRequest.ofText("sess_depth", "agent.recursive", "Start deep recursion", now.get()),
                    CancellationScope.root("depth"),
                    new ReasoningLoop.ApprovalBridge(asyncToolPort),
                    new ReasoningLoop.RunSink() {
                        @Override
                        public void onStateChanged(
                                @NonNull AgentRunState previous,
                                @NonNull AgentRunState current,
                                @Nullable String reason) {
                        }

                        @Override
                        public void onEvent(@NonNull RunEvent event) {
                            forwardedParentEvents.add(event);
                        }
                    });

            assertEquals(AgentRunState.COMPLETED, rootResult.finalState());
            assertNotNull(rootResult.finalAssistantMessage());
            // root (depth 0) -> child1 (depth 1) -> child2 (depth 2) -> child3 (depth 3) -> depth 4 blocked!
            // 共计最多 4 次模型首次调用（root + depth 1 + depth 2 + depth 3），绝不会无限递归
            assertEquals("Cross-thread depth guard must cap at maxSubAgentDepth=3", 4, maxObservedDepthCall.get());
            assertTrue("Deepest blocked error must propagate",
                    rootResult.finalAssistantMessage().plainText().contains("Sub-agent max nesting depth exceeded"));
            assertTrue("Child RunEvents must be forwarded to parent sink",
                    forwardedParentEvents.stream().anyMatch(e -> e.runId().startsWith("subrun_")));

            // 同时验证直接通过 ToolInvocationContext.callDepth() >= 3 调用工具也被拦截
            CountDownLatch directDone = new CountDownLatch(1);
            AtomicReference<ToolOutcome> directOutcome = new AtomicReference<>();
            ToolInvocationContext deepCtx = new ToolInvocationContext(
                    "direct_trace", "sess_direct", "agent.recursive", "c_direct", null, 3, null);
            subAgentTool.execute(deepCtx, "{\"task_brief\":\"too deep\"}", out -> {
                directOutcome.set(out);
                directDone.countDown();
            });
            assertTrue(directDone.await(5, TimeUnit.SECONDS));
            assertTrue("Direct depth >= 3 must fail with BUDGET_EXCEEDED",
                    directOutcome.get() instanceof ToolOutcome.Failure f
                            && "BUDGET_EXCEEDED".equals(f.errorCode()));
        } finally {
            toolPool.shutdownNow();
            orchPool.shutdownNow();
        }
    }

    // ---- Test Fakes & Helpers ----

    private static final ReasoningLoop.RunSink NO_OP_SINK = new ReasoningLoop.RunSink() {
        @Override
        public void onStateChanged(
                @NonNull AgentRunState previous,
                @NonNull AgentRunState current,
                @Nullable String reason) {
        }

        @Override
        public void onEvent(@NonNull RunEvent event) {
        }
    };

    private static void awaitQuietly(@NonNull CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    @NonNull
    private static AgentPlugin pluginWithPolicy(
            @NonNull String agentId,
            @NonNull ToolPolicy toolPolicy,
            @NonNull List<ToolExecutor> privateTools) {
        AgentDescriptor desc = new AgentDescriptor(
                agentId, agentId, "Test agent", AgentArchetype.TURN_BASED,
                ExecutionChannel.TEXT_CONCURRENT, 10,
                Set.of(Modality.TEXT), Set.of(Modality.TEXT), Set.of("text_chat"));
        ModelRequirement req = new ModelRequirement(
                ModelCapabilitySlot.DEFAULT_CHAT, Set.of(ModelCapability.TEXT_STREAM),
                Set.of(ModelCapability.TOOL_CALLING), ModelTier.BALANCED, 0);
        AgentSpec spec = new AgentSpec(
                desc,
                ctx -> "You are " + agentId,
                Map.of(ModelRole.PRIMARY, req),
                toolPolicy,
                privateTools,
                List.of(),
                MemoryPolicy.DISABLED,
                List.of());
        return () -> spec;
    }

    @NonNull
    private static ModelRouter createSingleModelRouter(@NonNull AtomicLong now) {
        ModelRef ref = new ModelRef("primary", "chat-a");
        ModelDescriptor desc = new ModelDescriptor(
                ref, "Primary Chat", "chat-a", ModelTransportKind.HTTP_CHAT, ModelTier.BALANCED,
                Set.of(ModelCapability.TEXT_STREAM, ModelCapability.TOOL_CALLING), 16_000, 2_048, true);
        ResolvedModelEndpoint ep = new ResolvedModelEndpoint(desc, "https://api.example.com", "k", "openai", null);
        ModelPoolPort pool = new ModelPoolPort() {
            @NonNull
            @Override
            public List<ModelDescriptor> listModels() {
                return List.of(desc);
            }

            @Nullable
            @Override
            public ResolvedModelEndpoint resolveEndpoint(@NonNull ModelRef r) {
                return ref.equals(r) ? ep : null;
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

            @Override
            public void setPerAgentBinding(@NonNull String agentId, @Nullable ModelRef modelRef) {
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
        return new ModelRouter(pool, new EndpointCircuitBreaker(now::get, 3, 30_000L));
    }

    @FunctionalInterface
    private interface GatewayScript {
        void run(
                @NonNull ResolvedModelEndpoint endpoint,
                @NonNull ModelGatewayPort.ChatRequest request,
                @NonNull ModelGatewayPort.ChatListener listener);
    }

    private static final class ScriptedGateway implements ModelGatewayPort {
        private final GatewayScript script;

        ScriptedGateway(@NonNull GatewayScript script) {
            this.script = script;
        }

        @NonNull
        @Override
        public AgentSubscription streamChat(
                @NonNull ResolvedModelEndpoint endpoint,
                @NonNull ChatRequest request,
                @NonNull ChatListener listener) {
            script.run(endpoint, request, listener);
            return AgentSubscription.NO_OP;
        }

        @NonNull
        @Override
        public RealtimeChannel openRealtime(
                @NonNull ResolvedModelEndpoint endpoint,
                @NonNull RealtimeOpenRequest request,
                @NonNull RealtimeListener listener) {
            throw new UnsupportedOperationException("Realtime not used in AgentHarnessLifecycleTest");
        }
    }

    private static final class CapturingContextPort implements ContextPort {
        final List<String> recordedNotes = Collections.synchronizedList(new ArrayList<>());
        final List<Integer> recordedContextWindows = Collections.synchronizedList(new ArrayList<>());
        final List<Integer> recordedHistorySizes = Collections.synchronizedList(new ArrayList<>());

        @NonNull
        @Override
        public AssembledPrompt assemble(@NonNull AssemblyRequest request) {
            recordedNotes.add(request.dynamicContextNote());
            recordedContextWindows.add(request.modelContextWindowTokens());
            recordedHistorySizes.add(request.fullHistory().size());
            return new AssembledPrompt(
                    List.of(new PromptBlock("sys", PromptZone.ZONE_A_STATIC, true,
                            "You are " + request.agentSpec().descriptor().id())),
                    request.fullHistory(),
                    new ContextBudgetReport(
                            request.modelContextWindowTokens(), 100, 100, 50, 250, 0,
                            false, false, false, ContextBudgetReport.PressureZone.HEALTHY_GREEN),
                    null,
                    "cache_" + request.sessionId());
        }

        @NonNull
        @Override
        public AssembledPrompt forkForSubAgent(@NonNull SubAgentForkRequest request) {
            AgentMessage msg = new AgentMessage(
                    "fork_u", AgentMessage.Role.USER, List.of(new ContentPart.Text(request.taskBrief())),
                    AgentMessage.Status.COMPLETE, null, null, AgentUsage.EMPTY, null, null, 0L, 0L);
            return new AssembledPrompt(
                    List.of(new PromptBlock("sys", PromptZone.ZONE_A_STATIC, true,
                            "You are " + request.subAgentSpec().descriptor().id())),
                    List.of(msg),
                    new ContextBudgetReport(
                            request.modelContextWindowTokens(), 50, 50, 0, 100, 0,
                            false, false, false, ContextBudgetReport.PressureZone.HEALTHY_GREEN),
                    null,
                    "sub_" + request.childSessionId());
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
    }

    @FunctionalInterface
    private interface BatchHandler {
        void handle(
                @NonNull List<ToolCallRequest> calls,
                @NonNull ToolPort.ExecutionContext ctx,
                @NonNull Consumer<ToolBatchDispatchResult> cb);
    }

    private static final class StubToolPort implements ToolPort {
        private final BatchHandler batchHandler;
        private final Map<String, PendingApproval> pending = new ConcurrentHashMap<>();
        @Nullable
        private volatile TicketResolutionListener resolutionListener;

        StubToolPort(@NonNull BatchHandler batchHandler) {
            this.batchHandler = batchHandler;
        }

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
            List<ToolSpec> specs = new ArrayList<>();
            for (ToolExecutor t : privateTools) {
                specs.add(t.spec());
            }
            return List.copyOf(specs);
        }

        @Override
        public void executeBatch(
                @NonNull List<ToolCallRequest> calls,
                @NonNull ExecutionContext context,
                @NonNull Consumer<ToolBatchDispatchResult> callback) {
            batchHandler.handle(calls, context, result -> {
                if (result instanceof ToolBatchDispatchResult.SuspendedForApproval sus) {
                    for (PendingApproval p : sus.tickets()) {
                        pending.put(p.approvalId(), p);
                    }
                }
                callback.accept(result);
            });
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
            PendingApproval ticket = pending.remove(resolution.ticketId());
            if (ticket == null) {
                return false;
            }
            ToolCallOutput out = new ToolCallOutput(
                    ticket.callId(), ticket.toolName(), ToolInvocationState.SUCCEEDED,
                    ToolOutcome.Respond.json("{\"approved\":true}"), "{\"approved\":true}", null, 2L, 0);
            if (onResolved != null) {
                onResolved.accept(out);
            }
            TicketResolutionListener l = resolutionListener;
            if (l != null) {
                l.onTicketTerminated(ticket, resolution, out);
            }
            return true;
        }

        @NonNull
        @Override
        public List<PendingApproval> listPendingApprovals() {
            return List.copyOf(pending.values());
        }

        @NonNull
        @Override
        public List<PendingApproval> listPendingApprovals(@NonNull String sessionId) {
            return List.copyOf(pending.values());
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

        @Override
        public void setTicketResolutionListener(@Nullable TicketResolutionListener listener) {
            this.resolutionListener = listener;
        }
    }

    private static final class InMemoryAgentRegistry implements AgentRegistry {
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
            return plugins.values().stream().map(p -> p.spec().descriptor()).toList();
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
}
