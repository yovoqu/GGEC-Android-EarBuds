package com.yovo.biz_agent.internal.kernel.cognition;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.internal.kernel.background.BackgroundLoopRunner;
import com.yovo.biz_agent.internal.kernel.model.ModelRouter;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.MemoryService;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.model.agent.Modality;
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
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 大小脑双认知协调器（System 1 Talker ↔ System 2 Reasoner）：
 * <ul>
 *   <li>接收 System 1 的复杂任务升级请求，异步在独立隔离上下文中调用 {@code ModelRole.REASONER} 推理；</li>
 *   <li>将任务进度、结论与感知摘要写入 {@link WorkingBeliefState}；</li>
 *   <li>任务完成后同步沉淀至 Episodic Memory，并由 {@link BackgroundLoopRunner} 触发主动触达评估。</li>
 * </ul>
 */
public final class DualBrainCoordinator {

    private static final String TAG = "DualBrainCoordinator";
    private static final long REASONER_TIMEOUT_SEC = 45L;

    private static final ModelRequirement DEFAULT_REASONER_REQUIREMENT = new ModelRequirement(
            ModelCapabilitySlot.DEFAULT_CHAT,
            Set.of(ModelCapability.TEXT_STREAM),
            Set.of(ModelCapability.REASONING, ModelCapability.TOOL_CALLING),
            ModelTier.REASONING,
            0);

    private final WorkingBeliefState beliefState;
    private final BackgroundLoopRunner backgroundLoop;
    private final ModelRouter modelRouter;
    private final ModelGatewayPort modelGateway;
    private final MemoryService memoryService;
    private final AgentLogger logger;

    public DualBrainCoordinator(
            @NonNull WorkingBeliefState beliefState,
            @NonNull BackgroundLoopRunner backgroundLoop,
            @NonNull ModelRouter modelRouter,
            @NonNull ModelGatewayPort modelGateway,
            @NonNull MemoryService memoryService,
            @NonNull AgentLogger logger) {
        this.beliefState = Objects.requireNonNull(beliefState, "beliefState");
        this.backgroundLoop = Objects.requireNonNull(backgroundLoop, "backgroundLoop");
        this.modelRouter = Objects.requireNonNull(modelRouter, "modelRouter");
        this.modelGateway = Objects.requireNonNull(modelGateway, "modelGateway");
        this.memoryService = Objects.requireNonNull(memoryService, "memoryService");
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

    /** 洞见已成功投递至用户/主会话后调用，标记对应 {@code taskId} 已消费。 */
    public void consumeInsight(@NonNull String taskId) {
        beliefState.consumeInsight(taskId);
    }

    /**
     * 将复杂思考/总结/规划目标从 System 1 异步升级至 System 2 独立上下文执行。
     * <p>本协调器为 {@link WorkingBeliefState} 的唯一任务状态写者，使用统一 {@code taskId} 消除双写。</p>
     */
    @NonNull
    public String escalateGoal(
            @Nullable String sessionId,
            @NonNull String agentId,
            @NonNull String goal,
            @Nullable String extraContext,
            @Nullable ModelRequirement customRequirement,
            int urgency) {
        Objects.requireNonNull(agentId, "agentId");
        Objects.requireNonNull(goal, "goal");
        ModelRequirement req = customRequirement != null ? customRequirement : DEFAULT_REASONER_REQUIREMENT;
        String taskId = "s2_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        // 在提交后台任务之前先写入 QUEUED，确保无论同步或异步执行器均严格按 QUEUED -> RUNNING -> COMPLETED/FAILED 单调推进
        beliefState.upsertTask(taskId, goal, "QUEUED");

        return backgroundLoop.submitTask(taskId, sessionId, agentId, "System2: " + goal, urgency, () -> {
            beliefState.upsertTask(taskId, goal, "RUNNING");
            try {
                String answer = runIsolatedReasoner(agentId, goal, extraContext, req);
                beliefState.upsertTask(taskId, goal, "COMPLETED");
                beliefState.addInsight(taskId, "reasoner", answer, urgency);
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
                            System.currentTimeMillis()));
                }
                return answer;
            } catch (Exception ex) {
                String err = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
                beliefState.upsertTask(taskId, goal, "FAILED");
                logger.w(TAG, "System 2 reasoning failed id=" + taskId + " err=" + err);
                throw ex;
            }
        });
    }

    @NonNull
    private String runIsolatedReasoner(
            @NonNull String agentId,
            @NonNull String goal,
            @Nullable String extraContext,
            @NonNull ModelRequirement requirement) throws Exception {
        ModelResolution resolution = modelRouter.resolveForRole(ModelRole.REASONER, requirement);
        if (!(resolution instanceof ModelResolution.Resolved)) {
            resolution = modelRouter.resolve(agentId, requirement, null);
        }
        if (!(resolution instanceof ModelResolution.Resolved resolved)) {
            throw new IllegalStateException("Reasoner model unavailable for System 2 escalation");
        }
        ResolvedModelEndpoint endpoint = resolved.endpoint();
        StringBuilder sysPrompt = new StringBuilder(
                "You are the deliberate System 2 reasoning engine supporting a real-time personal assistant. "
                        + "Synthesize a concise, structured, directly actionable answer (3-6 crisp sentences or bullets).");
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
        String userPrompt = extraContext != null && !extraContext.isBlank()
                ? "Goal: " + goal + "\n\nContext:\n" + extraContext
                : goal;
        long now = System.currentTimeMillis();
        AgentMessage msg = new AgentMessage(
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
                now);

        ModelGatewayPort.ReasoningConfig reasoningCfg =
                ModelGatewayPort.ReasoningConfig.of(ModelGatewayPort.ReasoningEffort.MEDIUM);
        ModelGatewayPort.ChatRequest req = new ModelGatewayPort.ChatRequest(
                List.of(new PromptBlock("system2.core", PromptZone.ZONE_A_STATIC, true, sysPrompt.toString())),
                List.of(msg),
                List.of(),
                0.3,
                1_024,
                reasoningCfg,
                null,
                null);
        CountDownLatch latch = new CountDownLatch(1);
        StringBuilder out = new StringBuilder();
        AtomicReference<AgentError> errorRef = new AtomicReference<>();

        AgentSubscription sub = modelGateway.streamChat(endpoint, req, new ModelGatewayPort.ChatListener() {
            @Override
            public void onTextDelta(@NonNull String delta) {
                out.append(delta);
            }

            @Override
            public void onReasoningDelta(@NonNull String delta) {
            }

            @Override
            public void onToolCall(@NonNull String callId, @NonNull String name, @NonNull String argumentsJson) {
            }

            @Override
            public void onComplete(@NonNull AgentMessage.FinishReason finishReason, @NonNull AgentUsage usage) {
                modelRouter.recordSuccess(endpoint.descriptor().ref());
                latch.countDown();
            }

            @Override
            public void onError(@NonNull AgentError error) {
                if (error.retryable()) {
                    modelRouter.recordFailure(endpoint.descriptor().ref());
                }
                errorRef.set(error);
                latch.countDown();
            }
        });

        try {
            if (!latch.await(REASONER_TIMEOUT_SEC, TimeUnit.SECONDS)) {
                sub.cancel();
                throw new IllegalStateException("System 2 reasoning timed out");
            }
        } catch (InterruptedException ex) {
            sub.cancel();
            Thread.currentThread().interrupt();
            throw ex;
        }
        AgentError err = errorRef.get();
        if (err != null) {
            throw new IllegalStateException(err.detail() != null ? err.detail() : err.kind().name());
        }
        String result = out.toString().trim();
        return result.isEmpty() ? "(no output)" : result;
    }
}
