package com.yovo.biz_agent.internal.kernel.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.kernel.perception.MediaPerceptionPort;
import com.yovo.biz_agent.internal.port.ToolErrorJson;
import com.yovo.biz_agent.internal.port.ToolPort;
import com.yovo.biz_agent.internal.port.ToolTraceSummarizer;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.session.ToolTraceStatus;
import com.yovo.biz_agent.model.session.TurnActivityStage;
import com.yovo.biz_agent.model.tool.ToolCallOutput;
import com.yovo.biz_agent.model.tool.ToolCallRequest;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolError;
import com.yovo.biz_agent.model.tool.ToolInvocationState;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolSpec;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;

/**
 * 实时通道工具调用执行处理器（包内高内聚协作者）：
 * <ul>
 *   <li>统一经由 {@link ToolPort} 执行交互工具或异步后台工具，并在会话历史中成对写入 {@code ASSISTANT(ToolInvocation)} + {@code TOOL}；</li>
 *   <li>与 {@link ActiveResponseLedger} / {@link RealtimeInboundRouter} 协同实现 Response #1 续播围栏，
 *       无论工具慢于还是快于 {@code response.done} 返回，均精确触发且仅触发一次 {@code createResponse(null)}；</li>
 *   <li>原样透传 {@link ToolCallOutput#outputJson()} 规范化失败信封，绝不剥离 {@code recoveryGuidance} 或校验详情；</li>
 *   <li>原子按方言帧序投递多模态图片与工具输出，模型无视觉能力时显式标注 {@code imagesDeliveredToModel:false}。</li>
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
    private long batchEpoch = -1L;
    private boolean batchHasNonSilenceOutput;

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

    void clearActiveMeta() {
        state.toolBridge.clearActiveMeta();
        batchEpoch = -1L;
        batchHasNonSilenceOutput = false;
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
            if (batchEpoch != capturedEpoch) {
                batchEpoch = capturedEpoch;
                batchHasNonSilenceOutput = false;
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
            String modelLabel = state.activeEndpoint != null ? state.activeEndpoint.descriptor().displayName() : null;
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

            state.responseLedger.markToolCallEmitted(capturedEpoch);
            state.recordAssistantToolInvocation(callId, effectiveToolName, argumentsJson, agentId, modelLabel, startedAtMs);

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
                    if (state.channel != null) {
                        if (state.toolBridge.hasInFlightTools()) {
                            batchHasNonSilenceOutput = true;
                        }
                        state.channel.sendToolOutput(callId, ackJson);
                        scheduleOrTriggerToolFollowup(
                                "async_tool_dispatched",
                                "callId=" + callId + ",tool=" + effectiveToolName,
                                TurnActivityStage.THINKING_FAST);
                    }
                    actions.publishSnapshot();
                    return;
                }
            }

            state.toolBridge.putTraceMeta(
                    callId,
                    new RealtimeToolBridge.ToolTraceMeta(displayName, category, origin, argumentsJson, startedAtMs));
            ContentPart.ToolTrace runningTrace = new ContentPart.ToolTrace(
                    callId, effectiveToolName, displayName, category, origin,
                    ToolTraceStatus.PREPARING,
                    ContentPart.ToolTrace.Payload.inputOnly(argumentsJson),
                    null,
                    ContentPart.ToolTrace.Metrics.started(startedAtMs));
            state.upsertToolTraceMessage(runningTrace, null, List.of(), agentId, startedAtMs);
            state.toolBridge.onToolStarted(callId, effectiveToolName, matchedSpec, startedAtMs);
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
        RealtimeToolBridge.ToolTraceMeta meta = state.toolBridge.removeTraceMeta(callId);
        if (!reconnectPolicy.isCurrent(gen)
                || capturedEpoch != state.currentTurnEpoch()
                || state.channel == null
                || state.activePlugin == null) {
            return;
        }
        state.toolBridge.onToolFinished(callId);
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

        boolean hasMoreInFlight = state.toolBridge.hasInFlightTools();
        boolean allWorkSettled = !hasMoreInFlight && !state.hasActiveDelegations();
        if (allWorkSettled) {
            drainController.resumeFallback();
        }

        ToolOutcome outcome = toolOutput.outcome();
        switch (outcome) {
            case ToolOutcome.Silence silence -> {
                state.removeToolTraceMessage(callId);
                state.channel.sendToolOutput(callId, silence.resultJson());
                if (hasMoreInFlight) {
                    // 同批次仍有其他工具在途：不提前破坏 Response #1 围栏，待全批次收敛后决定是否静默
                    actions.publishSnapshot();
                    return;
                }
                boolean mixedWithNonSilence = batchHasNonSilenceOutput
                        || state.responseLedger.hasPendingToolContinuationAfterResponseDone();
                batchHasNonSilenceOutput = false;
                if (mixedWithNonSilence) {
                    // 混合批次中已有非静默工具输出，不能静默整轮，改为正常触发工具续播
                    scheduleOrTriggerToolFollowup(
                            "tool_batch_settled_with_output",
                            "callId=" + callId + ",tool=" + name,
                            TurnActivityStage.THINKING_FAST);
                    actions.publishSnapshot();
                    return;
                }
                actions.recordSilentAmbientObservation(
                        state.liveUserText != null ? state.liveUserText : state.lastTurnUserText);
                if (state.responseLedger.hasOpenServerResponse()) {
                    state.responseLedger.markDisposed(ActiveResponseLedger.ResponseDisposition.SILENCED_BY_TOOL);
                } else {
                    state.responseLedger.clearActive();
                }
                state.ambientController.settleTurn();
                state.liveAssistantText = null;
                state.liveUserText = null;
                state.assistantTextBuffer.setLength(0);
                drainController.cancelPlaybackPoll();
                mediaPerception.onAssistantSpeakingChanged(false);
                state.turnEngine.onTurnSettled("tool_stay_silent", "");
                if (actions.onTurnSettledIdle()) {
                    return;
                }
                actions.publishSnapshot();
            }
            case ToolOutcome.EscalateToReasoner esc -> {
                batchHasNonSilenceOutput = hasMoreInFlight;
                String taskId = actions.escalateToReasoner(esc.goal(), esc.extraContext(), esc.urgency());
                boolean accepted = taskId != null && !taskId.isBlank();
                ToolError unavailableErr = ToolError.precondition(
                        "REASONER_UNAVAILABLE",
                        "Reasoner unavailable",
                        "Continue answering directly without waiting for deep reasoning.");
                String replyJson = accepted
                        ? "{\"accepted\":true,\"status\":\"running_in_background\",\"task_id\":\""
                                + taskId + "\",\"note\":\"System 2 reasoning started asynchronously; briefly reassure the user and continue.\"}"
                        : ToolErrorJson.encode(unavailableErr);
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
                scheduleOrTriggerToolFollowup(
                        "tool_escalated_to_reasoner",
                        "callId=" + callId + ",taskId=" + taskId,
                        TurnActivityStage.DELEGATING);
                actions.publishSnapshot();
            }
            case ToolOutcome.Handoff handoff -> {
                batchHasNonSilenceOutput = hasMoreInFlight;
                String handoffJson = "{\"handoff\":true}";
                String handoffSummary = !handoff.summary().isBlank()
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
                long genBeforeHandoff = reconnectPolicy.currentGeneration();
                actions.onHandoffRequested(state.sessionId, handoff.targetCapabilityOrAgentId());
                if (!reconnectPolicy.isCurrent(genBeforeHandoff)) {
                    // hotSwapPlugin 已触发底层换轨重连：待新插件通道 onOpened() 后再触发续播，严禁向旧通道发 createResponse
                    if (state.logicalSession.isRunning() && state.transportFsm.isConnecting()) {
                        state.pendingFollowupResponseOnOpen = true;
                    }
                    batchHasNonSilenceOutput = false;
                } else if (state.isTransportOpened() && state.channel != null) {
                    scheduleOrTriggerToolFollowup(
                            "tool_handoff_completed",
                            "callId=" + callId + ",target=" + handoff.targetCapabilityOrAgentId(),
                            TurnActivityStage.THINKING_FAST);
                }
                actions.publishSnapshot();
            }
            case ToolOutcome.Respond respond -> {
                batchHasNonSilenceOutput = hasMoreInFlight;
                List<ContentPart.Image> images = new ArrayList<>();
                for (ContentPart att : respond.attachments()) {
                    if (att instanceof ContentPart.Image img && img.data().length > 0) {
                        images.add(img);
                    }
                }
                boolean supportsVision = state.activeEndpoint != null
                        && state.activeEndpoint.descriptor().supports(ModelCapability.VISION_IMAGE);
                String wireOutputJson = respond.resultJson();
                if (!images.isEmpty() && !supportsVision) {
                    wireOutputJson = annotateImagesNotDelivered(
                            wireOutputJson,
                            "Active realtime model does not support vision input; images were saved locally but NOT sent to the model. Do NOT claim you can see the image.");
                }
                String summary = respond.displaySummary() != null && !respond.displaySummary().isBlank()
                        ? respond.displaySummary()
                        : ToolTraceSummarizer.summarizeResult(respond.resultJson(), false);
                ContentPart.ToolTrace trace = new ContentPart.ToolTrace(
                        callId, name, displayName, category, origin,
                        ToolTraceStatus.COMPLETED,
                        new ContentPart.ToolTrace.Payload(argumentsJson, respond.resultJson(), summary),
                        null,
                        new ContentPart.ToolTrace.Metrics(startedAtMs, durationMs, toolOutput.retryCount()));
                state.upsertToolTraceMessage(
                        trace,
                        new ContentPart.ToolOutput(callId, name, wireOutputJson, false),
                        images,
                        agentId,
                        nowMs);
                if (!images.isEmpty() && supportsVision) {
                    state.channel.sendToolOutputWithImages(callId, wireOutputJson, images);
                } else {
                    state.channel.sendToolOutput(callId, wireOutputJson);
                }
                scheduleOrTriggerToolFollowup(
                        "tool_output_submitted",
                        "callId=" + callId + ",tool=" + name,
                        TurnActivityStage.THINKING_FAST);
                actions.publishSnapshot();
            }
            case ToolOutcome.Failure failure -> {
                batchHasNonSilenceOutput = hasMoreInFlight;
                String failureJson = !toolOutput.outputJson().isBlank()
                        ? toolOutput.outputJson()
                        : ToolErrorJson.encode(failure.error());
                ToolTraceStatus failStatus = toolOutput.state() == ToolInvocationState.CANCELLED
                        ? ToolTraceStatus.CANCELLED
                        : ToolTraceStatus.FAILED;
                String failSummary = !failure.message().isBlank()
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
                scheduleOrTriggerToolFollowup(
                        "tool_failure_submitted",
                        "callId=" + callId + ",error=" + failure.errorCode(),
                        TurnActivityStage.THINKING_FAST);
                actions.publishSnapshot();
            }
        }
    }

    /**
     * 统一续播协调闸门：
     * <ul>
     *   <li>若同批次尚有工具在途，则等待最后一个工具完成；</li>
     *   <li>若 Response #1 已收到 {@code response.done}（或无未闭环的 Response #1），立刻复位单轮排空标记并触发唯一一次 {@code createResponse(null)}；</li>
     *   <li>若 Response #1 尚未收到 {@code response.done}（工具快速失败/瞬时返回竞态），挂起续播标记，由 {@code onResponseDone} 统一触发唯一一次 {@code createResponse(null)}。</li>
     * </ul>
     */
    private void scheduleOrTriggerToolFollowup(
            @NonNull String event,
            @NonNull String detail,
            @NonNull TurnActivityStage stage) {
        if (state.toolBridge.hasInFlightTools()) {
            return;
        }
        state.turnEngine.onGenerating(event, detail, stage);
        state.turnEngine.armGenerationWatchdog(actions::onGenerationWatchdogTimeout);
        if (!state.supportsManualTurnControl() || state.channel == null) {
            return;
        }
        if (state.responseLedger.isResponseDoneForToolBatch()) {
            state.responseLedger.transitionToAwaitingToolFollowup(state.currentTurnEpoch());
            drainController.resetResponseSeenForFollowup();
            state.channel.createResponse(null);
        } else {
            state.responseLedger.markPendingToolContinuationAfterResponseDone();
        }
    }

    @NonNull
    private static String annotateImagesNotDelivered(@NonNull String rawJson, @NonNull String warning) {
        String trimmed = rawJson.trim();
        if (!trimmed.startsWith("{")) {
            return rawJson;
        }
        try {
            JSONObject obj = new JSONObject(trimmed);
            obj.put("imagesDeliveredToModel", false);
            obj.put("imageDeliveryWarning", warning);
            return obj.toString();
        } catch (JSONException ignored) {
            return rawJson;
        }
    }
}
