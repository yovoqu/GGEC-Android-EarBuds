package com.yovo.biz_agent.internal.kernel.core;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.internal.kernel.security.SecretRedactor;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentEventBus;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.AgentRegistry;
import com.yovo.biz_agent.internal.port.AgentSessionRecord;
import com.yovo.biz_agent.internal.port.ContextPort;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.internal.port.ModelRoutingPort;
import com.yovo.biz_agent.internal.port.PolicyPort;
import com.yovo.biz_agent.internal.port.SessionStore;
import com.yovo.biz_agent.internal.port.SubAgentPort;
import com.yovo.biz_agent.internal.port.ToolPort;
import com.yovo.biz_agent.model.agent.HostPersonaOverride;
import com.yovo.biz_agent.model.context.AssembledPrompt;
import com.yovo.biz_agent.model.context.CompactionCheckpoint;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.run.AgentRunState;
import com.yovo.biz_agent.model.run.RunBudget;
import com.yovo.biz_agent.model.run.RunEvent;
import com.yovo.biz_agent.model.run.RunRequest;
import com.yovo.biz_agent.model.run.RunResult;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentSessionSummary;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.telemetry.EventEnvelope;
import com.yovo.biz_agent.model.telemetry.TopicId;
import com.yovo.biz_agent.spi.SubAgentSpec;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * 隔离上下文 Sub-Agent 执行器（实现 {@link SubAgentPort}）：
 * <ul>
 *   <li>经 {@link ContextPort#forkForSubAgent} 构造隔离上下文，杜绝子任务工具中间轨迹污染父会话；</li>
 *   <li>派生绑定父节点的子 {@link CancellationScope} 与受控子预算（经 {@link BudgetGovernor#deriveChildBudget}）；</li>
 *   <li>通过显式跨线程深度参数严格限制最大嵌套深度 {@code maxSubAgentDepth}（默认 3），杜绝跨线程池无限递归派发；</li>
 *   <li>注入真实运行期标志与 {@link PolicyPort}，并将子任务关键 {@link RunEvent} 转发至父槽位或 {@link AgentEventBus}；</li>
 *   <li>将子 {@link ReasoningLoop.ApprovalBridge} 注册到 {@link ApprovalBridgeRegistrar}（{@link RunCoordinator}），
 *       确保子代理 HITL 审批可被路由与终态唤醒而不死锁。</li>
 * </ul>
 */
public final class SubAgentRunner implements SubAgentPort {

    public static final int DEFAULT_MAX_SUB_AGENT_DEPTH = 3;

    /** 可选的子代理 {@link ReasoningLoop.ApprovalBridge} 注册器（由 {@link RunCoordinator} 实现）。 */
    public interface ApprovalBridgeRegistrar {
        void register(@NonNull String childRunId, @NonNull ReasoningLoop.ApprovalBridge bridge);

        void unregister(@NonNull String childRunId);
    }

    private final ContextPort contextPort;
    private final ToolPort toolPort;
    private final ModelGatewayPort modelGateway;
    private final ModelRoutingPort modelRouter;
    private final AgentRegistry agentRegistry;
    private final AgentClock clock;
    private final AgentLogger logger;
    private final GuardrailEvaluator guardrailEvaluator;
    @Nullable
    private final ReasonerEscalator reasonerEscalator;
    private final HostPersonaOverride hostPersona;
    private final Executor executor;
    private final int maxSubAgentDepth;
    private final Supplier<ReasoningLoop.RuntimeFlags> runtimeFlagsSupplier;
    @Nullable
    private final PolicyPort policyPort;
    @Nullable
    private final AgentEventBus eventBus;
    @Nullable
    private volatile ApprovalBridgeRegistrar approvalBridgeRegistrar;

    public SubAgentRunner(
            @NonNull ContextPort contextPort,
            @NonNull ToolPort toolPort,
            @NonNull ModelGatewayPort modelGateway,
            @NonNull ModelRoutingPort modelRouter,
            @NonNull AgentRegistry agentRegistry,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @NonNull GuardrailEvaluator guardrailEvaluator,
            @Nullable ReasonerEscalator reasonerEscalator,
            @NonNull HostPersonaOverride hostPersona,
            @NonNull Executor executor) {
        this(contextPort, toolPort, modelGateway, modelRouter, agentRegistry, clock, logger,
                guardrailEvaluator, reasonerEscalator, hostPersona, executor, DEFAULT_MAX_SUB_AGENT_DEPTH,
                () -> ReasoningLoop.RuntimeFlags.ALL_ONLINE, null, null);
    }

    public SubAgentRunner(
            @NonNull ContextPort contextPort,
            @NonNull ToolPort toolPort,
            @NonNull ModelGatewayPort modelGateway,
            @NonNull ModelRoutingPort modelRouter,
            @NonNull AgentRegistry agentRegistry,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @NonNull GuardrailEvaluator guardrailEvaluator,
            @Nullable ReasonerEscalator reasonerEscalator,
            @NonNull HostPersonaOverride hostPersona,
            @NonNull Executor executor,
            int maxSubAgentDepth) {
        this(contextPort, toolPort, modelGateway, modelRouter, agentRegistry, clock, logger,
                guardrailEvaluator, reasonerEscalator, hostPersona, executor, maxSubAgentDepth,
                () -> ReasoningLoop.RuntimeFlags.ALL_ONLINE, null, null);
    }

    public SubAgentRunner(
            @NonNull ContextPort contextPort,
            @NonNull ToolPort toolPort,
            @NonNull ModelGatewayPort modelGateway,
            @NonNull ModelRoutingPort modelRouter,
            @NonNull AgentRegistry agentRegistry,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @NonNull GuardrailEvaluator guardrailEvaluator,
            @Nullable ReasonerEscalator reasonerEscalator,
            @NonNull HostPersonaOverride hostPersona,
            @NonNull Executor executor,
            int maxSubAgentDepth,
            @NonNull Supplier<ReasoningLoop.RuntimeFlags> runtimeFlagsSupplier,
            @Nullable PolicyPort policyPort,
            @Nullable AgentEventBus eventBus) {
        this.contextPort = Objects.requireNonNull(contextPort, "contextPort");
        this.toolPort = Objects.requireNonNull(toolPort, "toolPort");
        this.modelGateway = Objects.requireNonNull(modelGateway, "modelGateway");
        this.modelRouter = Objects.requireNonNull(modelRouter, "modelRouter");
        this.agentRegistry = Objects.requireNonNull(agentRegistry, "agentRegistry");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.guardrailEvaluator = Objects.requireNonNull(guardrailEvaluator, "guardrailEvaluator");
        this.reasonerEscalator = reasonerEscalator;
        this.hostPersona = Objects.requireNonNull(hostPersona, "hostPersona");
        this.executor = Objects.requireNonNull(executor, "executor");
        this.maxSubAgentDepth = Math.max(1, maxSubAgentDepth);
        this.runtimeFlagsSupplier = Objects.requireNonNull(runtimeFlagsSupplier, "runtimeFlagsSupplier");
        this.policyPort = policyPort;
        this.eventBus = eventBus;
    }

    /** 挂载 {@link ApprovalBridgeRegistrar}（通常为 {@link RunCoordinator}），保障子代理 HITL 审批可被正确路由。 */
    public void setApprovalBridgeRegistrar(@Nullable ApprovalBridgeRegistrar registrar) {
        this.approvalBridgeRegistrar = registrar;
    }

    @NonNull
    @Override
    public CompletableFuture<SubAgentResult> delegate(
            @NonNull String parentRunId,
            @Nullable CancellationNode parentScope,
            @NonNull SubAgentSpec spec,
            @NonNull String taskBrief,
            @Nullable String sharedExcerpt) {
        return delegate(parentRunId, parentScope, null, spec, taskBrief, sharedExcerpt, 0, null);
    }

    @NonNull
    @Override
    public CompletableFuture<SubAgentResult> delegate(
            @NonNull String parentRunId,
            @Nullable CancellationNode parentScope,
            @NonNull SubAgentSpec spec,
            @NonNull String taskBrief,
            @Nullable String sharedExcerpt,
            int depth) {
        return delegate(parentRunId, parentScope, null, spec, taskBrief, sharedExcerpt, depth, null);
    }

    /** 带父级 {@link BudgetGovernor} 的子代理派发入口，确保子预算严格受限于父剩余预算。 */
    @NonNull
    public CompletableFuture<SubAgentResult> delegate(
            @NonNull String parentRunId,
            @Nullable CancellationNode parentScope,
            @Nullable BudgetGovernor parentBudget,
            @NonNull SubAgentSpec spec,
            @NonNull String taskBrief,
            @Nullable String sharedExcerpt) {
        return delegate(parentRunId, parentScope, parentBudget, spec, taskBrief, sharedExcerpt, 0, null);
    }

    /** 带父级预算与显式跨线程嵌套深度的子代理派发入口。 */
    @NonNull
    public CompletableFuture<SubAgentResult> delegate(
            @NonNull String parentRunId,
            @Nullable CancellationNode parentScope,
            @Nullable BudgetGovernor parentBudget,
            @NonNull SubAgentSpec spec,
            @NonNull String taskBrief,
            @Nullable String sharedExcerpt,
            int depth) {
        return delegate(parentRunId, parentScope, parentBudget, spec, taskBrief, sharedExcerpt, depth, null);
    }

    /** 完整子代理派发入口：显式跨线程深度守卫 + 父预算钳制 + 子事件转发。 */
    @NonNull
    public CompletableFuture<SubAgentResult> delegate(
            @NonNull String parentRunId,
            @Nullable CancellationNode parentScope,
            @Nullable BudgetGovernor parentBudget,
            @NonNull SubAgentSpec spec,
            @NonNull String taskBrief,
            @Nullable String sharedExcerpt,
            int depth,
            @Nullable ReasoningLoop.RunSink parentSink) {
        Objects.requireNonNull(parentRunId, "parentRunId");
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(taskBrief, "taskBrief");

        int nextDepth = Math.max(0, depth) + 1;
        String childRunId = "subrun_" + UUID.randomUUID().toString().replace("-", "");
        if (nextDepth > maxSubAgentDepth) {
            AgentError err = AgentError.of(
                    AgentError.Kind.BUDGET_EXCEEDED,
                    "Sub-agent max nesting depth exceeded: depth=" + nextDepth + " > max=" + maxSubAgentDepth);
            return CompletableFuture.completedFuture(new SubAgentResult(
                    childRunId,
                    spec.subAgentId(),
                    spec.targetAgentId(),
                    AgentRunState.FAILED,
                    "",
                    AgentUsage.EMPTY,
                    err,
                    0L));
        }

        String childSessionId = "subsession_" + parentRunId + "_" + spec.subAgentId()
                + "_" + UUID.randomUUID().toString().substring(0, 8);
        String effectiveExcerpt = spec.inheritSharedContextExcerpt() ? sharedExcerpt : null;
        BudgetGovernor effectiveParentBudget = parentBudget != null
                ? parentBudget
                : new BudgetGovernor(RunBudget.DEFAULT, clock);
        RunBudget childBudget = effectiveParentBudget.deriveChildBudget(spec.budgetOverride());

        final CancellationScope childScope;
        final AgentSubscription parentBridgeSub;
        if (parentScope instanceof CancellationScope cs) {
            childScope = cs.createChild("subagent:" + spec.subAgentId() + ":" + childRunId);
            parentBridgeSub = AgentSubscription.NO_OP;
        } else {
            childScope = CancellationScope.root("subagent:" + spec.subAgentId() + ":" + childRunId);
            if (parentScope != null) {
                parentBridgeSub = parentScope.registerCancelable(
                        () -> childScope.cancel(parentScope.cancellationReason()));
            } else {
                parentBridgeSub = AgentSubscription.NO_OP;
            }
        }

        if (childScope.isCancelled()) {
            parentBridgeSub.cancel();
            childScope.close();
            return CompletableFuture.completedFuture(new SubAgentResult(
                    childRunId,
                    spec.subAgentId(),
                    spec.targetAgentId(),
                    AgentRunState.CANCELLED,
                    "",
                    AgentUsage.EMPTY,
                    null,
                    0L));
        }

        CompletableFuture<SubAgentResult> resultFuture = new CompletableFuture<>();
        long startedAtMs = clock.nowMs();
        ReasoningLoop.RunSink childSink = buildForwardingSink(parentRunId, childSessionId, spec.targetAgentId(), parentSink);

        executor.execute(() -> {
            EphemeralSessionStore isolatedStore = new EphemeralSessionStore();
            ForkedContextPortAdapter forkedContext = new ForkedContextPortAdapter(
                    contextPort, childSessionId, taskBrief, effectiveExcerpt);
            ReasoningLoop childLoop = new ReasoningLoop(
                    forkedContext,
                    toolPort,
                    modelGateway,
                    modelRouter,
                    agentRegistry,
                    isolatedStore,
                    this,
                    clock,
                    logger,
                    guardrailEvaluator,
                    reasonerEscalator,
                    hostPersona,
                    runtimeFlagsSupplier,
                    SecretRedactor::redact,
                    policyPort,
                    null);

            ReasoningLoop.ApprovalBridge approvalBridge = new ReasoningLoop.ApprovalBridge(toolPort);
            ApprovalBridgeRegistrar registrar = this.approvalBridgeRegistrar;
            if (registrar != null) {
                registrar.register(childRunId, approvalBridge);
            }
            RunRequest childRequest = RunRequest.ofText(
                    childSessionId,
                    spec.targetAgentId(),
                    taskBrief,
                    childBudget,
                    clock.nowMs());

            SubAgentResult outcome;
            try {
                RunResult runResult = childLoop.execute(
                        childRunId,
                        childRequest,
                        childScope,
                        approvalBridge,
                        childSink,
                        null,
                        null,
                        nextDepth);
                String summary = runResult.finalAssistantMessage() != null
                        ? runResult.finalAssistantMessage().plainText()
                        : (runResult.error() != null && runResult.error().detail() != null
                        ? runResult.error().detail()
                        : "");
                outcome = new SubAgentResult(
                        childRunId,
                        spec.subAgentId(),
                        runResult.finalAgentId(),
                        runResult.finalState(),
                        summary,
                        runResult.totalUsage(),
                        runResult.error(),
                        runResult.durationMs());
            } catch (RuntimeException ex) {
                long dur = Math.max(0L, clock.nowMs() - startedAtMs);
                AgentError err = AgentError.of(
                        AgentError.Kind.INTERNAL,
                        ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName());
                outcome = new SubAgentResult(
                        childRunId,
                        spec.subAgentId(),
                        spec.targetAgentId(),
                        AgentRunState.FAILED,
                        "",
                        AgentUsage.EMPTY,
                        err,
                        dur);
            } finally {
                if (registrar != null) {
                    registrar.unregister(childRunId);
                }
                parentBridgeSub.cancel();
                childScope.close();
                contextPort.clearSession(childSessionId);
            }
            resultFuture.complete(outcome);
        });

        return resultFuture;
    }

    @NonNull
    private ReasoningLoop.RunSink buildForwardingSink(
            @NonNull String parentRunId,
            @NonNull String childSessionId,
            @NonNull String targetAgentId,
            @Nullable ReasoningLoop.RunSink parentSink) {
        return new ReasoningLoop.RunSink() {
            @Override
            public void onStateChanged(
                    @NonNull AgentRunState previous,
                    @NonNull AgentRunState current,
                    @Nullable String reason) {
                // 不覆盖父 Run 的主状态，但状态事件经 onEvent 透传给观察者与事件总线
            }

            @Override
            public void onEvent(@NonNull RunEvent event) {
                boolean forward = event instanceof RunEvent.ApprovalRequested
                        || event instanceof RunEvent.ToolBatchStarted
                        || event instanceof RunEvent.ToolCallFinished
                        || event instanceof RunEvent.StateChanged
                        || event instanceof RunEvent.DelegationStarted
                        || event instanceof RunEvent.HandoffOccurred;
                if (!forward) {
                    return;
                }
                if (parentSink != null) {
                    try {
                        parentSink.onEvent(event);
                    } catch (RuntimeException ex) {
                        logger.w("SubAgentRunner", "Failed to forward child RunEvent to parent sink: " + ex.getMessage());
                    }
                }
                if (eventBus != null) {
                    TopicId topic = event instanceof RunEvent.ApprovalRequested
                            || event instanceof RunEvent.ToolBatchStarted
                            || event instanceof RunEvent.ToolCallFinished
                            ? TopicId.TOOL
                            : TopicId.AGENT;
                    eventBus.publish(new EventEnvelope<>(
                            UUID.randomUUID().toString(),
                            parentRunId,
                            topic,
                            childSessionId,
                            targetAgentId,
                            clock.nowMs(),
                            event));
                }
            }
        };
    }

    /**
     * 首次推理通过 {@link ContextPort#forkForSubAgent} 构造隔离 Prompt；
     * 若 Sub-Agent 内部触发多步工具调用，则后续回合携带隔离摘要与子会话历史继续装配。
     */
    private static final class ForkedContextPortAdapter implements ContextPort {
        private final ContextPort delegate;
        private final String childSessionId;
        private final String taskBrief;
        @Nullable
        private final String sharedExcerpt;
        private final AtomicBoolean firstStep = new AtomicBoolean(true);

        ForkedContextPortAdapter(
                @NonNull ContextPort delegate,
                @NonNull String childSessionId,
                @NonNull String taskBrief,
                @Nullable String sharedExcerpt) {
            this.delegate = delegate;
            this.childSessionId = childSessionId;
            this.taskBrief = taskBrief;
            this.sharedExcerpt = sharedExcerpt;
        }

        @NonNull
        @Override
        public AssembledPrompt assemble(@NonNull AssemblyRequest request) {
            if (firstStep.compareAndSet(true, false)) {
                Set<ModelCapability> activeCaps = request.activeEndpoint() != null
                        ? request.activeEndpoint().descriptor().capabilities()
                        : Set.of();
                return delegate.forkForSubAgent(new SubAgentForkRequest(
                        request.agentSpec(),
                        request.hostPersona(),
                        childSessionId,
                        taskBrief,
                        sharedExcerpt,
                        request.visibleTools(),
                        activeCaps,
                        request.modelContextWindowTokens()));
            }
            String mergedNote = mergeExcerptNote(sharedExcerpt, request.dynamicContextNote());
            return delegate.assemble(new AssemblyRequest(
                    request.agentSpec(),
                    request.hostPersona(),
                    childSessionId,
                    request.fullHistory(),
                    request.visibleTools(),
                    request.activeEndpoint(),
                    request.latestUserText(),
                    request.beliefSummary(),
                    request.userCustomInstructions(),
                    mergedNote,
                    request.channelType(),
                    request.modelContextWindowTokens(),
                    request.reservedOutputTokens()));
        }

        @NonNull
        @Override
        public AssembledPrompt forkForSubAgent(@NonNull SubAgentForkRequest request) {
            return delegate.forkForSubAgent(request);
        }

        @Override
        public void recordActualUsage(int estimatedInputTokens, @NonNull AgentUsage actualUsage) {
            delegate.recordActualUsage(estimatedInputTokens, actualUsage);
        }

        @Nullable
        @Override
        public CompactionCheckpoint getCheckpoint(@NonNull String sessionId) {
            return delegate.getCheckpoint(sessionId);
        }

        @Override
        public void clearSession(@NonNull String sessionId) {
            delegate.clearSession(sessionId);
        }

        @Nullable
        private static String mergeExcerptNote(@Nullable String excerpt, @Nullable String note) {
            if (excerpt == null || excerpt.isBlank()) {
                return note;
            }
            if (note == null || note.isBlank()) {
                return "[Shared Context Excerpt]\n" + excerpt;
            }
            return "[Shared Context Excerpt]\n" + excerpt + "\n\n" + note;
        }
    }

    /** Sub-Agent 专用内存隔离会话库（与父会话持久化库完全隔离，任务结束即自动回收）。 */
    private static final class EphemeralSessionStore implements SessionStore {
        private final Map<String, AgentSessionRecord> records = new ConcurrentHashMap<>();

        @NonNull
        @Override
        public List<AgentSessionSummary> listSummaries() {
            return records.values().stream().map(AgentSessionRecord::toSummary).toList();
        }

        @Nullable
        @Override
        public AgentSessionRecord load(@NonNull String sessionId) {
            return records.get(sessionId);
        }

        @Override
        public void save(@NonNull AgentSessionRecord record) {
            records.put(record.sessionId(), record);
        }

        @Override
        public void delete(@NonNull String sessionId) {
            records.remove(sessionId);
        }
    }
}
