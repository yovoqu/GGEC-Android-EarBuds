package com.yovo.biz_agent.internal.kernel.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.internal.kernel.perception.MediaPerceptionPort;
import com.yovo.biz_agent.internal.port.ToolErrorJson;
import com.yovo.biz_agent.internal.port.ToolPort;
import com.yovo.biz_agent.internal.port.ToolTraceSummarizer;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.RealtimeProtocolProfile;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
    @Nullable
    private final ToolImageVisualGrounder visualGrounder;
    private final Executor actorExecutor;
    private final RealtimeInboundRouter.Actions actions;
    private final Map<String, AgentSubscription> activeGroundings = new LinkedHashMap<>();
    private long batchEpoch = -1L;
    private boolean batchHasNonSilenceOutput;

    RealtimeToolExecutionHandler(
            long gen,
            @NonNull RealtimeSessionState state,
            @NonNull RealtimeReconnectPolicy reconnectPolicy,
            @NonNull RealtimeDrainController drainController,
            @NonNull MediaPerceptionPort mediaPerception,
            @NonNull ToolPort toolPort,
            @Nullable ToolImageVisualGrounder visualGrounder,
            @NonNull Executor actorExecutor,
            @NonNull RealtimeInboundRouter.Actions actions) {
        this.gen = gen;
        this.state = state;
        this.reconnectPolicy = reconnectPolicy;
        this.drainController = drainController;
        this.mediaPerception = mediaPerception;
        this.toolPort = toolPort;
        this.visualGrounder = visualGrounder;
        this.actorExecutor = actorExecutor;
        this.actions = actions;
    }

    void clearActiveMeta() {
        cancelAllActiveGroundings();
        state.toolBridge.clearActiveMeta();
        batchEpoch = -1L;
        batchHasNonSilenceOutput = false;
    }

    private void cancelAllActiveGroundings() {
        if (activeGroundings.isEmpty()) {
            return;
        }
        List<AgentSubscription> subs = new ArrayList<>(activeGroundings.values());
        activeGroundings.clear();
        for (AgentSubscription sub : subs) {
            sub.cancel();
        }
    }

    void handleToolCall(@NonNull String callId, @NonNull String name, @NonNull String argumentsJson) {
        final long capturedEpoch = state.currentTurnEpoch();
        actorExecutor.execute(() -> {
            if (!reconnectPolicy.isCurrent(gen)
                    || capturedEpoch != state.currentTurnEpoch()
                    || state.activePlugin == null
                    || state.sessionId == null
                    || state.logicalSession.isPaused()
                    || state.isSilentAmbientObservation()
                    || state.responseLedger.isSuppressedOrSilenced()) {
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
            state.toolBridge.onToolFinished(callId);
            return;
        }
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

        ToolOutcome outcome = toolOutput.outcome();
        if (outcome instanceof ToolOutcome.Respond respond) {
            List<ContentPart.Image> images = extractNonEmptyImages(respond.attachments());
            boolean inlineImageDelivery = canDeliverInlineToolImages();
            if (!images.isEmpty() && !inlineImageDelivery && visualGrounder != null) {
                // Single Source of Truth: active wire protocol cannot bind mid-turn images to
                // function_call_output (e.g. Qwen input_image_buffer.append). Ground the EXACT
                // returned image bytes via fast VLM before submitting function_call_output while
                // keeping this tool call in-flight so watchdogs stay suspended and UI shows thumbnail.
                String pendingSummary = respond.displaySummary() != null && !respond.displaySummary().isBlank()
                        ? respond.displaySummary()
                        : ToolTraceSummarizer.summarizeResult(respond.resultJson(), false);
                ContentPart.ToolTrace groundingTrace = new ContentPart.ToolTrace(
                        callId, name, displayName, category, origin,
                        ToolTraceStatus.EXECUTING,
                        new ContentPart.ToolTrace.Payload(argumentsJson, respond.resultJson(), pendingSummary),
                        null,
                        new ContentPart.ToolTrace.Metrics(startedAtMs, durationMs, toolOutput.retryCount()));
                state.upsertToolTraceMessage(groundingTrace, null, images, agentId, nowMs);
                actions.publishSnapshot();

                String userHint = state.lastTurnUserText != null ? state.lastTurnUserText : state.liveUserText;
                AgentSubscription groundSub = visualGrounder.groundAsync(
                        images,
                        userHint,
                        grounding -> completeGroundedImageTool(
                                capturedEpoch, callId, name, displayName, category, origin,
                                argumentsJson, startedAtMs, toolOutput.retryCount(), agentId,
                                respond, images, grounding));
                AgentSubscription prev = activeGroundings.put(callId, groundSub);
                if (prev != null) {
                    prev.cancel();
                }
                return;
            }
        }

        boolean hasMoreInFlight = finishToolAndResumeFallback(callId);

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
                state.turnEngine.onTurnSettled("tool_outcome_silence", "");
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
                List<ContentPart.Image> images = extractNonEmptyImages(respond.attachments());
                boolean inlineImageDelivery = canDeliverInlineToolImages();
                String wireOutputJson = respond.resultJson();
                if (!images.isEmpty()) {
                    if (inlineImageDelivery) {
                        wireOutputJson = annotateInlineImageGroundingRule(wireOutputJson);
                    } else {
                        wireOutputJson = annotateImagesNotDelivered(
                                wireOutputJson,
                                "Active realtime channel cannot deliver inline tool images and no visual grounder was available; images were attached only to this turn's ephemeral tool trace and were NOT delivered to the model. Do NOT claim you can see the image or that it was saved.");
                    }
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
                if (!images.isEmpty() && inlineImageDelivery) {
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

    private boolean finishToolAndResumeFallback(@NonNull String callId) {
        state.toolBridge.onToolFinished(callId);
        boolean hasMoreInFlight = state.toolBridge.hasInFlightTools();
        if (!hasMoreInFlight && !state.hasActiveDelegations()) {
            drainController.resumeFallback();
        }
        return hasMoreInFlight;
    }

    private void completeGroundedImageTool(
            long capturedEpoch,
            @NonNull String callId,
            @NonNull String name,
            @NonNull String displayName,
            @NonNull ToolCategory category,
            @NonNull ToolOrigin origin,
            @NonNull String argumentsJson,
            long startedAtMs,
            int retryCount,
            @NonNull String agentId,
            @NonNull ToolOutcome.Respond respond,
            @NonNull List<ContentPart.Image> images,
            @NonNull ToolImageVisualGrounder.GroundingResult grounding) {
        activeGroundings.remove(callId);
        if (!reconnectPolicy.isCurrent(gen)
                || capturedEpoch != state.currentTurnEpoch()
                || state.channel == null
                || state.activePlugin == null) {
            state.toolBridge.onToolFinished(callId);
            return;
        }
        boolean hasMoreInFlight = finishToolAndResumeFallback(callId);
        batchHasNonSilenceOutput = hasMoreInFlight;
        long nowMs = actions.nowMs();
        long durationMs = Math.max(0L, nowMs - startedAtMs);

        String wireOutputJson = grounding.grounded()
                ? annotateGroundedVisualResult(respond.resultJson(), grounding)
                : annotateImagesNotDelivered(
                        respond.resultJson(),
                        "Visual grounding unavailable (" + grounding.failureReason()
                                + "); images were attached only to this turn's ephemeral tool trace and were NOT delivered to the model. Do NOT invent details or claim it was saved.");
        String summary = respond.displaySummary() != null && !respond.displaySummary().isBlank()
                ? respond.displaySummary()
                : ToolTraceSummarizer.summarizeResult(respond.resultJson(), false);
        ContentPart.ToolTrace trace = new ContentPart.ToolTrace(
                callId, name, displayName, category, origin,
                ToolTraceStatus.COMPLETED,
                new ContentPart.ToolTrace.Payload(argumentsJson, respond.resultJson(), summary),
                null,
                new ContentPart.ToolTrace.Metrics(startedAtMs, durationMs, retryCount));
        state.upsertToolTraceMessage(
                trace,
                new ContentPart.ToolOutput(callId, name, wireOutputJson, false),
                images,
                agentId,
                nowMs);
        // Never send dangling uncommitted input_image_buffer frames on non-inline-image protocols;
        // the exact returned image is grounded directly inside function_call_output.
        state.channel.sendToolOutput(callId, wireOutputJson);
        scheduleOrTriggerToolFollowup(
                "tool_output_grounded_submitted",
                "callId=" + callId + ",tool=" + name + ",grounded=" + grounding.grounded(),
                TurnActivityStage.THINKING_FAST);
        actions.publishSnapshot();
    }

    private boolean canDeliverInlineToolImages() {
        if (state.channel == null || state.activeEndpoint == null) {
            return false;
        }
        if (!state.activeEndpoint.descriptor().supports(ModelCapability.VISION_IMAGE)) {
            return false;
        }
        return state.channel.protocolProfile().toolImageDeliveryPolicy()
                == RealtimeProtocolProfile.ToolImageDeliveryPolicy.INLINE_ATTACH;
    }

    @NonNull
    private static List<ContentPart.Image> extractNonEmptyImages(@NonNull List<ContentPart> attachments) {
        List<ContentPart.Image> images = new ArrayList<>();
        for (ContentPart att : attachments) {
            if (att instanceof ContentPart.Image img && img.data().length > 0) {
                images.add(img);
            }
        }
        return images;
    }

    @NonNull
    private static String annotateGroundedVisualResult(
            @NonNull String rawJson,
            @NonNull ToolImageVisualGrounder.GroundingResult grounding) {
        String trimmed = rawJson.trim();
        try {
            JSONObject obj = trimmed.startsWith("{") ? new JSONObject(trimmed) : new JSONObject().put("result", rawJson);
            obj.put("visual_grounding", grounding.toJsonObject());
            obj.put("grounding_rule",
                    "Answer STRICTLY and EXCLUSIVELY based on visual_grounding from the exact image returned by this tool call. "
                            + "Quote all visible numbers, codes, prices, gates, and labels verbatim. "
                            + "If visual_grounding does NOT show what the user asked about (for example, it shows a ceiling, wall, "
                            + "or unrelated scene instead of a boarding pass or menu), you MUST truthfully describe what IS visible "
                            + "and ask the user to aim the camera — NEVER invent or guess unseen numbers, gate codes, or prices.");
            return obj.toString();
        } catch (JSONException ignored) {
            return rawJson;
        }
    }

    @NonNull
    private static String annotateInlineImageGroundingRule(@NonNull String rawJson) {
        String trimmed = rawJson.trim();
        if (!trimmed.startsWith("{")) {
            return rawJson;
        }
        try {
            JSONObject obj = new JSONObject(trimmed);
            obj.put("grounding_rule",
                    "Base your answer STRICTLY on the newly captured image attached immediately after this "
                            + "function_call_output. Read all visible text, numbers, prices, and codes verbatim. "
                            + "If the captured image does NOT contain what the user asked about, truthfully state what "
                            + "is actually visible and ask them to aim the camera — NEVER invent unseen details.");
            return obj.toString();
        } catch (JSONException ignored) {
            return rawJson;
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
