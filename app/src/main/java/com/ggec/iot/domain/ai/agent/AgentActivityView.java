package com.ggec.iot.domain.ai.agent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.List;
import java.util.Objects;

/**
 * 会话级细粒度过程活动快照（纯领域只读视图，统一覆盖媒体上传、思考推理、结构化工具与 HITL 审批）。
 */
public record AgentActivityView(
        @NonNull AgentActivityStage stage,
        @NonNull List<AgentActiveToolView> activeTools,
        boolean mediaUploading,
        @Nullable String liveReasoningText,
        @Nullable String detail,
        @Nullable AgentPendingApproval pendingApproval) {

    public static final AgentActivityView IDLE = new AgentActivityView(
            AgentActivityStage.IDLE, List.of(), false, null, null, null);

    public AgentActivityView {
        Objects.requireNonNull(stage, "stage");
        activeTools = List.copyOf(Objects.requireNonNull(activeTools, "activeTools"));
    }

    @Nullable
    public AgentActiveToolView primaryTool() {
        return activeTools.isEmpty() ? null : activeTools.get(0);
    }

    @Nullable
    public String primaryToolName() {
        AgentActiveToolView tool = primaryTool();
        return tool != null ? tool.toolName() : null;
    }
}
