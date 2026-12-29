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

    /** 请求在下一个安全边界暂停指定 Run 并落盘检查点。 */
    default boolean pauseRun(@NonNull String runId, @Nullable String reason) {
        return false;
    }

    /** 恢复指定暂停态 Run，并可选附加恢复提示备注。 */
    default boolean resumeRun(@NonNull String runId, @Nullable String resumeNote) {
        return false;
    }

    /** 向指定活跃 Run 注入运行中纠偏指令（STEER）。 */
    default boolean steerRun(@NonNull String runId, @NonNull String instruction) {
        return false;
    }

    @NonNull
    List<RunHandle> listActiveRuns();

    /** 提交指定 Run 下挂起的 HITL 工具审批裁决（支持人工批准、拒绝或参数修订）。 */
    default boolean resolveApproval(@NonNull String runId, @NonNull ApprovalResolution resolution) {
        return false;
    }
}
