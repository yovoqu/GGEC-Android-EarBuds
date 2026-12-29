package com.yovo.biz_agent.internal.kernel.workflow;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.WorkflowPort;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.workflow.WorkflowInterrupt;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 一等 {@code interrupt()} 与治理面 {@link PendingApproval} 的双向桥接器。
 */
public final class WorkflowInterruptBridge {

    private static final String TAG = "WorkflowInterruptBridge";

    private final TypedJsonCheckpointCodec codec;
    @Nullable
    private final WorkflowPort.ApprovalPublisher approvalPublisher;
    private final AgentLogger logger;

    public WorkflowInterruptBridge(
            @NonNull TypedJsonCheckpointCodec codec,
            @Nullable WorkflowPort.ApprovalPublisher approvalPublisher,
            @NonNull AgentLogger logger) {
        this.codec = Objects.requireNonNull(codec, "codec");
        this.approvalPublisher = approvalPublisher;
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    @NonNull
    public WorkflowInterrupt createInterrupt(
            @NonNull String nodeId,
            @NonNull String prompt,
            @Nullable String inputSchemaJson,
            long nowMs) {
        String interruptId = "wfi_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        return new WorkflowInterrupt(interruptId, nodeId, prompt, inputSchemaJson, nowMs);
    }

    @NonNull
    public PendingApproval toPendingApproval(
            @NonNull String runId,
            @NonNull String graphId,
            int superstep,
            @NonNull WorkflowInterrupt interrupt) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("runId", runId);
        args.put("graphId", graphId);
        args.put("superstep", superstep);
        args.put("nodeId", interrupt.nodeId());
        args.put("prompt", interrupt.prompt());
        args.put("inputSchemaJson", interrupt.inputSchemaJson());

        return new PendingApproval(
                interrupt.interruptId(),
                runId,
                runId,
                graphId,
                interrupt.nodeId() + "@step-" + superstep,
                "workflow.interrupt." + interrupt.nodeId(),
                codec.encodeValue(args),
                ToolRiskTier.TIER_2_CONSEQUENTIAL_HITL,
                interrupt.createdAtMs());
    }

    public void publishApproval(
            @NonNull String runId,
            @NonNull String graphId,
            int superstep,
            @NonNull WorkflowInterrupt interrupt) {
        if (approvalPublisher == null) {
            return;
        }
        PendingApproval approval = toPendingApproval(runId, graphId, superstep, interrupt);
        try {
            approvalPublisher.publish(approval);
        } catch (RuntimeException ex) {
            logger.e(TAG, "ApprovalPublisher failed for interruptId=" + interrupt.interruptId(), ex);
        }
    }
}
