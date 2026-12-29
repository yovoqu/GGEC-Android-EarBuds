package com.yovo.biz_agent.internal.kernel.runtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.internal.kernel.core.CancellationScope;
import com.yovo.biz_agent.internal.kernel.core.SubAgentRunner;
import com.yovo.biz_agent.internal.kernel.model.ModelRouter;
import com.yovo.biz_agent.internal.kernel.security.SecretRedactor;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.internal.port.PolicyPort;
import com.yovo.biz_agent.internal.port.SubAgentPort;
import com.yovo.biz_agent.internal.port.ToolPort;
import com.yovo.biz_agent.model.context.PromptBlock;
import com.yovo.biz_agent.model.context.PromptZone;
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
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolPolicy;
import com.yovo.biz_agent.spi.SubAgentSpec;
import com.yovo.biz_agent.spi.WorkflowExecutionContext;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

/**
 * Superstep Workflow Engine 运行时能力桥接器：
 * <ul>
 *   <li>{@link #invokeModel}：按 {@link ModelRole} 路由对应能力槽位（{@code REASONER -> DEFAULT_REASONER}），
 *       支持 {@link WorkflowExecutionContext.InvocationMeta} 实时取消与 {@link PolicyPort}/{@link SecretRedactor} 输出治理脱敏；</li>
 *   <li>{@link #invokeTool}：透传真实 {@code runId}、隔离 {@code sessionId = "wf:" + runId} 与实时取消探针，
 *       避免并发工作流共享审批取消域与会话白名单；</li>
 *   <li>{@link #invokeSubAgent}：派生绑定当前工作流节点的 {@link CancellationScope}，在工作流取消时级联终止子代理。</li>
 * </ul>
 */
public final class WorkflowRuntimeBridge {

    private static final long MODEL_TIMEOUT_MS = 60_000L;
    private static final long TOOL_TIMEOUT_MS = 30_000L;
    private static final long SUB_AGENT_TIMEOUT_MS = 60_000L;
    private static final long CANCEL_POLL_SLICE_MS = 50L;
    private static final List<String> DEFAULT_GUARDRAIL_IDS =
            List.of("guardrail.global_enable", "guardrail.network_online", "guardrail.secret_redactor");

    private final ModelRouter modelRouter;
    private final ModelGatewayPort modelGateway;
    private final ToolPort toolPort;
    private final SubAgentRunner subAgentRunner;
    private final AgentClock clock;
    @Nullable
    private final PolicyPort policyPort;

    public WorkflowRuntimeBridge(
            @NonNull ModelRouter modelRouter,
            @NonNull ModelGatewayPort modelGateway,
            @NonNull ToolPort toolPort,
            @NonNull SubAgentRunner subAgentRunner,
            @NonNull AgentClock clock) {
        this(modelRouter, modelGateway, toolPort, subAgentRunner, clock, null);
    }

    public WorkflowRuntimeBridge(
            @NonNull ModelRouter modelRouter,
            @NonNull ModelGatewayPort modelGateway,
            @NonNull ToolPort toolPort,
            @NonNull SubAgentRunner subAgentRunner,
            @NonNull AgentClock clock,
            @Nullable PolicyPort policyPort) {
        this.modelRouter = Objects.requireNonNull(modelRouter, "modelRouter");
        this.modelGateway = Objects.requireNonNull(modelGateway, "modelGateway");
        this.toolPort = Objects.requireNonNull(toolPort, "toolPort");
        this.subAgentRunner = Objects.requireNonNull(subAgentRunner, "subAgentRunner");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.policyPort = policyPort;
    }

    /** 返回透传 {@link WorkflowExecutionContext.InvocationMeta} 的模型调用器适配器。 */
    @NonNull
    public WorkflowExecutionContext.ModelInvoker modelInvoker() {
        return new WorkflowExecutionContext.ModelInvoker() {
            @NonNull
            @Override
            public WorkflowExecutionContext.ModelInvocationResult invoke(
                    @NonNull WorkflowExecutionContext.ModelInvocationRequest request) {
                return invokeModel(request);
            }

            @NonNull
            @Override
            public WorkflowExecutionContext.ModelInvocationResult invoke(
                    @NonNull WorkflowExecutionContext.InvocationMeta meta,
                    @NonNull WorkflowExecutionContext.ModelInvocationRequest request) {
                return invokeModel(meta, request);
            }
        };
    }

    /** 返回透传 {@link WorkflowExecutionContext.InvocationMeta} 的工具调用器适配器。 */
    @NonNull
    public WorkflowExecutionContext.ToolInvoker toolInvoker() {
        return new WorkflowExecutionContext.ToolInvoker() {
            @NonNull
            @Override
            public ToolOutcome invoke(@NonNull String toolName, @NonNull String argumentsJson) {
                return invokeTool(toolName, argumentsJson);
            }

            @NonNull
            @Override
            public ToolOutcome invoke(
                    @NonNull WorkflowExecutionContext.InvocationMeta meta,
                    @NonNull String toolName,
                    @NonNull String argumentsJson) {
                return invokeTool(meta, toolName, argumentsJson);
            }
        };
    }

    /** 返回透传 {@link WorkflowExecutionContext.InvocationMeta} 的子代理调用器适配器。 */
    @NonNull
    public WorkflowExecutionContext.SubAgentInvoker subAgentInvoker() {
        return new WorkflowExecutionContext.SubAgentInvoker() {
            @NonNull
            @Override
            public WorkflowExecutionContext.SubAgentInvocationResult invoke(
                    @NonNull WorkflowExecutionContext.SubAgentInvocationRequest request) {
                return invokeSubAgent(request);
            }

            @NonNull
            @Override
            public WorkflowExecutionContext.SubAgentInvocationResult invoke(
                    @NonNull WorkflowExecutionContext.InvocationMeta meta,
                    @NonNull WorkflowExecutionContext.SubAgentInvocationRequest request) {
                return invokeSubAgent(meta, request);
            }
        };
    }

    @NonNull
    public WorkflowExecutionContext.ModelInvocationResult invokeModel(
            @NonNull WorkflowExecutionContext.ModelInvocationRequest req) {
        return invokeModelInternal(null, Objects.requireNonNull(req, "req"));
    }

    @NonNull
    public WorkflowExecutionContext.ModelInvocationResult invokeModel(
            @NonNull WorkflowExecutionContext.InvocationMeta meta,
            @NonNull WorkflowExecutionContext.ModelInvocationRequest req) {
        return invokeModelInternal(
                Objects.requireNonNull(meta, "meta"),
                Objects.requireNonNull(req, "req"));
    }

    @NonNull
    private WorkflowExecutionContext.ModelInvocationResult invokeModelInternal(
            @Nullable WorkflowExecutionContext.InvocationMeta meta,
            @NonNull WorkflowExecutionContext.ModelInvocationRequest req) {
        BooleanSupplier cancelled = meta != null ? meta.isCancelled() : () -> false;
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) {
            throw new IllegalStateException("Workflow model invocation cancelled before start");
        }

        ModelCapabilitySlot slot = slotForRole(req.role());
        ModelRequirement requirement = new ModelRequirement(
                slot,
                Set.of(ModelCapability.TEXT_STREAM),
                req.role() == ModelRole.REASONER ? Set.of(ModelCapability.REASONING) : Set.of(),
                tierForRole(req.role()),
                0);
        ModelResolution resolution = modelRouter.resolveForRole(req.role(), requirement);
        if (!(resolution instanceof ModelResolution.Resolved resolved)) {
            throw new IllegalStateException(
                    "No compatible model available for workflow LLM node (role=" + req.role() + ", slot=" + slot + ")");
        }
        ResolvedModelEndpoint endpoint = resolved.endpoint();
        long now = clock.nowMs();
        AgentMessage userMsg = new AgentMessage(
                "wf_u_" + UUID.randomUUID().toString().substring(0, 8),
                AgentMessage.Role.USER,
                List.of(new ContentPart.Text(req.userPrompt())),
                AgentMessage.Status.COMPLETE,
                null,
                null,
                AgentUsage.EMPTY,
                null,
                null,
                now,
                now);
        ModelGatewayPort.StructuredOutputSchema schema = req.outputSchemaJson() != null
                ? new ModelGatewayPort.StructuredOutputSchema("workflow_output", req.outputSchemaJson(), true)
                : null;
        ModelGatewayPort.ReasoningConfig reasoningConfig =
                req.role() == ModelRole.REASONER
                        && endpoint.descriptor().capabilities().contains(ModelCapability.REASONING)
                        ? new ModelGatewayPort.ReasoningConfig(true, ModelGatewayPort.ReasoningEffort.MEDIUM, null)
                        : ModelGatewayPort.ReasoningConfig.DISABLED;
        ModelGatewayPort.ChatRequest chatRequest = new ModelGatewayPort.ChatRequest(
                req.systemPrompt().isBlank()
                        ? List.of()
                        : List.of(new PromptBlock(
                                "workflow.system",
                                PromptZone.ZONE_A_STATIC,
                                true,
                                req.systemPrompt())),
                List.of(userMsg),
                List.of(),
                req.temperature(),
                req.maxOutputTokens(),
                reasoningConfig,
                schema,
                null);

        CompletableFuture<WorkflowExecutionContext.ModelInvocationResult> future = new CompletableFuture<>();
        StringBuilder text = new StringBuilder();
        StringBuilder reasoning = new StringBuilder();
        AgentSubscription sub = modelGateway.streamChat(endpoint, chatRequest, new ModelGatewayPort.ChatListener() {
            @Override
            public void onTextDelta(@NonNull String delta) {
                text.append(delta);
            }

            @Override
            public void onReasoningDelta(@NonNull String delta) {
                reasoning.append(delta);
            }

            @Override
            public void onToolCall(@NonNull String callId, @NonNull String name, @NonNull String argumentsJson) {
            }

            @Override
            public void onComplete(
                    @NonNull AgentMessage.FinishReason finishReason,
                    @NonNull AgentUsage usage) {
                modelRouter.recordSuccess(endpoint.descriptor().ref());
                future.complete(new WorkflowExecutionContext.ModelInvocationResult(
                        text.toString(),
                        reasoning.length() > 0 ? reasoning.toString() : null,
                        finishReason.name()));
            }

            @Override
            public void onError(@NonNull AgentError error) {
                if (error.retryable()) {
                    modelRouter.recordFailure(endpoint.descriptor().ref());
                }
                future.completeExceptionally(new IllegalStateException(
                        error.kind() + ": " + (error.detail() != null ? error.detail() : error.code())));
            }
        });
        try {
            WorkflowExecutionContext.ModelInvocationResult rawResult =
                    awaitCancellable(future, MODEL_TIMEOUT_MS, cancelled, sub::cancel);
            return governModelOutput(meta, rawResult);
        } catch (CancellationTriggeredException ex) {
            sub.cancel();
            throw new IllegalStateException("Workflow model invocation cancelled", ex);
        } catch (TimeoutException ex) {
            sub.cancel();
            throw new IllegalStateException("Workflow model invocation timed out after " + MODEL_TIMEOUT_MS + "ms", ex);
        } catch (InterruptedException ex) {
            sub.cancel();
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Workflow model invocation interrupted", ex);
        } catch (ExecutionException ex) {
            sub.cancel();
            Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
            throw new IllegalStateException("Workflow model invocation failed: " + cause.getMessage(), cause);
        }
    }

    @NonNull
    private WorkflowExecutionContext.ModelInvocationResult governModelOutput(
            @Nullable WorkflowExecutionContext.InvocationMeta meta,
            @NonNull WorkflowExecutionContext.ModelInvocationResult raw) {
        String outputText = raw.text();
        String outputReasoning = raw.reasoning();

        if (policyPort != null) {
            String runId = meta != null ? meta.runId() : "wf_run";
            String sessionId = "wf:" + runId;
            String agentId = meta != null ? "workflow:" + meta.graphId() : "workflow_engine";
            String traceId = "wf_trace_" + UUID.randomUUID().toString().substring(0, 8);
            PolicyPort.PolicyContext policyCtx = new PolicyPort.PolicyContext(traceId, runId, sessionId, agentId);
            PolicyVerdict verdict = policyPort.evaluateModelOutput(policyCtx, outputText, DEFAULT_GUARDRAIL_IDS);
            if (verdict instanceof PolicyVerdict.Deny deny) {
                throw new IllegalStateException(
                        "Workflow model output blocked by policy [" + deny.ruleId() + "]: " + deny.reason());
            }
            if (verdict instanceof PolicyVerdict.Allow allow && allow.sanitizedPayload() != null) {
                outputText = allow.sanitizedPayload();
            }
            outputText = policyPort.redactText(outputText);
            if (outputReasoning != null) {
                outputReasoning = policyPort.redactText(outputReasoning);
            }
        } else {
            outputText = SecretRedactor.redact(outputText);
            if (outputReasoning != null) {
                outputReasoning = SecretRedactor.redact(outputReasoning);
            }
        }

        return new WorkflowExecutionContext.ModelInvocationResult(
                outputText, outputReasoning, raw.finishReason());
    }

    @NonNull
    public ToolOutcome invokeTool(@NonNull String toolName, @NonNull String argsJson) {
        return invokeTool("workflow_session", "wf_run", toolName, argsJson, () -> false);
    }

    @NonNull
    public ToolOutcome invokeTool(
            @NonNull WorkflowExecutionContext.InvocationMeta meta,
            @NonNull String toolName,
            @NonNull String argsJson) {
        Objects.requireNonNull(meta, "meta");
        Objects.requireNonNull(toolName, "toolName");
        Objects.requireNonNull(argsJson, "argsJson");
        String runId = meta.runId();
        String sessionId = "wf:" + runId;
        String agentId = "workflow:" + meta.graphId();
        return invokeToolInternal(sessionId, runId, agentId, toolName, argsJson, meta.isCancelled());
    }

    @NonNull
    public ToolOutcome invokeTool(
            @NonNull String sessionId,
            @NonNull String runId,
            @NonNull String toolName,
            @NonNull String argsJson,
            @NonNull BooleanSupplier cancelled) {
        return invokeToolInternal(sessionId, runId, "workflow_engine", toolName, argsJson, cancelled);
    }

    @NonNull
    private ToolOutcome invokeToolInternal(
            @NonNull String sessionId,
            @NonNull String runId,
            @NonNull String agentId,
            @NonNull String toolName,
            @NonNull String argsJson,
            @NonNull BooleanSupplier cancelled) {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(agentId, "agentId");
        Objects.requireNonNull(toolName, "toolName");
        Objects.requireNonNull(argsJson, "argsJson");
        Objects.requireNonNull(cancelled, "cancelled");

        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) {
            return new ToolOutcome.Failure("WORKFLOW_TOOL_CANCELLED", "Tool invocation cancelled");
        }

        CompletableFuture<ToolCallOutput> future = new CompletableFuture<>();
        ToolPort.ExecutionContext ctx = new ToolPort.ExecutionContext(
                "wf_trace_" + UUID.randomUUID().toString().substring(0, 8),
                runId,
                sessionId,
                agentId,
                null,
                ToolPolicy.PERSONAL_AGENT_FULL,
                List.of(),
                Set.of(ModelCapability.TOOL_CALLING),
                DEFAULT_GUARDRAIL_IDS,
                cancelled);
        toolPort.executeSingle(
                new ToolCallRequest("wf_call_" + UUID.randomUUID().toString().substring(0, 8), toolName, argsJson),
                ctx,
                future::complete);
        try {
            ToolCallOutput out = awaitCancellable(
                    future,
                    TOOL_TIMEOUT_MS,
                    cancelled,
                    () -> toolPort.cancelPendingForRun(runId));
            return out.outcome();
        } catch (CancellationTriggeredException ex) {
            toolPort.cancelPendingForRun(runId);
            return new ToolOutcome.Failure("WORKFLOW_TOOL_CANCELLED", "Tool invocation cancelled");
        } catch (TimeoutException ex) {
            toolPort.cancelPendingForRun(runId);
            return new ToolOutcome.Failure("WORKFLOW_TOOL_TIMEOUT", "Tool invocation timed out");
        } catch (InterruptedException ex) {
            toolPort.cancelPendingForRun(runId);
            Thread.currentThread().interrupt();
            return new ToolOutcome.Failure("WORKFLOW_TOOL_CANCELLED", "Tool invocation interrupted");
        } catch (Exception ex) {
            return new ToolOutcome.Failure(
                    "WORKFLOW_TOOL_ERROR",
                    ex.getMessage() != null ? ex.getMessage() : "Tool failed");
        }
    }

    @NonNull
    public WorkflowExecutionContext.SubAgentInvocationResult invokeSubAgent(
            @NonNull WorkflowExecutionContext.SubAgentInvocationRequest req) {
        return invokeSubAgentInternal(null, Objects.requireNonNull(req, "req"));
    }

    @NonNull
    public WorkflowExecutionContext.SubAgentInvocationResult invokeSubAgent(
            @NonNull WorkflowExecutionContext.InvocationMeta meta,
            @NonNull WorkflowExecutionContext.SubAgentInvocationRequest req) {
        return invokeSubAgentInternal(
                Objects.requireNonNull(meta, "meta"),
                Objects.requireNonNull(req, "req"));
    }

    @NonNull
    private WorkflowExecutionContext.SubAgentInvocationResult invokeSubAgentInternal(
            @Nullable WorkflowExecutionContext.InvocationMeta meta,
            @NonNull WorkflowExecutionContext.SubAgentInvocationRequest req) {
        BooleanSupplier cancelled = meta != null ? meta.isCancelled() : () -> false;
        String parentRunId = meta != null ? meta.runId() : "wf_parent_" + clock.nowMs();
        String scopeName = meta != null
                ? "wf_sub:" + meta.runId() + ":" + meta.nodeId() + "@" + meta.superstep()
                : "wf_sub:" + parentRunId;

        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) {
            return new WorkflowExecutionContext.SubAgentInvocationResult(
                    false, "", Map.of(), "Sub-agent invocation cancelled");
        }

        SubAgentSpec spec = new SubAgentSpec(
                "wf_sub_" + req.targetAgentIdOrCapability(),
                req.targetAgentIdOrCapability(),
                "Workflow sub-agent delegation",
                null,
                true);

        CancellationScope parentScope = CancellationScope.root(scopeName);
        CancellationScope childScope = parentScope.createChild(scopeName + ":delegate");
        try {
            CompletableFuture<SubAgentPort.SubAgentResult> future = subAgentRunner.delegate(
                    parentRunId,
                    childScope,
                    spec,
                    req.prompt(),
                    req.inputs().isEmpty() ? null : req.inputs().toString());
            SubAgentPort.SubAgentResult res = awaitCancellable(
                    future,
                    SUB_AGENT_TIMEOUT_MS,
                    cancelled,
                    () -> {
                        parentScope.cancel("workflow cancelled: " + parentRunId);
                        future.cancel(true);
                    });
            return new WorkflowExecutionContext.SubAgentInvocationResult(
                    res.isSuccess(),
                    res.summaryText(),
                    Map.of("childRunId", res.childRunId()),
                    res.error() != null ? res.error().detail() : null);
        } catch (CancellationTriggeredException ex) {
            parentScope.cancel("workflow cancelled: " + parentRunId);
            return new WorkflowExecutionContext.SubAgentInvocationResult(
                    false, "", Map.of(), "Sub-agent invocation cancelled");
        } catch (TimeoutException ex) {
            parentScope.cancel("workflow sub-agent timeout: " + parentRunId);
            return new WorkflowExecutionContext.SubAgentInvocationResult(
                    false, "", Map.of(), "Sub-agent invocation timed out after " + SUB_AGENT_TIMEOUT_MS + "ms");
        } catch (InterruptedException ex) {
            parentScope.cancel("workflow sub-agent interrupted: " + parentRunId);
            Thread.currentThread().interrupt();
            return new WorkflowExecutionContext.SubAgentInvocationResult(
                    false, "", Map.of(), "Sub-agent invocation interrupted");
        } catch (Exception ex) {
            return new WorkflowExecutionContext.SubAgentInvocationResult(
                    false, "", Map.of(), ex.getMessage());
        } finally {
            childScope.close();
            parentScope.close();
        }
    }

    @NonNull
    private static ModelCapabilitySlot slotForRole(@NonNull ModelRole role) {
        return switch (role) {
            case REASONER -> ModelCapabilitySlot.DEFAULT_REASONER;
            case UTILITY_FAST, EXTRACTION, RERANK -> ModelCapabilitySlot.DEFAULT_FAST_UTILITY;
            case EMBEDDING -> ModelCapabilitySlot.DEFAULT_EMBEDDING;
            case PRIMARY -> ModelCapabilitySlot.DEFAULT_CHAT;
        };
    }

    @NonNull
    private static ModelTier tierForRole(@NonNull ModelRole role) {
        return switch (role) {
            case REASONER -> ModelTier.REASONING;
            case UTILITY_FAST, EXTRACTION, RERANK, EMBEDDING -> ModelTier.FAST;
            case PRIMARY -> ModelTier.BALANCED;
        };
    }

    private static <T> T awaitCancellable(
            @NonNull CompletableFuture<T> future,
            long timeoutMs,
            @NonNull BooleanSupplier cancelled,
            @NonNull Runnable onCancel)
            throws InterruptedException, ExecutionException, TimeoutException, CancellationTriggeredException {
        long deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(1L, timeoutMs));
        while (true) {
            if (cancelled.getAsBoolean()) {
                onCancel.run();
                throw new CancellationTriggeredException();
            }
            long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNs - System.nanoTime());
            if (remainingMs <= 0L) {
                throw new TimeoutException("Timed out after " + timeoutMs + "ms");
            }
            long waitSliceMs = Math.min(CANCEL_POLL_SLICE_MS, Math.max(1L, remainingMs));
            try {
                return future.get(waitSliceMs, TimeUnit.MILLISECONDS);
            } catch (TimeoutException sliceExpired) {
                if (cancelled.getAsBoolean()) {
                    onCancel.run();
                    throw new CancellationTriggeredException();
                }
                if (System.nanoTime() >= deadlineNs) {
                    throw new TimeoutException("Timed out after " + timeoutMs + "ms");
                }
            }
        }
    }

    private static final class CancellationTriggeredException extends Exception {
    }
}
