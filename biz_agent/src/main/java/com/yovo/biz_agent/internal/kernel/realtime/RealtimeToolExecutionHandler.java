package com.yovo.biz_agent.internal.kernel.realtime;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.internal.kernel.perception.MediaPerceptionPort;
import com.yovo.biz_agent.internal.port.ToolPort;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.session.TurnActivityStage;
import com.yovo.biz_agent.model.tool.ToolCallOutput;
import com.yovo.biz_agent.model.tool.ToolCallRequest;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolSpec;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;

/**
 * 实时通道工具调用执行处理器（包内高内聚协作者）：
 * <ul>
 *   <li>统一经由 {@link ToolPort} 执行交互工具或异步后台工具；</li>
 *   <li>在途工具期间同步挂起 {@link TurnEngine} 看门狗与 {@link RealtimeDrainController} 兜底回收定时器，
 *       待所有在途工具与委派收敛后再恢复；</li>
 *   <li>基于 {@code activeTurnEpoch} 与通道代数严格隔离打断后的过期回调。</li>
 * </ul>
 */
final class RealtimeToolExecutionHandler {

    private final long gen;
    private final RealtimeSessionState state;
    private final RealtimeReconnectPolicy reconnectPolicy;
    private final RealtimeDrainController drainController;
    private final MediaPerceptionPort mediaPerception;
    private final ToolPort toolPort;
    private final Executor actorExecutor;
    private final RealtimeInboundRouter.Actions actions;

    RealtimeToolExecutionHandler(
            long gen,
            @NonNull RealtimeSessionState state,
            @NonNull RealtimeReconnectPolicy reconnectPolicy,
            @NonNull RealtimeDrainController drainController,
            @NonNull MediaPerceptionPort mediaPerception,
            @NonNull ToolPort toolPort,
            @NonNull Executor actorExecutor,
            @NonNull RealtimeInboundRouter.Actions actions) {
        this.gen = gen;
        this.state = state;
        this.reconnectPolicy = reconnectPolicy;
        this.drainController = drainController;
        this.mediaPerception = mediaPerception;
        this.toolPort = toolPort;
        this.actorExecutor = actorExecutor;
        this.actions = actions;
    }

    void handleToolCall(@NonNull String callId, @NonNull String name, @NonNull String argumentsJson) {
        final long capturedEpoch = state.currentTurnEpoch();
        actorExecutor.execute(() -> {
            if (!reconnectPolicy.isCurrent(gen)
                    || capturedEpoch != state.currentTurnEpoch()
                    || state.activePlugin == null
                    || state.sessionId == null) {
                return;
            }
            Set<ModelCapability> activeCaps = state.activeEndpoint != null
                    ? state.activeEndpoint.descriptor().capabilities() : Set.of();
            List<ToolSpec> visibleTools = toolPort.listVisibleTools(
                    state.activePlugin.spec().toolPolicy(),
                    state.activePlugin.spec().privateTools(),
                    activeCaps);
            ToolSpec matchedSpec = matchVisibleTool(visibleTools, name);
            String effectiveToolName = matchedSpec != null ? matchedSpec.name() : name;
            ToolCallRequest request = new ToolCallRequest(callId, effectiveToolName, argumentsJson);
            String runId = "rt_run_" + state.sessionId + "_" + capturedEpoch;
            ToolPort.ExecutionContext execCtx = new ToolPort.ExecutionContext(
                    state.traceId != null ? state.traceId : "",
                    runId,
                    state.sessionId,
                    state.activePlugin.spec().descriptor().id(),
                    state.activeEndpoint != null ? state.activeEndpoint.descriptor().ref().key() : null,
                    state.activePlugin.spec().toolPolicy(),
                    state.activePlugin.spec().privateTools(),
                    activeCaps,
                    state.activePlugin.spec().guardrailIds(),
                    () -> !reconnectPolicy.isCurrent(gen) || capturedEpoch != state.currentTurnEpoch());

            if (matchedSpec != null && matchedSpec.asyncBackground()) {
                if (actions.dispatchAsyncBackgroundTool(matchedSpec, request, execCtx)) {
                    if (state.channel != null) {
                        state.channel.sendToolOutput(callId,
                                "{\"accepted\":true,\"status\":\"running_in_background\","
                                        + "\"note\":\"Task dispatched to background loop; briefly acknowledge and continue.\"}");
                        if (state.supportsManualTurnControl()) {
                            state.channel.createResponse(null);
                        }
                    }
                    return;
                }
            }

            state.toolBridge.onToolStarted(callId, effectiveToolName, matchedSpec, actions.nowMs());
            state.responseLedger.adoptLiveStreamIfUnbound(capturedEpoch);
            // 工具与 HITL 审批期间同步挂起生成看门狗与单轮排空兜底定时器
            state.turnEngine.suspendWatchdogsForTools();
            drainController.suspendFallback();
            state.turnEngine.onGenerating(
                    "tool_call_started",
                    "callId=" + callId + ",tool=" + effectiveToolName,
                    TurnActivityStage.EXECUTING_TOOL);
            actions.publishSnapshot();

            toolPort.executeSingle(request, execCtx, (ToolCallOutput toolOutput) ->
                    actorExecutor.execute(() -> onToolCompleted(capturedEpoch, callId, effectiveToolName, toolOutput)));
        });
    }

    @androidx.annotation.Nullable
    private ToolSpec matchVisibleTool(@NonNull List<ToolSpec> visibleTools, @NonNull String requestedName) {
        for (ToolSpec candidate : visibleTools) {
            if (candidate.name().equals(requestedName)) {
                return candidate;
            }
        }
        ToolSpec uniqueAlias = null;
        String suffix = "__" + requestedName;
        for (ToolSpec candidate : visibleTools) {
            ToolPort.ToolSourceMapping source = toolPort.resolveToolSource(candidate.name());
            boolean matchesOriginal = source != null
                    ? source.originalToolName().equals(requestedName)
                    : candidate.name().endsWith(suffix);
            if (matchesOriginal) {
                if (uniqueAlias != null) {
                    return null;
                }
                uniqueAlias = candidate;
            }
        }
        return uniqueAlias;
    }

    private void onToolCompleted(
            long capturedEpoch,
            @NonNull String callId,
            @NonNull String name,
            @NonNull ToolCallOutput toolOutput) {
        if (!reconnectPolicy.isCurrent(gen)
                || capturedEpoch != state.currentTurnEpoch()
                || state.channel == null
                || state.activePlugin == null) {
            return;
        }
        state.toolBridge.onToolFinished(callId);
        boolean allWorkSettled = !state.toolBridge.hasInFlightTools() && !state.hasActiveDelegations();
        if (allWorkSettled) {
            drainController.resumeFallback();
        }

        ToolOutcome outcome = toolOutput.outcome();
        if (outcome instanceof ToolOutcome.Silence silence) {
            state.channel.sendToolOutput(callId, silence.resultJson());
            actions.recordSilentAmbientObservation(
                    state.liveUserText != null ? state.liveUserText : state.lastTurnUserText);
            state.responseLedger.markDisposed(ActiveResponseLedger.ResponseDisposition.SILENCED_BY_TOOL);
            state.ambientController.settleTurn();
            state.liveAssistantText = null;
            state.liveUserText = null;
            state.assistantTextBuffer.setLength(0);
            drainController.cancelPlaybackPoll();
            mediaPerception.onAssistantSpeakingChanged(false);
            if (!state.toolBridge.hasInFlightTools()) {
                state.turnEngine.onTurnSettled("tool_stay_silent", "");
                if (actions.onTurnSettledIdle()) {
                    return;
                }
            }
            actions.publishSnapshot();
        } else if (outcome instanceof ToolOutcome.EscalateToReasoner esc) {
            String taskId = actions.escalateToReasoner(esc.goal(), esc.extraContext(), esc.urgency());
            String replyJson = taskId != null && !taskId.isBlank()
                    ? "{\"accepted\":true,\"status\":\"running_in_background\",\"task_id\":\""
                            + taskId + "\",\"note\":\"System 2 reasoning started asynchronously; briefly reassure the user and continue.\"}"
                    : "{\"accepted\":false,\"error\":\"REASONER_UNAVAILABLE\"}";
            state.channel.sendToolOutput(callId, replyJson);
            if (!state.toolBridge.hasInFlightTools()) {
                state.turnEngine.onGenerating(
                        "tool_escalated_to_reasoner",
                        "callId=" + callId + ",taskId=" + taskId,
                        TurnActivityStage.DELEGATING);
                state.turnEngine.armGenerationWatchdog(actions::onGenerationWatchdogTimeout);
                if (state.supportsManualTurnControl()) {
                    state.channel.createResponse(null);
                }
                actions.publishSnapshot();
            }
        } else if (outcome instanceof ToolOutcome.Handoff handoff) {
            state.channel.sendToolOutput(callId, "{\"handoff\":true}");
            state.turnEngine.setActivityStage(TurnActivityStage.HANDING_OFF, handoff.targetCapabilityOrAgentId());
            actions.publishSnapshot();
            actions.onHandoffRequested(state.sessionId, handoff.targetCapabilityOrAgentId());
        } else if (outcome instanceof ToolOutcome.Respond respond) {
            boolean recordedToolImage = false;
            for (ContentPart att : respond.attachments()) {
                if (att instanceof ContentPart.Image img && img.data().length > 0) {
                    if (state.activeEndpoint != null
                            && state.activeEndpoint.descriptor().supports(ModelCapability.VISION_IMAGE)) {
                        state.channel.sendImage(img.data(), img.mimeType());
                    }
                    // 工具拍照结果以 Role.TOOL 落入会话消息，与用户主动即时消息图片严格区分
                    if (state.activePlugin != null) {
                        state.appendToolImageMessage(
                                callId,
                                name,
                                respond.resultJson(),
                                img,
                                state.activePlugin.spec().descriptor().id(),
                                actions.nowMs());
                        recordedToolImage = true;
                    }
                }
            }
            state.channel.sendToolOutput(callId, respond.resultJson());
            if (!state.toolBridge.hasInFlightTools()) {
                state.turnEngine.onGenerating(
                        "tool_output_submitted",
                        "callId=" + callId + ",tool=" + name,
                        TurnActivityStage.THINKING_FAST);
                state.turnEngine.armGenerationWatchdog(actions::onGenerationWatchdogTimeout);
                if (state.supportsManualTurnControl()) {
                    state.channel.createResponse(null);
                }
                actions.publishSnapshot();
            } else if (recordedToolImage) {
                actions.publishSnapshot();
            }
        } else if (outcome instanceof ToolOutcome.Failure failure) {
            state.channel.sendToolOutput(callId, encodeToolFailureJson(failure));
            if (!state.toolBridge.hasInFlightTools()) {
                state.turnEngine.onGenerating(
                        "tool_failure_submitted",
                        "callId=" + callId + ",error=" + failure.errorCode(),
                        TurnActivityStage.THINKING_FAST);
                state.turnEngine.armGenerationWatchdog(actions::onGenerationWatchdogTimeout);
                if (state.supportsManualTurnControl()) {
                    state.channel.createResponse(null);
                }
                actions.publishSnapshot();
            }
        }
    }

    @NonNull
    private static String encodeToolFailureJson(@NonNull ToolOutcome.Failure failure) {
        try {
            return new JSONObject()
                    .put("ok", false)
                    .put("error", failure.errorCode())
                    .put("message", failure.message())
                    .toString();
        } catch (JSONException ignored) {
            return "{\"ok\":false,\"error\":\"TOOL_ERROR\"}";
        }
    }
}
