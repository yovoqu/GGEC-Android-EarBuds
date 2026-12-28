package com.yovo.biz_agent.internal.kernel.turn;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.ModelPoolPort;
import com.yovo.biz_agent.internal.kernel.model.ModelRouter;
import com.yovo.biz_agent.internal.kernel.security.GuardrailChain;
import com.yovo.biz_agent.internal.kernel.security.SecretRedactor;
import com.yovo.biz_agent.internal.kernel.telemetry.AgentTracer;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentRegistry;
import com.yovo.biz_agent.internal.port.AgentSessionRecord;
import com.yovo.biz_agent.internal.port.ContextPort;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.internal.port.ToolPort;
import com.yovo.biz_agent.model.agent.HostPersonaOverride;
import com.yovo.biz_agent.model.context.AssembledPrompt;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ModelResolution;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.tool.ApprovalResolution;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.tool.ToolBatchDispatchResult;
import com.yovo.biz_agent.model.tool.ToolCallOutput;
import com.yovo.biz_agent.model.tool.ToolCallRequest;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.AgentPlugin;
import com.yovo.biz_agent.spi.AgentSpec;
import com.yovo.biz_agent.spi.Guardrail;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

/**
 * Turn 型 Agent 流式生成 + 多步 ReAct 工具循环执行器：
 * <ul>
 *   <li>经由 {@link ContextPort} 装配三区缓存 {@code PromptBlock}、工具清理与持久化增量压缩，并回灌真实 {@link AgentUsage} 校准 Token 计量；</li>
 *   <li>经由 {@link ToolPort} 执行因果保序读写调度、JSON Schema 校验、熔断限流、HITL 审批与产物溢出；</li>
 *   <li>真实打通 {@link ToolOutcome.Handoff}（原子切换目标 Agent）与 {@link ToolOutcome.EscalateToReasoner}（调用深思脑升级）。</li>
 * </ul>
 */
final class TurnExecutionLoop {

    private static final String CONTINUE_INSTRUCTION =
            "Please continue seamlessly from exactly where your previous message stopped, without repeating prior text.";
    private static final int DEFAULT_CONTEXT_WINDOW_TOKENS = 32_000;
    private static final int DEFAULT_RESERVED_OUTPUT_TOKENS = 2_048;
    private static final int MAX_HANDOFF_DEPTH = 4;

    interface Host {
        @NonNull
        AgentSessionRecord currentRecord();

        void replaceRecord(@NonNull AgentSessionRecord updated, boolean publishHistory);

        void onModelSelected(@NonNull String modelLabel, @NonNull ModelRef modelRef);

        default void onAgentSwitched(@NonNull AgentPlugin newPlugin) {
        }

        @Nullable
        default String onEscalateToReasoner(
                @NonNull String sessionId,
                @NonNull String agentId,
                @NonNull String goal,
                @Nullable String extraContext,
                int urgency) {
            return null;
        }

        void onTurnCompleted(@Nullable AgentMessage finalized);

        void onTurnFailed(@NonNull AgentError error, boolean persistRecord);
    }

    private final ModelRouter modelRouter;
    private final ModelPoolPort modelPool;
    private final ModelGatewayPort modelGateway;
    private final ToolPort toolPort;
    private final ContextPort contextPort;
    @Nullable
    private final AgentRegistry agentRegistry;
    private final HostPersonaOverride hostPersona;
    private final GuardrailChain guardrailChain;
    private final AgentTracer tracer;
    private final AgentClock clock;
    private final Executor actorExecutor;
    private final Host host;

    @Nullable
    private AgentSubscription activeCall;
    private long activeGenerationToken;
    @Nullable
    private SuspendedTurn suspendedTurn;

    private static final class SuspendedTurn {
        final long token;
        final AgentPlugin plugin;
        @Nullable
        final ModelRef modelOverride;
        final int nextRound;
        final int handoffDepth;
        final Map<String, PendingApproval> pendingTickets = new LinkedHashMap<>();
        final List<ToolCallOutput> collectedOutputs = new ArrayList<>();

        SuspendedTurn(
                long token,
                @NonNull AgentPlugin plugin,
                @Nullable ModelRef modelOverride,
                int nextRound,
                int handoffDepth,
                @NonNull List<PendingApproval> tickets,
                @NonNull List<ToolCallOutput> alreadyDone) {
            this.token = token;
            this.plugin = plugin;
            this.modelOverride = modelOverride;
            this.nextRound = nextRound;
            this.handoffDepth = handoffDepth;
            for (PendingApproval ticket : tickets) {
                this.pendingTickets.put(ticket.approvalId(), ticket);
            }
            this.collectedOutputs.addAll(alreadyDone);
        }
    }

    TurnExecutionLoop(
            @NonNull ModelRouter modelRouter,
            @NonNull ModelPoolPort modelPool,
            @NonNull ModelGatewayPort modelGateway,
            @NonNull ToolPort toolPort,
            @NonNull ContextPort contextPort,
            @Nullable AgentRegistry agentRegistry,
            @NonNull HostPersonaOverride hostPersona,
            @NonNull GuardrailChain guardrailChain,
            @NonNull AgentTracer tracer,
            @NonNull AgentClock clock,
            @NonNull Executor actorExecutor,
            @NonNull Host host) {
        this.modelRouter = modelRouter;
        this.modelPool = modelPool;
        this.modelGateway = modelGateway;
        this.toolPort = toolPort;
        this.contextPort = contextPort;
        this.agentRegistry = agentRegistry;
        this.hostPersona = hostPersona;
        this.guardrailChain = guardrailChain;
        this.tracer = tracer;
        this.clock = clock;
        this.actorExecutor = actorExecutor;
        this.host = host;
    }

    boolean isRunning() {
        return activeCall != null || suspendedTurn != null;
    }

    void cancel() {
        activeGenerationToken++;
        suspendedTurn = null;
        if (activeCall != null) {
            activeCall.cancel();
            activeCall = null;
        }
    }

    boolean resolveApproval(@NonNull ApprovalResolution resolution) {
        SuspendedTurn suspended = this.suspendedTurn;
        if (suspended == null || !suspended.pendingTickets.containsKey(resolution.ticketId())) {
            return false;
        }
        long token = suspended.token;
        return toolPort.resolveApproval(resolution, output -> actorExecutor.execute(() -> {
            if (token != activeGenerationToken || this.suspendedTurn != suspended) {
                return;
            }
            suspended.pendingTickets.remove(resolution.ticketId());
            suspended.collectedOutputs.add(output);
            if (suspended.pendingTickets.isEmpty()) {
                this.suspendedTurn = null;
                finishToolOutputsAndContinue(
                        suspended.plugin,
                        suspended.collectedOutputs,
                        suspended.modelOverride,
                        suspended.nextRound,
                        suspended.handoffDepth);
            }
        }));
    }

    void run(
            @NonNull AgentPlugin plugin,
            @Nullable ModelRef modelOverride,
            @Nullable String continueMessageId,
            int toolRound) {
        run(plugin, modelOverride, continueMessageId, toolRound, 0);
    }

    private void run(
            @NonNull AgentPlugin plugin,
            @Nullable ModelRef modelOverride,
            @Nullable String continueMessageId,
            int toolRound,
            int handoffDepth) {
        AgentSpec spec = plugin.spec();
        ModelResolution resolution = modelRouter.resolve(
                spec.descriptor().id(), spec.primaryModelRequirement(), modelOverride);
        if (resolution instanceof ModelResolution.NotConfigured nc) {
            host.onTurnFailed(AgentError.of(AgentError.Kind.MODEL_NOT_CONFIGURED, nc.reason()), false);
            return;
        }
        if (resolution instanceof ModelResolution.MissingCapability mc) {
            host.onTurnFailed(AgentError.of(AgentError.Kind.MODEL_INCOMPATIBLE, mc.reason()), false);
            return;
        }

        ResolvedModelEndpoint endpoint = ((ModelResolution.Resolved) resolution).endpoint();
        host.onModelSelected(endpoint.descriptor().displayName(), endpoint.descriptor().ref());

        AgentSessionRecord record = host.currentRecord();
        List<AgentMessage> messages = new ArrayList<>(record.messages());
        String existingText = "";
        String existingReasoning = "";
        String assistantMsgId;
        long now = clock.nowMs();

        if (continueMessageId != null) {
            assistantMsgId = continueMessageId;
            for (int i = 0; i < messages.size(); i++) {
                if (messages.get(i).id().equals(continueMessageId)) {
                    existingText = messages.get(i).plainText();
                    existingReasoning = messages.get(i).reasoningText();
                    messages.set(i, messages.get(i).withPartsAndStatus(
                            messages.get(i).parts(), AgentMessage.Status.STREAMING,
                            messages.get(i).usage(), null, null, now));
                    break;
                }
            }
        } else {
            assistantMsgId = TurnHistoryReducer.newMessageId();
            messages.add(new AgentMessage(
                    assistantMsgId, AgentMessage.Role.ASSISTANT, List.of(),
                    AgentMessage.Status.STREAMING, spec.descriptor().id(),
                    endpoint.descriptor().displayName(), AgentUsage.EMPTY, null, null, now, now));
        }

        host.replaceRecord(new AgentSessionRecord(
                record.sessionId(), record.primaryAgentId(), record.title(), messages,
                record.metadata(), record.createdAtMs(), now, record.pinned()), false);

        String latestUserText = TurnHistoryReducer.latestUserQuery(messages);
        List<AgentMessage> promptHistory = new ArrayList<>();
        for (AgentMessage m : messages) {
            if (!m.id().equals(assistantMsgId) || continueMessageId != null) {
                promptHistory.add(m);
            }
        }
        if (continueMessageId != null) {
            promptHistory.add(new AgentMessage(
                    "sys_continue", AgentMessage.Role.USER,
                    List.of(new ContentPart.Text(CONTINUE_INSTRUCTION)),
                    AgentMessage.Status.COMPLETE, null, null, AgentUsage.EMPTY, null, null, now, now));
        }

        List<ToolSpec> toolSpecs = endpoint.descriptor().supports(ModelCapability.TOOL_CALLING)
                ? toolPort.listVisibleTools(spec.toolPolicy(), spec.privateTools(), endpoint.descriptor().capabilities())
                : List.of();

        int contextWindow = endpoint.descriptor().contextWindow() != null
                ? endpoint.descriptor().contextWindow() : DEFAULT_CONTEXT_WINDOW_TOKENS;
        int reservedOutput = endpoint.descriptor().maxOutputTokens() != null
                ? Math.min(endpoint.descriptor().maxOutputTokens(), contextWindow / 4)
                : DEFAULT_RESERVED_OUTPUT_TOKENS;
        String userCustom = modelPool.userCustomInstructions();

        AssembledPrompt assembled = contextPort.assemble(new ContextPort.AssemblyRequest(
                spec,
                hostPersona,
                record.sessionId(),
                promptHistory,
                toolSpecs,
                endpoint,
                latestUserText,
                null,
                userCustom == null || userCustom.isBlank() ? null : userCustom,
                contextWindow,
                reservedOutput));

        long token = ++activeGenerationToken;
        String traceId = tracer.newTraceId();
        AgentTracer.SpanHandle span = tracer.startSpan(traceId, null, "gen_ai.llm.call",
                Map.of("agent.id", spec.descriptor().id(), "model", endpoint.descriptor().ref().key()));

        StringBuilder textBuf = new StringBuilder(existingText);
        StringBuilder reasoningBuf = new StringBuilder(existingReasoning);
        List<ContentPart.ToolInvocation> pendingToolCalls = new ArrayList<>();

        ModelGatewayPort.ReasoningConfig reasoningConfig =
                endpoint.descriptor().supports(ModelCapability.REASONING)
                        ? ModelGatewayPort.ReasoningConfig.of(ModelGatewayPort.ReasoningEffort.MEDIUM)
                        : ModelGatewayPort.ReasoningConfig.DISABLED;

        ModelGatewayPort.ChatRequest request = new ModelGatewayPort.ChatRequest(
                assembled.systemBlocks(),
                assembled.messages(),
                toolSpecs,
                null,
                endpoint.descriptor().maxOutputTokens(),
                reasoningConfig,
                null,
                assembled.promptCacheKey());

        activeCall = modelGateway.streamChat(endpoint, request, new ModelGatewayPort.ChatListener() {
            @Override
            public void onTextDelta(@NonNull String delta) {
                actorExecutor.execute(() -> {
                    if (token != activeGenerationToken) {
                        return;
                    }
                    textBuf.append(delta);
                    updateDraft(assistantMsgId, textBuf.toString(), reasoningBuf.toString(),
                            AgentMessage.Status.STREAMING, AgentUsage.EMPTY, null, null);
                });
            }

            @Override
            public void onReasoningDelta(@NonNull String delta) {
                actorExecutor.execute(() -> {
                    if (token != activeGenerationToken) {
                        return;
                    }
                    reasoningBuf.append(delta);
                    updateDraft(assistantMsgId, textBuf.toString(), reasoningBuf.toString(),
                            AgentMessage.Status.STREAMING, AgentUsage.EMPTY, null, null);
                });
            }

            @Override
            public void onToolCall(@NonNull String callId, @NonNull String name, @NonNull String argumentsJson) {
                actorExecutor.execute(() -> {
                    if (token != activeGenerationToken) {
                        return;
                    }
                    pendingToolCalls.add(new ContentPart.ToolInvocation(callId, name, argumentsJson));
                });
            }

            @Override
            public void onComplete(@NonNull AgentMessage.FinishReason finishReason, @NonNull AgentUsage usage) {
                actorExecutor.execute(() -> {
                    if (token != activeGenerationToken) {
                        return;
                    }
                    activeCall = null;
                    modelRouter.recordSuccess(endpoint.descriptor().ref());
                    contextPort.recordActualUsage(assembled.budgetReport().estimatedTotalTokens(), usage);
                    span.endOk();
                    String finalText = SecretRedactor.redact(textBuf.toString());
                    Guardrail.Result outCheck = guardrailChain.evaluateChain(
                            spec.guardrailIds(),
                            new Guardrail.Context(
                                    Guardrail.Phase.OUTPUT,
                                    spec.descriptor().id(),
                                    host.currentRecord().sessionId(),
                                    finalText,
                                    true,
                                    true));
                    if (outCheck instanceof Guardrail.Result.Block block) {
                        AgentError err = new AgentError(
                                AgentError.Kind.GUARDRAIL_BLOCKED, block.code(), block.reason(), false);
                        updateDraft(assistantMsgId, "", reasoningBuf.toString(),
                                AgentMessage.Status.FAILED, usage, err, null);
                        host.onTurnFailed(err, true);
                        return;
                    }
                    if (outCheck instanceof Guardrail.Result.Allow allow && allow.sanitizedText() != null) {
                        finalText = allow.sanitizedText();
                    }
                    if (!pendingToolCalls.isEmpty() && toolRound < spec.toolPolicy().maxToolRoundsPerTurn()) {
                        executeToolRound(plugin, pendingToolCalls, assistantMsgId,
                                finalText, reasoningBuf.toString(), usage, traceId,
                                endpoint, modelOverride, toolRound + 1, handoffDepth);
                        return;
                    }
                    AgentMessage finalized = updateDraft(
                            assistantMsgId, finalText, reasoningBuf.toString(),
                            AgentMessage.Status.COMPLETE, usage, null, finishReason);
                    host.onTurnCompleted(finalized);
                });
            }

            @Override
            public void onError(@NonNull AgentError error) {
                actorExecutor.execute(() -> {
                    if (token != activeGenerationToken) {
                        return;
                    }
                    activeCall = null;
                    if (error.kind() == AgentError.Kind.RATE_LIMITED) {
                        modelRouter.recordRateLimit(endpoint.descriptor().ref(), error.retryAfterMs());
                    } else if (error.retryable()) {
                        modelRouter.recordFailure(endpoint.descriptor().ref());
                    }
                    span.endError(error.kind().name());
                    updateDraft(
                            assistantMsgId, SecretRedactor.redact(textBuf.toString()), reasoningBuf.toString(),
                            AgentMessage.Status.FAILED, AgentUsage.EMPTY, error, null);
                    host.onTurnFailed(error, true);
                });
            }
        });
    }

    private void executeToolRound(
            @NonNull AgentPlugin plugin,
            @NonNull List<ContentPart.ToolInvocation> calls,
            @NonNull String assistantMsgId,
            @NonNull String assistantText,
            @NonNull String reasoningText,
            @NonNull AgentUsage usage,
            @NonNull String traceId,
            @NonNull ResolvedModelEndpoint endpoint,
            @Nullable ModelRef modelOverride,
            int nextRound,
            int handoffDepth) {
        List<ContentPart> assistantParts = new ArrayList<>();
        if (!reasoningText.isEmpty()) {
            assistantParts.add(new ContentPart.Reasoning(reasoningText));
        }
        if (!assistantText.isEmpty()) {
            assistantParts.add(new ContentPart.Text(assistantText));
        }
        assistantParts.addAll(calls);
        host.replaceRecord(TurnHistoryReducer.replaceMessageParts(
                host.currentRecord(), assistantMsgId, assistantParts,
                AgentMessage.Status.COMPLETE, usage, null, AgentMessage.FinishReason.TOOL_CALLS, clock.nowMs()),
                false);

        long token = activeGenerationToken;
        List<ToolCallRequest> batchRequests = new ArrayList<>(calls.size());
        for (ContentPart.ToolInvocation call : calls) {
            batchRequests.add(new ToolCallRequest(call.callId(), call.toolName(), call.argumentsJson()));
        }

        AgentSpec spec = plugin.spec();
        ToolPort.ExecutionContext execCtx = new ToolPort.ExecutionContext(
                traceId,
                "turn_" + token,
                host.currentRecord().sessionId(),
                spec.descriptor().id(),
                endpoint.descriptor().ref().key(),
                spec.toolPolicy(),
                spec.privateTools(),
                endpoint.descriptor().capabilities(),
                spec.guardrailIds(),
                () -> token != activeGenerationToken);

        toolPort.executeBatch(batchRequests, execCtx, batchResult -> actorExecutor.execute(() -> {
            if (token != activeGenerationToken) {
                return;
            }
            if (batchResult instanceof ToolBatchDispatchResult.SuspendedForApproval suspended) {
                this.suspendedTurn = new SuspendedTurn(
                        token, plugin, modelOverride, nextRound, handoffDepth,
                        suspended.tickets(), suspended.alreadyDone());
                return;
            }

            ToolBatchDispatchResult.Completed completed = (ToolBatchDispatchResult.Completed) batchResult;
            finishToolOutputsAndContinue(plugin, completed.outputs(), modelOverride, nextRound, handoffDepth);
        }));
    }

    private void finishToolOutputsAndContinue(
            @NonNull AgentPlugin plugin,
            @NonNull List<ToolCallOutput> outputs,
            @Nullable ModelRef modelOverride,
            int nextRound,
            int handoffDepth) {
        AgentSpec spec = plugin.spec();
        AgentPlugin nextPlugin = plugin;
        int nextHandoffDepth = handoffDepth;

        for (ToolCallOutput out : outputs) {
            ToolOutcome outcome = out.outcome();
            if (outcome instanceof ToolOutcome.Handoff handoff) {
                AgentPlugin resolvedTarget = resolveHandoffTarget(handoff.targetCapabilityOrAgentId());
                if (resolvedTarget != null && nextHandoffDepth < MAX_HANDOFF_DEPTH) {
                    nextPlugin = resolvedTarget;
                    nextHandoffDepth++;
                    host.onAgentSwitched(resolvedTarget);
                    appendToolRawOutput(plugin, out.callId(), out.toolName(),
                            encodeHandoffJson(true, resolvedTarget.spec().descriptor().id()), false, List.of());
                } else {
                    appendToolRawOutput(plugin, out.callId(), out.toolName(),
                            encodeHandoffJson(false, handoff.targetCapabilityOrAgentId()), true, List.of());
                }
            } else if (outcome instanceof ToolOutcome.EscalateToReasoner esc) {
                String taskId = host.onEscalateToReasoner(
                        host.currentRecord().sessionId(),
                        spec.descriptor().id(),
                        esc.goal(),
                        esc.extraContext(),
                        esc.urgency());
                String escJson = encodeEscalationJson(taskId, esc.goal());
                appendToolRawOutput(plugin, out.callId(), out.toolName(), escJson, taskId == null, List.of());
            } else {
                appendToolMessage(plugin, out);
            }
        }

        run(nextPlugin, modelOverride, null, nextRound, nextHandoffDepth);
    }

    private void appendToolMessage(@NonNull AgentPlugin plugin, @NonNull ToolCallOutput out) {
        List<ContentPart> attachments = new ArrayList<>();
        if (out.outcome() instanceof ToolOutcome.Respond respond) {
            for (ContentPart att : respond.attachments()) {
                if (att instanceof ContentPart.Image) {
                    attachments.add(att);
                }
            }
        }
        boolean isErr = !out.state().isSuccess();
        appendToolRawOutput(plugin, out.callId(), out.toolName(), out.outputJson(), isErr, attachments);
    }

    private void appendToolRawOutput(
            @NonNull AgentPlugin plugin,
            @NonNull String callId,
            @NonNull String toolName,
            @NonNull String outJson,
            boolean isErr,
            @NonNull List<ContentPart> attachments) {
        List<ContentPart> toolParts = new ArrayList<>();
        toolParts.add(new ContentPart.ToolOutput(callId, toolName, outJson, isErr));
        toolParts.addAll(attachments);
        long now = clock.nowMs();
        AgentMessage toolMsg = new AgentMessage(
                TurnHistoryReducer.newMessageId(), AgentMessage.Role.TOOL,
                toolParts, AgentMessage.Status.COMPLETE, plugin.spec().descriptor().id(), null,
                AgentUsage.EMPTY, null, null, now, now);
        AgentSessionRecord cur = host.currentRecord();
        List<AgentMessage> nextMsgs = new ArrayList<>(cur.messages());
        nextMsgs.add(toolMsg);
        host.replaceRecord(new AgentSessionRecord(
                cur.sessionId(), cur.primaryAgentId(), cur.title(), nextMsgs,
                cur.metadata(), cur.createdAtMs(), now, cur.pinned()), false);
    }

    @Nullable
    private AgentPlugin resolveHandoffTarget(@NonNull String targetCapabilityOrAgentId) {
        if (agentRegistry == null) {
            return null;
        }
        AgentPlugin byId = agentRegistry.find(targetCapabilityOrAgentId);
        if (byId != null) {
            return byId;
        }
        return agentRegistry.findByCapability(targetCapabilityOrAgentId);
    }

    @Nullable
    private AgentMessage updateDraft(
            @NonNull String msgId,
            @NonNull String text,
            @NonNull String reasoning,
            @NonNull AgentMessage.Status status,
            @NonNull AgentUsage usage,
            @Nullable AgentError error,
            @Nullable AgentMessage.FinishReason finish) {
        List<ContentPart> parts = new ArrayList<>();
        if (!reasoning.isEmpty()) {
            parts.add(new ContentPart.Reasoning(reasoning));
        }
        if (!text.isEmpty()) {
            parts.add(new ContentPart.Text(text));
        }
        AgentSessionRecord updated = TurnHistoryReducer.replaceMessageParts(
                host.currentRecord(), msgId, parts, status, usage, error, finish, clock.nowMs());
        host.replaceRecord(updated, false);
        for (int i = updated.messages().size() - 1; i >= 0; i--) {
            if (updated.messages().get(i).id().equals(msgId)) {
                return updated.messages().get(i);
            }
        }
        return null;
    }

    @NonNull
    private static String encodeHandoffJson(boolean accepted, @NonNull String target) {
        try {
            return new JSONObject()
                    .put("handoff_accepted", accepted)
                    .put("target_agent", target)
                    .toString();
        } catch (JSONException ignored) {
            return "{\"handoff_accepted\":" + accepted + "}";
        }
    }

    @NonNull
    private static String encodeEscalationJson(@Nullable String taskId, @NonNull String goal) {
        try {
            JSONObject obj = new JSONObject()
                    .put("escalated", taskId != null && !taskId.isBlank())
                    .put("goal", goal);
            if (taskId != null && !taskId.isBlank()) {
                obj.put("task_id", taskId);
                obj.put("status", "running_in_background");
            } else {
                obj.put("error", "REASONER_UNAVAILABLE");
            }
            return obj.toString();
        } catch (JSONException ignored) {
            return "{\"escalated\":false}";
        }
    }
}
