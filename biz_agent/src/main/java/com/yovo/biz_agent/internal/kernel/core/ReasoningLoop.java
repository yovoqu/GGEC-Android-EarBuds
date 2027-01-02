package com.yovo.biz_agent.internal.kernel.core;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.internal.kernel.model.ModelRouter;
import com.yovo.biz_agent.internal.kernel.security.SecretRedactor;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.AgentRegistry;
import com.yovo.biz_agent.internal.port.AgentSessionRecord;
import com.yovo.biz_agent.internal.port.ContextPort;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.internal.port.ModelRoutingPort;
import com.yovo.biz_agent.internal.port.PolicyPort;
import com.yovo.biz_agent.internal.port.SessionStore;
import com.yovo.biz_agent.internal.port.SubAgentPort;
import com.yovo.biz_agent.internal.port.ToolErrorJson;
import com.yovo.biz_agent.internal.port.ToolPort;
import com.yovo.biz_agent.internal.port.ToolTraceSummarizer;
import com.yovo.biz_agent.model.agent.HostPersonaOverride;
import com.yovo.biz_agent.model.context.AssembledPrompt;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ModelRequirement;
import com.yovo.biz_agent.model.model.ModelResolution;
import com.yovo.biz_agent.model.model.ModelRole;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.policy.PolicyVerdict;
import com.yovo.biz_agent.model.run.AgentRunState;
import com.yovo.biz_agent.model.run.ReasoningConfig;
import com.yovo.biz_agent.model.run.ResponseSchema;
import com.yovo.biz_agent.model.run.RunCheckpoint;
import com.yovo.biz_agent.model.run.RunEvent;
import com.yovo.biz_agent.model.run.RunRequest;
import com.yovo.biz_agent.model.run.RunResult;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.session.ExecutionChannel;
import com.yovo.biz_agent.model.session.ToolTraceStatus;
import com.yovo.biz_agent.model.tool.ApprovalResolution;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.tool.ToolBatchDispatchResult;
import com.yovo.biz_agent.model.tool.ToolCallOutput;
import com.yovo.biz_agent.model.tool.ToolCallRequest;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolError;
import com.yovo.biz_agent.model.tool.ToolInvocationState;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.AgentPlugin;
import com.yovo.biz_agent.spi.AgentSpec;
import com.yovo.biz_agent.spi.Guardrail;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * 统一 ReAct + Extended Thinking 推理主循环（纯 Java 21，100% 通过端口通信，零跨引擎实现耦合）：
 * <ul>
 *   <li>严格驱动 12 态 {@link AgentRunState} 状态机（含 {@code PAUSED} 检查点暂停/恢复与 {@code RETRY_BACKOFF} 退避重试）；</li>
 *   <li>支持首字前自动 Failover 至备选健康端点与抖动指数退避重试（429 / 5xx / 步超时），以及 {@code CONTEXT_LENGTH} 紧急压缩自愈；</li>
 *   <li>完整打通 {@link ToolOutcome.Handoff}（经 {@link HandoffRouter} 原子切换目标 Agent 与上下文）、
 *       {@link ToolOutcome.EscalateToReasoner}（经 {@link ReasonerEscalator} 真实升级深思脑）、
 *       {@link ToolBatchDispatchResult.SuspendedForApproval}（HITL 挂起期间自动冻结墙钟并恢复）；</li>
 *   <li>原子防悬空 {@code tool_call_id} 保护：取消或异常中断时自动成对补齐 {@code tool_result(cancelled)} 或整组回滚，
 *       绝不向 {@link SessionStore} 持久化孤立 {@code assistant(tool_calls)}。</li>
 * </ul>
 */
public final class ReasoningLoop {

    private static final String TAG = "ReasoningLoop";
    private static final int DEFAULT_CONTEXT_WINDOW_TOKENS = 32_000;
    private static final int DEFAULT_RESERVED_OUTPUT_TOKENS = 2_048;
    private static final long BACKOFF_POLL_SLICE_MS = 25L;

    /** 运行时全局开关与网络可达性快照（供输入/输出护栏实时读取）。 */
    public record RuntimeFlags(boolean globalEnabled, boolean networkAvailable) {
        public static final RuntimeFlags ALL_ONLINE = new RuntimeFlags(true, true);
    }

    /** 单次 Run 生命周期状态与事件发布回调。 */
    public interface RunSink {
        void onStateChanged(@NonNull AgentRunState previous, @NonNull AgentRunState current, @Nullable String reason);

        void onEvent(@NonNull RunEvent event);
    }

    /** 单次 Run 挂起期间的 HITL 审批票据等待协调器。 */
    public static final class ApprovalBridge {
        private final ToolPort toolPort;
        private final Map<String, CompletableFuture<ToolCallOutput>> pendingFutures = new ConcurrentHashMap<>();
        private final Set<String> resolvedTicketIds = ConcurrentHashMap.newKeySet();
        @Nullable
        private volatile Function<String, ToolCallOutput> preResolvedLookup;

        public ApprovalBridge(@NonNull ToolPort toolPort) {
            this.toolPort = Objects.requireNonNull(toolPort, "toolPort");
        }

        void setPreResolvedLookup(@Nullable Function<String, ToolCallOutput> lookup) {
            this.preResolvedLookup = lookup;
        }

        @NonNull
        CompletableFuture<ToolCallOutput> registerTicket(@NonNull String approvalId) {
            CompletableFuture<ToolCallOutput> future = new CompletableFuture<>();
            pendingFutures.put(approvalId, future);
            Function<String, ToolCallOutput> lookup = this.preResolvedLookup;
            if (lookup != null) {
                ToolCallOutput early = lookup.apply(approvalId);
                if (early != null) {
                    resolvedTicketIds.add(approvalId);
                    pendingFutures.remove(approvalId);
                    future.complete(early);
                }
            }
            return future;
        }

        void clearTickets(@NonNull List<PendingApproval> tickets) {
            for (PendingApproval ticket : tickets) {
                pendingFutures.remove(ticket.approvalId());
            }
        }

        void cancelAll() {
            for (CompletableFuture<ToolCallOutput> future : pendingFutures.values()) {
                future.cancel(true);
            }
            pendingFutures.clear();
        }

        /** 判断本桥接器是否持有指定审批票据。 */
        public boolean ownsTicket(@NonNull String approvalId) {
            return pendingFutures.containsKey(approvalId);
        }

        /** 判断指定审批票据是否已在本桥接器上完成裁决（避免终态回调误写为未认领票据）。 */
        public boolean wasAlreadyResolved(@NonNull String approvalId) {
            return resolvedTicketIds.contains(approvalId);
        }

        /** 由 {@link ToolPort.TicketResolutionListener} 异步回调，立即唤醒超时/撤销/终态票据等待方。 */
        public boolean completeTicket(@NonNull String approvalId, @NonNull ToolCallOutput output) {
            Objects.requireNonNull(approvalId, "approvalId");
            Objects.requireNonNull(output, "output");
            CompletableFuture<ToolCallOutput> future = pendingFutures.remove(approvalId);
            if (future == null) {
                return false;
            }
            resolvedTicketIds.add(approvalId);
            return future.complete(output);
        }

        /** 由外部控制面提交人工审批裁决，驱动挂起的 {@link ReasoningLoop} 恢复执行。 */
        public boolean resolve(@NonNull ApprovalResolution resolution) {
            Objects.requireNonNull(resolution, "resolution");
            CompletableFuture<ToolCallOutput> future = pendingFutures.get(resolution.ticketId());
            if (future == null) {
                return false;
            }
            return toolPort.resolveApproval(resolution, output -> {
                resolvedTicketIds.add(resolution.ticketId());
                pendingFutures.remove(resolution.ticketId());
                future.complete(output);
            });
        }
    }

    private record ThinkingBlockData(@NonNull String text, @Nullable String signature) {
    }

    private record ModelStreamOutcome(
            boolean success,
            @NonNull String text,
            @NonNull String reasoning,
            @NonNull List<ThinkingBlockData> thinkingBlocks,
            @NonNull List<String> redactedThinkingBlocks,
            @NonNull List<ToolCallRequest> toolCalls,
            @NonNull Map<String, String> toolThoughtSignatures,
            @Nullable AgentMessage.FinishReason finishReason,
            @NonNull AgentUsage usage,
            @Nullable AgentError error,
            boolean visibleTokenEmitted) {
    }

    private final ContextPort contextPort;
    private final ToolPort toolPort;
    private final ModelGatewayPort modelGateway;
    private final ModelRoutingPort modelRouter;
    private final AgentRegistry agentRegistry;
    private final SessionStore sessionStore;
    @Nullable
    private final SubAgentPort subAgentPort;
    private final AgentClock clock;
    private final AgentLogger logger;
    private final GuardrailEvaluator guardrailEvaluator;
    @Nullable
    private final ReasonerEscalator reasonerEscalator;
    private final HostPersonaOverride hostPersona;
    private final Supplier<RuntimeFlags> runtimeFlagsSupplier;
    private final UnaryOperator<String> textRedactor;
    @Nullable
    private final PolicyPort policyPort;
    @Nullable
    private final RunCheckpointStore checkpointStore;
    @Nullable
    private final Supplier<String> userCustomInstructionsSupplier;

    public ReasoningLoop(
            @NonNull ContextPort contextPort,
            @NonNull ToolPort toolPort,
            @NonNull ModelGatewayPort modelGateway,
            @NonNull ModelRoutingPort modelRouter,
            @NonNull AgentRegistry agentRegistry,
            @NonNull SessionStore sessionStore,
            @Nullable SubAgentPort subAgentPort,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @NonNull GuardrailEvaluator guardrailEvaluator,
            @Nullable ReasonerEscalator reasonerEscalator,
            @NonNull HostPersonaOverride hostPersona) {
        this(contextPort, toolPort, modelGateway, modelRouter, agentRegistry, sessionStore,
                subAgentPort, clock, logger, guardrailEvaluator, reasonerEscalator, hostPersona,
                () -> RuntimeFlags.ALL_ONLINE, SecretRedactor::redact, null, null);
    }

    public ReasoningLoop(
            @NonNull ContextPort contextPort,
            @NonNull ToolPort toolPort,
            @NonNull ModelGatewayPort modelGateway,
            @NonNull ModelRoutingPort modelRouter,
            @NonNull AgentRegistry agentRegistry,
            @NonNull SessionStore sessionStore,
            @Nullable SubAgentPort subAgentPort,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @NonNull GuardrailEvaluator guardrailEvaluator,
            @Nullable ReasonerEscalator reasonerEscalator,
            @NonNull HostPersonaOverride hostPersona,
            @NonNull Supplier<RuntimeFlags> runtimeFlagsSupplier,
            @NonNull UnaryOperator<String> textRedactor) {
        this(contextPort, toolPort, modelGateway, modelRouter, agentRegistry, sessionStore,
                subAgentPort, clock, logger, guardrailEvaluator, reasonerEscalator, hostPersona,
                runtimeFlagsSupplier, textRedactor, null, null);
    }

    public ReasoningLoop(
            @NonNull ContextPort contextPort,
            @NonNull ToolPort toolPort,
            @NonNull ModelGatewayPort modelGateway,
            @NonNull ModelRoutingPort modelRouter,
            @NonNull AgentRegistry agentRegistry,
            @NonNull SessionStore sessionStore,
            @Nullable SubAgentPort subAgentPort,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @NonNull GuardrailEvaluator guardrailEvaluator,
            @Nullable ReasonerEscalator reasonerEscalator,
            @NonNull HostPersonaOverride hostPersona,
            @NonNull Supplier<RuntimeFlags> runtimeFlagsSupplier,
            @NonNull UnaryOperator<String> textRedactor,
            @Nullable PolicyPort policyPort,
            @Nullable RunCheckpointStore checkpointStore) {
        this(contextPort, toolPort, modelGateway, modelRouter, agentRegistry, sessionStore,
                subAgentPort, clock, logger, guardrailEvaluator, reasonerEscalator, hostPersona,
                runtimeFlagsSupplier, textRedactor, policyPort, checkpointStore, null);
    }

    public ReasoningLoop(
            @NonNull ContextPort contextPort,
            @NonNull ToolPort toolPort,
            @NonNull ModelGatewayPort modelGateway,
            @NonNull ModelRoutingPort modelRouter,
            @NonNull AgentRegistry agentRegistry,
            @NonNull SessionStore sessionStore,
            @Nullable SubAgentPort subAgentPort,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @NonNull GuardrailEvaluator guardrailEvaluator,
            @Nullable ReasonerEscalator reasonerEscalator,
            @NonNull HostPersonaOverride hostPersona,
            @NonNull Supplier<RuntimeFlags> runtimeFlagsSupplier,
            @NonNull UnaryOperator<String> textRedactor,
            @Nullable PolicyPort policyPort,
            @Nullable RunCheckpointStore checkpointStore,
            @Nullable Supplier<String> userCustomInstructionsSupplier) {
        this.contextPort = Objects.requireNonNull(contextPort, "contextPort");
        this.toolPort = Objects.requireNonNull(toolPort, "toolPort");
        this.modelGateway = Objects.requireNonNull(modelGateway, "modelGateway");
        this.modelRouter = Objects.requireNonNull(modelRouter, "modelRouter");
        this.agentRegistry = Objects.requireNonNull(agentRegistry, "agentRegistry");
        this.sessionStore = Objects.requireNonNull(sessionStore, "sessionStore");
        this.subAgentPort = subAgentPort;
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.guardrailEvaluator = Objects.requireNonNull(guardrailEvaluator, "guardrailEvaluator");
        this.reasonerEscalator = reasonerEscalator;
        this.hostPersona = Objects.requireNonNull(hostPersona, "hostPersona");
        this.runtimeFlagsSupplier = Objects.requireNonNull(runtimeFlagsSupplier, "runtimeFlagsSupplier");
        this.textRedactor = Objects.requireNonNull(textRedactor, "textRedactor");
        this.policyPort = policyPort;
        this.checkpointStore = checkpointStore;
        this.userCustomInstructionsSupplier = userCustomInstructionsSupplier;
    }

    @Nullable
    public SubAgentPort subAgentPort() {
        return subAgentPort;
    }

    @Nullable
    public RunCheckpointStore checkpointStore() {
        return checkpointStore;
    }

    /**
     * 在当前调用线程（通常为 Session Actor 泳道工作线程）同步驱动完整 12 态推理循环并返回终态 {@link RunResult}。
     */
    @NonNull
    public RunResult execute(
            @NonNull String runId,
            @NonNull RunRequest request,
            @NonNull CancellationScope scope,
            @NonNull ApprovalBridge approvalBridge,
            @NonNull RunSink sink) {
        return execute(runId, request, scope, approvalBridge, sink, null, null, 0);
    }

    /**
     * 完整推理循环执行入口（支持协作式 {@link PauseGate}、运行中 {@code STEER} 纠偏队列与跨线程嵌套深度传递）。
     */
    @NonNull
    public RunResult execute(
            @NonNull String runId,
            @NonNull RunRequest request,
            @NonNull CancellationScope scope,
            @NonNull ApprovalBridge approvalBridge,
            @NonNull RunSink sink,
            @Nullable PauseGate pauseGate,
            @Nullable Queue<String> pendingSteering,
            int callDepth) {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(approvalBridge, "approvalBridge");
        Objects.requireNonNull(sink, "sink");

        String sessionId = request.sessionId();
        BudgetGovernor budget = new BudgetGovernor(request.budget(), clock);
        LoopDetector loopDetector = new LoopDetector();
        HandoffRouter handoffRouter = new HandoffRouter(agentRegistry, clock);
        StateTracker state = new StateTracker(runId, sessionId, clock, sink);

        ActiveRunContextRegistry.register(new ActiveRunContextRegistry.Entry(
                runId, sessionId, Math.max(0, callDepth), budget, scope, sink));
        try {
            return executeInternal(
                    runId,
                    request,
                    sessionId,
                    scope,
                    approvalBridge,
                    sink,
                    pauseGate,
                    pendingSteering,
                    budget,
                    loopDetector,
                    handoffRouter,
                    state);
        } finally {
            ActiveRunContextRegistry.unregister(runId);
            deleteCheckpointIfPresent(runId);
        }
    }

    @NonNull
    private RunResult executeInternal(
            @NonNull String runId,
            @NonNull RunRequest request,
            @NonNull String sessionId,
            @NonNull CancellationScope scope,
            @NonNull ApprovalBridge approvalBridge,
            @NonNull RunSink sink,
            @Nullable PauseGate pauseGate,
            @Nullable Queue<String> pendingSteering,
            @NonNull BudgetGovernor budget,
            @NonNull LoopDetector loopDetector,
            @NonNull HandoffRouter handoffRouter,
            @NonNull StateTracker state) {
        if (scope.isCancelled()) {
            return finishCancelled(runId, sessionId, request.agentId(), budget, state, scope.cancellationReason());
        }

        // QUEUED -> PREPARING
        state.transitionTo(AgentRunState.PREPARING, "Preparing run context and guardrails");

        AgentPlugin activePlugin = agentRegistry.find(request.agentId());
        if (activePlugin == null) {
            return finishFailed(
                    runId, sessionId, request.agentId(), budget, state,
                    AgentError.of(AgentError.Kind.INTERNAL, "Agent not registered: " + request.agentId()));
        }
        String activeAgentId = activePlugin.spec().descriptor().id();

        // 输入策略 / 护栏校验（优先走统一 PolicyPort，缺省退化至 GuardrailEvaluator + 真实运行时标志）
        AgentMessage incomingUserMsg = request.userMessage();
        String userText = incomingUserMsg.plainText();
        if (policyPort != null) {
            PolicyVerdict verdict = policyPort.evaluateInput(
                    new PolicyPort.PolicyContext(runId, runId, sessionId, activeAgentId),
                    userText,
                    activePlugin.spec().guardrailIds());
            if (verdict instanceof PolicyVerdict.Deny deny) {
                AgentError.Kind kind = "NETWORK_OFFLINE".equals(deny.ruleId())
                        ? AgentError.Kind.NETWORK_OFFLINE
                        : AgentError.Kind.GUARDRAIL_BLOCKED;
                AgentError err = new AgentError(kind, deny.ruleId(), deny.reason(), false);
                return finishFailed(runId, sessionId, activeAgentId, budget, state, err);
            }
            if (verdict instanceof PolicyVerdict.Allow allow && allow.sanitizedPayload() != null) {
                incomingUserMsg = replaceUserText(incomingUserMsg, allow.sanitizedPayload(), clock.nowMs());
            }
        } else {
            RuntimeFlags inputFlags = runtimeFlagsSupplier.get();
            Guardrail.Result inputCheck = guardrailEvaluator.evaluate(
                    activePlugin.spec().guardrailIds(),
                    new Guardrail.Context(
                            Guardrail.Phase.INPUT,
                            activeAgentId,
                            sessionId,
                            userText,
                            inputFlags.globalEnabled(),
                            inputFlags.networkAvailable()));
            if (inputCheck instanceof Guardrail.Result.Block block) {
                AgentError err = new AgentError(
                        AgentError.Kind.GUARDRAIL_BLOCKED, block.code(), block.reason(), false);
                return finishFailed(runId, sessionId, activeAgentId, budget, state, err);
            }
            if (inputCheck instanceof Guardrail.Result.Allow allow && allow.sanitizedText() != null) {
                incomingUserMsg = replaceUserText(incomingUserMsg, allow.sanitizedText(), clock.nowMs());
            }
        }

        if (scope.isCancelled()) {
            return finishCancelled(runId, sessionId, activeAgentId, budget, state, scope.cancellationReason());
        }

        // 加载/初始化会话记录并原子写入本轮用户输入
        AgentSessionRecord loaded = sessionStore.load(sessionId);
        long now = clock.nowMs();
        AgentSessionRecord baseRecord = loaded != null
                ? loaded
                : AgentSessionRecord.empty(sessionId, activeAgentId, now);
        List<AgentMessage> committedMessages = new ArrayList<>(baseRecord.messages());
        committedMessages.add(incomingUserMsg);
        Map<String, String> sessionMetadata = new LinkedHashMap<>(baseRecord.metadata());
        AgentSessionRecord sessionRecord = new AgentSessionRecord(
                sessionId,
                activeAgentId,
                baseRecord.title(),
                committedMessages,
                sessionMetadata,
                baseRecord.createdAtMs(),
                now,
                baseRecord.pinned());
        sessionStore.save(sessionRecord);

        String baseDynamicNote = request.dynamicContextNote();
        String pendingCorrectionNote = null;
        String latestHandoffNote = null;
        StringBuilder steeringNotes = new StringBuilder();
        int toolRoundsThisTurn = 0;

        // ReAct + Extended Thinking 主循环
        while (true) {
            if (scope.isCancelled()) {
                return finishCancelled(runId, sessionId, activeAgentId, budget, state, scope.cancellationReason());
            }

            // 协作式暂停检查点（步间边界）：落盘检查点、冻结墙钟、挂起等待恢复或取消
            String previewNote = combineDynamicNotes(
                    baseDynamicNote, latestHandoffNote, pendingCorrectionNote,
                    steeringNotes.length() > 0 ? steeringNotes.toString() : null);
            if (!awaitPauseIfRequested(
                    runId, sessionId, activeAgentId, budget, state, scope, pauseGate,
                    previewNote, steeringNotes, AgentRunState.PREPARING)) {
                return finishCancelled(runId, sessionId, activeAgentId, budget, state, scope.cancellationReason());
            }

            // 排空 STEER 运行期纠偏指令并注入当前推理步动态上下文
            drainPendingSteering(pendingSteering, steeringNotes);

            BudgetGovernor.CheckResult stepBudget = budget.checkBeforeReasoningStep();
            if (stepBudget instanceof BudgetGovernor.CheckResult.Exceeded exceeded) {
                return finishFailed(runId, sessionId, activeAgentId, budget, state, exceeded.toAgentError());
            }

            state.transitionTo(AgentRunState.REASONING, "Reasoning step " + (budget.reasoningSteps() + 1));
            int stepIndex = budget.recordReasoningStep();

            AgentSpec activeSpec = activePlugin.spec();
            ModelRequirement primaryReq = activeSpec.textChannelModelRequirement();
            ModelRef modelOverride = request.modelOverride();
            List<ResolvedModelEndpoint> candidates =
                    modelRouter.resolveCandidates(activeAgentId, ModelRole.PRIMARY, primaryReq, modelOverride);

            if (candidates.isEmpty()) {
                AgentError routeError = resolveNoHealthyEndpointError(activeAgentId, primaryReq, modelOverride);
                return finishFailed(runId, sessionId, activeAgentId, budget, state, routeError);
            }

            // 首字前自动 Failover + 抖动指数退避重试（RETRY_BACKOFF）+ CONTEXT_LENGTH 紧急压缩自愈
            ResolvedModelEndpoint selectedEndpoint = null;
            ModelStreamOutcome streamOutcome = null;
            String combinedNote = combineDynamicNotes(
                    baseDynamicNote, latestHandoffNote, pendingCorrectionNote,
                    steeringNotes.length() > 0 ? steeringNotes.toString() : null);
            pendingCorrectionNote = null;

            int maxRetryRounds = budget.budget().maxModelRetries();
            boolean emergencyCompactApplied = false;
            List<ResolvedModelEndpoint> roundCandidates = candidates;

            outerRetryLoop:
            for (int retryRound = 0; retryRound <= maxRetryRounds; retryRound++) {
                AgentError lastRetryableError = null;
                boolean anyVisibleTokenEmitted = false;

                for (int i = 0; i < roundCandidates.size(); i++) {
                    if (scope.isCancelled()) {
                        return finishCancelled(runId, sessionId, activeAgentId, budget, state, scope.cancellationReason());
                    }
                    ResolvedModelEndpoint candidate = roundCandidates.get(i);
                    selectedEndpoint = candidate;
                    List<AgentMessage> effectiveHistory = emergencyCompactApplied
                            ? emergencyTrimHistory(committedMessages)
                            : committedMessages;
                    double contextWindowScale = emergencyCompactApplied ? 0.5 : 1.0;

                    streamOutcome = invokeModelEndpoint(
                            runId,
                            sessionId,
                            activeAgentId,
                            activeSpec,
                            candidate,
                            effectiveHistory,
                            combinedNote,
                            request.reasoningConfig(),
                            request.responseSchema(),
                            contextWindowScale,
                            scope,
                            budget,
                            sink);

                    if (scope.isCancelled()) {
                        return finishCancelled(runId, sessionId, activeAgentId, budget, state, scope.cancellationReason());
                    }
                    if (streamOutcome.success()) {
                        modelRouter.recordSuccess(candidate.descriptor().ref());
                        break outerRetryLoop;
                    }

                    anyVisibleTokenEmitted = streamOutcome.visibleTokenEmitted();
                    AgentError err = streamOutcome.error();
                    if (err == null) {
                        break outerRetryLoop;
                    }

                    // 首字前 CONTEXT_LENGTH 错误：本步强制执行一次紧急压缩并立刻重试当前端点
                    if (!anyVisibleTokenEmitted
                            && err.kind() == AgentError.Kind.CONTEXT_LENGTH
                            && !emergencyCompactApplied) {
                        emergencyCompactApplied = true;
                        logger.w(TAG, "Pre-first-token CONTEXT_LENGTH on "
                                + candidate.descriptor().ref().key()
                                + "; forcing emergency context compaction and retrying once");
                        i--;
                        continue;
                    }

                    if (err.kind() == AgentError.Kind.RATE_LIMITED) {
                        modelRouter.recordRateLimit(candidate.descriptor().ref(), err.retryAfterMs());
                    } else if (err.retryable() || err.kind() == AgentError.Kind.TOOL_TIMEOUT) {
                        modelRouter.recordFailure(candidate.descriptor().ref());
                    }

                    if (!anyVisibleTokenEmitted && isPreFirstTokenRetryable(err)) {
                        lastRetryableError = err;
                        if ((i + 1) < roundCandidates.size()) {
                            logger.w(TAG, "Pre-first-token failover from "
                                    + candidate.descriptor().ref().key()
                                    + " due to " + err.kind() + ", trying next healthy endpoint");
                            continue;
                        }
                    } else {
                        break outerRetryLoop;
                    }
                }

                if (anyVisibleTokenEmitted || lastRetryableError == null || retryRound >= maxRetryRounds) {
                    break;
                }

                long backoffMs = computeBackoffDelayMs(lastRetryableError, retryRound, budget);
                if (backoffMs < 0L) {
                    streamOutcome = new ModelStreamOutcome(
                            false, "", "", List.of(), List.of(), List.of(), Map.of(),
                            null, AgentUsage.EMPTY,
                            AgentError.of(AgentError.Kind.BUDGET_EXCEEDED,
                                    "Wall-time budget exhausted before retry backoff"),
                            false);
                    break;
                }

                state.transitionTo(
                        AgentRunState.RETRY_BACKOFF,
                        "Retrying after " + lastRetryableError.kind()
                                + " (attempt " + (retryRound + 1) + "/" + maxRetryRounds
                                + ", delay=" + backoffMs + "ms)");

                BackoffWaitResult waitRes = sleepBackoffInterruptibly(backoffMs, scope, pauseGate);
                if (waitRes == BackoffWaitResult.CANCELLED || scope.isCancelled()) {
                    return finishCancelled(runId, sessionId, activeAgentId, budget, state, scope.cancellationReason());
                }
                if (waitRes == BackoffWaitResult.PAUSED) {
                    if (!awaitPauseIfRequested(
                            runId, sessionId, activeAgentId, budget, state, scope, pauseGate,
                            combinedNote, steeringNotes, AgentRunState.PREPARING)) {
                        return finishCancelled(runId, sessionId, activeAgentId, budget, state, scope.cancellationReason());
                    }
                    drainPendingSteering(pendingSteering, steeringNotes);
                    combinedNote = combineDynamicNotes(
                            baseDynamicNote, latestHandoffNote, pendingCorrectionNote,
                            steeringNotes.length() > 0 ? steeringNotes.toString() : null);
                }

                if (budget.remainingWallTimeMs() <= 0L) {
                    return finishFailed(
                            runId, sessionId, activeAgentId, budget, state,
                            AgentError.of(AgentError.Kind.BUDGET_EXCEEDED,
                                    "Wall-time budget exceeded during retry backoff"));
                }

                state.transitionTo(AgentRunState.REASONING, "Retry reasoning step " + stepIndex + " round " + (retryRound + 1));
                List<ResolvedModelEndpoint> refreshed =
                        modelRouter.resolveCandidates(activeAgentId, ModelRole.PRIMARY, primaryReq, modelOverride);
                roundCandidates = refreshed.isEmpty() ? candidates : refreshed;
            }

            if (scope.isCancelled()) {
                return finishCancelled(runId, sessionId, activeAgentId, budget, state, scope.cancellationReason());
            }
            if (streamOutcome == null || !streamOutcome.success()) {
                AgentError err = streamOutcome != null && streamOutcome.error() != null
                        ? streamOutcome.error()
                        : AgentError.of(AgentError.Kind.INTERNAL, "Model call failed without error details");
                return finishFailed(runId, sessionId, activeAgentId, budget, state, err);
            }

            budget.recordUsage(streamOutcome.usage());
            List<ToolCallRequest> toolCalls = streamOutcome.toolCalls();

            // 分支 A：无工具调用 -> FINALIZING -> COMPLETED
            if (toolCalls.isEmpty()) {
                state.transitionTo(AgentRunState.FINALIZING, "Evaluating output guardrails and committing response");
                String finalText;
                if (policyPort != null) {
                    PolicyVerdict outVerdict = policyPort.evaluateModelOutput(
                            new PolicyPort.PolicyContext(runId, runId, sessionId, activeAgentId),
                            streamOutcome.text(),
                            activeSpec.guardrailIds());
                    if (outVerdict instanceof PolicyVerdict.Deny deny) {
                        AgentError.Kind kind = "NETWORK_OFFLINE".equals(deny.ruleId())
                                ? AgentError.Kind.NETWORK_OFFLINE
                                : AgentError.Kind.GUARDRAIL_BLOCKED;
                        AgentError err = new AgentError(kind, deny.ruleId(), deny.reason(), false);
                        return finishFailed(runId, sessionId, activeAgentId, budget, state, err);
                    }
                    if (outVerdict instanceof PolicyVerdict.Allow allow && allow.sanitizedPayload() != null) {
                        finalText = allow.sanitizedPayload();
                    } else {
                        finalText = redactText(streamOutcome.text());
                    }
                } else {
                    String redactedText = redactText(streamOutcome.text());
                    RuntimeFlags outputFlags = runtimeFlagsSupplier.get();
                    Guardrail.Result outCheck = guardrailEvaluator.evaluate(
                            activeSpec.guardrailIds(),
                            new Guardrail.Context(
                                    Guardrail.Phase.OUTPUT,
                                    activeAgentId,
                                    sessionId,
                                    redactedText,
                                    outputFlags.globalEnabled(),
                                    outputFlags.networkAvailable()));
                    if (outCheck instanceof Guardrail.Result.Block block) {
                        AgentError err = new AgentError(
                                AgentError.Kind.GUARDRAIL_BLOCKED, block.code(), block.reason(), false);
                        return finishFailed(runId, sessionId, activeAgentId, budget, state, err);
                    }
                    if (outCheck instanceof Guardrail.Result.Allow allow && allow.sanitizedText() != null) {
                        redactedText = allow.sanitizedText();
                    }
                    finalText = redactedText;
                }

                List<ContentPart> finalParts = new ArrayList<>();
                appendReasoningParts(finalParts, streamOutcome);
                finalParts.add(new ContentPart.Text(finalText));
                long completeNow = clock.nowMs();
                AgentMessage finalMsg = new AgentMessage(
                        newMessageId(),
                        AgentMessage.Role.ASSISTANT,
                        finalParts,
                        AgentMessage.Status.COMPLETE,
                        activeAgentId,
                        selectedEndpoint.descriptor().displayName(),
                        streamOutcome.usage(),
                        null,
                        streamOutcome.finishReason() != null
                                ? streamOutcome.finishReason()
                                : AgentMessage.FinishReason.STOP,
                        completeNow,
                        completeNow);
                committedMessages.add(finalMsg);
                sessionRecord = saveSession(sessionRecord, activeAgentId, committedMessages, sessionMetadata, completeNow);
                return finishCompleted(runId, sessionId, activeAgentId, finalMsg, budget, state);
            }

            // 分支 B：存在工具调用 -> 规范化工具名 + 校验 maxToolRoundsPerTurn、预算 & LoopDetector -> EXECUTING_TOOLS
            List<ToolSpec> stepVisibleTools = toolPort.listVisibleTools(
                    activeSpec.toolPolicy(), activeSpec.privateTools(), selectedEndpoint.descriptor().capabilities());
            toolCalls = normalizeToolCalls(toolCalls, stepVisibleTools);

            int maxToolRounds = activeSpec.toolPolicy().maxToolRoundsPerTurn();
            if (toolRoundsThisTurn >= maxToolRounds) {
                return finishFailed(
                        runId, sessionId, activeAgentId, budget, state,
                        AgentError.of(
                                AgentError.Kind.BUDGET_EXCEEDED,
                                "Max tool rounds per turn exceeded: used=" + toolRoundsThisTurn
                                        + ", max=" + maxToolRounds));
            }
            toolRoundsThisTurn++;

            BudgetGovernor.CheckResult toolBudget = budget.checkBeforeToolCalls(toolCalls.size());
            if (toolBudget instanceof BudgetGovernor.CheckResult.Exceeded exceeded) {
                return finishFailed(runId, sessionId, activeAgentId, budget, state, exceeded.toAgentError());
            }

            for (ToolCallRequest call : toolCalls) {
                LoopDetector.DetectionResult loopCheck =
                        loopDetector.recordToolCall(call.toolName(), call.rawArgumentsJson());
                if (loopCheck.action() == LoopDetector.Action.TRIP_BREAKER) {
                    return finishFailed(
                            runId, sessionId, activeAgentId, budget, state,
                            AgentError.of(AgentError.Kind.LOOP_DETECTED, loopCheck.reason()));
                }
                if (loopCheck.action() == LoopDetector.Action.WARN_AND_CORRECT) {
                    pendingCorrectionNote = loopCheck.correctionPrompt();
                }
            }

            // 工具批次启动前响应暂停请求（暂停于安全边界）
            if (!awaitPauseIfRequested(
                    runId, sessionId, activeAgentId, budget, state, scope, pauseGate,
                    combinedNote, steeringNotes, AgentRunState.EXECUTING_TOOLS)) {
                return finishCancelled(runId, sessionId, activeAgentId, budget, state, scope.cancellationReason());
            }

            budget.recordToolCalls(toolCalls.size());
            state.transitionTo(AgentRunState.EXECUTING_TOOLS, "Executing " + toolCalls.size() + " tool call(s)");
            sink.onEvent(new RunEvent.ToolBatchStarted(
                    runId, sessionId, activeAgentId, stepIndex, toolCalls, clock.nowMs()));

            // 构造暂存的 assistant(tool_calls) 消息：绝不单独落盘，必须与全部 tool_result 原子成对提交或整组回滚
            AgentMessage assistantToolCallMsg = buildAssistantToolCallMessage(
                    activeAgentId,
                    selectedEndpoint.descriptor().displayName(),
                    streamOutcome,
                    redactText(streamOutcome.text()),
                    toolCalls,
                    streamOutcome.usage(),
                    clock.nowMs());

            Map<String, ToolCallOutput> completedOutputs = new LinkedHashMap<>();
            List<ToolCallRequest> remainingCalls = new ArrayList<>(toolCalls);
            AgentError batchFatalError = null;
            boolean cancelledMidBatch = false;

            try (CancellationScope batchScope = scope.createChild("tools:step-" + stepIndex)) {
                AgentSubscription cancelPendingSub = batchScope.registerCancelable(() -> {
                    toolPort.cancelPendingForRun(runId);
                    approvalBridge.cancelAll();
                });
                try {
                    while (!remainingCalls.isEmpty()) {
                        if (scope.isCancelled()) {
                            cancelledMidBatch = true;
                            break;
                        }
                        ToolPort.ExecutionContext execCtx = new ToolPort.ExecutionContext(
                                runId,
                                runId,
                                sessionId,
                                activeAgentId,
                                selectedEndpoint.descriptor().ref().key(),
                                activeSpec.toolPolicy(),
                                activeSpec.privateTools(),
                                selectedEndpoint.descriptor().capabilities(),
                                activeSpec.guardrailIds(),
                                batchScope::isCancelled);

                        CompletableFuture<ToolBatchDispatchResult> dispatchFuture = new CompletableFuture<>();
                        toolPort.executeBatch(remainingCalls, execCtx, dispatchFuture::complete);

                        ToolBatchDispatchResult batchResult;
                        try {
                            batchResult = awaitFuture(dispatchFuture, batchScope, budget);
                        } catch (RunCancelledException ex) {
                            cancelledMidBatch = true;
                            break;
                        } catch (WallTimeExceededException ex) {
                            batchFatalError = AgentError.of(AgentError.Kind.BUDGET_EXCEEDED, ex.getMessage());
                            break;
                        }

                        if (scope.isCancelled()) {
                            cancelledMidBatch = true;
                            break;
                        }

                        if (batchResult instanceof ToolBatchDispatchResult.Completed completed) {
                            for (ToolCallOutput out : completed.outputs()) {
                                completedOutputs.put(out.callId(), out);
                                sink.onEvent(new RunEvent.ToolCallFinished(
                                        runId, sessionId, activeAgentId, out, clock.nowMs()));
                            }
                            remainingCalls.clear();
                        } else if (batchResult instanceof ToolBatchDispatchResult.SuspendedForApproval suspended) {
                            for (ToolCallOutput done : suspended.alreadyDone()) {
                                completedOutputs.put(done.callId(), done);
                                sink.onEvent(new RunEvent.ToolCallFinished(
                                        runId, sessionId, activeAgentId, done, clock.nowMs()));
                            }

                            List<PendingApproval> tickets = suspended.tickets();
                            List<CompletableFuture<ToolCallOutput>> ticketFutures = new ArrayList<>(tickets.size());
                            for (PendingApproval ticket : tickets) {
                                ticketFutures.add(approvalBridge.registerTicket(ticket.approvalId()));
                            }

                            // HITL 等待期间冻结墙钟，避免人类审批等待消耗 maxWallTimeMs
                            budget.pauseWallClock();
                            try {
                                state.transitionTo(
                                        AgentRunState.AWAITING_APPROVAL,
                                        "Awaiting human approval for " + tickets.size() + " tool call(s)");
                                sink.onEvent(new RunEvent.ApprovalRequested(
                                        runId, sessionId, tickets, clock.nowMs()));

                                CompletableFuture<Void> allTickets = CompletableFuture.allOf(
                                        ticketFutures.toArray(new CompletableFuture[0]));
                                try {
                                    awaitApprovalTickets(allTickets, batchScope);
                                } catch (RunCancelledException ex) {
                                    approvalBridge.clearTickets(tickets);
                                    cancelledMidBatch = true;
                                    break;
                                }
                            } finally {
                                budget.resumeWallClock();
                            }

                            for (CompletableFuture<ToolCallOutput> tf : ticketFutures) {
                                ToolCallOutput resolvedOut = tf.join();
                                completedOutputs.put(resolvedOut.callId(), resolvedOut);
                                sink.onEvent(new RunEvent.ToolCallFinished(
                                        runId, sessionId, activeAgentId, resolvedOut, clock.nowMs()));
                            }

                            remainingCalls.removeIf(req -> completedOutputs.containsKey(req.callId()));
                            if (!remainingCalls.isEmpty() && !scope.isCancelled()) {
                                state.transitionTo(
                                        AgentRunState.EXECUTING_TOOLS,
                                        "Resuming remaining tool calls after approval");
                            }
                        }
                    }
                } finally {
                    cancelPendingSub.cancel();
                }
            }

            // 悬空 tool_call_id 原子保护：若工具执行或审批期间取消/超预算，成对补齐 tool_result(cancelled) 或整组回滚
            if (cancelledMidBatch || scope.isCancelled()) {
                sessionRecord = commitOrRollbackCancelledToolBatch(
                        sessionRecord,
                        activeAgentId,
                        committedMessages,
                        sessionMetadata,
                        assistantToolCallMsg,
                        toolCalls,
                        completedOutputs,
                        scope.cancellationReason());
                return finishCancelled(runId, sessionId, activeAgentId, budget, state, scope.cancellationReason());
            }
            if (batchFatalError != null) {
                sessionRecord = commitOrRollbackCancelledToolBatch(
                        sessionRecord,
                        activeAgentId,
                        committedMessages,
                        sessionMetadata,
                        assistantToolCallMsg,
                        toolCalls,
                        completedOutputs,
                        batchFatalError.detail());
                return finishFailed(runId, sessionId, activeAgentId, budget, state, batchFatalError);
            }

            // 后处理本批次工具结果：Schema 连续错误检测、EscalateToReasoner 真实升级、Handoff 原子边界交接
            Map<String, ToolCallOutput> finalizedOutputs = new LinkedHashMap<>();
            ToolOutcome.Handoff deferredHandoff = null;
            String deferredHandoffCallId = null;
            boolean allSilence = !toolCalls.isEmpty();
            AgentError loopError = null;

            for (ToolCallRequest req : toolCalls) {
                ToolCallOutput out = completedOutputs.get(req.callId());
                if (out == null) {
                    out = syntheticCancelledOutput(req, "Tool output missing after batch execution");
                }

                String errorCode = out.outcome() instanceof ToolOutcome.Failure f ? f.errorCode() : null;
                LoopDetector.DetectionResult schemaCheck =
                        loopDetector.recordToolOutcome(out.toolName(), out.state(), errorCode);
                if (schemaCheck.action() == LoopDetector.Action.TRIP_BREAKER) {
                    loopError = AgentError.of(AgentError.Kind.LOOP_DETECTED, schemaCheck.reason());
                } else if (schemaCheck.action() == LoopDetector.Action.WARN_AND_CORRECT) {
                    pendingCorrectionNote = schemaCheck.correctionPrompt();
                }

                if (!(out.outcome() instanceof ToolOutcome.Silence)) {
                    allSilence = false;
                }

                if (out.outcome() instanceof ToolOutcome.EscalateToReasoner esc) {
                    ToolCallOutput escalatedOut = executeReasonerEscalation(
                            runId, sessionId, activeAgentId, out, esc, scope, budget, state, sink);
                    if (scope.isCancelled()) {
                        finalizedOutputs.put(req.callId(), syntheticCancelledOutput(req, scope.cancellationReason()));
                        sessionRecord = commitOrRollbackCancelledToolBatch(
                                sessionRecord, activeAgentId, committedMessages, sessionMetadata,
                                assistantToolCallMsg, toolCalls, finalizedOutputs, scope.cancellationReason());
                        return finishCancelled(runId, sessionId, activeAgentId, budget, state, scope.cancellationReason());
                    }
                    finalizedOutputs.put(req.callId(), escalatedOut);
                    continue;
                }

                if (out.outcome() instanceof ToolOutcome.Handoff handoff && deferredHandoff == null) {
                    deferredHandoff = handoff;
                    deferredHandoffCallId = req.callId();
                }
                finalizedOutputs.put(req.callId(), out);
            }

            // Handoff 原子边界：保留本批次 tool_result 归属原 Agent，仅对后续推理步切换 activeAgentId（每批次最多执行一次）
            String batchAgentId = activeAgentId;
            AgentError handoffFatalError = null;
            if (deferredHandoff != null && deferredHandoffCallId != null) {
                state.transitionTo(AgentRunState.DELEGATING, "Handoff to " + deferredHandoff.targetCapabilityOrAgentId());
                sink.onEvent(new RunEvent.DelegationStarted(
                        runId,
                        sessionId,
                        "HANDOFF",
                        deferredHandoff.targetCapabilityOrAgentId(),
                        deferredHandoff.summary(),
                        clock.nowMs()));

                HandoffRouter.HandoffDecision decision =
                        handoffRouter.resolveHandoff(batchAgentId, deferredHandoff, budget);
                ToolCallOutput origHandoffOut = finalizedOutputs.get(deferredHandoffCallId);
                if (decision instanceof HandoffRouter.HandoffDecision.Switched switched) {
                    activePlugin = switched.targetPlugin();
                    activeAgentId = switched.record().toAgentId();
                    sessionMetadata.putAll(switched.record().stateDelta());
                    latestHandoffNote = "[Handoff from " + switched.record().fromAgentId()
                            + " to " + activeAgentId + "]: " + switched.record().summary();

                    String handoffJson = encodeHandoffSuccessJson(switched.record());
                    finalizedOutputs.put(
                            deferredHandoffCallId,
                            replaceOutputPayload(origHandoffOut, ToolInvocationState.SUCCEEDED,
                                    ToolOutcome.Respond.json(handoffJson), handoffJson));
                    sink.onEvent(new RunEvent.HandoffOccurred(
                            runId,
                            sessionId,
                            switched.record().fromAgentId(),
                            switched.record().toAgentId(),
                            switched.record().summary(),
                            switched.record().depth(),
                            clock.nowMs()));
                } else if (decision instanceof HandoffRouter.HandoffDecision.Rejected rejected) {
                    ToolError handoffErr = ToolError.precondition(
                            rejected.code(),
                            rejected.reason(),
                            "Continue handling the request with the current agent.");
                    String errJson = encodeFailureJson(handoffErr);
                    finalizedOutputs.put(
                            deferredHandoffCallId,
                            replaceOutputPayload(origHandoffOut, ToolInvocationState.EXEC_FAILED,
                                    new ToolOutcome.Failure(handoffErr), errJson));
                    if (HandoffRouter.CODE_MAX_DEPTH_EXCEEDED.equals(rejected.code())) {
                        handoffFatalError = AgentError.of(AgentError.Kind.BUDGET_EXCEEDED, rejected.reason());
                    }
                }
            }

            // 原子提交本轮 assistant(tool_calls) 与全部配对 tool_result（tool_result 保持归属 batchAgentId）
            long commitNow = clock.nowMs();
            committedMessages.add(assistantToolCallMsg);
            List<ToolSpec> batchVisibleTools = toolPort.listVisibleTools(
                    activeSpec.toolPolicy(), activeSpec.privateTools(), selectedEndpoint.descriptor().capabilities());
            for (ToolCallRequest req : toolCalls) {
                ToolCallOutput out = finalizedOutputs.get(req.callId());
                committedMessages.add(buildToolResultMessage(batchAgentId, req, out, batchVisibleTools, commitNow));
            }
            sessionRecord = saveSession(sessionRecord, activeAgentId, committedMessages, sessionMetadata, commitNow);

            if (loopError != null) {
                return finishFailed(runId, sessionId, activeAgentId, budget, state, loopError);
            }
            if (handoffFatalError != null) {
                return finishFailed(runId, sessionId, activeAgentId, budget, state, handoffFatalError);
            }
            if (allSilence) {
                state.transitionTo(AgentRunState.FINALIZING, "All tool calls resolved silently");
                return finishCompleted(runId, sessionId, activeAgentId, null, budget, state);
            }
        }
    }

    /**
     * 静态历史一致性检查器：扫描会话历史中所有孤立（缺少配对 {@code ToolOutput}）的 {@code tool_call_id}。
     */
    @NonNull
    public static Set<String> findDanglingToolCallIds(@NonNull List<AgentMessage> messages) {
        Objects.requireNonNull(messages, "messages");
        Set<String> pendingCallIds = new LinkedHashSet<>();
        for (AgentMessage msg : messages) {
            if (msg.role() == AgentMessage.Role.ASSISTANT) {
                for (ContentPart part : msg.parts()) {
                    if (part instanceof ContentPart.ToolInvocation inv) {
                        pendingCallIds.add(inv.callId());
                    }
                }
            } else if (msg.role() == AgentMessage.Role.TOOL) {
                for (ContentPart part : msg.parts()) {
                    if (part instanceof ContentPart.ToolOutput out) {
                        pendingCallIds.remove(out.callId());
                    }
                }
            }
        }
        return Collections.unmodifiableSet(pendingCallIds);
    }

    @NonNull
    private ModelStreamOutcome invokeModelEndpoint(
            @NonNull String runId,
            @NonNull String sessionId,
            @NonNull String agentId,
            @NonNull AgentSpec spec,
            @NonNull ResolvedModelEndpoint endpoint,
            @NonNull List<AgentMessage> history,
            @Nullable String dynamicContextNote,
            @NonNull ReasoningConfig reasoningConfig,
            @Nullable ResponseSchema responseSchema,
            double contextWindowScale,
            @NonNull CancellationScope scope,
            @NonNull BudgetGovernor budget,
            @NonNull RunSink sink) {
        List<ToolSpec> visibleTools = endpoint.descriptor().supports(ModelCapability.TOOL_CALLING)
                ? toolPort.listVisibleTools(spec.toolPolicy(), spec.privateTools(), endpoint.descriptor().capabilities())
                : List.of();
        int rawContextWindow = endpoint.descriptor().contextWindow() != null
                ? endpoint.descriptor().contextWindow()
                : DEFAULT_CONTEXT_WINDOW_TOKENS;
        int contextWindow = contextWindowScale < 1.0
                ? Math.max(1_024, (int) Math.round(rawContextWindow * contextWindowScale))
                : rawContextWindow;
        int reservedOutput = endpoint.descriptor().maxOutputTokens() != null
                ? endpoint.descriptor().maxOutputTokens()
                : DEFAULT_RESERVED_OUTPUT_TOKENS;

        String customInstructions = userCustomInstructionsSupplier != null
                ? userCustomInstructionsSupplier.get()
                : null;
        AssembledPrompt assembled = contextPort.assemble(new ContextPort.AssemblyRequest(
                spec,
                hostPersona,
                sessionId,
                history,
                visibleTools,
                endpoint,
                latestUserText(history),
                null,
                customInstructions,
                dynamicContextNote,
                toContextChannelType(spec.descriptor().channel()),
                contextWindow,
                reservedOutput));

        ModelGatewayPort.ChatRequest chatRequest = new ModelGatewayPort.ChatRequest(
                assembled.systemBlocks(),
                assembled.messages(),
                visibleTools,
                null,
                endpoint.descriptor().maxOutputTokens(),
                toGatewayReasoningConfig(reasoningConfig),
                toGatewaySchema(responseSchema),
                assembled.promptCacheKey());

        StringBuilder textBuf = new StringBuilder();
        StringBuilder reasoningBuf = new StringBuilder();
        List<ThinkingBlockData> thinkingBlocks = Collections.synchronizedList(new ArrayList<>());
        List<String> redactedThinkingBlocks = Collections.synchronizedList(new ArrayList<>());
        List<ToolCallRequest> collectedCalls = Collections.synchronizedList(new ArrayList<>());
        Map<String, String> toolThoughtSignatures = new ConcurrentHashMap<>();
        AtomicBoolean visibleEmitted = new AtomicBoolean(false);
        CompletableFuture<ModelStreamOutcome> turnFuture = new CompletableFuture<>();

        AgentSubscription streamSub = modelGateway.streamChat(
                endpoint,
                chatRequest,
                new ModelGatewayPort.ChatListener() {
                    @Override
                    public void onTextDelta(@NonNull String delta) {
                        if (scope.isCancelled() || turnFuture.isDone()) {
                            return;
                        }
                        if (!delta.isEmpty()) {
                            visibleEmitted.set(true);
                            synchronized (textBuf) {
                                textBuf.append(delta);
                            }
                            sink.onEvent(new RunEvent.TextDelta(runId, sessionId, agentId, delta, clock.nowMs()));
                        }
                    }

                    @Override
                    public void onReasoningDelta(@NonNull String delta) {
                        if (scope.isCancelled() || turnFuture.isDone()) {
                            return;
                        }
                        if (!delta.isEmpty()) {
                            String safeDelta = redactText(delta);
                            synchronized (reasoningBuf) {
                                reasoningBuf.append(delta);
                            }
                            sink.onEvent(new RunEvent.ReasoningDelta(runId, sessionId, agentId, safeDelta, clock.nowMs()));
                        }
                    }

                    @Override
                    public void onThinkingBlock(@NonNull String text, @Nullable String signature) {
                        if (scope.isCancelled() || turnFuture.isDone()) {
                            return;
                        }
                        thinkingBlocks.add(new ThinkingBlockData(redactText(text), signature));
                    }

                    @Override
                    public void onRedactedThinkingBlock(@NonNull String data) {
                        if (scope.isCancelled() || turnFuture.isDone()) {
                            return;
                        }
                        redactedThinkingBlocks.add(data);
                    }

                    @Override
                    public void onToolCall(
                            @NonNull String callId,
                            @NonNull String name,
                            @NonNull String argumentsJson) {
                        onToolCall(callId, name, argumentsJson, null);
                    }

                    @Override
                    public void onToolCall(
                            @NonNull String callId,
                            @NonNull String name,
                            @NonNull String argumentsJson,
                            @Nullable String thoughtSignature) {
                        if (scope.isCancelled() || turnFuture.isDone()) {
                            return;
                        }
                        visibleEmitted.set(true);
                        collectedCalls.add(new ToolCallRequest(callId, name, argumentsJson));
                        if (thoughtSignature != null && !thoughtSignature.isBlank()) {
                            toolThoughtSignatures.put(callId, thoughtSignature);
                        }
                    }

                    @Override
                    public void onComplete(
                            @NonNull AgentMessage.FinishReason finishReason,
                            @NonNull AgentUsage usage) {
                        String finalText;
                        String finalReasoning;
                        synchronized (textBuf) {
                            finalText = textBuf.toString();
                        }
                        synchronized (reasoningBuf) {
                            finalReasoning = redactText(reasoningBuf.toString());
                        }
                        List<ThinkingBlockData> tbCopy;
                        synchronized (thinkingBlocks) {
                            tbCopy = List.copyOf(thinkingBlocks);
                        }
                        List<String> rtbCopy;
                        synchronized (redactedThinkingBlocks) {
                            rtbCopy = List.copyOf(redactedThinkingBlocks);
                        }
                        List<ToolCallRequest> callsCopy;
                        synchronized (collectedCalls) {
                            callsCopy = List.copyOf(collectedCalls);
                        }
                        turnFuture.complete(new ModelStreamOutcome(
                                true,
                                finalText,
                                finalReasoning,
                                tbCopy,
                                rtbCopy,
                                callsCopy,
                                Map.copyOf(toolThoughtSignatures),
                                finishReason,
                                usage,
                                null,
                                visibleEmitted.get()));
                    }

                    @Override
                    public void onError(@NonNull AgentError error) {
                        String partialText;
                        String partialReasoning;
                        synchronized (textBuf) {
                            partialText = textBuf.toString();
                        }
                        synchronized (reasoningBuf) {
                            partialReasoning = redactText(reasoningBuf.toString());
                        }
                        turnFuture.complete(new ModelStreamOutcome(
                                false,
                                partialText,
                                partialReasoning,
                                List.of(),
                                List.of(),
                                List.of(),
                                Map.of(),
                                null,
                                AgentUsage.EMPTY,
                                error,
                                visibleEmitted.get()));
                    }
                });

        AgentSubscription cancelReg = scope.registerCancelable(() -> {
            streamSub.cancel();
            turnFuture.cancel(true);
        });
        try {
            long remainingWallMs = budget.remainingWallTimeMs();
            if (remainingWallMs <= 0L) {
                streamSub.cancel();
                throw new WallTimeExceededException(
                        "Wall-time budget exceeded: max=" + budget.budget().maxWallTimeMs() + "ms");
            }
            long stepTimeoutMs = Math.min(budget.budget().stepTimeoutMs(), remainingWallMs);
            boolean cappedByStepTimeout = budget.budget().stepTimeoutMs() < remainingWallMs;
            ModelStreamOutcome outcome = awaitFutureWithTimeout(
                    turnFuture, scope, stepTimeoutMs, cappedByStepTimeout);
            if (outcome.success() && !outcome.usage().isEmpty()) {
                contextPort.recordActualUsage(assembled.budgetReport().estimatedTotalTokens(), outcome.usage());
            }
            return outcome;
        } catch (RunCancelledException ex) {
            streamSub.cancel();
            return new ModelStreamOutcome(
                    false, "", "", List.of(), List.of(), List.of(), Map.of(),
                    AgentMessage.FinishReason.CANCELLED, AgentUsage.EMPTY, null, visibleEmitted.get());
        } catch (StepTimeoutException ex) {
            streamSub.cancel();
            AgentError timeoutErr = new AgentError(
                    AgentError.Kind.TOOL_TIMEOUT,
                    AgentError.Kind.TOOL_TIMEOUT.name(),
                    ex.getMessage(),
                    true,
                    -1L);
            return new ModelStreamOutcome(
                    false, "", "", List.of(), List.of(), List.of(), Map.of(),
                    null, AgentUsage.EMPTY, timeoutErr, visibleEmitted.get());
        } catch (WallTimeExceededException ex) {
            streamSub.cancel();
            return new ModelStreamOutcome(
                    false, "", "", List.of(), List.of(), List.of(), Map.of(),
                    null, AgentUsage.EMPTY,
                    AgentError.of(AgentError.Kind.BUDGET_EXCEEDED, ex.getMessage()),
                    visibleEmitted.get());
        } finally {
            cancelReg.cancel();
        }
    }

    @NonNull
    private ToolCallOutput executeReasonerEscalation(
            @NonNull String runId,
            @NonNull String sessionId,
            @NonNull String activeAgentId,
            @NonNull ToolCallOutput originalOutput,
            @NonNull ToolOutcome.EscalateToReasoner escalation,
            @NonNull CancellationScope parentScope,
            @NonNull BudgetGovernor budget,
            @NonNull StateTracker state,
            @NonNull RunSink sink) {
        state.transitionTo(AgentRunState.DELEGATING, "Escalating to reasoner: " + escalation.goal());
        sink.onEvent(new RunEvent.DelegationStarted(
                runId,
                sessionId,
                "REASONER_ESCALATION",
                activeAgentId,
                escalation.goal(),
                clock.nowMs()));

        if (reasonerEscalator == null) {
            ToolError unavailableErr = ToolError.precondition(
                    "REASONER_UNAVAILABLE",
                    "No ReasonerEscalator configured",
                    "Continue answering directly without waiting for deep reasoning.");
            String errJson = encodeFailureJson(unavailableErr);
            return replaceOutputPayload(
                    originalOutput,
                    ToolInvocationState.EXEC_FAILED,
                    new ToolOutcome.Failure(unavailableErr),
                    errJson);
        }

        try (CancellationScope reasonerScope = parentScope.createChild("reasoner:" + originalOutput.callId())) {
            ReasonerEscalator.EscalationRequest req = new ReasonerEscalator.EscalationRequest(
                    runId,
                    sessionId,
                    activeAgentId,
                    escalation.goal(),
                    escalation.extraContext(),
                    escalation.urgency(),
                    reasonerScope);
            CompletableFuture<ReasonerEscalator.EscalationResult> future = reasonerEscalator.escalate(req);
            ReasonerEscalator.EscalationResult result;
            try {
                result = awaitFuture(future, reasonerScope, budget);
            } catch (RunCancelledException ex) {
                return syntheticCancelledOutput(
                        new ToolCallRequest(originalOutput.callId(), originalOutput.toolName(), "{}"),
                        parentScope.cancellationReason());
            } catch (WallTimeExceededException ex) {
                String timeoutMsg = ex.getMessage() != null && !ex.getMessage().isBlank()
                        ? ex.getMessage()
                        : "Reasoner timed out";
                ToolError timeoutErr = ToolError.transientFailure(
                        "REASONER_TIMEOUT",
                        timeoutMsg,
                        "Summarize available context or ask the user whether to retry deep reasoning.");
                String errJson = encodeFailureJson(timeoutErr);
                return replaceOutputPayload(
                        originalOutput,
                        ToolInvocationState.EXEC_FAILED,
                        new ToolOutcome.Failure(timeoutErr),
                        errJson);
            }

            if (result != null && !result.usage().isEmpty()) {
                budget.recordUsage(result.usage());
            }
            if (result != null && result.ok()) {
                String cleanAnalysis = redactText(result.analysisText());
                String json = encodeEscalationResultJson(escalation.goal(), cleanAnalysis);
                return replaceOutputPayload(
                        originalOutput,
                        ToolInvocationState.SUCCEEDED,
                        ToolOutcome.Respond.json(json),
                        json);
            }
            String errMsg = result != null ? result.analysisText() : "Reasoner returned empty result";
            ToolError failErr = ToolError.internal(
                    "REASONER_FAILED",
                    errMsg,
                    "Continue answering directly or inform the user that deep reasoning failed.");
            String errJson = encodeFailureJson(failErr);
            return replaceOutputPayload(
                    originalOutput,
                    ToolInvocationState.EXEC_FAILED,
                    new ToolOutcome.Failure(failErr),
                    errJson);
        }
    }

    @NonNull
    private AgentSessionRecord commitOrRollbackCancelledToolBatch(
            @NonNull AgentSessionRecord currentRecord,
            @NonNull String activeAgentId,
            @NonNull List<AgentMessage> committedMessages,
            @NonNull Map<String, String> sessionMetadata,
            @NonNull AgentMessage assistantToolCallMsg,
            @NonNull List<ToolCallRequest> toolCalls,
            @NonNull Map<String, ToolCallOutput> completedOutputs,
            @Nullable String cancelReason) {
        // 若尚未产生任何部分工具输出，整组回滚：绝不向 SessionStore 写入孤立 assistant(tool_calls)
        if (completedOutputs.isEmpty()) {
            return currentRecord;
        }
        // 若已有部分工具执行完成，则为所有未完成的 tool_call_id 原子补齐 tool_result(cancelled) 成对落盘
        long now = clock.nowMs();
        committedMessages.add(assistantToolCallMsg);
        for (ToolCallRequest req : toolCalls) {
            ToolCallOutput out = completedOutputs.get(req.callId());
            if (out == null) {
                out = syntheticCancelledOutput(req, cancelReason);
            }
            committedMessages.add(buildToolResultMessage(activeAgentId, req, out, List.of(), now));
        }
        return saveSession(currentRecord, activeAgentId, committedMessages, sessionMetadata, now);
    }

    @NonNull
    private AgentSessionRecord saveSession(
            @NonNull AgentSessionRecord current,
            @NonNull String activeAgentId,
            @NonNull List<AgentMessage> messages,
            @NonNull Map<String, String> metadata,
            long nowMs) {
        AgentSessionRecord updated = new AgentSessionRecord(
                current.sessionId(),
                activeAgentId,
                current.title(),
                messages,
                metadata,
                current.createdAtMs(),
                nowMs,
                current.pinned());
        sessionStore.save(updated);
        return updated;
    }

    @NonNull
    private AgentError resolveNoHealthyEndpointError(
            @NonNull String agentId,
            @NonNull ModelRequirement requirement,
            @Nullable ModelRef modelOverride) {
        ModelResolution diag = modelRouter.resolve(agentId, requirement, modelOverride);
        if (diag instanceof ModelResolution.NotConfigured nc) {
            return AgentError.of(AgentError.Kind.MODEL_NOT_CONFIGURED, nc.reason());
        }
        if (diag instanceof ModelResolution.MissingCapability mc) {
            return AgentError.of(AgentError.Kind.MODEL_INCOMPATIBLE, mc.reason());
        }
        if (diag instanceof ModelResolution.Resolved resolved && modelRouter instanceof ModelRouter router) {
            long rem = router.circuitBreaker().remainingCooldownMs(resolved.endpoint().descriptor().ref());
            if (router.circuitBreaker().isRateLimited(resolved.endpoint().descriptor().ref())) {
                return AgentError.rateLimited("All compatible model endpoints are rate-limited", rem);
            }
            return AgentError.of(AgentError.Kind.UPSTREAM_UNAVAILABLE,
                    "All compatible model endpoints are currently circuit-open (remainingMs=" + rem + ")");
        }
        return AgentError.of(AgentError.Kind.UPSTREAM_UNAVAILABLE, "No healthy model endpoint available");
    }

    @NonNull
    private String redactText(@NonNull String text) {
        if (policyPort != null) {
            return policyPort.redactText(text);
        }
        return textRedactor.apply(text);
    }

    private void deleteCheckpointIfPresent(@NonNull String runId) {
        if (checkpointStore != null) {
            try {
                checkpointStore.delete(runId);
            } catch (RuntimeException ex) {
                logger.w(TAG, "Failed to delete checkpoint for run=" + runId + ": " + ex.getMessage());
            }
        }
    }

    /**
     * 检查并响应协作式暂停请求：原子持久化 {@link RunCheckpoint}、冻结 {@link BudgetGovernor} 墙钟、
     * 迁移至 {@link AgentRunState#PAUSED} 挂起等待，恢复后解冻墙钟并回到 {@code resumeTargetState}。
     *
     * @return {@code true} 表示正常继续执行（未暂停或已成功恢复）；{@code false} 表示等待期间被取消
     */
    private boolean awaitPauseIfRequested(
            @NonNull String runId,
            @NonNull String sessionId,
            @NonNull String activeAgentId,
            @NonNull BudgetGovernor budget,
            @NonNull StateTracker state,
            @NonNull CancellationScope scope,
            @Nullable PauseGate pauseGate,
            @Nullable String dynamicContextNote,
            @NonNull StringBuilder steeringNotes,
            @NonNull AgentRunState resumeTargetState) {
        if (pauseGate == null || !pauseGate.isPauseRequested()) {
            return true;
        }
        String pauseReason = pauseGate.pauseReason();
        if (checkpointStore != null) {
            RunCheckpoint checkpoint = new RunCheckpoint(
                    runId,
                    sessionId,
                    activeAgentId,
                    AgentRunState.PAUSED,
                    budget.reasoningSteps(),
                    budget.toolCallCount(),
                    budget.handoffCount(),
                    pauseReason,
                    dynamicContextNote,
                    clock.nowMs());
            checkpointStore.save(checkpoint);
        }
        budget.pauseWallClock();
        try {
            state.transitionTo(AgentRunState.PAUSED, pauseReason != null ? pauseReason : "Paused");
            String resumeNote = pauseGate.awaitResume(scope);
            if (scope.isCancelled()) {
                return false;
            }
            if (resumeNote != null && !resumeNote.isBlank()) {
                appendSteeringInstruction(steeringNotes, resumeNote);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        } finally {
            budget.resumeWallClock();
        }
        if (scope.isCancelled()) {
            return false;
        }
        state.transitionTo(resumeTargetState, "Resumed from checkpoint");
        return true;
    }

    private static void drainPendingSteering(
            @Nullable Queue<String> pendingSteering,
            @NonNull StringBuilder steeringNotes) {
        if (pendingSteering == null) {
            return;
        }
        String next;
        while ((next = pendingSteering.poll()) != null) {
            if (!next.isBlank()) {
                appendSteeringInstruction(steeringNotes, next.trim());
            }
        }
    }

    private static void appendSteeringInstruction(
            @NonNull StringBuilder steeringNotes,
            @NonNull String instruction) {
        if (steeringNotes.length() == 0) {
            steeringNotes.append("[Steering Instructions]");
        }
        steeringNotes.append("\n- ").append(instruction);
    }

    private static boolean isPreFirstTokenRetryable(@NonNull AgentError error) {
        return switch (error.kind()) {
            case RATE_LIMITED, UPSTREAM_UNAVAILABLE, TRANSPORT_DROPPED, TOOL_TIMEOUT -> true;
            default -> error.retryable();
        };
    }

    private static long computeBackoffDelayMs(
            @NonNull AgentError error,
            int retryRound,
            @NonNull BudgetGovernor budget) {
        long remaining = budget.remainingWallTimeMs();
        if (remaining <= 0L) {
            return -1L;
        }
        long initialMs = budget.budget().retryInitialBackoffMs();
        long maxMs = budget.budget().retryMaxBackoffMs();
        long delayMs;
        if (error.retryAfterMs() > 0L) {
            delayMs = Math.min(error.retryAfterMs(), maxMs);
        } else {
            long exp = initialMs;
            int shift = Math.min(retryRound, 10);
            for (int i = 0; i < shift; i++) {
                if (exp >= maxMs) {
                    exp = maxMs;
                    break;
                }
                exp = Math.min(maxMs, exp * 2L);
            }
            long jitterBound = Math.max(1L, exp / 4L);
            long jitter = jitterBound > 1L ? ThreadLocalRandom.current().nextLong(jitterBound) : 0L;
            delayMs = Math.min(maxMs, exp + jitter);
        }
        return Math.min(delayMs, remaining);
    }

    private enum BackoffWaitResult {
        COMPLETED,
        CANCELLED,
        PAUSED
    }

    @NonNull
    private static BackoffWaitResult sleepBackoffInterruptibly(
            long delayMs,
            @NonNull CancellationScope scope,
            @Nullable PauseGate pauseGate) {
        long remaining = Math.max(0L, delayMs);
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(remaining);
        while (remaining > 0L) {
            if (scope.isCancelled()) {
                return BackoffWaitResult.CANCELLED;
            }
            if (pauseGate != null && pauseGate.isPauseRequested()) {
                return BackoffWaitResult.PAUSED;
            }
            long slice = Math.min(BACKOFF_POLL_SLICE_MS, remaining);
            try {
                Thread.sleep(slice);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return BackoffWaitResult.CANCELLED;
            }
            long leftNanos = deadlineNanos - System.nanoTime();
            remaining = leftNanos <= 0L ? 0L : TimeUnit.NANOSECONDS.toMillis(leftNanos);
        }
        if (scope.isCancelled()) {
            return BackoffWaitResult.CANCELLED;
        }
        if (pauseGate != null && pauseGate.isPauseRequested()) {
            return BackoffWaitResult.PAUSED;
        }
        return BackoffWaitResult.COMPLETED;
    }

    /**
     * 命中 {@link AgentError.Kind#CONTEXT_LENGTH} 时的紧急历史裁剪：
     * 保留最近一轮安全配对消息（绝不切断 {@code assistant(tool_calls)} 与配对 {@code tool} 边界）。
     */
    @NonNull
    private static List<AgentMessage> emergencyTrimHistory(@NonNull List<AgentMessage> fullHistory) {
        if (fullHistory.size() <= 2) {
            return fullHistory;
        }
        int keepFrom = Math.max(0, fullHistory.size() / 2);
        // 避免从孤立的 TOOL 结果开始，向前寻找安全的 USER 或非 TOOL 起点
        while (keepFrom < fullHistory.size() - 1
                && fullHistory.get(keepFrom).role() == AgentMessage.Role.TOOL) {
            keepFrom++;
        }
        List<AgentMessage> trimmed = new ArrayList<>(fullHistory.subList(keepFrom, fullHistory.size()));
        if (trimmed.isEmpty()) {
            return List.of(fullHistory.get(fullHistory.size() - 1));
        }
        return trimmed;
    }

    @NonNull
    private RunResult finishCompleted(
            @NonNull String runId,
            @NonNull String sessionId,
            @NonNull String finalAgentId,
            @Nullable AgentMessage finalAssistantMessage,
            @NonNull BudgetGovernor budget,
            @NonNull StateTracker state) {
        state.transitionTo(AgentRunState.COMPLETED, "Run completed");
        RunResult result = new RunResult(
                runId,
                sessionId,
                finalAgentId,
                AgentRunState.COMPLETED,
                finalAssistantMessage,
                budget.totalUsage(),
                budget.reasoningSteps(),
                budget.toolCallCount(),
                budget.handoffCount(),
                null,
                budget.elapsedMs());
        state.emitCompleted(result);
        return result;
    }

    @NonNull
    private RunResult finishFailed(
            @NonNull String runId,
            @NonNull String sessionId,
            @NonNull String finalAgentId,
            @NonNull BudgetGovernor budget,
            @NonNull StateTracker state,
            @NonNull AgentError error) {
        state.transitionTo(AgentRunState.FAILED, error.detail() != null ? error.detail() : error.code());
        RunResult result = new RunResult(
                runId,
                sessionId,
                finalAgentId,
                AgentRunState.FAILED,
                null,
                budget.totalUsage(),
                budget.reasoningSteps(),
                budget.toolCallCount(),
                budget.handoffCount(),
                error,
                budget.elapsedMs());
        state.emitCompleted(result);
        return result;
    }

    @NonNull
    private RunResult finishCancelled(
            @NonNull String runId,
            @NonNull String sessionId,
            @NonNull String finalAgentId,
            @NonNull BudgetGovernor budget,
            @NonNull StateTracker state,
            @Nullable String reason) {
        state.transitionTo(AgentRunState.CANCELLED, reason != null ? reason : "Cancelled");
        RunResult result = new RunResult(
                runId,
                sessionId,
                finalAgentId,
                AgentRunState.CANCELLED,
                null,
                budget.totalUsage(),
                budget.reasoningSteps(),
                budget.toolCallCount(),
                budget.handoffCount(),
                null,
                budget.elapsedMs());
        state.emitCompleted(result);
        return result;
    }

    private <T> T awaitFuture(
            @NonNull CompletableFuture<T> future,
            @NonNull CancellationScope scope,
            @NonNull BudgetGovernor budget)
            throws RunCancelledException, WallTimeExceededException {
        if (scope.isCancelled()) {
            future.cancel(true);
            throw new RunCancelledException();
        }
        long remainingMs = budget.remainingWallTimeMs();
        if (remainingMs <= 0L) {
            future.cancel(true);
            throw new WallTimeExceededException("Wall-time budget exceeded: max=" + budget.budget().maxWallTimeMs() + "ms");
        }
        try {
            return awaitFutureWithTimeout(future, scope, remainingMs, false);
        } catch (StepTimeoutException impossible) {
            throw new WallTimeExceededException(impossible.getMessage());
        }
    }

    private <T> T awaitFutureWithTimeout(
            @NonNull CompletableFuture<T> future,
            @NonNull CancellationScope scope,
            long timeoutMs,
            boolean isStepTimeout)
            throws RunCancelledException, WallTimeExceededException, StepTimeoutException {
        if (scope.isCancelled()) {
            future.cancel(true);
            throw new RunCancelledException();
        }
        if (timeoutMs <= 0L) {
            future.cancel(true);
            throw new WallTimeExceededException("Wall-time budget exceeded");
        }
        AgentSubscription cancelHook = scope.registerCancelable(() -> future.cancel(true));
        try {
            return future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (CancellationException ex) {
            throw new RunCancelledException();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new RunCancelledException();
        } catch (TimeoutException ex) {
            future.cancel(true);
            if (isStepTimeout) {
                throw new StepTimeoutException("Model reasoning step timed out after " + timeoutMs + "ms");
            }
            throw new WallTimeExceededException("Wall-time budget exceeded while awaiting async operation");
        } catch (ExecutionException ex) {
            if (scope.isCancelled()) {
                throw new RunCancelledException();
            }
            Throwable cause = ex.getCause();
            throw new IllegalStateException(
                    cause != null ? cause.getMessage() : "Async operation failed",
                    cause != null ? cause : ex);
        } finally {
            cancelHook.cancel();
        }
    }

    private void awaitApprovalTickets(
            @NonNull CompletableFuture<Void> allTickets,
            @NonNull CancellationScope scope)
            throws RunCancelledException {
        if (scope.isCancelled()) {
            allTickets.cancel(true);
            throw new RunCancelledException();
        }
        AgentSubscription cancelHook = scope.registerCancelable(() -> allTickets.cancel(true));
        try {
            allTickets.get();
        } catch (CancellationException ex) {
            throw new RunCancelledException();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new RunCancelledException();
        } catch (ExecutionException ex) {
            if (scope.isCancelled()) {
                throw new RunCancelledException();
            }
            Throwable cause = ex.getCause();
            throw new IllegalStateException(
                    cause != null ? cause.getMessage() : "Approval wait failed",
                    cause != null ? cause : ex);
        } finally {
            cancelHook.cancel();
        }
    }

    private static void appendReasoningParts(
            @NonNull List<ContentPart> parts,
            @NonNull ModelStreamOutcome outcome) {
        if (!outcome.thinkingBlocks().isEmpty()) {
            for (ThinkingBlockData tb : outcome.thinkingBlocks()) {
                parts.add(new ContentPart.Reasoning(tb.text(), tb.signature()));
            }
        } else if (!outcome.reasoning().isEmpty()) {
            parts.add(new ContentPart.Reasoning(outcome.reasoning()));
        }
        for (String redacted : outcome.redactedThinkingBlocks()) {
            parts.add(new ContentPart.RedactedReasoning(redacted));
        }
    }

    @NonNull
    private static AgentMessage buildAssistantToolCallMessage(
            @NonNull String agentId,
            @NonNull String modelLabel,
            @NonNull ModelStreamOutcome streamOutcome,
            @NonNull String assistantText,
            @NonNull List<ToolCallRequest> toolCalls,
            @NonNull AgentUsage usage,
            long nowMs) {
        List<ContentPart> parts = new ArrayList<>();
        appendReasoningParts(parts, streamOutcome);
        if (!assistantText.isEmpty()) {
            parts.add(new ContentPart.Text(assistantText));
        }
        for (ToolCallRequest call : toolCalls) {
            String thoughtSig = streamOutcome.toolThoughtSignatures().get(call.callId());
            parts.add(new ContentPart.ToolInvocation(call.callId(), call.toolName(), call.rawArgumentsJson(), thoughtSig));
        }
        return new AgentMessage(
                newMessageId(),
                AgentMessage.Role.ASSISTANT,
                parts,
                AgentMessage.Status.COMPLETE,
                agentId,
                modelLabel,
                usage,
                null,
                AgentMessage.FinishReason.TOOL_CALLS,
                nowMs,
                nowMs);
    }

    @NonNull
    private List<ToolCallRequest> normalizeToolCalls(
            @NonNull List<ToolCallRequest> rawCalls,
            @NonNull List<ToolSpec> visibleTools) {
        if (rawCalls.isEmpty()) {
            return rawCalls;
        }
        List<ToolCallRequest> normalized = new ArrayList<>(rawCalls.size());
        for (ToolCallRequest call : rawCalls) {
            String canonical = resolveCanonicalToolName(call.toolName(), visibleTools);
            if (canonical.equals(call.toolName())) {
                normalized.add(call);
            } else {
                normalized.add(new ToolCallRequest(call.callId(), canonical, call.rawArgumentsJson()));
            }
        }
        return List.copyOf(normalized);
    }

    @NonNull
    private String resolveCanonicalToolName(
            @NonNull String requestedName,
            @NonNull List<ToolSpec> visibleTools) {
        for (ToolSpec spec : visibleTools) {
            if (spec.name().equals(requestedName)) {
                return requestedName;
            }
        }
        String portResolved = toolPort.resolveCanonicalToolName(requestedName);
        if (!portResolved.equals(requestedName)) {
            return portResolved;
        }
        String suffix = "__" + requestedName;
        String uniqueMatch = null;
        for (ToolSpec spec : visibleTools) {
            if (spec.name().endsWith(suffix)) {
                if (uniqueMatch != null) {
                    return requestedName;
                }
                uniqueMatch = spec.name();
            }
        }
        return uniqueMatch != null ? uniqueMatch : requestedName;
    }

    @NonNull
    private static ContextPort.ChannelType toContextChannelType(@NonNull ExecutionChannel channel) {
        // Any turn executing inside ReasoningLoop is an HTTP/text turn, never a live realtime audio WebSocket.
        return channel == ExecutionChannel.BACKGROUND_WORKFLOW
                ? ContextPort.ChannelType.BACKGROUND_STRUCTURED
                : ContextPort.ChannelType.TEXT;
    }

    @NonNull
    private AgentMessage buildToolResultMessage(
            @NonNull String agentId,
            @NonNull ToolCallRequest request,
            @NonNull ToolCallOutput output,
            @NonNull List<ToolSpec> visibleTools,
            long nowMs) {
        boolean isError = !output.state().isSuccess() || output.outcome() instanceof ToolOutcome.Failure;
        ToolSpec matchedSpec = null;
        for (ToolSpec spec : visibleTools) {
            if (spec.name().equals(output.toolName()) || spec.name().equals(request.toolName())) {
                matchedSpec = spec;
                break;
            }
        }
        ToolPort.ToolSourceMapping sourceMapping = toolPort.resolveToolSource(output.toolName());
        String displayName = ToolTraceSummarizer.resolveDisplayName(output.toolName(), sourceMapping, matchedSpec);
        ToolCategory category = matchedSpec != null ? matchedSpec.category() : ToolCategory.EXTERNAL_SERVICE;
        ToolOrigin origin = sourceMapping != null
                ? sourceMapping.origin()
                : (matchedSpec != null ? matchedSpec.origin() : ToolOrigin.HOST_ENDPOINT);
        ToolTraceStatus traceStatus;
        String errorCode = null;
        String errorMessage = null;
        if (output.state() == ToolInvocationState.CANCELLED) {
            traceStatus = ToolTraceStatus.CANCELLED;
            if (output.outcome() instanceof ToolOutcome.Failure f) {
                errorCode = f.errorCode();
                errorMessage = f.message();
            }
        } else if (output.outcome() instanceof ToolOutcome.Failure f) {
            traceStatus = ToolTraceStatus.FAILED;
            errorCode = f.errorCode();
            errorMessage = f.message();
        } else if (isError) {
            traceStatus = ToolTraceStatus.FAILED;
            errorCode = output.state().name();
            errorMessage = ToolTraceSummarizer.summarizeResult(output.outputJson(), true);
        } else {
            traceStatus = ToolTraceStatus.COMPLETED;
        }
        String explicitDisplaySummary = output.outcome() instanceof ToolOutcome.Respond r
                ? r.displaySummary()
                : null;
        String summary = errorMessage != null && !errorMessage.isBlank()
                ? errorMessage
                : (explicitDisplaySummary != null && !explicitDisplaySummary.isBlank()
                        ? explicitDisplaySummary
                        : ToolTraceSummarizer.summarizeResult(output.outputJson(), isError));
        long startedAtMs = Math.max(0L, nowMs - output.durationMs());
        ContentPart.ToolTrace trace = new ContentPart.ToolTrace(
                request.callId(),
                output.toolName(),
                displayName,
                category,
                origin,
                traceStatus,
                new ContentPart.ToolTrace.Payload(request.rawArgumentsJson(), output.outputJson(), summary),
                (errorCode != null || errorMessage != null)
                        ? new ContentPart.ToolTrace.FailureDetail(errorCode, errorMessage)
                        : null,
                new ContentPart.ToolTrace.Metrics(startedAtMs, output.durationMs(), output.retryCount()));

        List<ContentPart> parts = new ArrayList<>();
        parts.add(trace);
        parts.add(new ContentPart.ToolOutput(request.callId(), output.toolName(), output.outputJson(), isError));
        if (output.outcome() instanceof ToolOutcome.Respond respond) {
            for (ContentPart attachment : respond.attachments()) {
                if (attachment instanceof ContentPart.Image) {
                    parts.add(attachment);
                }
            }
        }
        return new AgentMessage(
                newMessageId(),
                AgentMessage.Role.TOOL,
                parts,
                AgentMessage.Status.COMPLETE,
                agentId,
                null,
                AgentUsage.EMPTY,
                null,
                null,
                nowMs,
                nowMs);
    }

    @NonNull
    private static ToolCallOutput syntheticCancelledOutput(
            @NonNull ToolCallRequest request,
            @Nullable String reason) {
        String msg = reason != null && !reason.isBlank() ? reason : "Run cancelled before tool completion";
        ToolError cancelErr = ToolError.precondition("TOOL_CANCELLED", msg);
        String json = encodeFailureJson(cancelErr);
        return new ToolCallOutput(
                request.callId(),
                request.toolName(),
                ToolInvocationState.CANCELLED,
                new ToolOutcome.Failure(cancelErr),
                json,
                null,
                0L,
                0);
    }

    @NonNull
    private static ToolCallOutput replaceOutputPayload(
            @Nullable ToolCallOutput base,
            @NonNull ToolInvocationState nextState,
            @NonNull ToolOutcome nextOutcome,
            @NonNull String nextJson) {
        if (base == null) {
            throw new IllegalStateException("Missing base ToolCallOutput");
        }
        return new ToolCallOutput(
                base.callId(),
                base.toolName(),
                nextState,
                nextOutcome,
                nextJson,
                base.artifactUri(),
                base.durationMs(),
                base.retryCount());
    }

    @NonNull
    private static AgentMessage replaceUserText(
            @NonNull AgentMessage original,
            @NonNull String sanitizedText,
            long nowMs) {
        List<ContentPart> nextParts = new ArrayList<>();
        boolean replaced = false;
        for (ContentPart part : original.parts()) {
            if (!replaced && part instanceof ContentPart.Text) {
                nextParts.add(new ContentPart.Text(sanitizedText));
                replaced = true;
            } else {
                nextParts.add(part);
            }
        }
        if (!replaced) {
            nextParts.add(new ContentPart.Text(sanitizedText));
        }
        return original.withPartsAndStatus(nextParts, original.status(), original.usage(),
                original.error(), original.finishReason(), nowMs);
    }

    @Nullable
    private static String latestUserText(@NonNull List<AgentMessage> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            AgentMessage m = messages.get(i);
            if (m.role() == AgentMessage.Role.USER) {
                String text = m.plainText().trim();
                if (!text.isEmpty()) {
                    return text;
                }
            }
        }
        return null;
    }

    @Nullable
    private static String combineDynamicNotes(
            @Nullable String baseNote,
            @Nullable String handoffNote,
            @Nullable String correctionNote,
            @Nullable String steeringNote) {
        StringBuilder sb = new StringBuilder();
        appendNote(sb, baseNote);
        appendNote(sb, handoffNote);
        appendNote(sb, correctionNote);
        appendNote(sb, steeringNote);
        return sb.length() == 0 ? null : sb.toString();
    }

    private static void appendNote(@NonNull StringBuilder sb, @Nullable String note) {
        if (note == null || note.isBlank()) {
            return;
        }
        if (sb.length() > 0) {
            sb.append("\n\n");
        }
        sb.append(note.trim());
    }

    @NonNull
    private static ModelGatewayPort.ReasoningConfig toGatewayReasoningConfig(@NonNull ReasoningConfig cfg) {
        if (!cfg.enabled()) {
            return ModelGatewayPort.ReasoningConfig.DISABLED;
        }
        ModelGatewayPort.ReasoningEffort effort = switch (cfg.effort()) {
            case MINIMAL -> ModelGatewayPort.ReasoningEffort.MINIMAL;
            case LOW -> ModelGatewayPort.ReasoningEffort.LOW;
            case MEDIUM -> ModelGatewayPort.ReasoningEffort.MEDIUM;
            case HIGH -> ModelGatewayPort.ReasoningEffort.HIGH;
        };
        return new ModelGatewayPort.ReasoningConfig(true, effort, cfg.budgetTokens());
    }

    @Nullable
    private static ModelGatewayPort.StructuredOutputSchema toGatewaySchema(@Nullable ResponseSchema schema) {
        if (schema == null) {
            return null;
        }
        return new ModelGatewayPort.StructuredOutputSchema(schema.name(), schema.jsonSchema(), schema.strict());
    }

    @NonNull
    private static String encodeHandoffSuccessJson(@NonNull HandoffRouter.HandoffRecord record) {
        try {
            return new JSONObject()
                    .put("ok", true)
                    .put("handoff_completed", true)
                    .put("from_agent", record.fromAgentId())
                    .put("to_agent", record.toAgentId())
                    .put("summary", record.summary())
                    .put("depth", record.depth())
                    .toString();
        } catch (JSONException ignored) {
            return "{\"ok\":true,\"handoff_completed\":true}";
        }
    }

    @NonNull
    private static String encodeEscalationResultJson(@NonNull String goal, @NonNull String analysis) {
        try {
            return new JSONObject()
                    .put("ok", true)
                    .put("escalated_goal", goal)
                    .put("analysis", analysis)
                    .toString();
        } catch (JSONException ignored) {
            return "{\"ok\":true}";
        }
    }

    @NonNull
    private static String encodeFailureJson(@NonNull ToolError error) {
        return ToolErrorJson.encode(error);
    }

    @NonNull
    private static String newMessageId() {
        return "msg_" + UUID.randomUUID().toString().replace("-", "");
    }

    private static final class StateTracker {
        private final String runId;
        private final String sessionId;
        private final AgentClock clock;
        private final RunSink sink;
        private AgentRunState current = AgentRunState.QUEUED;

        StateTracker(
                @NonNull String runId,
                @NonNull String sessionId,
                @NonNull AgentClock clock,
                @NonNull RunSink sink) {
            this.runId = runId;
            this.sessionId = sessionId;
            this.clock = clock;
            this.sink = sink;
        }

        void transitionTo(@NonNull AgentRunState next, @Nullable String reason) {
            if (current == next || current.isTerminal()) {
                return;
            }
            if (!current.canTransitionTo(next)) {
                throw new IllegalStateException("Illegal AgentRunState transition: " + current + " -> " + next);
            }
            AgentRunState prev = current;
            current = next;
            sink.onStateChanged(prev, next, reason);
            sink.onEvent(new RunEvent.StateChanged(runId, sessionId, prev, next, reason, clock.nowMs()));
        }

        void emitCompleted(@NonNull RunResult result) {
            sink.onEvent(new RunEvent.RunCompleted(runId, sessionId, result, clock.nowMs()));
        }
    }

    private static final class RunCancelledException extends Exception {
    }

    private static final class WallTimeExceededException extends Exception {
        WallTimeExceededException(@NonNull String message) {
            super(message);
        }
    }

    private static final class StepTimeoutException extends Exception {
        StepTimeoutException(@NonNull String message) {
            super(message);
        }
    }
}
