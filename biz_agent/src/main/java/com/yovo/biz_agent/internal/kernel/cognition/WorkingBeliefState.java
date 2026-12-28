package com.yovo.biz_agent.internal.kernel.cognition;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.model.cognition.WorkingBeliefSnapshot;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 线程安全的大小脑共享信念板（DeepMind Talker-Reasoner Shared Belief State 模式）：
 * System 1（实时流）与 System 2（深思考/后台任务/Sleep-Time 记忆整理）通过此结构化黑板异步同步，
 * 严禁互相锁死等待，严格限制条目数以控制 Prompt 注入预算。
 */
public final class WorkingBeliefState {

    private static final int MAX_TASKS = 8;
    private static final int MAX_INSIGHTS = 6;
    private static final int MAX_PERCEPTION_NOTES = 5;

    private final AgentClock clock;
    private long version;
    private long updatedAtMs;
    private final Map<String, WorkingBeliefSnapshot.ActiveTaskBrief> tasks = new LinkedHashMap<>();
    private final Map<String, WorkingBeliefSnapshot.InsightItem> insights = new LinkedHashMap<>();
    private final Deque<String> perceptionNotes = new ArrayDeque<>(MAX_PERCEPTION_NOTES);

    public WorkingBeliefState(@NonNull AgentClock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public synchronized void upsertTask(
            @NonNull String taskId,
            @NonNull String goal,
            @NonNull String status) {
        long now = clock.nowMs();
        tasks.put(taskId, new WorkingBeliefSnapshot.ActiveTaskBrief(taskId, clip(goal, 140), status, now));
        while (tasks.size() > MAX_TASKS) {
            String oldest = tasks.keySet().iterator().next();
            tasks.remove(oldest);
        }
        touch(now);
    }

    public synchronized void addInsight(
            @NonNull String insightId,
            @NonNull String source,
            @NonNull String summary,
            int urgency) {
        if (summary.isBlank()) {
            return;
        }
        long now = clock.nowMs();
        insights.put(insightId, new WorkingBeliefSnapshot.InsightItem(
                insightId, source, clip(summary.trim(), 240), urgency, now));
        while (insights.size() > MAX_INSIGHTS) {
            String oldest = insights.keySet().iterator().next();
            insights.remove(oldest);
        }
        touch(now);
    }

    public synchronized void consumeInsight(@NonNull String insightId) {
        if (insights.remove(insightId) != null) {
            touch(clock.nowMs());
        }
    }

    public synchronized void recordPerceptionNote(@NonNull String note) {
        if (note.isBlank()) {
            return;
        }
        String clipped = clip(note.trim(), 160);
        if (perceptionNotes.size() >= MAX_PERCEPTION_NOTES) {
            perceptionNotes.pollFirst();
        }
        perceptionNotes.addLast(clipped);
        touch(clock.nowMs());
    }

    public synchronized void clear() {
        tasks.clear();
        insights.clear();
        perceptionNotes.clear();
        touch(clock.nowMs());
    }

    @NonNull
    public synchronized WorkingBeliefSnapshot snapshot() {
        return new WorkingBeliefSnapshot(
                version,
                new ArrayList<>(tasks.values()),
                new ArrayList<>(insights.values()),
                new ArrayList<>(perceptionNotes),
                updatedAtMs);
    }

    @NonNull
    public static String renderCompactSection(@NonNull WorkingBeliefSnapshot snap) {
        if (snap.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(256);
        if (!snap.runningTasks().isEmpty()) {
            sb.append("Active background tasks:");
            for (WorkingBeliefSnapshot.ActiveTaskBrief t : snap.runningTasks()) {
                sb.append("\n- [").append(t.status()).append("] ").append(t.goal());
            }
        }
        if (!snap.pendingInsights().isEmpty()) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append("Pending insights from System 2:");
            for (WorkingBeliefSnapshot.InsightItem item : snap.pendingInsights()) {
                sb.append("\n- (").append(item.source()).append(") ").append(item.summary());
            }
        }
        if (!snap.recentPerceptionNotes().isEmpty()) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append("Recent perception state:");
            for (String note : snap.recentPerceptionNotes()) {
                sb.append("\n- ").append(note);
            }
        }
        return sb.toString();
    }

    private void touch(long now) {
        version++;
        updatedAtMs = now;
    }

    @NonNull
    private static String clip(@NonNull String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 3) + "...";
    }
}
