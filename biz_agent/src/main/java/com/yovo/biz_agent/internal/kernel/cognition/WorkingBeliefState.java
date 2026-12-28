package com.yovo.biz_agent.internal.kernel.cognition;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.kernel.memory.WorkingBeliefSnapshotStore;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.model.cognition.WorkingBeliefSnapshot;

import java.io.File;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 线程安全的大小脑共享信念板（L0 工作记忆 / DeepMind Talker-Reasoner Shared Belief State 模式）：
 * System 1（实时流）与 System 2（深思考/后台任务/Sleep-Time 记忆整理）通过此结构化黑板异步同步，
 * 支持可选的原子文件快照持久化（{@link WorkingBeliefSnapshotStore}），进程重启可无损恢复当前任务与洞见。
 */
public final class WorkingBeliefState {

    private static final int MAX_TASKS = 8;
    private static final int MAX_INSIGHTS = 6;
    private static final int MAX_PERCEPTION_NOTES = 5;

    private final AgentClock clock;
    @Nullable
    private final WorkingBeliefSnapshotStore snapshotStore;
    private long version;
    private long updatedAtMs;
    private final Map<String, WorkingBeliefSnapshot.ActiveTaskBrief> tasks = new LinkedHashMap<>();
    private final Map<String, WorkingBeliefSnapshot.InsightItem> insights = new LinkedHashMap<>();
    private final Deque<String> perceptionNotes = new ArrayDeque<>(MAX_PERCEPTION_NOTES);

    /** 默认无参构造器（纯内存模式，兼容无外部依赖场景）。 */
    public WorkingBeliefState() {
        this(System::currentTimeMillis, null);
    }

    /** 仅注入时钟的纯内存构造器（兼容既有调用方）。 */
    public WorkingBeliefState(@NonNull AgentClock clock) {
        this(clock, null);
    }

    /** 支持原子文件快照持久化与启动自动恢复的构造器。 */
    public WorkingBeliefState(
            @NonNull AgentClock clock,
            @Nullable WorkingBeliefSnapshotStore snapshotStore) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.snapshotStore = snapshotStore;
        if (this.snapshotStore != null) {
            restoreFromStore();
        }
    }

    /** 便捷文件持久化构造器。 */
    public WorkingBeliefState(
            @NonNull AgentClock clock,
            @NonNull File snapshotFile,
            @NonNull AgentLogger logger) {
        this(clock, new WorkingBeliefSnapshotStore(snapshotFile, logger));
    }

    public synchronized boolean restoreFromStore() {
        if (snapshotStore == null) {
            return false;
        }
        WorkingBeliefSnapshot loaded = snapshotStore.loadOrNull(clock.nowMs());
        if (loaded == null) {
            return false;
        }
        tasks.clear();
        for (WorkingBeliefSnapshot.ActiveTaskBrief t : loaded.runningTasks()) {
            tasks.put(t.taskId(), t);
            if (tasks.size() >= MAX_TASKS) {
                break;
            }
        }
        insights.clear();
        for (WorkingBeliefSnapshot.InsightItem item : loaded.pendingInsights()) {
            insights.put(item.insightId(), item);
            if (insights.size() >= MAX_INSIGHTS) {
                break;
            }
        }
        perceptionNotes.clear();
        for (String note : loaded.recentPerceptionNotes()) {
            if (perceptionNotes.size() >= MAX_PERCEPTION_NOTES) {
                perceptionNotes.pollFirst();
            }
            perceptionNotes.addLast(note);
        }
        this.version = loaded.version();
        this.updatedAtMs = loaded.updatedAtMs();
        return true;
    }

    public synchronized void persistSnapshot() {
        if (snapshotStore != null) {
            snapshotStore.save(snapshot());
        }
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
        touchAndPersist(now);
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
        touchAndPersist(now);
    }

    public synchronized void consumeInsight(@NonNull String insightId) {
        if (insights.remove(insightId) != null) {
            touchAndPersist(clock.nowMs());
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
        touchAndPersist(clock.nowMs());
    }

    public synchronized void clear() {
        tasks.clear();
        insights.clear();
        perceptionNotes.clear();
        touchAndPersist(clock.nowMs());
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

    private void touchAndPersist(long now) {
        version++;
        updatedAtMs = now;
        if (snapshotStore != null) {
            snapshotStore.save(snapshot());
        }
    }

    @NonNull
    private static String clip(@NonNull String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 3) + "...";
    }
}
