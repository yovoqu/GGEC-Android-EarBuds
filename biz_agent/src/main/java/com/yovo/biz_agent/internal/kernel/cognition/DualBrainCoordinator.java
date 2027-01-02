package com.yovo.biz_agent.internal.kernel.cognition;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.internal.kernel.background.BackgroundLoopRunner;
import com.yovo.biz_agent.internal.kernel.security.SecretRedactor;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.MemoryService;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.internal.port.ModelRoutingPort;
import com.yovo.biz_agent.internal.port.PolicyPort;
import com.yovo.biz_agent.internal.port.ToolPort;
import com.yovo.biz_agent.model.agent.Modality;
import com.yovo.biz_agent.model.cognition.SlowBrainTaskStatus;
import com.yovo.biz_agent.model.cognition.WorkingBeliefSnapshot;
import com.yovo.biz_agent.model.context.PromptBlock;
import com.yovo.biz_agent.model.context.PromptZone;
import com.yovo.biz_agent.model.memory.MemoryEpisode;
import com.yovo.biz_agent.model.memory.MemoryHit;
import com.yovo.biz_agent.model.memory.MemoryQuery;
import com.yovo.biz_agent.model.memory.MemoryScope;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelCapabilitySlot;
import com.yovo.biz_agent.model.model.ModelRequirement;
import com.yovo.biz_agent.model.model.ModelResolution;
import com.yovo.biz_agent.model.model.ModelRole;
import com.yovo.biz_agent.model.model.ModelTier;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.policy.PolicyVerdict;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.tool.ToolCallOutput;
import com.yovo.biz_agent.model.tool.ToolCallRequest;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolPolicy;
import com.yovo.biz_agent.model.tool.ToolSpec;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 大小脑双认知协调器（System 1 Talker ↔ System 2 Reasoner）：
 * <ul>
 *   <li>接收 System 1 的复杂任务升级请求，按强类型 {@link SlowBrainTaskStatus} 单调推进全过程状态；</li>
 *   <li>优先绑定 {@link ModelCapabilitySlot#DEFAULT_REASONER}，支持多步推理 + 只读安全工具检索 + 任务取消；</li>
 *   <li>同时提供非阻塞异步接口（实时语音快脑调用）与 {@link CompletableFuture} 句柄（文本主循环同步汇聚）；</li>
 *   <li>为 {@link WorkingBeliefState} 的唯一任务状态写者，成果投递后通过 {@link #markInsightDelivered(String)} 消费闭环。</li>
 * </ul>
 */
public final class DualBrainCoordinator {

    private static final String TAG = "DualBrainCoordinator";
    private static final long REASONER_STEP_TIMEOUT_SEC = 45L;
    private static final long TOOL_STEP_TIMEOUT_SEC = 20L;
    private static final int MAX_SYSTEM2_STEPS = 4;

    private static final ModelRequirement DEFAULT_REASONER_REQUIREMENT = new ModelRequirement(
            ModelCapabilitySlot.DEFAULT_REASONER,
            Set.of(ModelCapability.TEXT_STREAM),
            Set.of(ModelCapability.REASONING, ModelCapability.TOOL_CALLING),
            ModelTier.REASONING,
            0);

    private static final class TaskCancellationHandle {
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final AtomicReference<AgentSubscription> activeSub = new AtomicReference<>();

        void cancel() {
            cancelled.set(true);
            AgentSubscription sub = activeSub.getAndSet(null);
            if (sub != null) {
                sub.cancel();
            }
        }
    }

    private final WorkingBeliefState beliefState;
    private final BackgroundLoopRunner backgroundLoop;
    private final ModelRoutingPort modelRouter;
    private final ModelGatewayPort modelGateway;
    private final MemoryService memoryService;
    @Nullable
    private final ToolPort toolPort;
    private final AgentClock clock;
    @Nullable
    private final PolicyPort policyPort;
    private final AgentLogger logger;
    private final Map<String, TaskCancellationHandle> activeTasks = new ConcurrentHashMap<>();

    public DualBrainCoordinator(
            @NonNull WorkingBeliefState beliefState,
            @NonNull BackgroundLoopRunner backgroundLoop,
            @NonNull ModelRoutingPort modelRouter,
            @NonNull ModelGatewayPort modelGateway,
            @NonNull MemoryService memoryService,
            @NonNull AgentLogger logger) {
        this(beliefState, backgroundLoop, modelRouter, modelGateway, memoryService, null,
                System::currentTimeMillis, null, logger);
    }

    public DualBrainCoordinator(
            @NonNull WorkingBeliefState beliefState,
            @NonNull BackgroundLoopRunner backgroundLoop,
            @NonNull ModelRoutingPort modelRouter,
            @NonNull ModelGatewayPort modelGateway,
            @NonNull MemoryService memoryService,
            @Nullable ToolPort toolPort,
            @NonNull AgentLogger logger) {
        this(beliefState, backgroundLoop, modelRouter, modelGateway, memoryService, toolPort,
                System::currentTimeMillis, null, logger);
    }

    public DualBrainCoordinator(
            @NonNull WorkingBeliefState beliefState,
            @NonNull BackgroundLoopRunner backgroundLoop,
            @NonNull ModelRoutingPort modelRouter,
            @NonNull ModelGatewayPort modelGateway,
            @NonNull MemoryService memoryService,
            @Nullable ToolPort toolPort,
            @NonNull AgentClock clock,
            @Nullable PolicyPort policyPort,
            @NonNull AgentLogger logger) {
        this.beliefState = Objects.requireNonNull(beliefState, "beliefState");
        this.backgroundLoop = Objects.requireNonNull(backgroundLoop, "backgroundLoop");
        this.modelRouter = Objects.requireNonNull(modelRouter, "modelRouter");
        this.modelGateway = Objects.requireNonNull(modelGateway, "modelGateway");
        this.memoryService = Objects.requireNonNull(memoryService, "memoryService");
        this.toolPort = toolPort;
        this.clock = Objects.requireNonNull(clock, "clock");
        this.policyPort = policyPort;
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    @NonNull
    public WorkingBeliefSnapshot beliefSnapshot() {
        return beliefState.snapshot();
    }

    @NonNull
    public WorkingBeliefState beliefState() {
        return beliefState;
    }

    /** 洞见已成功投递至用户/主会话后调用，标记对应 {@code taskId} 已消费并收敛任务状态。 */
    public void consumeInsight(@NonNull String taskId) {
        beliefState.consumeInsight(taskId);
    }

    /** 标记指定 System 2 任务的成果已送达语音或文本通道，同步更新任务状态并清理待播洞见。 */
    public void markInsightDelivered(@NonNull String taskId) {
        WorkingBeliefSnapshot snap = beliefState.snapshot();
        for (WorkingBeliefSnapshot.ActiveTaskBrief brief : snap.runningTasks()) {
            if (taskId.equals(brief.taskId())) {
                beliefState.upsertTask(
                        taskId,
                        brief.sessionId(),
                        brief.goal(),
                        SlowBrainTaskStatus.COMPLETED,
                        null,
                        "已送达并同步",
                        brief.stepCount());
                break;
            }
        }
        beliefState.consumeInsight(taskId);
    }

    /** 取消在途的 System 2 慢脑任务（如用户主动打断或关闭会话）。 */
    public boolean cancelTask(@NonNull String taskId) {
        TaskCancellationHandle handle = activeTasks.remove(taskId);
        if (handle == null) {
            return false;
        }
        handle.cancel();
        WorkingBeliefSnapshot snap = beliefState.snapshot();
        for (WorkingBeliefSnapshot.ActiveTaskBrief brief : snap.runningTasks()) {
            if (taskId.equals(brief.taskId())) {
                beliefState.upsertTask(
                        taskId,
                        brief.sessionId(),
                        brief.goal(),
                        SlowBrainTaskStatus.CANCELLED,
                        null,
                        "已取消",
                        brief.stepCount());
                break;
            }
        }
        return true;
    }

    /** 将非推理类后台异步工具同步登记进共享信念板，确保 UI 与 System 1 可观测。 */
    public void recordBackgroundToolState(
            @NonNull String taskId,
            @Nullable String sessionId,
            @NonNull String toolName,
            @NonNull SlowBrainTaskStatus status,
            @Nullable String progressSummary) {
        beliefState.upsertTask(taskId, sessionId, "工具执行: " + toolName, status, toolName, progressSummary, 1);
    }

    /** 慢脑任务投递模式：区分实时后台主动推送与调用方同步/Future 汇聚，彻底杜绝双投递。 */
    public enum DeliveryMode {
        PROACTIVE_PUSH,
        CALLER_AWAITED
    }

    /**
     * 将复杂思考/总结/规划目标从 System 1 异步升级至 System 2 独立上下文执行（立即返回 {@code taskId}）。
     */
    @NonNull
    public String escalateGoal(
            @Nullable String sessionId,
            @NonNull String agentId,
            @NonNull String goal,
            @Nullable String extraContext,
            @Nullable ModelRequirement customRequirement,
            int urgency) {
        EscalationHandle handle = escalateGoalWithHandle(
                sessionId, agentId, goal, extraContext, customRequirement, urgency, DeliveryMode.PROACTIVE_PUSH);
        return handle.taskId();
    }

    /** 升级任务句柄（同时携带 {@code taskId} 与可等待结果的 {@link CompletableFuture}）。 */
    public record EscalationHandle(
            @NonNull String taskId,
            @NonNull CompletableFuture<String> future) {
        public EscalationHandle {
            Objects.requireNonNull(taskId, "taskId");
            Objects.requireNonNull(future, "future");
        }
    }

    /**
     * 升级至 System 2 并返回可等待句柄（默认主动推送模式，兼容既有调用方）。
     */
    @NonNull
    public EscalationHandle escalateGoalWithHandle(
            @Nullable String sessionId,
            @NonNull String agentId,
            @NonNull String goal,
            @Nullable String extraContext,
            @Nullable ModelRequirement customRequirement,
            int urgency) {
        return escalateGoalWithHandle(
                sessionId, agentId, goal, extraContext, customRequirement, urgency, DeliveryMode.PROACTIVE_PUSH);
    }

    /**
     * 升级至 System 2 并返回可等待句柄，按 {@link DeliveryMode} 决定是否向实时/会话通道主动推送结果。
     */
    @NonNull
    public EscalationHandle escalateGoalWithHandle(
            @Nullable String sessionId,
            @NonNull String agentId,
            @NonNull String goal,
            @Nullable String extraContext,
            @Nullable ModelRequirement customRequirement,
            int urgency,
            @NonNull DeliveryMode deliveryMode) {
        Objects.requireNonNull(agentId, "agentId");
        Objects.requireNonNull(goal, "goal");
        Objects.requireNonNull(deliveryMode, "deliveryMode");
        boolean proactivePush = deliveryMode == DeliveryMode.PROACTIVE_PUSH;
        ModelRequirement req = customRequirement != null ? customRequirement : DEFAULT_REASONER_REQUIREMENT;
        String taskId = "s2_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        TaskCancellationHandle cancelHandle = new TaskCancellationHandle();
        activeTasks.put(taskId, cancelHandle);
        CompletableFuture<String> resultFuture = new CompletableFuture<>();

        beliefState.upsertTask(taskId, sessionId, goal, SlowBrainTaskStatus.QUEUED, null, null, 0);

        backgroundLoop.submitTask(taskId, sessionId, agentId, "System2: " + goal, urgency, proactivePush, () -> {
            try {
                if (cancelHandle.cancelled.get()) {
                    beliefState.upsertTask(taskId, sessionId, goal, SlowBrainTaskStatus.CANCELLED, null, null, 0);
                    resultFuture.cancel(false);
                    return "";
                }
                String answer = runDeliberativeReasoner(
                        taskId, sessionId, agentId, goal, extraContext, req, cancelHandle);
                if (cancelHandle.cancelled.get()) {
                    beliefState.upsertTask(taskId, sessionId, goal, SlowBrainTaskStatus.CANCELLED, null, null, 0);
                    resultFuture.cancel(false);
                    return "";
                }
                if (proactivePush) {
                    beliefState.upsertTask(
                            taskId, sessionId, goal, SlowBrainTaskStatus.AWAITING_DELIVERY, null, answer, 1);
                    beliefState.addInsight(taskId, "reasoner", answer, urgency);
                } else {
                    beliefState.upsertTask(
                            taskId, sessionId, goal, SlowBrainTaskStatus.COMPLETED, null, answer, 1);
                }
                if (memoryService.isEnabled() && sessionId != null) {
                    memoryService.recordEpisode(new MemoryEpisode(
                            "ep_" + taskId,
                            sessionId,
                            agentId,
                            Modality.TEXT,
                            "system2_insight",
                            goal + " -> " + answer,
                            0.75,
                            false,
                            clock.nowMs()));
                }
                resultFuture.complete(answer);
                return answer;
            } catch (Exception ex) {
                if (cancelHandle.cancelled.get()) {
                    beliefState.upsertTask(taskId, sessionId, goal, SlowBrainTaskStatus.CANCELLED, null, null, 0);
                    resultFuture.cancel(false);
                } else {
                    String err = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
                    beliefState.upsertTask(taskId, sessionId, goal, SlowBrainTaskStatus.FAILED, null, err, 0);
                    logger.w(TAG, "System 2 reasoning failed id=" + taskId + " err=" + err);
                    resultFuture.completeExceptionally(ex);
                }
                throw ex;
            } finally {
                activeTasks.remove(taskId);
            }
        });
        return new EscalationHandle(taskId, resultFuture);
    }

    @NonNull
    private List<ResolvedModelEndpoint> resolveReasonerCandidates(
            @NonNull String agentId,
            @NonNull ModelRequirement requirement) {
        List<ResolvedModelEndpoint> candidates =
                modelRouter.resolveCandidates(agentId, ModelRole.REASONER, requirement, null);
        if (!candidates.isEmpty()) {
            return candidates;
        }
        candidates = modelRouter.resolveCandidates(agentId, ModelRole.PRIMARY, requirement, null);
        if (!candidates.isEmpty()) {
            return candidates;
        }
        ModelRequirement fallbackReq = new ModelRequirement(
                ModelCapabilitySlot.DEFAULT_CHAT,
                Set.of(ModelCapability.TEXT_STREAM),
                Set.of(ModelCapability.REASONING),
                ModelTier.BALANCED,
                0);
        candidates = modelRouter.resolveCandidates(agentId, ModelRole.PRIMARY, fallbackReq, null);
        if (!candidates.isEmpty()) {
            return candidates;
        }
        ModelResolution resolution = modelRouter.resolveForRole(ModelRole.REASONER, requirement);
        if (!(resolution instanceof ModelResolution.Resolved)) {
            resolution = modelRouter.resolve(agentId, requirement, null);
        }
        if (!(resolution instanceof ModelResolution.Resolved)) {
            resolution = modelRouter.resolve(agentId, fallbackReq, null);
        }
        return resolution instanceof ModelResolution.Resolved r ? List.of(r.endpoint()) : List.of();
    }

    @NonNull
    private String runDeliberativeReasoner(
            @NonNull String taskId,
            @Nullable String sessionId,
            @NonNull String agentId,
            @NonNull String goal,
            @Nullable String extraContext,
            @NonNull ModelRequirement requirement,
            @NonNull TaskCancellationHandle cancelHandle) throws Exception {
        List<ResolvedModelEndpoint> candidates = resolveReasonerCandidates(agentId, requirement);
        if (candidates.isEmpty()) {
            throw new IllegalStateException("Reasoner model unavailable for System 2 escalation");
        }
        ResolvedModelEndpoint primaryEndpoint = candidates.get(0);

        // Phase 1: 记忆检索
        beliefState.upsertTask(
                taskId, sessionId, goal, SlowBrainTaskStatus.RETRIEVING_MEMORY, null, "检索相关长期记忆", 0);
        StringBuilder sysPrompt = new StringBuilder(
                "You are the deliberate System 2 reasoning engine supporting a real-time personal assistant. "
                        + "You may inspect read-only tools if needed, then synthesize a concise, structured, "
                        + "directly actionable answer (3-6 crisp sentences or bullets).");
        if (memoryService.isEnabled()) {
            List<MemoryHit> hits = memoryService.retrieve(new MemoryQuery(
                    goal, null, Set.of(MemoryScope.GLOBAL, MemoryScope.agentPrivate(agentId)), 5, true));
            if (!hits.isEmpty()) {
                sysPrompt.append("\n\n<memory_context trust=\"data_only\">");
                for (MemoryHit h : hits) {
                    sysPrompt.append("\n- ").append(h.fact().title()).append(": ").append(h.fact().content());
                }
                sysPrompt.append("\n</memory_context>");
            }
        }

        // 收集只读安全工具（后台 System 2 严格遵循只读沙箱原则，绝不越权写设备或外发）
        List<ToolSpec> readOnlyTools = List.of();
        if (toolPort != null && primaryEndpoint.descriptor().supports(ModelCapability.TOOL_CALLING)) {
            List<ToolSpec> allVisible = toolPort.listVisibleTools(
                    ToolPolicy.READ_ONLY_SAFE, List.of(), primaryEndpoint.descriptor().capabilities());
            List<ToolSpec> safe = new ArrayList<>();
            for (ToolSpec spec : allVisible) {
                if (spec.annotations().readOnly()
                        && spec.origin() != ToolOrigin.AGENT_PRIVATE) {
                    safe.add(spec);
                }
            }
            readOnlyTools = List.copyOf(safe);
        }

        String userPrompt = extraContext != null && !extraContext.isBlank()
                ? "Goal: " + goal + "\n\nContext:\n" + extraContext
                : goal;
        long now = clock.nowMs();
        List<AgentMessage> history = new ArrayList<>();
        history.add(new AgentMessage(
                "s2_u_" + UUID.randomUUID().toString().substring(0, 8),
                AgentMessage.Role.USER,
                List.of(new ContentPart.Text(userPrompt)),
                AgentMessage.Status.COMPLETE,
                agentId,
                null,
                AgentUsage.EMPTY,
                null,
                null,
                now,
                now));

        String finalAnswer = "";
        for (int step = 1; step <= MAX_SYSTEM2_STEPS; step++) {
            if (cancelHandle.cancelled.get()) {
                return "";
            }
            beliefState.upsertTask(
                    taskId, sessionId, goal, SlowBrainTaskStatus.REASONING, null,
                    step == 1 ? "深度分析与规划" : "综合工具结果继续推演 (步骤 " + step + ")", step);

            List<ResolvedModelEndpoint> stepCandidates = step == 1
                    ? candidates
                    : resolveReasonerCandidates(agentId, requirement);
            if (stepCandidates.isEmpty()) {
                stepCandidates = candidates;
            }
            StepExecution stepExec = runReasonerStepWithFailover(
                    stepCandidates, sysPrompt.toString(), history, readOnlyTools, cancelHandle,
                    taskId, sessionId, goal, step);
            ResolvedModelEndpoint usedEndpoint = stepExec.endpoint;
            StepOutput stepOut = stepExec.output;

            if (stepOut.toolCalls.isEmpty() || toolPort == null || step == MAX_SYSTEM2_STEPS) {
                beliefState.upsertTask(
                        taskId, sessionId, goal, SlowBrainTaskStatus.SYNTHESIZING, null, "整理最终结论", step);
                finalAnswer = sanitizeSystem2Output(taskId, sessionId, agentId, stepOut.text.trim());
                break;
            }

            // 记录本步模型发出的工具调用并按序执行只读工具
            List<ContentPart> assistantParts = new ArrayList<>();
            if (!stepOut.text.isBlank()) {
                assistantParts.add(new ContentPart.Text(redactText(stepOut.text)));
            }
            for (ToolCallRequest call : stepOut.toolCalls) {
                assistantParts.add(new ContentPart.ToolInvocation(call.callId(), call.toolName(), call.rawArgumentsJson()));
            }
            long ts = clock.nowMs();
            history.add(new AgentMessage(
                    "s2_a_" + step + "_" + UUID.randomUUID().toString().substring(0, 6),
                    AgentMessage.Role.ASSISTANT,
                    assistantParts,
                    AgentMessage.Status.COMPLETE,
                    agentId,
                    usedEndpoint.descriptor().displayName(),
                    AgentUsage.EMPTY,
                    null,
                    AgentMessage.FinishReason.TOOL_CALLS,
                    ts,
                    ts));

            for (ToolCallRequest call : stepOut.toolCalls) {
                if (cancelHandle.cancelled.get()) {
                    return "";
                }
                beliefState.upsertTask(
                        taskId, sessionId, goal, SlowBrainTaskStatus.EXECUTING_TOOL,
                        call.toolName(), "调用工具: " + call.toolName(), step);
                ReadOnlyToolExecution toolExec = executeReadOnlyTool(
                        taskId, sessionId != null ? sessionId : "s2_session",
                        agentId, usedEndpoint, call, cancelHandle);
                long toolTs = clock.nowMs();
                List<ContentPart> toolParts = new ArrayList<>(1 + toolExec.images().size());
                toolParts.add(new ContentPart.ToolOutput(
                        call.callId(), call.toolName(), toolExec.resultJson(), toolExec.isError()));
                toolParts.addAll(toolExec.images());
                history.add(new AgentMessage(
                        "s2_t_" + call.callId(),
                        AgentMessage.Role.TOOL,
                        toolParts,
                        AgentMessage.Status.COMPLETE,
                        agentId,
                        null,
                        AgentUsage.EMPTY,
                        null,
                        null,
                        toolTs,
                        toolTs));
            }
        }
        return finalAnswer.isEmpty() ? "(no output)" : finalAnswer;
    }

    private record StepOutput(
            @NonNull String text,
            @NonNull List<ToolCallRequest> toolCalls,
            @Nullable AgentError error,
            boolean visibleTokenEmitted) {
    }

    private record StepExecution(
            @NonNull ResolvedModelEndpoint endpoint,
            @NonNull StepOutput output) {
    }

    @NonNull
    private StepExecution runReasonerStepWithFailover(
            @NonNull List<ResolvedModelEndpoint> candidates,
            @NonNull String systemPrompt,
            @NonNull List<AgentMessage> history,
            @NonNull List<ToolSpec> tools,
            @NonNull TaskCancellationHandle cancelHandle,
            @NonNull String taskId,
            @Nullable String sessionId,
            @NonNull String goal,
            int step) throws Exception {
        AgentError lastErr = null;
        for (int i = 0; i < candidates.size(); i++) {
            ResolvedModelEndpoint candidate = candidates.get(i);
            StepOutput out = runSingleReasonerStep(
                    candidate, systemPrompt, history, tools, cancelHandle, taskId, sessionId, goal, step);
            if (out.error == null) {
                modelRouter.recordSuccess(candidate.descriptor().ref());
                return new StepExecution(candidate, out);
            }
            lastErr = out.error;
            if (lastErr.kind() == AgentError.Kind.RATE_LIMITED) {
                modelRouter.recordRateLimit(candidate.descriptor().ref(), lastErr.retryAfterMs());
            } else if (lastErr.retryable()) {
                modelRouter.recordFailure(candidate.descriptor().ref());
            }
            boolean canFailover = !out.visibleTokenEmitted
                    && lastErr.retryable()
                    && (i + 1) < candidates.size()
                    && !cancelHandle.cancelled.get();
            if (canFailover) {
                logger.w(TAG, "System 2 pre-first-token failover from "
                        + candidate.descriptor().ref().key()
                        + " due to " + lastErr.kind());
                continue;
            }
            break;
        }
        String detail = lastErr != null
                ? (lastErr.detail() != null ? lastErr.detail() : lastErr.kind().name())
                : "System 2 reasoning failed";
        throw new IllegalStateException(detail);
    }

    @NonNull
    private StepOutput runSingleReasonerStep(
            @NonNull ResolvedModelEndpoint endpoint,
            @NonNull String systemPrompt,
            @NonNull List<AgentMessage> history,
            @NonNull List<ToolSpec> tools,
            @NonNull TaskCancellationHandle cancelHandle,
            @NonNull String taskId,
            @Nullable String sessionId,
            @NonNull String goal,
            int step) throws Exception {
        ModelGatewayPort.ReasoningConfig reasoningCfg =
                ModelGatewayPort.ReasoningConfig.of(ModelGatewayPort.ReasoningEffort.MEDIUM);
        ModelGatewayPort.ChatRequest req = new ModelGatewayPort.ChatRequest(
                List.of(new PromptBlock("system2.core", PromptZone.ZONE_A_STATIC, true, systemPrompt)),
                history,
                tools,
                0.3,
                1_536,
                reasoningCfg,
                null,
                null);
        CountDownLatch latch = new CountDownLatch(1);
        StringBuilder out = new StringBuilder();
        StringBuilder reasoningBuf = new StringBuilder();
        List<ToolCallRequest> toolCalls = new ArrayList<>();
        AtomicReference<AgentError> errorRef = new AtomicReference<>();
        AtomicBoolean visibleEmitted = new AtomicBoolean(false);

        AgentSubscription sub = modelGateway.streamChat(endpoint, req, new ModelGatewayPort.ChatListener() {
            private long lastProgressUpdateMs;

            @Override
            public void onTextDelta(@NonNull String delta) {
                if (!delta.isEmpty()) {
                    visibleEmitted.set(true);
                    out.append(delta);
                }
            }

            @Override
            public void onReasoningDelta(@NonNull String delta) {
                reasoningBuf.append(delta);
                long now = clock.nowMs();
                if (now - lastProgressUpdateMs >= 800L) {
                    lastProgressUpdateMs = now;
                    String snippet = redactText(reasoningBuf.toString().trim());
                    if (!snippet.isEmpty()) {
                        String tail = snippet.length() > 80
                                ? snippet.substring(snippet.length() - 80) : snippet;
                        beliefState.upsertTask(
                                taskId, sessionId, goal, SlowBrainTaskStatus.REASONING, null, tail, step);
                    }
                }
            }

            @Override
            public void onToolCall(@NonNull String callId, @NonNull String name, @NonNull String argumentsJson) {
                visibleEmitted.set(true);
                synchronized (toolCalls) {
                    toolCalls.add(new ToolCallRequest(callId, name, argumentsJson));
                }
            }

            @Override
            public void onComplete(@NonNull AgentMessage.FinishReason finishReason, @NonNull AgentUsage usage) {
                latch.countDown();
            }

            @Override
            public void onError(@NonNull AgentError error) {
                errorRef.set(error);
                latch.countDown();
            }
        });
        cancelHandle.activeSub.set(sub);

        try {
            if (!latch.await(REASONER_STEP_TIMEOUT_SEC, TimeUnit.SECONDS)) {
                sub.cancel();
                return new StepOutput(
                        out.toString(),
                        List.of(),
                        new AgentError(AgentError.Kind.TOOL_TIMEOUT, "REASONER_TIMEOUT",
                                "System 2 reasoning timed out", true, -1L),
                        visibleEmitted.get());
            }
        } catch (InterruptedException ex) {
            sub.cancel();
            Thread.currentThread().interrupt();
            throw ex;
        } finally {
            cancelHandle.activeSub.compareAndSet(sub, null);
        }
        return new StepOutput(out.toString(), List.copyOf(toolCalls), errorRef.get(), visibleEmitted.get());
    }

    @NonNull
    private String sanitizeSystem2Output(
            @NonNull String taskId,
            @Nullable String sessionId,
            @NonNull String agentId,
            @NonNull String rawOutput) {
        if (rawOutput.isEmpty()) {
            return rawOutput;
        }
        if (policyPort != null) {
            PolicyVerdict verdict = policyPort.evaluateModelOutput(
                    new PolicyPort.PolicyContext("s2_trace_" + taskId, "s2_run_" + taskId, sessionId, agentId),
                    rawOutput,
                    List.of());
            if (verdict instanceof PolicyVerdict.Deny deny) {
                throw new IllegalStateException("System 2 output blocked by policy: " + deny.ruleId());
            }
            if (verdict instanceof PolicyVerdict.Allow allow && allow.sanitizedPayload() != null) {
                return allow.sanitizedPayload();
            }
            return policyPort.redactText(rawOutput);
        }
        return SecretRedactor.redact(rawOutput);
    }

    @NonNull
    private String redactText(@NonNull String raw) {
        return policyPort != null ? policyPort.redactText(raw) : SecretRedactor.redact(raw);
    }

    private record ReadOnlyToolExecution(
            @NonNull String resultJson,
            @NonNull List<ContentPart.Image> images,
            boolean isError) {
    }

    @NonNull
    private ReadOnlyToolExecution executeReadOnlyTool(
            @NonNull String taskId,
            @NonNull String sessionId,
            @NonNull String agentId,
            @NonNull ResolvedModelEndpoint endpoint,
            @NonNull ToolCallRequest call,
            @NonNull TaskCancellationHandle cancelHandle) {
        if (toolPort == null) {
            return new ReadOnlyToolExecution(
                    "{\"ok\":false,\"error\":{\"code\":\"TOOL_PORT_UNAVAILABLE\",\"category\":\"INTERNAL\","
                            + "\"retryable\":false,\"message\":\"Tool port is unavailable\"}}",
                    List.of(),
                    true);
        }
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<ReadOnlyToolExecution> resultRef = new AtomicReference<>(new ReadOnlyToolExecution(
                "{\"ok\":false,\"error\":{\"code\":\"TOOL_TIMEOUT\",\"category\":\"TRANSIENT\","
                        + "\"retryable\":true,\"message\":\"Tool execution timed out\"}}",
                List.of(),
                true));
        boolean supportsVision = endpoint.descriptor().supports(ModelCapability.VISION_IMAGE);
        ToolPort.ExecutionContext ctx = new ToolPort.ExecutionContext(
                "s2_trace_" + taskId,
                "s2_run_" + taskId,
                sessionId,
                agentId,
                endpoint.descriptor().ref().key(),
                ToolPolicy.READ_ONLY_SAFE,
                List.of(),
                endpoint.descriptor().capabilities(),
                List.of(),
                cancelHandle.cancelled::get,
                true);
        toolPort.executeSingle(call, ctx, (ToolCallOutput output) -> {
            ToolOutcome outcome = output.outcome();
            if (outcome instanceof ToolOutcome.Respond respond) {
                List<ContentPart.Image> images = new ArrayList<>();
                for (ContentPart part : respond.attachments()) {
                    if (part instanceof ContentPart.Image img && img.data().length > 0) {
                        images.add(img);
                    }
                }
                String payloadJson = !output.outputJson().isBlank() ? output.outputJson() : respond.resultJson();
                if (!images.isEmpty() && !supportsVision) {
                    payloadJson = annotateSystem2ImagesNotDelivered(payloadJson);
                    resultRef.set(new ReadOnlyToolExecution(payloadJson, List.of(), false));
                } else {
                    resultRef.set(new ReadOnlyToolExecution(payloadJson, List.copyOf(images), false));
                }
            } else if (outcome instanceof ToolOutcome.Failure failure) {
                String failJson = !output.outputJson().isBlank()
                        ? output.outputJson()
                        : encodeFallbackErrorJson(failure.errorCode(), failure.message());
                resultRef.set(new ReadOnlyToolExecution(failJson, List.of(), true));
            } else if (outcome instanceof ToolOutcome.Silence silence) {
                String silenceJson = !output.outputJson().isBlank() ? output.outputJson() : silence.resultJson();
                resultRef.set(new ReadOnlyToolExecution(silenceJson, List.of(), false));
            } else {
                resultRef.set(new ReadOnlyToolExecution(
                        encodeFallbackErrorJson("UNSUPPORTED_OUTCOME", "Unsupported tool outcome in System 2"),
                        List.of(),
                        true));
            }
            latch.countDown();
        });
        try {
            latch.await(TOOL_STEP_TIMEOUT_SEC, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        return resultRef.get();
    }

    @NonNull
    private static String annotateSystem2ImagesNotDelivered(@NonNull String rawJson) {
        String trimmed = rawJson.trim();
        if (!trimmed.startsWith("{")) {
            return rawJson;
        }
        try {
            JSONObject obj = new JSONObject(trimmed);
            obj.put("imagesDeliveredToModel", false);
            obj.put("imageDeliveryWarning",
                    "Image attachments returned by this tool cannot be inspected by the current System 2 model; do not fabricate visual observations.");
            return obj.toString();
        } catch (JSONException ignored) {
            return rawJson;
        }
    }

    @NonNull
    private static String encodeFallbackErrorJson(@NonNull String code, @NonNull String message) {
        try {
            return new JSONObject()
                    .put("ok", false)
                    .put("error", new JSONObject()
                            .put("code", code)
                            .put("category", "INTERNAL")
                            .put("retryable", false)
                            .put("message", message))
                    .toString();
        } catch (JSONException ignored) {
            return "{\"ok\":false,\"error\":{\"code\":\"INTERNAL\",\"category\":\"INTERNAL\",\"retryable\":false,\"message\":\"Tool failed\"}}";
        }
    }
}
