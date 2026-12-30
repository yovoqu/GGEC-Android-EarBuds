package com.yovo.biz_agent.internal.kernel.telemetry;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.internal.port.AgentEventBus;
import com.yovo.biz_agent.internal.port.AgentFaultEvent;
import com.yovo.biz_agent.internal.port.AgentFaultPort;
import com.yovo.biz_agent.model.policy.PolicyAuditRecord;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.telemetry.EventEnvelope;
import com.yovo.biz_agent.model.telemetry.TopicId;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.workflow.WorkflowNodeState;
import com.yovo.biz_agent.model.workflow.WorkflowRunEvent;
import com.yovo.biz_agent.model.workflow.WorkflowRunState;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * 遥测与故障总线桥接器（纯 Java 21）：
 * <ul>
 *   <li>订阅 {@link AgentEventBus} 全平台核心主题（Session / Agent / Tool / Memory / Stream / System / Workflow）；</li>
 *   <li>将结构化事件转换为 {@link AgentTracer} Span，使 {@code GovernanceApi.recentTraces()} 持续输出可观测链路；</li>
 *   <li>将故障/拒绝/失败事件路由至 {@link AgentFaultPort#report}，将正常生命周期事件记为轻量 {@link AgentFaultPort#breadcrumb}。</li>
 * </ul>
 */
public final class TelemetryAndFaultBridge implements AutoCloseable {

    private static final TopicId WORKFLOW_TOPIC = new TopicId("topic.workflow", "lifecycle");

    private final AgentTracer tracer;
    private final AgentFaultPort faultPort;
    private final List<AgentSubscription> subscriptions = new ArrayList<>();

    public TelemetryAndFaultBridge(
            @NonNull AgentEventBus eventBus,
            @NonNull AgentTracer tracer,
            @NonNull AgentFaultPort faultPort) {
        Objects.requireNonNull(eventBus, "eventBus");
        this.tracer = Objects.requireNonNull(tracer, "tracer");
        this.faultPort = Objects.requireNonNull(faultPort, "faultPort");

        List<TopicId> topics = List.of(
                TopicId.SESSION,
                TopicId.AGENT,
                TopicId.TOOL,
                TopicId.MEMORY,
                TopicId.STREAM,
                TopicId.SYSTEM,
                WORKFLOW_TOPIC);
        for (TopicId topic : topics) {
            subscriptions.add(eventBus.subscribe(topic, this::onEvent));
        }
    }

    private void onEvent(@NonNull EventEnvelope<?> envelope) {
        Object payload = envelope.payload();
        String traceId = envelope.traceId().isBlank() ? tracer.newTraceId() : envelope.traceId();
        Map<String, String> attrs = new LinkedHashMap<>();
        attrs.put("topic", envelope.topic().key());
        if (envelope.sessionId() != null) {
            attrs.put("session_id", envelope.sessionId());
        }
        if (envelope.sourceAgentId() != null) {
            attrs.put("agent_id", envelope.sourceAgentId());
        }

        if (payload instanceof AgentFaultEvent fault) {
            attrs.put("fault_code", fault.code());
            attrs.put("fault_domain", fault.domain().name());
            attrs.put("severity", fault.severity().name());
            attrs.put("source", fault.source());
            AgentTracer.SpanHandle span = tracer.startSpan(
                    traceId, null, "fault." + fault.domain().name().toLowerCase(Locale.ROOT), attrs);
            span.endError(fault.code());
            faultPort.report(
                    fault.severity(),
                    fault.domain(),
                    fault.code(),
                    fault.source(),
                    fault.message(),
                    fault.retryable(),
                    traceId,
                    envelope.sessionId(),
                    fault.cause());
            return;
        }

        if (payload instanceof AgentError error) {
            AgentFaultPort.Domain domain = mapTopicToDomain(envelope.topic());
            attrs.put("error_kind", error.kind().name());
            attrs.put("error_code", error.code());
            AgentTracer.SpanHandle span = tracer.startSpan(
                    traceId, null, "error." + envelope.topic().name(), attrs);
            span.endError(error.kind().name());
            faultPort.report(
                    error.retryable() ? AgentFaultPort.Severity.WARN : AgentFaultPort.Severity.ERROR,
                    domain,
                    error.code(),
                    envelope.sourceAgentId() != null ? envelope.sourceAgentId() : envelope.topic().key(),
                    error.detail() != null ? error.detail() : error.kind().name(),
                    error.retryable(),
                    traceId,
                    envelope.sessionId(),
                    null);
            return;
        }

        if (payload instanceof WorkflowRunEvent wfEvent) {
            handleWorkflowEvent(traceId, envelope, wfEvent, attrs);
            return;
        }

        if (payload instanceof PolicyAuditRecord audit) {
            attrs.put("policy_phase", audit.phase().name());
            attrs.put("verdict", audit.verdictKind());
            AgentTracer.SpanHandle span = tracer.startSpan(traceId, null, "policy.audit", attrs);
            if ("DENY".equalsIgnoreCase(audit.verdictKind())) {
                String ruleCode = audit.ruleId() != null && !audit.ruleId().isBlank()
                        ? audit.ruleId() : "POLICY_DENIED";
                span.endError(ruleCode);
                faultPort.report(
                        AgentFaultPort.Severity.WARN,
                        AgentFaultPort.Domain.AGENT,
                        ruleCode,
                        "PolicyEngine",
                        audit.detail() != null ? audit.detail() : audit.subject(),
                        false,
                        traceId,
                        envelope.sessionId(),
                        null);
            } else {
                span.endOk();
                faultPort.breadcrumb(
                        AgentFaultPort.Domain.AGENT,
                        "policy",
                        audit.phase().name() + ":" + audit.verdictKind());
            }
            return;
        }

        if (payload instanceof PendingApproval approval) {
            attrs.put("approval_id", approval.approvalId());
            attrs.put("tool_name", approval.toolName());
            AgentTracer.SpanHandle span = tracer.startSpan(traceId, null, "hitl.approval_requested", attrs);
            span.endOk();
            faultPort.breadcrumb(
                    AgentFaultPort.Domain.TOOL,
                    "hitl",
                    "PendingApproval tool=" + approval.toolName() + " id=" + approval.approvalId());
            return;
        }

        String summary = String.valueOf(payload);
        attrs.put("event", summary.length() > 120 ? summary.substring(0, 120) : summary);
        AgentTracer.SpanHandle span = tracer.startSpan(traceId, null, "event." + envelope.topic().key(), attrs);
        span.endOk();
        faultPort.breadcrumb(mapTopicToDomain(envelope.topic()), envelope.topic().name(), summary);
    }

    private void handleWorkflowEvent(
            @NonNull String traceId,
            @NonNull EventEnvelope<?> envelope,
            @NonNull WorkflowRunEvent wfEvent,
            @NonNull Map<String, String> attrs) {
        attrs.put("graph_id", wfEvent.graphId());
        attrs.put("run_id", wfEvent.runId());
        attrs.put("event_type", wfEvent.getClass().getSimpleName());
        AgentTracer.SpanHandle span = tracer.startSpan(
                traceId, null, "workflow." + wfEvent.getClass().getSimpleName(), attrs);
        if (wfEvent instanceof WorkflowRunEvent.RunFinished finished
                && (finished.finalState() == WorkflowRunState.FAILED
                || finished.finalState() == WorkflowRunState.COMPENSATED)) {
            String errCode = "WORKFLOW_" + finished.finalState().name();
            span.endError(errCode);
            faultPort.report(
                    AgentFaultPort.Severity.ERROR,
                    AgentFaultPort.Domain.WORKFLOW,
                    errCode,
                    wfEvent.graphId(),
                    finished.errorMessage() != null ? finished.errorMessage() : finished.finalState().name(),
                    false,
                    traceId,
                    envelope.sessionId(),
                    null);
        } else if (wfEvent instanceof WorkflowRunEvent.NodeStateChanged nodeChanged
                && nodeChanged.newState() == WorkflowNodeState.FAILED) {
            span.endError("WORKFLOW_NODE_FAILED");
            faultPort.report(
                    AgentFaultPort.Severity.WARN,
                    AgentFaultPort.Domain.WORKFLOW,
                    "WORKFLOW_NODE_FAILED",
                    wfEvent.graphId() + "/" + nodeChanged.nodeId(),
                    nodeChanged.detail() != null ? nodeChanged.detail() : "Node execution failed",
                    nodeChanged.attempt() > 0,
                    traceId,
                    envelope.sessionId(),
                    null);
        } else {
            span.endOk();
            faultPort.breadcrumb(
                    AgentFaultPort.Domain.WORKFLOW,
                    wfEvent.graphId(),
                    wfEvent.getClass().getSimpleName() + " runId=" + wfEvent.runId());
        }
    }

    @NonNull
    private static AgentFaultPort.Domain mapTopicToDomain(@NonNull TopicId topic) {
        String key = topic.key();
        if (TopicId.TOOL.key().equals(key)) {
            return AgentFaultPort.Domain.TOOL;
        }
        if (TopicId.MEMORY.key().equals(key)) {
            return AgentFaultPort.Domain.MEMORY;
        }
        if (TopicId.STREAM.key().equals(key)) {
            return AgentFaultPort.Domain.REALTIME;
        }
        if (TopicId.SYSTEM.key().equals(key)) {
            return AgentFaultPort.Domain.SYSTEM;
        }
        if (WORKFLOW_TOPIC.key().equals(key)) {
            return AgentFaultPort.Domain.WORKFLOW;
        }
        return AgentFaultPort.Domain.AGENT;
    }

    @Override
    public void close() {
        for (AgentSubscription sub : subscriptions) {
            sub.cancel();
        }
        subscriptions.clear();
    }
}
