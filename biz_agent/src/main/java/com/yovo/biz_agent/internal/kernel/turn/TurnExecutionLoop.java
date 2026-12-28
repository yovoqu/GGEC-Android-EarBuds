package com.yovo.biz_agent.internal.kernel.turn;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.ModelPoolPort;
import com.yovo.biz_agent.internal.kernel.context.ContextAssembler;
import com.yovo.biz_agent.internal.kernel.model.ModelRouter;
import com.yovo.biz_agent.internal.kernel.security.GuardrailChain;
import com.yovo.biz_agent.internal.kernel.security.SecretRedactor;
import com.yovo.biz_agent.internal.kernel.security.ToolDispatcher;
import com.yovo.biz_agent.internal.kernel.telemetry.AgentTracer;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentSessionRecord;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.internal.port.ToolRegistry;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ModelResolution;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.AgentPlugin;
import com.yovo.biz_agent.spi.AgentSpec;
import com.yovo.biz_agent.spi.Guardrail;
import com.yovo.biz_agent.spi.ToolExecutor;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

/**
 * Turn 型 Agent 流式生成 + 多步 ReAct 工具循环执行器（从原 778 行 TurnRunner 拆解而来的高内聚协作者）。
 */
final class TurnExecutionLoop {

    private static final String CONTINUE_INSTRUCTION =
            "Please continue seamlessly from exactly where your previous message stopped, without repeating prior text.";

    interface Host {
        @NonNull
        AgentSessionRecord currentRecord();

        void replaceRecord(@NonNull AgentSessionRecord updated, boolean publishHistory);

        void onModelSelected(@NonNull String modelLabel, @NonNull ModelRef modelRef);

        void onTurnCompleted(@Nullable AgentMessage finalized);

        void onTurnFailed(@NonNull AgentError error, boolean persistRecord);
    }

    private final ModelRouter modelRouter;
    private final ModelPoolPort modelPool;
    private final ModelGatewayPort modelGateway;
    private final ToolRegistry toolRegistry;
    private final ToolDispatcher toolDispatcher;
    private final ContextAssembler contextAssembler;
    private final GuardrailChain guardrailChain;
    private final AgentTracer tracer;
    private final AgentClock clock;
    private final Executor actorExecutor;
    private final Host host;

    @Nullable
    private AgentSubscription activeCall;
    private long activeGenerationToken;

    TurnExecutionLoop(
            @NonNull ModelRouter modelRouter,
            @NonNull ModelPoolPort modelPool,
            @NonNull ModelGatewayPort modelGateway,
            @NonNull ToolRegistry toolRegistry,
            @NonNull ToolDispatcher toolDispatcher,
            @NonNull ContextAssembler contextAssembler,
            @NonNull GuardrailChain guardrailChain,
            @NonNull AgentTracer tracer,
            @NonNull AgentClock clock,
            @NonNull Executor actorExecutor,
            @NonNull Host host) {
        this.modelRouter = modelRouter;
        this.modelPool = modelPool;
        this.modelGateway = modelGateway;
        this.toolRegistry = toolRegistry;
        this.toolDispatcher = toolDispatcher;
        this.contextAssembler = contextAssembler;
        this.guardrailChain = guardrailChain;
        this.tracer = tracer;
        this.clock = clock;
        this.actorExecutor = actorExecutor;
        this.host = host;
    }

    boolean isRunning() {
        return activeCall != null;
    }

    void cancel() {
        activeGenerationToken++;
        if (activeCall != null) {
            activeCall.cancel();
            activeCall = null;
        }
    }

    void run(
            @NonNull AgentPlugin plugin,
            @Nullable ModelRef modelOverride,
            @Nullable String continueMessageId,
            @NonNull Map<String, String> activatedSkills,
            int toolRound) {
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

        ContextAssembler.AssembledContext assembled = contextAssembler.assemble(
                spec,
                endpoint.descriptor().capabilities(),
                endpoint.descriptor().contextWindow(),
                modelPool.userCustomInstructions(),
                latestUserText,
                promptHistory,
                activatedSkills);

        List<ToolExecutor> allowedTools = endpoint.descriptor().supports(ModelCapability.TOOL_CALLING)
                ? toolRegistry.resolveFor(spec.toolPolicy(), spec.privateTools(), endpoint.descriptor().capabilities())
                : List.of();
        List<ToolSpec> toolSpecs = new ArrayList<>(allowedTools.size());
        for (ToolExecutor exec : allowedTools) {
            toolSpecs.add(exec.spec());
        }

        long token = ++activeGenerationToken;
        String traceId = tracer.newTraceId();
        AgentTracer.SpanHandle span = tracer.startSpan(traceId, null, "gen_ai.llm.call",
                Map.of("agent.id", spec.descriptor().id(), "model", endpoint.descriptor().ref().key()));

        StringBuilder textBuf = new StringBuilder(existingText);
        StringBuilder reasoningBuf = new StringBuilder(existingReasoning);
        List<ContentPart.ToolInvocation> pendingToolCalls = new ArrayList<>();

        ModelGatewayPort.ChatRequest request = new ModelGatewayPort.ChatRequest(
                assembled.systemPrompt(),
                assembled.trimmedWorkingTurns(),
                toolSpecs,
                null,
                endpoint.descriptor().maxOutputTokens(),
                false);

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
                        executeToolRound(plugin, allowedTools, pendingToolCalls, assistantMsgId,
                                finalText, reasoningBuf.toString(), usage, traceId,
                                endpoint.descriptor().ref().key(), modelOverride, activatedSkills, toolRound + 1);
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
                    if (error.retryable()) {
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
            @NonNull List<ToolExecutor> allowedTools,
            @NonNull List<ContentPart.ToolInvocation> calls,
            @NonNull String assistantMsgId,
            @NonNull String assistantText,
            @NonNull String reasoningText,
            @NonNull AgentUsage usage,
            @NonNull String traceId,
            @NonNull String modelKey,
            @Nullable ModelRef modelOverride,
            @NonNull Map<String, String> activatedSkills,
            int nextRound) {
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

        int[] remaining = {calls.size()};
        long token = activeGenerationToken;
        for (ContentPart.ToolInvocation call : calls) {
            ToolInvocationContext ctx = new ToolInvocationContext(
                    traceId, host.currentRecord().sessionId(), plugin.spec().descriptor().id(), call.callId(), modelKey);
            toolDispatcher.dispatch(allowedTools, ctx, call.toolName(), call.argumentsJson(), outcome ->
                    actorExecutor.execute(() -> {
                        if (token != activeGenerationToken) {
                            return;
                        }
                        String outJson;
                        boolean isErr = false;
                        List<ContentPart> toolParts = new ArrayList<>();
                        if (outcome instanceof ToolOutcome.Respond r) {
                            outJson = r.resultJson();
                            toolParts.add(new ContentPart.ToolOutput(call.callId(), call.toolName(), outJson, false));
                            for (ContentPart att : r.attachments()) {
                                if (att instanceof ContentPart.Image) {
                                    toolParts.add(att);
                                }
                            }
                        } else if (outcome instanceof ToolOutcome.Silence s) {
                            outJson = s.resultJson();
                            toolParts.add(new ContentPart.ToolOutput(call.callId(), call.toolName(), outJson, false));
                        } else if (outcome instanceof ToolOutcome.Handoff h) {
                            outJson = encodeSimpleJson("handoff", h.targetCapabilityOrAgentId());
                            toolParts.add(new ContentPart.ToolOutput(call.callId(), call.toolName(), outJson, false));
                        } else if (outcome instanceof ToolOutcome.EscalateToReasoner esc) {
                            outJson = encodeSimpleJson("escalated_goal", esc.goal());
                            toolParts.add(new ContentPart.ToolOutput(call.callId(), call.toolName(), outJson, false));
                        } else {
                            ToolOutcome.Failure f = (ToolOutcome.Failure) outcome;
                            outJson = encodeFailureJson(f);
                            isErr = true;
                            toolParts.add(new ContentPart.ToolOutput(call.callId(), call.toolName(), outJson, isErr));
                        }
                        long now = clock.nowMs();
                        AgentMessage toolMsg = new AgentMessage(
                                TurnHistoryReducer.newMessageId(), AgentMessage.Role.TOOL,
                                toolParts,
                                AgentMessage.Status.COMPLETE, plugin.spec().descriptor().id(), null,
                                AgentUsage.EMPTY, null, null, now, now);
                        AgentSessionRecord cur = host.currentRecord();
                        List<AgentMessage> nextMsgs = new ArrayList<>(cur.messages());
                        nextMsgs.add(toolMsg);
                        host.replaceRecord(new AgentSessionRecord(
                                cur.sessionId(), cur.primaryAgentId(), cur.title(), nextMsgs,
                                cur.metadata(), cur.createdAtMs(), now, cur.pinned()), false);
                        remaining[0]--;
                        if (remaining[0] == 0) {
                            run(plugin, modelOverride, null, activatedSkills, nextRound);
                        }
                    }));
        }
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
    private static String encodeFailureJson(@NonNull ToolOutcome.Failure f) {
        try {
            return new JSONObject()
                    .put("ok", false)
                    .put("error", f.errorCode())
                    .put("message", f.message())
                    .toString();
        } catch (JSONException ignored) {
            return "{\"ok\":false,\"error\":\"TOOL_ERROR\"}";
        }
    }

    @NonNull
    private static String encodeSimpleJson(@NonNull String key, @NonNull String value) {
        try {
            return new JSONObject().put(key, value).toString();
        } catch (JSONException ignored) {
            return "{}";
        }
    }
}
