package com.yovo.biz_agent.internal.kernel.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.kernel.perception.MediaPerceptionPort;
import com.yovo.biz_agent.internal.port.ToolPort;
import com.yovo.biz_agent.internal.port.ToolTraceSummarizer;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.session.ToolTraceStatus;
import com.yovo.biz_agent.model.session.TurnActivityStage;
import com.yovo.biz_agent.model.tool.ToolCallOutput;
import com.yovo.biz_agent.model.tool.ToolCallRequest;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolInvocationState;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolSpec;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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

    private record ToolTraceMeta(
            @NonNull String displayName,
            @NonNull ToolCategory category,
            @NonNull ToolOrigin origin,
            @NonNull String argumentsJson,
            long startedAtMs) {
    }

    private final long gen;
    private final RealtimeSessionState state;
    private final RealtimeReconnectPolicy reconnectPolicy;
    private final RealtimeDrainController drainController;
    private final MediaPerceptionPort mediaPerception;
    private final ToolPort toolPort;
    private final Executor actorExecutor;
    private final RealtimeInboundRouter.Actions actions;
    private final Map<String, ToolTraceMeta> activeTraceMeta = new LinkedHashMap<>();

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
            ToolPort.ToolSourceMapping sourceMapping = toolPort.resolveToolSource(effectiveToolName);
            String displayName = ToolTraceSummarizer.resolveDisplayName(effectiveToolName, sourceMapping, matchedSpec);
            ToolCategory category = matchedSpec != null ? matchedSpec.category() : ToolCategory.EXTERNAL_SERVICE;
            ToolOrigin origin = sourceMapping != null
                    ? sourceMapping.origin()
                    : (matchedSpec != null ? matchedSpec.origin() : ToolOrigin.HOST_ENDPOINT);
            long startedAtMs = actions.nowMs();
            String agentId = state.activePlugin.spec().descriptor().id();
            ToolCallRequest request = new ToolCallRequest(callId, effectiveToolName, argumentsJson);
            String runId = "rt_run_" + state.sessionId + "_" + capturedEpoch;
            ToolPort.ExecutionContext execCtx = new ToolPort.ExecutionContext(
                    state.traceId != null ? state.traceId : "",
                    runId,
                    state.sessionId,
                    agentId,
                    state.activeEndpoint != null ? state.activeEndpoint.descriptor().ref().key() : null,
                    state.activePlugin.spec().toolPolicy(),
                    state.activePlugin.spec().privateTools(),
                    activeCaps,
                    state.activePlugin.spec().guardrailIds(),
                    () -> !reconnectPolicy.isCurrent(gen) || capturedEpoch != state.currentTurnEpoch());

            if (matchedSpec != null && matchedSpec.asyncBackground()) {
                if (actions.dispatchAsyncBackgroundTool(matchedSpec, request, execCtx)) {
                    String ackJson = "{\"accepted\":true,\"status\":\"running_in_background\","
                            + "\"note\":\"Task dispatched to background loop; briefly acknowledge and continue.\"}";
                    ContentPart.ToolTrace bgTrace = new ContentPart.ToolTrace(
                            callId, effectiveToolName, displayName, category, origin,
                            ToolTraceStatus.DISPATCHED_BACKGROUND,
                            new ContentPart.ToolTrace.Payload(argumentsJson, ackJson, null),
                            null,
                            ContentPart.ToolTrace.Metrics.started(startedAtMs));
                    state.upsertToolTraceMessage(
                            bgTrace,
                            new ContentPart.ToolOutput(callId, effectiveToolName, ackJson, false),
                            List.of(),
                            agentId,
                            startedAtMs);
                    actions.publishSnapshot();
                    if (state.channel != null) {
                        state.channel.sendToolOutput(callId, ackJson);
                        if (state.supportsManualTurnControl()) {
                            state.channel.createResponse(null);
                        }
                    }
                    return;
                }
            }

            activeTraceMeta.put(callId, new ToolTraceMeta(displayName, category, origin, argumentsJson, startedAtMs));
            ContentPart.ToolTrace runningTrace = new ContentPart.ToolTrace(
                    callId, effectiveToolName, displayName, category, origin,
                    ToolTraceStatus.PREPARING,
                    ContentPart.ToolTrace.Payload.inputOnly(argumentsJson),
                    null,
                    ContentPart.ToolTrace.Metrics.started(startedAtMs));
            state.upsertToolTraceMessage(runningTrace, null, List.of(), agentId, startedAtMs);
            state.toolBridge.onToolStarted(callId, effectiveToolName, matchedSpec, startedAtMs);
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

    @Nullable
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
        ToolTraceMeta meta = activeTraceMeta.remove(callId);
        long nowMs = actions.nowMs();
        String agentId = state.activePlugin.spec().descriptor().id();
        ToolPort.ToolSourceMapping fallbackSource = meta == null ? toolPort.resolveToolSource(name) : null;
        String displayName = meta != null
                ? meta.displayName()
                : ToolTraceSummarizer.resolveDisplayName(name, fallbackSource, null);
        ToolCategory category = meta != null ? meta.category() : ToolCategory.EXTERNAL_SERVICE;
        ToolOrigin origin = meta != null
                ? meta.origin()
                : (fallbackSource != null ? fallbackSource.origin() : ToolOrigin.HOST_ENDPOINT);
        String argumentsJson = meta != null ? meta.argumentsJson() : "{}";
        long startedAtMs = meta != null ? meta.startedAtMs() : nowMs;
        long durationMs = toolOutput.durationMs() > 0L
                ? toolOutput.durationMs()
                : Math.max(0L, nowMs - startedAtMs);

        boolean allWorkSettled = !state.toolBridge.hasInFlightTools() && !state.hasActiveDelegations();
        if (allWorkSettled) {
            drainController.resumeFallback();
        }

        ToolOutcome outcome = toolOutput.outcome();
        if (outcome instanceof ToolOutcome.Silence silence) {
            state.removeToolTraceMessage(callId);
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
            boolean accepted = taskId != null && !taskId.isBlank();
            String replyJson = accepted
                    ? "{\"accepted\":true,\"status\":\"running_in_background\",\"task_id\":\""
                            + taskId + "\",\"note\":\"System 2 reasoning started asynchronously; briefly reassure the user and continue.\"}"
                    : "{\"accepted\":false,\"error\":\"REASONER_UNAVAILABLE\"}";
            ContentPart.ToolTrace trace = new ContentPart.ToolTrace(
                    callId, name, displayName, category, origin,
                    accepted ? ToolTraceStatus.DISPATCHED_BACKGROUND : ToolTraceStatus.FAILED,
                    new ContentPart.ToolTrace.Payload(
                            argumentsJson, replyJson, accepted ? esc.goal() : "REASONER_UNAVAILABLE"),
                    accepted ? null : new ContentPart.ToolTrace.FailureDetail("REASONER_UNAVAILABLE", "Reasoner unavailable"),
                    new ContentPart.ToolTrace.Metrics(startedAtMs, durationMs, toolOutput.retryCount()));
            state.upsertToolTraceMessage(
                    trace,
                    new ContentPart.ToolOutput(callId, name, replyJson, !accepted),
                    List.of(),
                    agentId,
                    nowMs);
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
            }
            actions.publishSnapshot();
        } else if (outcome instanceof ToolOutcome.Handoff handoff) {
            String handoffJson = "{\"handoff\":true}";
            String handoffSummary = handoff.summary() != null && !handoff.summary().isBlank()
                    ? handoff.summary()
                    : handoff.targetCapabilityOrAgentId();
            ContentPart.ToolTrace trace = new ContentPart.ToolTrace(
                    callId, name, displayName, category, origin,
                    ToolTraceStatus.COMPLETED,
                    new ContentPart.ToolTrace.Payload(argumentsJson, handoffJson, handoffSummary),
                    null,
                    new ContentPart.ToolTrace.Metrics(startedAtMs, durationMs, toolOutput.retryCount()));
            state.upsertToolTraceMessage(
                    trace,
                    new ContentPart.ToolOutput(callId, name, handoffJson, false),
                    List.of(),
                    agentId,
                    nowMs);
            state.channel.sendToolOutput(callId, handoffJson);
            state.turnEngine.setActivityStage(TurnActivityStage.HANDING_OFF, handoff.targetCapabilityOrAgentId());
            actions.publishSnapshot();
            actions.onHandoffRequested(state.sessionId, handoff.targetCapabilityOrAgentId());
        } else if (outcome instanceof ToolOutcome.Respond respond) {
            List<ContentPart.Image> images = new ArrayList<>();
            for (ContentPart att : respond.attachments()) {
                if (att instanceof ContentPart.Image img && img.data().length > 0) {
                    if (state.activeEndpoint != null
                            && state.activeEndpoint.descriptor().supports(ModelCapability.VISION_IMAGE)) {
                        state.channel.sendImage(img.data(), img.mimeType());
                    }
                    images.add(img);
                }
            }
            String summary = ToolTraceSummarizer.summarizeResult(respond.resultJson(), false);
            ContentPart.ToolTrace trace = new ContentPart.ToolTrace(
                    callId, name, displayName, category, origin,
                    ToolTraceStatus.COMPLETED,
                    new ContentPart.ToolTrace.Payload(argumentsJson, respond.resultJson(), summary),
                    null,
                    new ContentPart.ToolTrace.Metrics(startedAtMs, durationMs, toolOutput.retryCount()));
            state.upsertToolTraceMessage(
                    trace,
                    new ContentPart.ToolOutput(callId, name, respond.resultJson(), false),
                    images,
                    agentId,
                    nowMs);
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
            }
            actions.publishSnapshot();
        } else if (outcome instanceof ToolOutcome.Failure failure) {
            String failureJson = encodeToolFailureJson(failure);
            ToolTraceStatus failStatus = toolOutput.state() == ToolInvocationState.CANCELLED
                    ? ToolTraceStatus.CANCELLED
                    : ToolTraceStatus.FAILED;
            String failSummary = failure.message() != null && !failure.message().isBlank()
                    ? failure.message()
                    : failure.errorCode();
            ContentPart.ToolTrace trace = new ContentPart.ToolTrace(
                    callId, name, displayName, category, origin,
                    failStatus,
                    new ContentPart.ToolTrace.Payload(argumentsJson, failureJson, failSummary),
                    new ContentPart.ToolTrace.FailureDetail(failure.errorCode(), failure.message()),
                    new ContentPart.ToolTrace.Metrics(startedAtMs, durationMs, toolOutput.retryCount()));
            state.upsertToolTraceMessage(
                    trace,
                    new ContentPart.ToolOutput(callId, name, failureJson, true),
                    List.of(),
                    agentId,
                    nowMs);
            state.channel.sendToolOutput(callId, failureJson);
            if (!state.toolBridge.hasInFlightTools()) {
                state.turnEngine.onGenerating(
                        "tool_failure_submitted",
                        "callId=" + callId + ",error=" + failure.errorCode(),
                        TurnActivityStage.THINKING_FAST);
                state.turnEngine.armGenerationWatchdog(actions::onGenerationWatchdogTimeout);
                if (state.supportsManualTurnControl()) {
                    state.channel.createResponse(null);
                }
            }
            actions.publishSnapshot();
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
