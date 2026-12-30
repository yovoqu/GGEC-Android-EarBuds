package com.yovo.biz_agent.internal.kernel.runtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.internal.kernel.cognition.WorkingBeliefState;
import com.yovo.biz_agent.internal.kernel.core.RunCoordinator;
import com.yovo.biz_agent.internal.kernel.core.SessionLaneQueue;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.ContextPort;
import com.yovo.biz_agent.internal.port.ModelRoutingPort;
import com.yovo.biz_agent.internal.port.RealtimeDelegationPort;
import com.yovo.biz_agent.internal.port.SessionStore;
import com.yovo.biz_agent.internal.port.SkillPort;
import com.yovo.biz_agent.internal.port.ToolPort;
import com.yovo.biz_agent.model.cognition.SlowBrainTaskStatus;
import com.yovo.biz_agent.model.media.MediaModality;
import com.yovo.biz_agent.model.media.PerceivedMediaFrame;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelCapabilitySlot;
import com.yovo.biz_agent.model.model.ModelRequirement;
import com.yovo.biz_agent.model.model.ModelResolution;
import com.yovo.biz_agent.model.model.ModelRole;
import com.yovo.biz_agent.model.model.ModelTier;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.run.AgentRunState;
import com.yovo.biz_agent.model.run.ReasoningConfig;
import com.yovo.biz_agent.model.run.RunBudget;
import com.yovo.biz_agent.model.run.RunEvent;
import com.yovo.biz_agent.model.run.RunHandle;
import com.yovo.biz_agent.model.run.RunRequest;
import com.yovo.biz_agent.model.run.RunResult;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.tool.ToolCallRequest;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 实时全双工客户端委派 ↔ Agent Harness 桥接实现（纯编排层，零厂商协议耦合）：
 * <ul>
 *   <li>将任意支持 {@link ModelCapability#CLIENT_DELEGATION} 的实时语音通道发出的委派任务，
 *       投递至完整 {@link RunCoordinator} + {@code ReasoningLoop}（全量启用 Tool / Policy / HITL / Memory / Skill / MCP）；</li>
 *   <li>自动通过 {@link ModelRoutingPort} 选取支持工具调用（有新鲜视觉帧时优先多模态视觉）的慢脑模型，
 *       实现「音频全双工快脑 + 多模态工具慢脑」解耦协同；</li>
 *   <li>在独立临时委派会话中执行并在结束后自动回收 {@link SessionStore}，绝不污染用户文本聊天历史列表；</li>
 *   <li>实时监听 {@link RunEvent} 将工具进度以静默 thinking、将 HITL 审批请求与最终结论以口语 commentary 回流至快脑，
 *       并同步更新 {@link WorkingBeliefState} 保持全局可观测性。</li>
 * </ul>
 */
final class HarnessDelegationBridge implements RealtimeDelegationPort {

    private static final String TAG = "HarnessDelegationBridge";
    private static final int MAX_RECENT_TURNS = 8;
    private static final int MAX_SPOKEN_RESULT_CHARS = 900;

    private static final RunBudget DELEGATION_BUDGET = new RunBudget(
            6,
            12,
            0,
            32_000,
            75_000L,
            30_000L,
            1,
            400L,
            2_000L);

    private final RunCoordinator runCoordinator;
    private final ModelRoutingPort modelRouter;
    private final SessionStore sessionStore;
    @Nullable
    private final ToolPort toolPort;
    @Nullable
    private final ContextPort contextPort;
    @Nullable
    private final SkillPort skillPort;
    private final WorkingBeliefState workingBeliefState;
    private final AgentClock clock;
    private final AgentLogger logger;

    HarnessDelegationBridge(
            @NonNull RunCoordinator runCoordinator,
            @NonNull ModelRoutingPort modelRouter,
            @NonNull SessionStore sessionStore,
            @NonNull WorkingBeliefState workingBeliefState,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger) {
        this(runCoordinator, modelRouter, sessionStore, null, null, null, workingBeliefState, clock, logger);
    }

    HarnessDelegationBridge(
            @NonNull RunCoordinator runCoordinator,
            @NonNull ModelRoutingPort modelRouter,
            @NonNull SessionStore sessionStore,
            @Nullable ToolPort toolPort,
            @Nullable ContextPort contextPort,
            @Nullable SkillPort skillPort,
            @NonNull WorkingBeliefState workingBeliefState,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger) {
        this.runCoordinator = Objects.requireNonNull(runCoordinator, "runCoordinator");
        this.modelRouter = Objects.requireNonNull(modelRouter, "modelRouter");
        this.sessionStore = Objects.requireNonNull(sessionStore, "sessionStore");
        this.toolPort = toolPort;
        this.contextPort = contextPort;
        this.skillPort = skillPort;
        this.workingBeliefState = Objects.requireNonNull(workingBeliefState, "workingBeliefState");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    @NonNull
    @Override
    public AgentSubscription execute(
            @NonNull DelegationRequest request,
            @NonNull ProgressSink sink) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(sink, "sink");

        AtomicBoolean cancelled = new AtomicBoolean(false);
        String delegationId = request.delegationId();
        String taskId = "del_" + delegationId;
        String goalSummary = buildBriefGoal(request);

        workingBeliefState.upsertTask(
                taskId,
                request.realtimeSessionId(),
                goalSummary,
                SlowBrainTaskStatus.QUEUED,
                null,
                "已受理实时委派，正在路由慢脑",
                0);

        boolean hasVisualFrame = isUsableVisualFrame(request.latestVisualFrame());
        ResolvedModelEndpoint reasonerEndpoint = resolveDelegationEndpoint(request.agentId(), hasVisualFrame);
        if (reasonerEndpoint == null) {
            String msg = "No text/tool reasoning model is configured to fulfill this live delegation.";
            workingBeliefState.upsertTask(
                    taskId,
                    request.realtimeSessionId(),
                    goalSummary,
                    SlowBrainTaskStatus.FAILED,
                    null,
                    msg,
                    0);
            logger.w(TAG, "Delegation id=" + delegationId + " failed: no reasoner/chat model available");
            sink.onFailed(delegationId, msg);
            return () -> cancelled.set(true);
        }

        String ephemeralSessionId = "live_del_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        long now = clock.nowMs();
        List<ContentPart> userParts = new ArrayList<>();
        userParts.add(new ContentPart.Text(buildDelegationPrompt(request, hasVisualFrame)));

        boolean attachVision = hasVisualFrame
                && request.latestVisualFrame() != null
                && reasonerEndpoint.descriptor().supports(ModelCapability.VISION_IMAGE);
        if (attachVision) {
            PerceivedMediaFrame frame = request.latestVisualFrame();
            userParts.add(new ContentPart.Image(frame.payload(), frame.mimeType(), frame.capturedAtMs()));
        }

        AgentMessage delegationMessage = new AgentMessage(
                "msg_del_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12),
                AgentMessage.Role.USER,
                userParts,
                AgentMessage.Status.COMPLETE,
                null,
                null,
                AgentUsage.EMPTY,
                null,
                null,
                now,
                now);

        String dynamicNote = "You are the backend Agent Harness fulfilling an asynchronous live voice delegation "
                + "(delegation_id=" + delegationId + ", realtime_session=" + request.realtimeSessionId() + "). "
                + "Execute any required tools (device control, memory, skills, MCP, workflows), inspect any attached "
                + "image frame if relevant, respect all Policy and HITL approval rules, and reply with a concise, "
                + "verified, natural spoken summary (1-3 crisp sentences, no raw JSON or markdown tables) that the "
                + "live voice assistant will relay directly to the user.";

        RunRequest runRequest = new RunRequest(
                ephemeralSessionId,
                request.agentId(),
                delegationMessage,
                DELEGATION_BUDGET,
                ReasoningConfig.DISABLED,
                null,
                dynamicNote,
                reasonerEndpoint.descriptor().ref());

        logger.i(TAG, "Dispatching live delegation id=" + delegationId
                + " agent=" + request.agentId()
                + " model=" + reasonerEndpoint.descriptor().ref().key()
                + " visualAttached=" + attachVision
                + " toolsVisible=" + request.delegatableTools().size());

        workingBeliefState.upsertTask(
                taskId,
                request.realtimeSessionId(),
                goalSummary,
                SlowBrainTaskStatus.REASONING,
                null,
                "慢脑推理中 (" + reasonerEndpoint.descriptor().displayName() + ")",
                1);

        RunHandle handle = runCoordinator.submitRun(runRequest, SessionLaneQueue.LanePolicy.FOLLOWUP);
        AgentSubscription eventSub = handle.subscribe(event -> {
            if (cancelled.get()) {
                return;
            }
            if (event instanceof RunEvent.ToolBatchStarted batch && !batch.calls().isEmpty()) {
                String toolNames = formatToolNames(batch.calls());
                workingBeliefState.upsertTask(
                        taskId,
                        request.realtimeSessionId(),
                        goalSummary,
                        SlowBrainTaskStatus.EXECUTING_TOOL,
                        batch.calls().get(0).toolName(),
                        "正在执行工具: " + toolNames,
                        batch.stepIndex() + 1);
                sink.onSilentProgress(delegationId, "Running backend tool(s): " + toolNames);
            } else if (event instanceof RunEvent.ApprovalRequested approvalEvent
                    && !approvalEvent.approvals().isEmpty()) {
                PendingApproval primary = approvalEvent.approvals().get(0);
                workingBeliefState.upsertTask(
                        taskId,
                        request.realtimeSessionId(),
                        goalSummary,
                        SlowBrainTaskStatus.AWAITING_DELIVERY,
                        primary.toolName(),
                        "等待用户人工审批: " + primary.toolName(),
                        1);
                sink.onApprovalPrompt(delegationId, primary);
            }
        });

        handle.awaitCompletion().whenComplete((RunResult result, Throwable throwable) -> {
            eventSub.cancel();
            cleanupEphemeralSession(ephemeralSessionId);

            if (cancelled.get()) {
                workingBeliefState.upsertTask(
                        taskId,
                        request.realtimeSessionId(),
                        goalSummary,
                        SlowBrainTaskStatus.CANCELLED,
                        null,
                        "委派已随实时会话取消",
                        1);
                return;
            }
            if (throwable != null) {
                String err = throwable.getMessage() != null
                        ? throwable.getMessage()
                        : throwable.getClass().getSimpleName();
                workingBeliefState.upsertTask(
                        taskId,
                        request.realtimeSessionId(),
                        goalSummary,
                        SlowBrainTaskStatus.FAILED,
                        null,
                        err,
                        1);
                sink.onFailed(delegationId, err);
                return;
            }
            if (result == null) {
                workingBeliefState.upsertTask(
                        taskId,
                        request.realtimeSessionId(),
                        goalSummary,
                        SlowBrainTaskStatus.FAILED,
                        null,
                        "Empty delegation result",
                        1);
                sink.onFailed(delegationId, "No response produced by backend agent.");
                return;
            }
            if (result.finalState() == AgentRunState.CANCELLED) {
                workingBeliefState.upsertTask(
                        taskId,
                        request.realtimeSessionId(),
                        goalSummary,
                        SlowBrainTaskStatus.CANCELLED,
                        null,
                        "已取消",
                        result.reasoningSteps());
                return;
            }
            if (result.finalState() != AgentRunState.COMPLETED) {
                String err = result.error() != null && result.error().detail() != null
                        ? result.error().detail()
                        : "Backend agent run ended in state " + result.finalState();
                workingBeliefState.upsertTask(
                        taskId,
                        request.realtimeSessionId(),
                        goalSummary,
                        SlowBrainTaskStatus.FAILED,
                        null,
                        err,
                        result.reasoningSteps());
                sink.onFailed(delegationId, err);
                return;
            }
            String spoken = result.finalAssistantMessage() != null
                    ? result.finalAssistantMessage().plainText().trim()
                    : "";
            if (spoken.isEmpty()) {
                spoken = "Done.";
            } else if (spoken.length() > MAX_SPOKEN_RESULT_CHARS) {
                spoken = spoken.substring(0, MAX_SPOKEN_RESULT_CHARS).trim() + "...";
            }
            workingBeliefState.upsertTask(
                    taskId,
                    request.realtimeSessionId(),
                    goalSummary,
                    SlowBrainTaskStatus.COMPLETED,
                    null,
                    spoken,
                    result.reasoningSteps());
            sink.onCompleted(delegationId, spoken);
        });

        return () -> {
            if (cancelled.compareAndSet(false, true)) {
                eventSub.cancel();
                runCoordinator.cancelRun(handle.runId(), "Live delegation cancelled by realtime session");
                cleanupEphemeralSession(ephemeralSessionId);
            }
        };
    }

    @Nullable
    private ResolvedModelEndpoint resolveDelegationEndpoint(@NonNull String agentId, boolean preferVision) {
        Set<ModelCapability> preferredWithTools = preferVision
                ? Set.of(ModelCapability.TOOL_CALLING, ModelCapability.VISION_IMAGE, ModelCapability.REASONING)
                : Set.of(ModelCapability.TOOL_CALLING, ModelCapability.REASONING);

        // 1. 优先匹配支持工具调用（以及视觉，若有新鲜图像）的 REASONER / CHAT 端点
        ModelRequirement toolReq = new ModelRequirement(
                ModelCapabilitySlot.DEFAULT_REASONER,
                Set.of(ModelCapability.TEXT_STREAM, ModelCapability.TOOL_CALLING),
                preferredWithTools,
                ModelTier.BALANCED,
                0);
        ResolvedModelEndpoint resolved = resolveFirstAvailable(agentId, ModelRole.REASONER, toolReq);
        if (resolved != null) {
            return resolved;
        }
        ModelRequirement chatToolReq = new ModelRequirement(
                ModelCapabilitySlot.DEFAULT_CHAT,
                Set.of(ModelCapability.TEXT_STREAM, ModelCapability.TOOL_CALLING),
                preferredWithTools,
                ModelTier.FAST,
                0);
        resolved = resolveFirstAvailable(agentId, ModelRole.PRIMARY, chatToolReq);
        if (resolved != null) {
            return resolved;
        }

        // 2. 兜底匹配任意可用 TEXT_STREAM 端点
        ModelRequirement fallbackReq = new ModelRequirement(
                ModelCapabilitySlot.DEFAULT_CHAT,
                Set.of(ModelCapability.TEXT_STREAM),
                preferVision ? Set.of(ModelCapability.VISION_IMAGE) : Set.of(),
                ModelTier.FAST,
                0);
        return resolveFirstAvailable(agentId, ModelRole.REASONER, fallbackReq);
    }

    @Nullable
    private ResolvedModelEndpoint resolveFirstAvailable(
            @NonNull String agentId,
            @NonNull ModelRole role,
            @NonNull ModelRequirement req) {
        List<ResolvedModelEndpoint> candidates = modelRouter.resolveCandidates(agentId, role, req, null);
        if (!candidates.isEmpty()) {
            return candidates.get(0);
        }
        ModelResolution direct = modelRouter.resolveForRole(role, req);
        if (direct instanceof ModelResolution.Resolved r) {
            return r.endpoint();
        }
        ModelResolution agentRes = modelRouter.resolve(agentId, req, null);
        return agentRes instanceof ModelResolution.Resolved r ? r.endpoint() : null;
    }

    private void cleanupEphemeralSession(@NonNull String ephemeralSessionId) {
        try {
            sessionStore.delete(ephemeralSessionId);
        } catch (Exception ex) {
            logger.w(TAG, "Failed to cleanup ephemeral delegation session " + ephemeralSessionId + ": " + ex.getMessage());
        }
        if (toolPort != null) {
            toolPort.cancelPendingForSession(ephemeralSessionId);
            toolPort.clearSessionPolicies(ephemeralSessionId);
        }
        if (contextPort != null) {
            contextPort.clearSession(ephemeralSessionId);
        }
        if (skillPort != null) {
            skillPort.clearSession(ephemeralSessionId);
        }
    }

    @NonNull
    private static String buildDelegationPrompt(@NonNull DelegationRequest request, boolean hasVisualFrame) {
        StringBuilder sb = new StringBuilder();
        sb.append("A live voice conversation triggered a backend delegation (id=")
                .append(request.delegationId()).append(").\n");
        if (request.target() != null && !request.target().isBlank()
                && !"client".equalsIgnoreCase(request.target())
                && !"delegation".equalsIgnoreCase(request.target())) {
            sb.append("Delegation target hint: ").append(request.target()).append('\n');
        }
        if (request.payloadJson() != null && !request.payloadJson().isBlank()) {
            sb.append("Delegation metadata: ").append(request.payloadJson()).append('\n');
        }
        sb.append("\nRecent live conversation transcript:\n");
        List<AgentMessage> recent = request.recentTranscripts();
        int start = Math.max(0, recent.size() - MAX_RECENT_TURNS);
        boolean anyLine = false;
        for (int i = start; i < recent.size(); i++) {
            AgentMessage m = recent.get(i);
            String txt = m.plainText().trim();
            if (!txt.isEmpty()) {
                sb.append("- ").append(m.role().name()).append(": ").append(txt).append('\n');
                anyLine = true;
            }
        }
        if (request.liveUserText() != null && !request.liveUserText().isBlank()) {
            sb.append("- USER (latest in-progress): ").append(request.liveUserText().trim()).append('\n');
            anyLine = true;
        }
        if (!anyLine) {
            sb.append("- (No prior transcript text captured; inspect delegation metadata and available context.)\n");
        }
        if (hasVisualFrame) {
            sb.append("\nNote: The latest camera/visual frame from the user's device is attached to this request.\n");
        }
        sb.append("\nFulfill the user's latest request using any appropriate tools or knowledge, "
                + "and return a concise spoken-ready answer.");
        return sb.toString();
    }

    @NonNull
    private static String buildBriefGoal(@NonNull DelegationRequest request) {
        if (request.liveUserText() != null && !request.liveUserText().isBlank()) {
            return truncate(request.liveUserText().trim(), 64);
        }
        List<AgentMessage> recent = request.recentTranscripts();
        for (int i = recent.size() - 1; i >= 0; i--) {
            AgentMessage m = recent.get(i);
            if (m.role() == AgentMessage.Role.USER) {
                String txt = m.plainText().trim();
                if (!txt.isEmpty()) {
                    return truncate(txt, 64);
                }
            }
        }
        return "Live delegation (" + request.delegationId() + ")";
    }

    private static boolean isUsableVisualFrame(@Nullable PerceivedMediaFrame frame) {
        if (frame == null || frame.payload().length == 0) {
            return false;
        }
        return frame.modality() == MediaModality.IMAGE
                || (frame.modality() == MediaModality.VIDEO && frame.mimeType().startsWith("image/"));
    }

    @NonNull
    private static String formatToolNames(@NonNull List<ToolCallRequest> calls) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < calls.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(calls.get(i).toolName());
        }
        return sb.toString();
    }

    @NonNull
    private static String truncate(@NonNull String s, int max) {
        return s.length() <= max ? s : s.substring(0, max).trim() + "...";
    }
}
