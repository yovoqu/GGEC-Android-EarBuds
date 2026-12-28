package com.yovo.biz_agent.internal.kernel.core;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.internal.kernel.model.ModelRouter;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.AgentRegistry;
import com.yovo.biz_agent.internal.port.AgentSessionRecord;
import com.yovo.biz_agent.internal.port.ContextPort;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.internal.port.SessionStore;
import com.yovo.biz_agent.internal.port.SubAgentPort;
import com.yovo.biz_agent.internal.port.ToolPort;
import com.yovo.biz_agent.model.agent.HostPersonaOverride;
import com.yovo.biz_agent.model.context.AssembledPrompt;
import com.yovo.biz_agent.model.context.CompactionCheckpoint;
import com.yovo.biz_agent.model.run.AgentRunState;
import com.yovo.biz_agent.model.run.RunBudget;
import com.yovo.biz_agent.model.run.RunEvent;
import com.yovo.biz_agent.model.run.RunRequest;
import com.yovo.biz_agent.model.run.RunResult;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentSessionSummary;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.spi.SubAgentSpec;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 隔离上下文 Sub-Agent 执行器（实现 {@link SubAgentPort}）：
 * <ul>
 *   <li>经 {@link ContextPort#forkForSubAgent} 构造隔离上下文，杜绝子任务工具中间轨迹污染父会话；</li>
 *   <li>派生绑定父节点的子 {@link CancellationScope}，父取消时同步级联中止子代理；</li>
 *   <li>使用独立临时内存会话存储运行子 {@link ReasoningLoop}，收敛返回紧凑 {@link SubAgentResult}。</li>
 * </ul>
 */
public final class SubAgentRunner implements SubAgentPort {

    private final ContextPort contextPort;
    private final ToolPort toolPort;
    private final ModelGatewayPort modelGateway;
    private final ModelRouter modelRouter;
    private final AgentRegistry agentRegistry;
    private final AgentClock clock;
    private final AgentLogger logger;
    private final GuardrailEvaluator guardrailEvaluator;
    @Nullable
    private final ReasonerEscalator reasonerEscalator;
    private final HostPersonaOverride hostPersona;
    private final Executor executor;

    public SubAgentRunner(
            @NonNull ContextPort contextPort,
            @NonNull ToolPort toolPort,
            @NonNull ModelGatewayPort modelGateway,
            @NonNull ModelRouter modelRouter,
            @NonNull AgentRegistry agentRegistry,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @NonNull GuardrailEvaluator guardrailEvaluator,
            @Nullable ReasonerEscalator reasonerEscalator,
            @NonNull HostPersonaOverride hostPersona,
            @NonNull Executor executor) {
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
    }

    @NonNull
    @Override
    public CompletableFuture<SubAgentResult> delegate(
            @NonNull String parentRunId,
            @Nullable CancellationNode parentScope,
            @NonNull SubAgentSpec spec,
            @NonNull String taskBrief,
            @Nullable String sharedExcerpt) {
        Objects.requireNonNull(parentRunId, "parentRunId");
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(taskBrief, "taskBrief");

        String childRunId = "subrun_" + UUID.randomUUID().toString().replace("-", "");
        String childSessionId = "subsession_" + parentRunId + "_" + spec.subAgentId()
                + "_" + UUID.randomUUID().toString().substring(0, 8);
        String effectiveExcerpt = spec.inheritSharedContextExcerpt() ? sharedExcerpt : null;
        RunBudget childBudget = spec.budgetOverride() != null ? spec.budgetOverride() : RunBudget.DEFAULT;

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
                    hostPersona);

            ReasoningLoop.ApprovalBridge approvalBridge = new ReasoningLoop.ApprovalBridge(toolPort);
            RunRequest childRequest = RunRequest.ofText(
                    childSessionId,
                    spec.targetAgentId(),
                    taskBrief,
                    childBudget,
                    clock.nowMs());

            try {
                RunResult runResult = childLoop.execute(
                        childRunId,
                        childRequest,
                        childScope,
                        approvalBridge,
                        NO_OP_SINK);
                String summary = runResult.finalAssistantMessage() != null
                        ? runResult.finalAssistantMessage().plainText()
                        : (runResult.error() != null && runResult.error().detail() != null
                        ? runResult.error().detail()
                        : "");
                resultFuture.complete(new SubAgentResult(
                        childRunId,
                        spec.subAgentId(),
                        runResult.finalAgentId(),
                        runResult.finalState(),
                        summary,
                        runResult.totalUsage(),
                        runResult.error(),
                        runResult.durationMs()));
            } catch (RuntimeException ex) {
                long dur = Math.max(0L, clock.nowMs() - startedAtMs);
                AgentError err = AgentError.of(
                        AgentError.Kind.INTERNAL,
                        ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName());
                resultFuture.complete(new SubAgentResult(
                        childRunId,
                        spec.subAgentId(),
                        spec.targetAgentId(),
                        AgentRunState.FAILED,
                        "",
                        AgentUsage.EMPTY,
                        err,
                        dur));
            } finally {
                parentBridgeSub.cancel();
                childScope.close();
                contextPort.clearSession(childSessionId);
            }
        });

        return resultFuture;
    }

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
                return delegate.forkForSubAgent(new SubAgentForkRequest(
                        request.agentSpec(),
                        request.hostPersona(),
                        childSessionId,
                        taskBrief,
                        sharedExcerpt,
                        request.visibleTools(),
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
                    mergedNote,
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
