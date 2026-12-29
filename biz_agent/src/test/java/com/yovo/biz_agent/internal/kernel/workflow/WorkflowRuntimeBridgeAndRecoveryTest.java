package com.yovo.biz_agent.internal.kernel.workflow;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.ModelPoolPort;
import com.yovo.biz_agent.internal.kernel.core.GuardrailEvaluator;
import com.yovo.biz_agent.internal.kernel.core.SubAgentRunner;
import com.yovo.biz_agent.internal.kernel.mcp.McpResourceBridge;
import com.yovo.biz_agent.internal.kernel.model.EndpointCircuitBreaker;
import com.yovo.biz_agent.internal.kernel.model.ModelRouter;
import com.yovo.biz_agent.internal.kernel.runtime.DefaultAgentEventBus;
import com.yovo.biz_agent.internal.kernel.runtime.DefaultAgentRegistry;
import com.yovo.biz_agent.internal.kernel.runtime.DefaultResourceRegistry;
import com.yovo.biz_agent.internal.kernel.runtime.DefaultToolRegistry;
import com.yovo.biz_agent.internal.kernel.runtime.WorkflowRuntimeBridge;
import com.yovo.biz_agent.internal.kernel.security.GuardrailChain;
import com.yovo.biz_agent.internal.kernel.tool.HitlPolicyEngine;
import com.yovo.biz_agent.internal.kernel.tool.InMemoryArtifactSpillStore;
import com.yovo.biz_agent.internal.kernel.tool.ToolBatchScheduler;
import com.yovo.biz_agent.internal.kernel.tool.ToolCircuitBreaker;
import com.yovo.biz_agent.internal.kernel.tool.ToolEngineImpl;
import com.yovo.biz_agent.internal.kernel.tool.ToolNamespaceResolver;
import com.yovo.biz_agent.internal.kernel.tool.ToolRateLimiter;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.ContextPort;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.model.agent.HostPersonaOverride;
import com.yovo.biz_agent.model.context.AssembledPrompt;
import com.yovo.biz_agent.model.context.CompactionCheckpoint;
import com.yovo.biz_agent.model.mcp.McpResourceTemplate;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelCapabilitySlot;
import com.yovo.biz_agent.model.model.ModelDescriptor;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ModelRole;
import com.yovo.biz_agent.model.model.ModelTier;
import com.yovo.biz_agent.model.model.ModelTransportKind;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.tool.ApprovalResolution;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.tool.ResourceDescriptor;
import com.yovo.biz_agent.model.tool.ToolAnnotations;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolExecutionClass;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.model.workflow.JoinPolicy;
import com.yovo.biz_agent.model.workflow.NodeRetryPolicy;
import com.yovo.biz_agent.model.workflow.WorkflowCheckpoint;
import com.yovo.biz_agent.model.workflow.WorkflowCommand;
import com.yovo.biz_agent.model.workflow.WorkflowNodeState;
import com.yovo.biz_agent.model.workflow.WorkflowRunEvent;
import com.yovo.biz_agent.model.workflow.WorkflowRunState;
import com.yovo.biz_agent.model.workflow.WorkflowStateSnapshot;
import com.yovo.biz_agent.spi.ResourceProvider;
import com.yovo.biz_agent.spi.StateReducer;
import com.yovo.biz_agent.spi.TemplateResourceProvider;
import com.yovo.biz_agent.spi.ToolExecutor;
import com.yovo.biz_agent.spi.WorkflowDefinition;
import com.yovo.biz_agent.spi.WorkflowExecutionContext;
import com.yovo.biz_agent.spi.WorkflowNode;

import org.junit.After;
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * 验证 Wave 4B 核心加固项：
 * <ol>
 *   <li>{@link WorkflowRuntimeBridge} 真实 {@code runId}/{@code sessionId}/取消传播与并发审批隔离 + {@code REASONER -> DEFAULT_REASONER} 路由与脱敏；</li>
 *   <li>外部 {@code pause(runId)} -> {@code PAUSED} 检查点（不触发 Saga）-> {@code resumePaused(runId)} -> {@code COMPLETED}；</li>
 *   <li>模拟进程崩溃遗留 {@code RUNNING} 检查点 -> 新引擎 {@code recoverRunningInstances()} 自动续跑 + {@code listSuspendedInterrupts()} 审批重水化；</li>
 *   <li>{@link JoinPolicy#WAIT_ANY}、{@link JoinPolicy#QUORUM} 与并行扇出中断前排空已完成同级分支；</li>
 *   <li>{@link NodeRetryPolicy} 确定性异常零重试、瞬态异常 ±25% 抖动重试与终态失败 Saga 补偿；</li>
 *   <li>{@link TemplateResourceProvider} SPI 解耦 {@link DefaultResourceRegistry} 与 {@link McpResourceBridge}。</li>
 * </ol>
 */
public final class WorkflowRuntimeBridgeAndRecoveryTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private final List<SuperstepWorkflowEngine> enginesToClose = new ArrayList<>();
    private final List<ScheduledExecutorService> timersToClose = new ArrayList<>();
    private final List<ToolEngineImpl> toolEnginesToClose = new ArrayList<>();

    @After
    public void tearDown() {
        for (SuperstepWorkflowEngine engine : enginesToClose) {
            engine.shutdown();
        }
        enginesToClose.clear();
        for (ToolEngineImpl toolEngine : toolEnginesToClose) {
            toolEngine.close();
        }
        toolEnginesToClose.clear();
        for (ScheduledExecutorService timer : timersToClose) {
            timer.shutdownNow();
        }
        timersToClose.clear();
    }

    private SuperstepWorkflowEngine track(SuperstepWorkflowEngine engine) {
        enginesToClose.add(engine);
        return engine;
    }

    private ScheduledExecutorService trackTimer(ScheduledExecutorService timer) {
        timersToClose.add(timer);
        return timer;
    }

    private ToolEngineImpl trackToolEngine(ToolEngineImpl toolEngine) {
        toolEnginesToClose.add(toolEngine);
        return toolEngine;
    }

    private static AgentClock monotonicClock() {
        AtomicLong now = new AtomicLong(1_700_000_000L);
        return () -> now.addAndGet(10L);
    }

    @Test
    public void workflowRuntimeBridgeIsolatesConcurrentRunsApprovalsAndAllowSession() throws Exception {
        AgentClock clock = monotonicClock();
        ScheduledExecutorService timer = trackTimer(Executors.newSingleThreadScheduledExecutor());
        ToolEngineImpl toolEngine = trackToolEngine(createToolEngine(clock, timer));

        ToolSpec hitlSpec = new ToolSpec(
                "wire_transfer",
                "Execute wire transfer",
                ToolSpec.EMPTY_OBJECT_SCHEMA,
                ToolCategory.EXTERNAL_SERVICE,
                ToolExecutionClass.INTERACTIVE_TURN,
                ToolAnnotations.ACTION_OPEN_WORLD,
                ToolOrigin.BUILTIN_CORE,
                ToolRiskTier.TIER_2_CONSEQUENTIAL_HITL,
                5_000L,
                Set.of(ModelCapability.TOOL_CALLING));

        AtomicInteger toolExecutions = new AtomicInteger(0);
        ToolExecutor wireExecutor = new ToolExecutor() {
            @NonNull
            @Override
            public ToolSpec spec() {
                return hitlSpec;
            }

            @Override
            public void execute(
                    @NonNull ToolInvocationContext context,
                    @NonNull String argumentsJson,
                    @NonNull Consumer<ToolOutcome> callback) {
                int count = toolExecutions.incrementAndGet();
                callback.accept(ToolOutcome.Respond.json("{\"settled\":true,\"seq\":" + count + "}"));
            }
        };
        toolEngine.registerSourceTools("wf.finance", ToolOrigin.BUILTIN_CORE, List.of(wireExecutor));

        ModelRouter router = createRouter(Map.of(), List.of());
        ModelGatewayPort gateway = stubGateway((ep, req, listener) -> {
            listener.onTextDelta("ok");
            listener.onComplete(AgentMessage.FinishReason.STOP, AgentUsage.EMPTY);
        });
        SubAgentRunner subAgentRunner = createSubAgentRunner(router, gateway, toolEngine, clock);
        WorkflowRuntimeBridge bridge = new WorkflowRuntimeBridge(router, gateway, toolEngine, subAgentRunner, clock);

        SuperstepWorkflowEngine engine = track(SuperstepWorkflowEngine.builder()
                .clock(clock)
                .logger(AgentLogger.SILENT)
                .modelInvoker(bridge.modelInvoker())
                .toolInvoker(bridge.toolInvoker())
                .subAgentInvoker(bridge.subAgentInvoker())
                .build());

        WorkflowDefinition graph = WorkflowDefinition.builder("graph.bridge.isolation")
                .addNode("transfer", ctx -> {
                    ToolOutcome outcome = ctx.invokeTool("wire_transfer", "{}");
                    if (outcome instanceof ToolOutcome.Respond respond) {
                        return WorkflowNode.StatePatch.of("result", respond.resultJson());
                    }
                    throw new IllegalStateException("Tool failed: " + outcome);
                })
                .setEntry("transfer")
                .addEdge("transfer", WorkflowDefinition.END)
                .build();

        String runA = engine.start(graph, Map.of("who", "A"));
        String runB = engine.start(graph, Map.of("who", "B"));

        // 等待两条并发工作流各自挂起在 HITL 工具审批队列
        List<PendingApproval> pending = awaitPendingCount(toolEngine, 2, 3_000L);
        Assert.assertEquals(2, pending.size());

        PendingApproval ticketA = findApprovalForRun(pending, runA);
        PendingApproval ticketB = findApprovalForRun(pending, runB);
        Assert.assertNotNull("Run A must carry its real runId on PendingApproval", ticketA);
        Assert.assertNotNull("Run B must carry its real runId on PendingApproval", ticketB);
        Assert.assertEquals("wf:" + runA, ticketA.sessionId());
        Assert.assertEquals("wf:" + runB, ticketB.sessionId());
        Assert.assertNotEquals(ticketA.sessionId(), ticketB.sessionId());

        // 取消 runA 只能撤销 runA 的审批，绝不能误杀并发中的 runB
        engine.cancel(runA, "abort_a");
        WorkflowStateSnapshot snapA = engine.awaitRun(runA, 5_000L);
        Assert.assertEquals(WorkflowRunState.CANCELLED, snapA.state());

        List<PendingApproval> remainingAfterCancelA = awaitPendingExactCount(toolEngine, 1, 3_000L);
        Assert.assertEquals(1, remainingAfterCancelA.size());
        Assert.assertEquals(ticketB.approvalId(), remainingAfterCancelA.get(0).approvalId());

        // 对 runB 批准 ALLOW_SESSION，验证 runB 顺利完成
        Assert.assertTrue(toolEngine.resolveApproval(ApprovalResolution.allowSession(ticketB.approvalId()), null));
        WorkflowStateSnapshot snapB = engine.awaitRun(runB, 5_000L);
        Assert.assertEquals(WorkflowRunState.COMPLETED, snapB.state());
        Assert.assertEquals(1, toolExecutions.get());

        // 启动第三条独立工作流 runC：因 sessionId = "wf:" + runC 与 runB 隔离，绝不能复用 runB 的 ALLOW_SESSION
        String runC = engine.start(graph, Map.of("who", "C"));
        List<PendingApproval> pendingForC = awaitPendingCount(toolEngine, 1, 3_000L);
        PendingApproval ticketC = findApprovalForRun(pendingForC, runC);
        Assert.assertNotNull("Run C must NOT inherit Run B's ALLOW_SESSION cache", ticketC);
        Assert.assertEquals("wf:" + runC, ticketC.sessionId());

        Assert.assertTrue(toolEngine.resolveApproval(ApprovalResolution.allowOnce(ticketC.approvalId()), null));
        WorkflowStateSnapshot snapC = engine.awaitRun(runC, 5_000L);
        Assert.assertEquals(WorkflowRunState.COMPLETED, snapC.state());
        Assert.assertEquals(2, toolExecutions.get());
    }

    @Test
    public void workflowRuntimeBridgeRoutesReasonerSlotAndRedactsSecrets() throws Exception {
        AgentClock clock = monotonicClock();
        ScheduledExecutorService timer = trackTimer(Executors.newSingleThreadScheduledExecutor());
        ToolEngineImpl toolEngine = trackToolEngine(createToolEngine(clock, timer));

        ModelRef chatRef = new ModelRef("provider:chat", "gpt-chat-fast");
        ModelDescriptor chatDesc = new ModelDescriptor(
                chatRef, "Chat", "gpt-chat-fast",
                ModelTransportKind.HTTP_CHAT, ModelTier.BALANCED,
                Set.of(ModelCapability.TEXT_STREAM),
                64_000, 4_096, true);

        ModelRef reasonerRef = new ModelRef("provider:reasoner", "o3-deep-reasoner");
        ModelDescriptor reasonerDesc = new ModelDescriptor(
                reasonerRef, "Reasoner", "o3-deep-reasoner",
                ModelTransportKind.HTTP_CHAT, ModelTier.REASONING,
                Set.of(ModelCapability.TEXT_STREAM, ModelCapability.REASONING),
                128_000, 8_192, true);

        ModelRouter router = createRouter(
                Map.of(
                        ModelCapabilitySlot.DEFAULT_CHAT, chatRef,
                        ModelCapabilitySlot.DEFAULT_REASONER, reasonerRef),
                List.of(chatDesc, reasonerDesc));

        List<String> invokedModels = new CopyOnWriteArrayList<>();
        List<Boolean> reasoningEnabledFlags = new CopyOnWriteArrayList<>();
        ModelGatewayPort gateway = stubGateway((endpoint, request, listener) -> {
            invokedModels.add(endpoint.descriptor().ref().modelId());
            reasoningEnabledFlags.add(request.reasoning().enabled());
            listener.onReasoningDelta("chain with key sk-proj-1234567890abcdef1234567890");
            listener.onTextDelta("answer with token sk-proj-1234567890abcdef1234567890");
            listener.onComplete(AgentMessage.FinishReason.STOP, AgentUsage.EMPTY);
        });

        SubAgentRunner subAgentRunner = createSubAgentRunner(router, gateway, toolEngine, clock);
        WorkflowRuntimeBridge bridge = new WorkflowRuntimeBridge(router, gateway, toolEngine, subAgentRunner, clock);

        SuperstepWorkflowEngine engine = track(SuperstepWorkflowEngine.builder()
                .clock(clock)
                .logger(AgentLogger.SILENT)
                .modelInvoker(bridge.modelInvoker())
                .toolInvoker(bridge.toolInvoker())
                .subAgentInvoker(bridge.subAgentInvoker())
                .build());

        WorkflowDefinition graph = WorkflowDefinition.builder("graph.bridge.model_roles")
                .addNode("plan_deep", ctx -> {
                    WorkflowExecutionContext.ModelInvocationResult res = ctx.invokeModel(
                            WorkflowExecutionContext.ModelInvocationRequest.of(
                                    ModelRole.REASONER, "system", "plan complex task"));
                    return WorkflowNode.StatePatch.builder()
                            .put("reasonerText", res.text())
                            .put("reasonerTrace", res.reasoning())
                            .build();
                })
                .addNode("reply_primary", ctx -> {
                    WorkflowExecutionContext.ModelInvocationResult res = ctx.invokeModel(
                            WorkflowExecutionContext.ModelInvocationRequest.of(
                                    ModelRole.PRIMARY, "system", "summarize"));
                    return WorkflowNode.StatePatch.of("primaryText", res.text());
                })
                .setEntry("plan_deep")
                .addEdge("plan_deep", "reply_primary")
                .addEdge("reply_primary", WorkflowDefinition.END)
                .build();

        String runId = engine.start(graph, Map.of());
        WorkflowStateSnapshot snapshot = engine.awaitRun(runId, 5_000L);

        Assert.assertEquals(WorkflowRunState.COMPLETED, snapshot.state());
        Assert.assertEquals(List.of("o3-deep-reasoner", "gpt-chat-fast"), invokedModels);
        Assert.assertEquals(List.of(Boolean.TRUE, Boolean.FALSE), reasoningEnabledFlags);

        String reasonerText = String.valueOf(snapshot.typedState().get("reasonerText"));
        String reasonerTrace = String.valueOf(snapshot.typedState().get("reasonerTrace"));
        Assert.assertFalse("Model output must redact raw API key", reasonerText.contains("1234567890abcdef"));
        Assert.assertTrue(reasonerText.contains("sk-***REDACTED***"));
        Assert.assertFalse("Model reasoning must redact raw API key", reasonerTrace.contains("1234567890abcdef"));
        Assert.assertTrue(reasonerTrace.contains("sk-***REDACTED***"));
    }

    @Test
    public void externalPausePersistsPausedCheckpointWithoutSagaAndResumesToCompleted() throws Exception {
        Path checkpointDir = temporaryFolder.newFolder("wf_pause").toPath();
        DurableWorkflowCheckpointStore store = DurableWorkflowCheckpointStore.atomicFile(checkpointDir);
        SuperstepWorkflowEngine engine = track(SuperstepWorkflowEngine.builder()
                .checkpointStore(store)
                .clock(monotonicClock())
                .logger(AgentLogger.SILENT)
                .build());

        CountDownLatch step1Entered = new CountDownLatch(1);
        CountDownLatch allowStep1Exit = new CountDownLatch(1);
        AtomicInteger step1Runs = new AtomicInteger(0);
        AtomicInteger step2Runs = new AtomicInteger(0);
        List<String> compensations = Collections.synchronizedList(new ArrayList<>());

        WorkflowDefinition graph = WorkflowDefinition.builder("graph.pause.resume")
                .addNode(
                        "step1",
                        ctx -> {
                            step1Runs.incrementAndGet();
                            step1Entered.countDown();
                            allowStep1Exit.await(3, TimeUnit.SECONDS);
                            return WorkflowNode.StatePatch.of("stage", "after_step1");
                        },
                        NodeRetryPolicy.NO_RETRY,
                        (ctx, patch) -> compensations.add("undo_step1"))
                .addNode("step2", ctx -> {
                    step2Runs.incrementAndGet();
                    return WorkflowNode.StatePatch.of("stage", "after_step2");
                })
                .addNode("step3", ctx -> WorkflowNode.StatePatch.of("done", true))
                .setEntry("step1")
                .addEdge("step1", "step2")
                .addEdge("step2", "step3")
                .addEdge("step3", WorkflowDefinition.END)
                .enableSagaRollback(true)
                .build();

        String runId = engine.start(graph, Map.of("seed", 1L));
        Assert.assertTrue(step1Entered.await(3, TimeUnit.SECONDS));

        engine.pause(runId, "maintenance_pause");
        allowStep1Exit.countDown();

        WorkflowStateSnapshot pausedSnap = engine.awaitRun(runId, 5_000L);
        Assert.assertEquals(WorkflowRunState.PAUSED, pausedSnap.state());
        Assert.assertEquals(1, pausedSnap.superstep());
        Assert.assertEquals(Set.of("step2"), pausedSnap.activeNodeIds());
        Assert.assertEquals("after_step1", pausedSnap.typedState().get("stage"));
        Assert.assertEquals("maintenance_pause", pausedSnap.errorMessage());
        Assert.assertEquals(0, step2Runs.get());
        Assert.assertTrue("Pause must NEVER trigger Saga compensation", compensations.isEmpty());

        // 恢复已暂停的运行实例并验证从 step2 续跑完成
        engine.resumePaused(runId);
        WorkflowStateSnapshot completedSnap = engine.awaitRun(runId, 5_000L);
        Assert.assertEquals(WorkflowRunState.COMPLETED, completedSnap.state());
        Assert.assertEquals(1, step1Runs.get());
        Assert.assertEquals(1, step2Runs.get());
        Assert.assertEquals("after_step2", completedSnap.typedState().get("stage"));
        Assert.assertEquals(Boolean.TRUE, completedSnap.typedState().get("done"));
        Assert.assertTrue(compensations.isEmpty());
    }

    @Test
    public void crashRecoveryResumesRunningCheckpointsAndRehydratesSuspendedInterrupts() throws Exception {
        Path checkpointDir = temporaryFolder.newFolder("wf_crash_recovery").toPath();
        DurableWorkflowCheckpointStore store1 = DurableWorkflowCheckpointStore.atomicFile(checkpointDir);

        AtomicInteger step1Runs = new AtomicInteger(0);
        AtomicInteger step2Runs = new AtomicInteger(0);

        WorkflowDefinition recoveryGraph = WorkflowDefinition.builder("graph.crash.recover")
                .addNode("step1", ctx -> {
                    step1Runs.incrementAndGet();
                    return WorkflowNode.StatePatch.of("step1Done", true);
                })
                .addNode("step2", ctx -> {
                    step2Runs.incrementAndGet();
                    boolean fromStep1 = Boolean.TRUE.equals(ctx.state().get("step1Done"));
                    return WorkflowNode.StatePatch.of("recoveredWithStep1", fromStep1);
                })
                .setEntry("step1")
                .addEdge("step1", "step2")
                .addEdge("step2", WorkflowDefinition.END)
                .build();

        WorkflowDefinition hitlGraph = WorkflowDefinition.builder("graph.crash.hitl")
                .addNode("gate", ctx -> {
                    Object answer = ctx.interrupt("Confirm recovery gate?");
                    return WorkflowNode.StatePatch.of("gateAnswer", String.valueOf(answer));
                })
                .setEntry("gate")
                .addEdge("gate", WorkflowDefinition.END)
                .build();

        // 1. 模拟进程崩溃前遗留的一条 RUNNING 检查点（step1 已提交，step2 待执行）
        String crashedRunId = "wfr_crashed_001";
        WorkflowCheckpoint crashedCheckpoint = new WorkflowCheckpoint(
                crashedRunId,
                recoveryGraph.graphId(),
                1,
                WorkflowRunState.RUNNING,
                Set.of("step2"),
                Map.of("step1Done", true),
                null,
                Map.of("step1", WorkflowNodeState.SUCCEEDED, "step2", WorkflowNodeState.PENDING),
                List.of(),
                null,
                1_700_000_100L);
        store1.save(crashedCheckpoint);

        // 2. 同时在旧引擎上挂起一条 SUSPENDED_FOR_INPUT 工作流，随后关闭旧引擎模拟进程重启
        SuperstepWorkflowEngine engine1 = track(SuperstepWorkflowEngine.builder()
                .checkpointStore(store1)
                .clock(monotonicClock())
                .logger(AgentLogger.SILENT)
                .build());
        String suspendedRunId = engine1.start(hitlGraph, Map.of());
        WorkflowStateSnapshot suspendedSnap = engine1.awaitRun(suspendedRunId, 5_000L);
        Assert.assertEquals(WorkflowRunState.SUSPENDED_FOR_INPUT, suspendedSnap.state());
        engine1.shutdown();

        // 3. 新进程启动：构造全新引擎挂载同一磁盘目录并注册状态图
        DurableWorkflowCheckpointStore store2 = DurableWorkflowCheckpointStore.atomicFile(checkpointDir);
        SuperstepWorkflowEngine engine2 = track(SuperstepWorkflowEngine.builder()
                .checkpointStore(store2)
                .clock(monotonicClock())
                .logger(AgentLogger.SILENT)
                .build());
        engine2.registerGraph(recoveryGraph);
        engine2.registerGraph(hitlGraph);

        // 验证重水化接口可发现重启前持久化的 SUSPENDED_FOR_INPUT 审批票据
        List<PendingApproval> rehydrated = engine2.listSuspendedInterrupts();
        Assert.assertEquals(1, rehydrated.size());
        PendingApproval rehydratedTicket = rehydrated.get(0);
        Assert.assertEquals(suspendedRunId, rehydratedTicket.sessionId());
        Assert.assertEquals(suspendedSnap.pendingInterrupt().interruptId(), rehydratedTicket.approvalId());

        // 执行崩溃恢复扫描：仅恢复 RUNNING 实例，绝不误触 SUSPENDED_FOR_INPUT 实例
        List<String> recoveredIds = engine2.recoverRunningInstances();
        Assert.assertEquals(List.of(crashedRunId), recoveredIds);

        WorkflowStateSnapshot recoveredSnap = engine2.awaitRun(crashedRunId, 5_000L);
        Assert.assertEquals(WorkflowRunState.COMPLETED, recoveredSnap.state());
        Assert.assertEquals(0, step1Runs.get());
        Assert.assertEquals(1, step2Runs.get());
        Assert.assertEquals(Boolean.TRUE, recoveredSnap.typedState().get("recoveredWithStep1"));

        // 通过重水化得到的票据恢复挂起工作流
        engine2.resume(suspendedRunId, new WorkflowCommand.Resume(rehydratedTicket.approvalId(), "APPROVED"));
        WorkflowStateSnapshot resumedHitl = engine2.awaitRun(suspendedRunId, 5_000L);
        Assert.assertEquals(WorkflowRunState.COMPLETED, resumedHitl.state());
        Assert.assertEquals("APPROVED", resumedHitl.typedState().get("gateAnswer"));
    }

    @Test
    public void parallelForkWaitAnyAndQuorumJoinPoliciesSucceed() throws Exception {
        SuperstepWorkflowEngine engine = track(SuperstepWorkflowEngine.builder()
                .clock(monotonicClock())
                .logger(AgentLogger.SILENT)
                .build());

        // WAIT_ANY: fast 立即返回，slow 阻塞等待取消
        AtomicBoolean slowCancelled = new AtomicBoolean(false);
        WorkflowDefinition waitAnyGraph = WorkflowDefinition.builder("graph.fork.wait_any")
                .addNode("start", ctx -> WorkflowNode.StatePatch.of("started", true))
                .addNode("fast", ctx -> WorkflowNode.StatePatch.of("winner", "fast_branch"))
                .addNode("slow", ctx -> {
                    try {
                        Thread.sleep(5_000L);
                    } catch (InterruptedException ex) {
                        slowCancelled.set(true);
                        Thread.currentThread().interrupt();
                    }
                    return WorkflowNode.StatePatch.of("winner", "slow_branch");
                })
                .addNode("join", ctx -> WorkflowNode.StatePatch.of("joinedWinner", ctx.state().get("winner")))
                .setEntry("start")
                .addParallelFork("start", List.of("fast", "slow"), "join", JoinPolicy.WAIT_ANY)
                .addEdge("join", WorkflowDefinition.END)
                .build();

        String waitAnyRun = engine.start(waitAnyGraph, Map.of());
        WorkflowStateSnapshot waitAnySnap = engine.awaitRun(waitAnyRun, 5_000L);
        Assert.assertEquals(WorkflowRunState.COMPLETED, waitAnySnap.state());
        Assert.assertEquals("fast_branch", waitAnySnap.typedState().get("joinedWinner"));

        // QUORUM(2/3): 两个分支成功、一个分支失败仍满足法定人数成功推进
        WorkflowDefinition quorumGraph = WorkflowDefinition.builder("graph.fork.quorum")
                .addNode("start", ctx -> WorkflowNode.StatePatch.of("votes", List.of()))
                .addNode("voter_1", ctx -> WorkflowNode.StatePatch.of("votes", List.of("vote_1")))
                .addNode("voter_2", ctx -> WorkflowNode.StatePatch.of("votes", List.of("vote_2")))
                .addNode("voter_3", ctx -> {
                    throw new IllegalStateException("voter_3 unavailable");
                })
                .addNode("tally", ctx -> {
                    @SuppressWarnings("unchecked")
                    List<Object> votes = (List<Object>) ctx.state().get("votes");
                    return WorkflowNode.StatePatch.of("voteCount", (long) votes.size());
                })
                .setEntry("start")
                .addParallelFork("start", List.of("voter_1", "voter_2", "voter_3"), "tally", JoinPolicy.QUORUM, 2)
                .addEdge("tally", WorkflowDefinition.END)
                .setReducer("votes", StateReducer.listAppend())
                .build();

        String quorumRun = engine.start(quorumGraph, Map.of());
        WorkflowStateSnapshot quorumSnap = engine.awaitRun(quorumRun, 5_000L);
        Assert.assertEquals(WorkflowRunState.COMPLETED, quorumSnap.state());
        Assert.assertEquals(Long.valueOf(2L), quorumSnap.typedState().get("voteCount"));
        Assert.assertEquals(List.of("vote_1", "vote_2"), quorumSnap.typedState().get("votes"));
    }

    @Test
    public void parallelForkInterruptDrainsCompletedSiblingBeforeSuspending() throws Exception {
        DurableWorkflowCheckpointStore store = DurableWorkflowCheckpointStore.inMemory();
        SuperstepWorkflowEngine engine = track(SuperstepWorkflowEngine.builder()
                .checkpointStore(store)
                .clock(monotonicClock())
                .logger(AgentLogger.SILENT)
                .build());

        CountDownLatch fastCompleted = new CountDownLatch(1);
        AtomicInteger fastExecutions = new AtomicInteger(0);

        WorkflowDefinition graph = WorkflowDefinition.builder("graph.fork.interrupt_drain")
                .addNode("prepare", ctx -> WorkflowNode.StatePatch.of("ready", true))
                .addNode(
                        "fast_ok",
                        ctx -> {
                            int n = fastExecutions.incrementAndGet();
                            fastCompleted.countDown();
                            return WorkflowNode.StatePatch.of("fastVal", "ok_" + n);
                        },
                        NodeRetryPolicy.NO_RETRY,
                        (ctx, patch) -> {
                        })
                .addNode("slow_interrupt", ctx -> {
                    fastCompleted.await(3, TimeUnit.SECONDS);
                    // 给 fast_ok 线程一个极短窗口完成投递到 completionQueue，确保测试覆盖排空路径
                    Thread.sleep(30L);
                    Object approved = ctx.interrupt("Approve slow branch?");
                    return WorkflowNode.StatePatch.of("slowVal", String.valueOf(approved));
                })
                .addNode("join", ctx -> WorkflowNode.StatePatch.of(
                        "merged", ctx.state().get("fastVal") + "+" + ctx.state().get("slowVal")))
                .setEntry("prepare")
                .addParallelFork("prepare", List.of("fast_ok", "slow_interrupt"), "join", JoinPolicy.WAIT_ALL)
                .addEdge("join", WorkflowDefinition.END)
                .enableSagaRollback(true)
                .build();

        String runId = engine.start(graph, Map.of());
        WorkflowStateSnapshot suspended = engine.awaitRun(runId, 5_000L);
        Assert.assertEquals(WorkflowRunState.SUSPENDED_FOR_INPUT, suspended.state());
        Assert.assertNotNull(suspended.pendingInterrupt());

        WorkflowCheckpoint persisted = store.loadLatest(runId);
        Assert.assertNotNull(persisted);
        Assert.assertNotNull(persisted.parallelForkState());
        Assert.assertTrue("Completed sibling patch must be captured before suspend",
                persisted.parallelForkState().completedBranchPatches().containsKey("fast_ok"));
        Assert.assertEquals(1, persisted.compensationStack().size());
        Assert.assertEquals("fast_ok", persisted.compensationStack().get(0).nodeId());

        engine.resume(runId, new WorkflowCommand.Resume(suspended.pendingInterrupt().interruptId(), "YES"));
        WorkflowStateSnapshot completed = engine.awaitRun(runId, 5_000L);
        Assert.assertEquals(WorkflowRunState.COMPLETED, completed.state());
        Assert.assertEquals("Completed sibling must NOT re-execute on resume", 1, fastExecutions.get());
        Assert.assertEquals("ok_1+YES", completed.typedState().get("merged"));
    }

    @Test
    public void retryPolicySkipsDeterministicErrorsRetriesTransientWithJitterAndRunsSagaOnFailure() throws Exception {
        // 1. 验证 ±25% 抖动计算边界
        NodeRetryPolicy jitterPolicy = NodeRetryPolicy.of(4, 100L, 2.0, 2_000L);
        Assert.assertEquals(75L, jitterPolicy.computeJitteredBackoffMs(1, 0.0));
        Assert.assertEquals(100L, jitterPolicy.computeJitteredBackoffMs(1, 0.5));
        Assert.assertEquals(125L, jitterPolicy.computeJitteredBackoffMs(1, 1.0));
        Assert.assertEquals(150L, jitterPolicy.computeJitteredBackoffMs(2, 0.0));
        Assert.assertEquals(250L, jitterPolicy.computeJitteredBackoffMs(2, 1.0));
        Assert.assertFalse(jitterPolicy.isRetryable(new IllegalArgumentException("bad arg")));
        Assert.assertFalse(jitterPolicy.isRetryable(new NullPointerException("npe")));
        Assert.assertFalse(jitterPolicy.isRetryable(new SecurityException("denied")));
        Assert.assertFalse(jitterPolicy.isRetryable(new UnsupportedOperationException("unsupported")));
        Assert.assertTrue(jitterPolicy.isRetryable(new IllegalStateException("transient io")));

        SuperstepWorkflowEngine engine = track(SuperstepWorkflowEngine.builder()
                .clock(monotonicClock())
                .logger(AgentLogger.SILENT)
                .build());

        // 2. 确定性 IllegalArgumentException 立即失败不重试，并触发 Saga 逆序补偿
        AtomicInteger deterministicAttempts = new AtomicInteger(0);
        List<String> sagaLog = Collections.synchronizedList(new ArrayList<>());
        List<WorkflowRunEvent> deterministicEvents = new CopyOnWriteArrayList<>();

        WorkflowDefinition deterministicFailGraph = WorkflowDefinition.builder("graph.retry.deterministic")
                .addNode(
                        "reserve",
                        ctx -> WorkflowNode.StatePatch.of("reservation", "R-1"),
                        NodeRetryPolicy.NO_RETRY,
                        (ctx, patch) -> sagaLog.add("release:" + patch.get("reservation")))
                .addNode(
                        "validate_input",
                        ctx -> {
                            deterministicAttempts.incrementAndGet();
                            throw new IllegalArgumentException("invalid payload schema");
                        },
                        NodeRetryPolicy.of(4, 20L, 2.0, 2_000L))
                .setEntry("reserve")
                .addEdge("reserve", "validate_input")
                .addEdge("validate_input", WorkflowDefinition.END)
                .enableSagaRollback(true)
                .build();

        engine.subscribeRunEvents(null, deterministicEvents::add);
        String detRunId = engine.start(deterministicFailGraph, Map.of());
        WorkflowStateSnapshot detSnap = engine.awaitRun(detRunId, 5_000L);

        Assert.assertEquals(WorkflowRunState.COMPENSATED, detSnap.state());
        Assert.assertEquals("Deterministic IllegalArgumentException must NOT be retried",
                1, deterministicAttempts.get());
        Assert.assertEquals(List.of("release:R-1"), sagaLog);
        long retryWaits = deterministicEvents.stream()
                .filter(e -> e instanceof WorkflowRunEvent.NodeStateChanged nsc
                        && detRunId.equals(nsc.runId())
                        && nsc.newState() == WorkflowNodeState.RETRY_WAIT)
                .count();
        Assert.assertEquals(0L, retryWaits);

        // 3. 瞬态 IllegalStateException 按策略抖动重试并最终成功
        AtomicInteger transientAttempts = new AtomicInteger(0);
        List<WorkflowRunEvent> transientEvents = new CopyOnWriteArrayList<>();
        WorkflowDefinition transientGraph = WorkflowDefinition.builder("graph.retry.transient")
                .addNode(
                        "flaky_rpc",
                        ctx -> {
                            int n = transientAttempts.incrementAndGet();
                            if (n < 3) {
                                throw new IllegalStateException("503 service unavailable");
                            }
                            return WorkflowNode.StatePatch.of("attempts", (long) n);
                        },
                        NodeRetryPolicy.of(4, 20L, 2.0, 2_000L))
                .setEntry("flaky_rpc")
                .addEdge("flaky_rpc", WorkflowDefinition.END)
                .build();

        engine.subscribeRunEvents(null, transientEvents::add);
        String transRunId = engine.start(transientGraph, Map.of());
        WorkflowStateSnapshot transSnap = engine.awaitRun(transRunId, 5_000L);

        Assert.assertEquals(WorkflowRunState.COMPLETED, transSnap.state());
        Assert.assertEquals(3, transientAttempts.get());
        long transRetryWaits = transientEvents.stream()
                .filter(e -> e instanceof WorkflowRunEvent.NodeStateChanged nsc
                        && transRunId.equals(nsc.runId())
                        && nsc.newState() == WorkflowNodeState.RETRY_WAIT)
                .count();
        Assert.assertEquals(2L, transRetryWaits);
    }

    @Test
    public void templateResourceProviderDecouplesDefaultResourceRegistryFromMcpBridge() throws Exception {
        DefaultResourceRegistry registry = new DefaultResourceRegistry();

        // 自定义非 MCP 的 TemplateResourceProvider 实现也能被 DefaultResourceRegistry 完整支持
        McpResourceTemplate customTemplate = new McpResourceTemplate(
                "notes://{folder}/{id}", "Notes", "Custom notes template", "text/plain");
        TemplateResourceProvider customProvider = new TemplateResourceProvider() {
            @Override
            public boolean canHandle(@NonNull String uri) {
                return uri.startsWith("notes://");
            }

            @Nullable
            @Override
            public String expandTemplate(@NonNull String uriTemplate, @NonNull Map<String, String> variables) {
                return "notes://" + variables.get("folder") + "/" + variables.get("id");
            }

            @NonNull
            @Override
            public List<McpResourceTemplate> listResourceTemplates() {
                return List.of(customTemplate);
            }

            @NonNull
            @Override
            public List<ResourceDescriptor> listResources() {
                return List.of();
            }

            @Override
            public void read(@NonNull String uri, @NonNull ResourceCallback callback) {
                callback.onResult(List.of(new ContentPart.Text("custom:" + uri)));
            }
        };

        registry.register(customProvider);
        Assert.assertEquals(1, registry.listTemplates().size());
        Assert.assertEquals("notes://{folder}/{id}", registry.listAll().get(0).uri());

        CompletableFuture<String> contentFuture = new CompletableFuture<>();
        registry.read("notes://work/42", new ResourceProvider.ResourceCallback() {
            @Override
            public void onResult(@NonNull List<ContentPart> parts) {
                contentFuture.complete(((ContentPart.Text) parts.get(0)).text());
            }

            @Override
            public void onError(@NonNull String reason) {
                contentFuture.completeExceptionally(new AssertionError(reason));
            }
        });
        Assert.assertEquals("custom:notes://work/42", contentFuture.get(2, TimeUnit.SECONDS));

        // 同时验证 McpResourceBridge 实现 TemplateResourceProvider 且支持 expandTemplate
        McpResourceBridge mcpBridge = new McpResourceBridge("srv-1", monotonicClock(), AgentLogger.SILENT);
        Assert.assertTrue(mcpBridge instanceof TemplateResourceProvider);
        mcpBridge.syncCatalog(
                List.of(),
                List.of(new McpResourceTemplate("docs://{+path}", "Docs", "Docs", "text/markdown")),
                false,
                new McpResourceBridge.RemoteResourceClient() {
                    @NonNull
                    @Override
                    public CompletableFuture<List<ContentPart>> readResource(@NonNull String uri) {
                        return CompletableFuture.completedFuture(List.of(new ContentPart.Text("doc:" + uri)));
                    }

                    @NonNull
                    @Override
                    public CompletableFuture<Void> subscribeResource(@NonNull String uri) {
                        return CompletableFuture.completedFuture(null);
                    }

                    @NonNull
                    @Override
                    public CompletableFuture<Void> unsubscribeResource(@NonNull String uri) {
                        return CompletableFuture.completedFuture(null);
                    }
                });
        Assert.assertEquals("docs://guide/intro.md",
                mcpBridge.expandTemplate("docs://{+path}", Map.of("path", "guide/intro.md")));
    }

    // -------------------------------------------------------------------------
    // Test helpers
    // -------------------------------------------------------------------------

    @NonNull
    private static ToolEngineImpl createToolEngine(
            @NonNull AgentClock clock,
            @NonNull ScheduledExecutorService timer) {
        return new ToolEngineImpl(
                new DefaultToolRegistry(),
                new ToolNamespaceResolver(),
                new ToolCircuitBreaker(clock),
                new ToolRateLimiter(clock),
                new HitlPolicyEngine(clock, timer),
                new ToolBatchScheduler(Runnable::run),
                new GuardrailChain(),
                new InMemoryArtifactSpillStore(),
                new DefaultAgentEventBus(AgentLogger.SILENT),
                clock,
                AgentLogger.SILENT,
                Runnable::run,
                timer,
                ToolEngineImpl.Config.defaults());
    }

    @NonNull
    private static ModelRouter createRouter(
            @NonNull Map<ModelCapabilitySlot, ModelRef> defaults,
            @NonNull List<ModelDescriptor> descriptors) {
        ModelPoolPort pool = new ModelPoolPort() {
            @NonNull
            @Override
            public List<ModelDescriptor> listModels() {
                return descriptors;
            }

            @NonNull
            @Override
            public Map<ModelCapabilitySlot, ModelRef> globalDefaults() {
                return defaults;
            }

            @NonNull
            @Override
            public Map<String, ModelRef> perAgentBindings() {
                return Map.of();
            }

            @Nullable
            @Override
            public ResolvedModelEndpoint resolveEndpoint(@NonNull ModelRef ref) {
                for (ModelDescriptor d : descriptors) {
                    if (d.ref().equals(ref)) {
                        return new ResolvedModelEndpoint(d, "https://example.test", "test-key", "openai", null);
                    }
                }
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
        return new ModelRouter(pool, new EndpointCircuitBreaker(monotonicClock()));
    }

    @FunctionalInterface
    private interface StreamChatHandler {
        void handle(
                @NonNull ResolvedModelEndpoint endpoint,
                @NonNull ModelGatewayPort.ChatRequest request,
                @NonNull ModelGatewayPort.ChatListener listener);
    }

    @NonNull
    private static ModelGatewayPort stubGateway(@NonNull StreamChatHandler handler) {
        return new ModelGatewayPort() {
            @NonNull
            @Override
            public AgentSubscription streamChat(
                    @NonNull ResolvedModelEndpoint endpoint,
                    @NonNull ChatRequest request,
                    @NonNull ChatListener listener) {
                handler.handle(endpoint, request, listener);
                return AgentSubscription.NO_OP;
            }

            @NonNull
            @Override
            public RealtimeChannel openRealtime(
                    @NonNull ResolvedModelEndpoint endpoint,
                    @NonNull RealtimeOpenRequest request,
                    @NonNull RealtimeListener listener) {
                throw new UnsupportedOperationException("Realtime not used in workflow bridge test");
            }
        };
    }

    @NonNull
    private static SubAgentRunner createSubAgentRunner(
            @NonNull ModelRouter router,
            @NonNull ModelGatewayPort gateway,
            @NonNull ToolEngineImpl toolEngine,
            @NonNull AgentClock clock) {
        ContextPort noopContext = new ContextPort() {
            @NonNull
            @Override
            public AssembledPrompt assemble(@NonNull AssemblyRequest request) {
                throw new UnsupportedOperationException("Not used");
            }

            @NonNull
            @Override
            public AssembledPrompt forkForSubAgent(@NonNull SubAgentForkRequest request) {
                throw new UnsupportedOperationException("Not used");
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
        return new SubAgentRunner(
                noopContext,
                toolEngine,
                gateway,
                router,
                new DefaultAgentRegistry(),
                clock,
                AgentLogger.SILENT,
                GuardrailEvaluator.PASS_THROUGH,
                null,
                HostPersonaOverride.NONE,
                Runnable::run);
    }

    @NonNull
    private static List<PendingApproval> awaitPendingCount(
            @NonNull ToolEngineImpl toolEngine,
            int expectedCount,
            long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            List<PendingApproval> list = toolEngine.listPendingApprovals();
            if (list.size() >= expectedCount) {
                return list;
            }
            Thread.sleep(15L);
        }
        return toolEngine.listPendingApprovals();
    }

    @NonNull
    private static List<PendingApproval> awaitPendingExactCount(
            @NonNull ToolEngineImpl toolEngine,
            int expectedCount,
            long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            List<PendingApproval> list = toolEngine.listPendingApprovals();
            if (list.size() == expectedCount) {
                return list;
            }
            Thread.sleep(15L);
        }
        return toolEngine.listPendingApprovals();
    }

    @Nullable
    private static PendingApproval findApprovalForRun(
            @NonNull List<PendingApproval> approvals,
            @NonNull String runId) {
        for (PendingApproval approval : approvals) {
            if (runId.equals(approval.runId())) {
                return approval;
            }
        }
        return null;
    }
}
