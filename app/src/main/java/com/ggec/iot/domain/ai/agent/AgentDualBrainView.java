package com.ggec.iot.domain.ai.agent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.List;
import java.util.Objects;

/**
 * System 2（慢脑深思 / 后台异步工具 / 工作流）并行状态领域视图（正交于快脑前景状态，供通话页/悬浮球/文本聊天共同展示）。
 */
public record AgentDualBrainView(
        @NonNull List<TaskItem> activeTasks,
        @NonNull List<InsightItem> pendingInsights) {

    public enum TaskPhase {
        QUEUED,
        RETRIEVING_MEMORY,
        REASONING,
        EXECUTING_TOOL,
        AWAITING_APPROVAL,
        SYNTHESIZING,
        AWAITING_DELIVERY,
        DELIVERED,
        COMPLETED,
        FAILED,
        CANCELLED;

        public boolean isActive() {
            return switch (this) {
                case QUEUED, RETRIEVING_MEMORY, REASONING, EXECUTING_TOOL,
                        AWAITING_APPROVAL, SYNTHESIZING, AWAITING_DELIVERY -> true;
                case DELIVERED, COMPLETED, FAILED, CANCELLED -> false;
            };
        }
    }

    public record TaskItem(
            @NonNull String taskId,
            @NonNull String goal,
            @NonNull TaskPhase phase,
            @Nullable String activeToolName,
            @Nullable String progressSummary,
            int stepCount,
            long updatedAtMs) {
        public TaskItem {
            Objects.requireNonNull(taskId, "taskId");
            Objects.requireNonNull(goal, "goal");
            Objects.requireNonNull(phase, "phase");
        }
    }

    public record InsightItem(
            @NonNull String insightId,
            @NonNull String source,
            @NonNull String summary,
            int urgency,
            long createdAtMs) {
        public InsightItem {
            Objects.requireNonNull(insightId, "insightId");
            Objects.requireNonNull(source, "source");
            Objects.requireNonNull(summary, "summary");
        }
    }

    public static final AgentDualBrainView EMPTY = new AgentDualBrainView(List.of(), List.of());

    public AgentDualBrainView {
        activeTasks = List.copyOf(Objects.requireNonNull(activeTasks, "activeTasks"));
        pendingInsights = List.copyOf(Objects.requireNonNull(pendingInsights, "pendingInsights"));
    }

    public boolean hasActiveTasks() {
        for (TaskItem t : activeTasks) {
            if (t.phase().isActive()) {
                return true;
            }
        }
        return false;
    }

    @Nullable
    public TaskItem primaryActiveTask() {
        for (TaskItem t : activeTasks) {
            if (t.phase().isActive()) {
                return t;
            }
        }
        return null;
    }

    @Nullable
    public InsightItem latestInsight() {
        return pendingInsights.isEmpty() ? null : pendingInsights.get(pendingInsights.size() - 1);
    }
}
