package com.ggec.iot.domain.ai.agent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 工具回合的封闭领域呈现契约（严格收敛为 2 种变体，拍照工具完全回归统一工具框架，严禁暴露原始 JSON）：
 * <ul>
 *   <li>{@link WorkflowSummary}：「默认」档位下将单轮或多轮连续工具调用（含拍照工具）收敛为单一简洁状态卡片，
 *       并按顺序聚合全部步骤产生的多模态媒体附件；</li>
 *   <li>{@link WorkflowStep}：「详细」档位下逐轮呈现具体调用的工具动作、状态、耗时与该步骤的多模态媒体附件。</li>
 * </ul>
 */
public sealed interface AgentToolPresentation
        permits AgentToolPresentation.WorkflowSummary,
                AgentToolPresentation.WorkflowStep {

    /** 默认档位下多轮连续工具调用汇总后的单一简洁状态契约。 */
    record WorkflowSummary(
            @NonNull AgentToolTraceView.Status status,
            int stepCount,
            int completedCount,
            int failedCount,
            long totalDurationMs,
            @Nullable AgentToolTraceView.Failure primaryFailure,
            @NonNull List<ToolMediaAttachment> mediaAttachments) implements AgentToolPresentation {

        public WorkflowSummary(
                @NonNull AgentToolTraceView.Status status,
                int stepCount,
                int completedCount,
                int failedCount,
                long totalDurationMs,
                @Nullable AgentToolTraceView.Failure primaryFailure) {
            this(status, stepCount, completedCount, failedCount, totalDurationMs, primaryFailure, List.of());
        }

        public WorkflowSummary {
            Objects.requireNonNull(status, "status");
            stepCount = Math.max(1, stepCount);
            completedCount = Math.max(0, completedCount);
            failedCount = Math.max(0, failedCount);
            totalDurationMs = Math.max(0L, totalDurationMs);
            mediaAttachments = mediaAttachments == null ? List.of() : List.copyOf(mediaAttachments);
        }

        public boolean isActive() {
            return status.isActive();
        }
    }

    /** 详细档位下单轮具象工具步骤契约（仅展示语义动作、来源、状态/耗时、本地化错误与关联媒体附件，严禁透传原始 JSON）。 */
    record WorkflowStep(@NonNull AgentToolTraceView trace) implements AgentToolPresentation {

        public WorkflowStep {
            Objects.requireNonNull(trace, "trace");
        }

        @NonNull
        @Override
        public List<ToolMediaAttachment> mediaAttachments() {
            return trace.mediaAttachments();
        }
    }

    @NonNull
    List<ToolMediaAttachment> mediaAttachments();

    default boolean hasRenderableMedia() {
        for (ToolMediaAttachment attachment : mediaAttachments()) {
            if (attachment.hasBytes()) {
                return true;
            }
        }
        return false;
    }

    /** 统一由工具轨迹构造单回合呈现契约（绝不因携带图片而丢弃轨迹，也绝不抹除历史已完成拍照步骤）。 */
    @Nullable
    static AgentToolPresentation from(@Nullable AgentToolTraceView trace) {
        return trace == null ? null : new WorkflowStep(trace);
    }

    /** 将一段连续的 {@link WorkflowStep} 轨迹收敛为默认档位的统一 {@link WorkflowSummary}（含全量媒体附件聚合）。 */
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
        List<ToolMediaAttachment> aggregatedMedia = new ArrayList<>();

        for (AgentToolTraceView trace : traces) {
            AgentToolTraceView.Status s = trace.status();
            totalDurationMs += trace.metrics().durationMs();
            if (!trace.mediaAttachments().isEmpty()) {
                aggregatedMedia.addAll(trace.mediaAttachments());
            }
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
                aggregatedStatus == AgentToolTraceView.Status.FAILED ? latestFailure : null,
                aggregatedMedia);
    }
}
