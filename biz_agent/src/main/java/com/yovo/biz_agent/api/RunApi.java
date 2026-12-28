package com.yovo.biz_agent.api;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.run.RunHandle;
import com.yovo.biz_agent.model.run.RunRequest;
import com.yovo.biz_agent.model.tool.ApprovalResolution;

import java.util.List;

/**
 * 统一 Agent 任务提交、观测与取消控制面。
 */
public interface RunApi {

    @NonNull
    RunHandle submitRun(@NonNull RunRequest request);

    @Nullable
    RunHandle getRunHandle(@NonNull String runId);

    boolean cancelRun(@NonNull String runId, @Nullable String reason);

    @NonNull
    List<RunHandle> listActiveRuns();

    /** 提交指定 Run 下挂起的 HITL 工具审批裁决（支持人工批准、拒绝或参数修订）。 */
    default boolean resolveApproval(@NonNull String runId, @NonNull ApprovalResolution resolution) {
        return false;
    }
}
