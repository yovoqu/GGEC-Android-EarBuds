package com.yovo.biz_agent.api;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Map;

/**
 * 确定性工作流与人工审批恢复控制面（支持 Checkpoint 断点续跑）。
 */
public interface WorkflowApi {

    @NonNull
    String launch(@NonNull String agentId, @NonNull Map<String, Object> inputs);

    void resume(@NonNull String runId, @NonNull Map<String, Object> approvalDelta);

    void resolveToolApproval(@NonNull String approvalId, boolean approved, @Nullable String modifiedArgsJson);
}
