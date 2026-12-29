package com.yovo.biz_agent.model.cognition;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.List;
import java.util.Objects;

/**
 * 大小脑（System 1 Talker ↔ System 2 Reasoner）共享工作信念板的不可变只读快照。
 */
public record WorkingBeliefSnapshot(
        long version,
        @NonNull List<ActiveTaskBrief> runningTasks,
        @NonNull List<InsightItem> pendingInsights,
        @NonNull List<String> recentPerceptionNotes,
        long updatedAtMs) {

    public record ActiveTaskBrief(
            @NonNull String taskId,
            @Nullable String sessionId,
            @NonNull String goal,
            @NonNull SlowBrainTaskStatus status,
            @Nullable String activeToolName,
            @Nullable String progressSummary,
            int stepCount,
            long startedAtMs,
            long updatedAtMs) {

        public ActiveTaskBrief {
            Objects.requireNonNull(taskId, "taskId");
            Objects.requireNonNull(goal, "goal");
            Objects.requireNonNull(status, "status");
            stepCount = Math.max(0, stepCount);
        }

        public ActiveTaskBrief(
                @NonNull String taskId,
                @NonNull String goal,
                @NonNull SlowBrainTaskStatus status,
                long updatedAtMs) {
            this(taskId, null, goal, status, null, null, 0, updatedAtMs, updatedAtMs);
        }

        public boolean isActive() {
            return status.isActive();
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

    public static final WorkingBeliefSnapshot EMPTY =
            new WorkingBeliefSnapshot(0L, List.of(), List.of(), List.of(), 0L);

    public WorkingBeliefSnapshot {
        runningTasks = List.copyOf(Objects.requireNonNull(runningTasks, "runningTasks"));
        pendingInsights = List.copyOf(Objects.requireNonNull(pendingInsights, "pendingInsights"));
        recentPerceptionNotes = List.copyOf(Objects.requireNonNull(recentPerceptionNotes, "recentPerceptionNotes"));
    }

    public boolean isEmpty() {
        return runningTasks.isEmpty() && pendingInsights.isEmpty() && recentPerceptionNotes.isEmpty();
    }

    public boolean hasActiveTasks() {
        for (ActiveTaskBrief task : runningTasks) {
            if (task.isActive()) {
                return true;
            }
        }
        return false;
    }
}
