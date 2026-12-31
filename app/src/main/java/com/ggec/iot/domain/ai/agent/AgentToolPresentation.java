package com.ggec.iot.domain.ai.agent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * 工具回合的封闭领域呈现契约（由领域/映射边界一次性决策收敛，UI 层只做穷举式声明渲染，严禁暴露原始 JSON）：
 * <ul>
 *   <li>{@link MediaCapture}：拍照类工具成功回传照片，会话中仅以简洁图片消息呈现；</li>
 *   <li>{@link WorkflowSummary}：「默认」档位下将单轮或多轮连续工具调用收敛为单一简洁状态提示（如“工具调用中…”）；</li>
 *   <li>{@link WorkflowStep}：「详细」档位下逐轮呈现具体调用的工具动作与状态（原始 JSON 参数与结果默认封装不对外暴露）。</li>
 * </ul>
 */
public sealed interface AgentToolPresentation
        permits AgentToolPresentation.MediaCapture,
                AgentToolPresentation.WorkflowSummary,
                AgentToolPresentation.WorkflowStep {

    /** 拍照类工具成功回传的纯图片消息契约。 */
    record MediaCapture(
            @NonNull byte[] imageBytes,
            @NonNull String mimeType) implements AgentToolPresentation {

        public MediaCapture {
            Objects.requireNonNull(imageBytes, "imageBytes");
            if (imageBytes.length == 0) {
                throw new IllegalArgumentException("imageBytes must not be empty");
            }
            imageBytes = imageBytes.clone();
            mimeType = mimeType == null || mimeType.isBlank() ? "image/jpeg" : mimeType.trim();
        }

        @Override
        public byte[] imageBytes() {
            return imageBytes.clone();
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof MediaCapture other)) {
                return false;
            }
            return Arrays.equals(imageBytes, other.imageBytes)
                    && mimeType.equals(other.mimeType);
        }

        @Override
        public int hashCode() {
            int result = mimeType.hashCode();
            result = 31 * result + Arrays.hashCode(imageBytes);
            return result;
        }
    }

    /** 默认档位下多轮连续工具调用汇总后的单一简洁状态契约。 */
    record WorkflowSummary(
            @NonNull AgentToolTraceView.Status status,
            int stepCount,
            int completedCount,
            int failedCount,
            long totalDurationMs,
            @Nullable AgentToolTraceView.Failure primaryFailure) implements AgentToolPresentation {

        public WorkflowSummary {
            Objects.requireNonNull(status, "status");
            stepCount = Math.max(1, stepCount);
            completedCount = Math.max(0, completedCount);
            failedCount = Math.max(0, failedCount);
            totalDurationMs = Math.max(0L, totalDurationMs);
        }

        public boolean isActive() {
            return status.isActive();
        }
    }

    /** 详细档位下单轮具象工具步骤契约（仅展示语义动作、来源、状态/耗时与本地化错误，严禁透传原始 JSON）。 */
    record WorkflowStep(@NonNull AgentToolTraceView trace) implements AgentToolPresentation {

        public WorkflowStep {
            Objects.requireNonNull(trace, "trace");
        }
    }

    /** 统一由领域数据构造唯一合法的单回合呈现契约（无有效载荷或缺失图片的历史拍照终态返回 {@code null} 以过滤噪声）。 */
    @Nullable
    static AgentToolPresentation from(@Nullable AgentToolTraceView trace,
                                      @Nullable byte[] imageBytes,
                                      @Nullable String imageMimeType) {
        if (imageBytes != null && imageBytes.length > 0) {
            return new MediaCapture(imageBytes, imageMimeType != null ? imageMimeType : "image/jpeg");
        }
        if (trace == null) {
            return null;
        }
        if (trace.isMediaPerception() && trace.status() == AgentToolTraceView.Status.COMPLETED) {
            return null;
        }
        return new WorkflowStep(trace);
    }

    /** 将一段连续的 {@link WorkflowStep} 轨迹收敛为默认档位的统一 {@link WorkflowSummary}。 */
    @NonNull
    static WorkflowSummary summarize(@NonNull List<AgentToolTraceView> traces) {
        Objects.requireNonNull(traces, "traces");
        if (traces.isEmpty()) {
            throw new IllegalArgumentException("traces must not be empty");
        }
        int completedCount = 0;
        int failedCount = 0;
        int cancelledCount = 0;
        int backgroundCount = 0;
        boolean hasAwaitingApproval = false;
        boolean hasActive = false;
        long totalDurationMs = 0L;
        AgentToolTraceView.Failure latestFailure = null;

        for (AgentToolTraceView trace : traces) {
            AgentToolTraceView.Status s = trace.status();
            totalDurationMs += trace.metrics().durationMs();
            if (s == AgentToolTraceView.Status.AWAITING_APPROVAL) {
                hasAwaitingApproval = true;
                hasActive = true;
            } else if (s.isActive()) {
                hasActive = true;
            } else if (s == AgentToolTraceView.Status.DISPATCHED_BACKGROUND) {
                backgroundCount++;
            } else if (s == AgentToolTraceView.Status.FAILED) {
                failedCount++;
                latestFailure = trace.failure() != null
                        ? trace.failure()
                        : new AgentToolTraceView.Failure(AgentToolTraceView.FailureKind.EXECUTION_FAILED, null);
            } else if (s == AgentToolTraceView.Status.CANCELLED) {
                cancelledCount++;
            } else if (s == AgentToolTraceView.Status.COMPLETED) {
                completedCount++;
            }
        }

        AgentToolTraceView.Status aggregatedStatus;
        if (hasAwaitingApproval) {
            aggregatedStatus = AgentToolTraceView.Status.AWAITING_APPROVAL;
        } else if (hasActive) {
            aggregatedStatus = AgentToolTraceView.Status.EXECUTING;
        } else if (backgroundCount > 0) {
            aggregatedStatus = AgentToolTraceView.Status.DISPATCHED_BACKGROUND;
        } else if (failedCount > 0) {
            aggregatedStatus = AgentToolTraceView.Status.FAILED;
        } else if (cancelledCount == traces.size()) {
            aggregatedStatus = AgentToolTraceView.Status.CANCELLED;
        } else {
            aggregatedStatus = AgentToolTraceView.Status.COMPLETED;
        }

        return new WorkflowSummary(
                aggregatedStatus,
                traces.size(),
                completedCount,
                failedCount,
                totalDurationMs,
                aggregatedStatus == AgentToolTraceView.Status.FAILED ? latestFailure : null);
    }
}
