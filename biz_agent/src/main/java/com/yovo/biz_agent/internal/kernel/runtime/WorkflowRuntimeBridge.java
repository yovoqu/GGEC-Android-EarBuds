package com.yovo.biz_agent.internal.kernel.runtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.internal.kernel.core.SubAgentRunner;
import com.yovo.biz_agent.internal.kernel.model.ModelRouter;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.internal.port.SubAgentPort;
import com.yovo.biz_agent.internal.port.ToolPort;
import com.yovo.biz_agent.model.context.PromptBlock;
import com.yovo.biz_agent.model.context.PromptZone;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelCapabilitySlot;
import com.yovo.biz_agent.model.model.ModelRequirement;
import com.yovo.biz_agent.model.model.ModelResolution;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

/**
 * Superstep Workflow Engine 运行时能力桥接器：
 * <ul>
 *   <li>{@link #invokeModel}：超时或中断时显式取消底层 {@link AgentSubscription}，防止泄漏连接与配额；</li>
 *   <li>{@link #invokeTool}：传入真实 {@code sessionId}、取消谓词与默认安全护栏，完整走 Tool Engine 治理与 HITL；</li>
 *   <li>{@link #invokeSubAgent}：绑定 {@link AgentClock} 与真实子代理派发预算。</li>
 * </ul>
 */
public final class WorkflowRuntimeBridge {

    private static final long MODEL_TIMEOUT_MS = 60_000L;
    private static final long TOOL_TIMEOUT_MS = 30_000L;
    private static final long SUB_AGENT_TIMEOUT_MS = 60_000L;
    private static final List<String> DEFAULT_GUARDRAIL_IDS =
            List.of("guardrail.global_enable", "guardrail.network_online", "guardrail.secret_redactor");

    private final ModelRouter modelRouter;
    private final ModelGatewayPort modelGateway;
    private final ToolPort toolPort;
    private final SubAgentRunner subAgentRunner;
    private final AgentClock clock;

    public WorkflowRuntimeBridge(
            @NonNull ModelRouter modelRouter,
            @NonNull ModelGatewayPort modelGateway,
            @NonNull ToolPort toolPort,
            @NonNull SubAgentRunner subAgentRunner,
            @NonNull AgentClock clock) {
        this.modelRouter = Objects.requireNonNull(modelRouter, "modelRouter");
        this.modelGateway = Objects.requireNonNull(modelGateway, "modelGateway");
        this.toolPort = Objects.requireNonNull(toolPort, "toolPort");
        this.subAgentRunner = Objects.requireNonNull(subAgentRunner, "subAgentRunner");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @NonNull
    public WorkflowExecutionContext.ModelInvocationResult invokeModel(
            @NonNull WorkflowExecutionContext.ModelInvocationRequest req) {
        Objects.requireNonNull(req, "req");
        ModelRequirement requirement = new ModelRequirement(
                ModelCapabilitySlot.DEFAULT_CHAT,
                Set.of(ModelCapability.TEXT_STREAM),
                Set.of(),
                null,
                0);
        ModelResolution resolution = modelRouter.resolveForRole(req.role(), requirement);
        if (!(resolution instanceof ModelResolution.Resolved resolved)) {
            throw new IllegalStateException("No compatible model available for workflow LLM node");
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
                ModelGatewayPort.ReasoningConfig.DISABLED,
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
            return future.get(MODEL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException ex) {
            sub.cancel();
            throw new IllegalStateException("Workflow model invocation timed out after " + MODEL_TIMEOUT_MS + "ms", ex);
        } catch (InterruptedException ex) {
            sub.cancel();
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Workflow model invocation interrupted", ex);
        } catch (Exception ex) {
            sub.cancel();
            throw new IllegalStateException("Workflow model invocation failed: " + ex.getMessage(), ex);
        }
    }

    @NonNull
    public ToolOutcome invokeTool(@NonNull String toolName, @NonNull String argsJson) {
        return invokeTool("workflow_session", "wf_run", toolName, argsJson, () -> false);
    }

    @NonNull
    public ToolOutcome invokeTool(
            @NonNull String sessionId,
            @NonNull String runId,
            @NonNull String toolName,
            @NonNull String argsJson,
            @NonNull BooleanSupplier cancelled) {
        CompletableFuture<ToolCallOutput> future = new CompletableFuture<>();
        ToolPort.ExecutionContext ctx = new ToolPort.ExecutionContext(
                "wf_trace_" + UUID.randomUUID().toString().substring(0, 8),
                runId,
                sessionId,
                "workflow_engine",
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
            ToolCallOutput out = future.get(TOOL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            return out.outcome();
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
        Objects.requireNonNull(req, "req");
        SubAgentSpec spec = new SubAgentSpec(
                "wf_sub_" + req.targetAgentIdOrCapability(),
                req.targetAgentIdOrCapability(),
                "Workflow sub-agent delegation",
                null,
                true);
        try {
            SubAgentPort.SubAgentResult res = subAgentRunner.delegate(
                    "wf_parent_" + clock.nowMs(),
                    null,
                    spec,
                    req.prompt(),
                    req.inputs().isEmpty() ? null : req.inputs().toString())
                    .get(SUB_AGENT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            return new WorkflowExecutionContext.SubAgentInvocationResult(
                    res.isSuccess(),
                    res.summaryText(),
                    Map.of("childRunId", res.childRunId()),
                    res.error() != null ? res.error().detail() : null);
        } catch (Exception ex) {
            return new WorkflowExecutionContext.SubAgentInvocationResult(
                    false, "", Map.of(), ex.getMessage());
        }
    }
}
