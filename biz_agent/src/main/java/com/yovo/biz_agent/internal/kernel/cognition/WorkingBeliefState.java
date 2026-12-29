package com.yovo.biz_agent.internal.kernel.cognition;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.kernel.memory.WorkingBeliefSnapshotStore;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.model.cognition.SlowBrainTaskStatus;
import com.yovo.biz_agent.model.cognition.WorkingBeliefSnapshot;

import java.io.File;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 线程安全的大小脑共享信念板（L0 工作记忆 / DeepMind Talker-Reasoner Shared Belief State 模式）：
 * System 1（实时流）与 System 2（深思考/后台任务/Sleep-Time 记忆整理）通过此结构化黑板异步同步，
 * 支持可选的异步防抖文件快照持久化（在后台线程写入，绝不阻塞锁或 Actor 主线程）。
 */
public final class WorkingBeliefState implements AutoCloseable {

    private static final int MAX_TASKS = 8;
    private static final int MAX_INSIGHTS = 6;
    private static final int MAX_PERCEPTION_NOTES = 5;
    private static final long DEFAULT_PERSIST_DEBOUNCE_MS = 250L;

    private final AgentClock clock;
    @Nullable
    private final WorkingBeliefSnapshotStore snapshotStore;
    @Nullable
    private final Executor persistExecutor;
    @Nullable
    private final ScheduledExecutorService debounceScheduler;
    private final long debounceMs;
    private final AtomicBoolean dirty = new AtomicBoolean(false);
    private final Object persistLock = new Object();
    @Nullable
    private volatile Runnable changeListener;
    @Nullable
    private ScheduledFuture<?> scheduledFlush;
    private long version;
    private long updatedAtMs;
    private final Map<String, WorkingBeliefSnapshot.ActiveTaskBrief> tasks = new LinkedHashMap<>();
    private final Map<String, WorkingBeliefSnapshot.InsightItem> insights = new LinkedHashMap<>();
    private final Deque<String> perceptionNotes = new ArrayDeque<>(MAX_PERCEPTION_NOTES);

    /** 默认无参构造器（纯内存模式，兼容无外部依赖场景）。 */
    public WorkingBeliefState() {
        this(System::currentTimeMillis, null, null, null, DEFAULT_PERSIST_DEBOUNCE_MS);
    }

    /** 仅注入时钟的纯内存构造器（兼容既有调用方）。 */
    public WorkingBeliefState(@NonNull AgentClock clock) {
        this(clock, null, null, null, DEFAULT_PERSIST_DEBOUNCE_MS);
    }

    /** 支持原子文件快照持久化与启动自动恢复的构造器（无后台执行器时同步持久化）。 */
    public WorkingBeliefState(
            @NonNull AgentClock clock,
            @Nullable WorkingBeliefSnapshotStore snapshotStore) {
        this(clock, snapshotStore, null, null, DEFAULT_PERSIST_DEBOUNCE_MS);
    }

    /** 便捷文件持久化构造器（兼容同步持久化单测场景）。 */
    public WorkingBeliefState(
            @NonNull AgentClock clock,
            @NonNull File snapshotFile,
            @NonNull AgentLogger logger) {
        this(clock, new WorkingBeliefSnapshotStore(snapshotFile, logger), null, null, DEFAULT_PERSIST_DEBOUNCE_MS);
    }

    /** 生产推荐构造器：将快照落盘卸载到后台线程池并启用防抖合并，关机时调用 {@link #flush()} 落盘。 */
    public WorkingBeliefState(
            @NonNull AgentClock clock,
            @NonNull File snapshotFile,
            @NonNull AgentLogger logger,
            @NonNull Executor persistExecutor,
            @Nullable ScheduledExecutorService debounceScheduler) {
        this(clock, new WorkingBeliefSnapshotStore(snapshotFile, logger),
                persistExecutor, debounceScheduler, DEFAULT_PERSIST_DEBOUNCE_MS);
    }

    public WorkingBeliefState(
            @NonNull AgentClock clock,
            @Nullable WorkingBeliefSnapshotStore snapshotStore,
            @Nullable Executor persistExecutor,
            @Nullable ScheduledExecutorService debounceScheduler,
            long debounceMs) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.snapshotStore = snapshotStore;
        this.persistExecutor = persistExecutor;
        this.debounceScheduler = debounceScheduler;
        this.debounceMs = Math.max(0L, debounceMs);
        if (this.snapshotStore != null) {
            restoreFromStore();
        }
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

    public void persistSnapshot() {
        flush();
    }

    /** 立即刷新任何待写入的信念板快照（关机前调用确保零丢失）。 */
    public void flush() {
        if (snapshotStore == null) {
            return;
        }
        synchronized (persistLock) {
            if (scheduledFlush != null) {
                scheduledFlush.cancel(false);
                scheduledFlush = null;
            }
        }
        WorkingBeliefSnapshot toWrite = snapshot();
        dirty.set(false);
        snapshotStore.save(toWrite);
    }

    @Override
    public void close() {
        flush();
    }

    /** 注册信念板变更通知回调（用于向 RuntimeSnapshot 实时发布 System 2 阶段推进）。 */
    public void setChangeListener(@Nullable Runnable listener) {
        this.changeListener = listener;
    }

    public void upsertTask(
            @NonNull String taskId,
            @NonNull String goal,
            @NonNull SlowBrainTaskStatus status) {
        upsertTask(taskId, null, goal, status, null, null, 0);
    }

    public void upsertTask(
            @NonNull String taskId,
            @Nullable String sessionId,
            @NonNull String goal,
            @NonNull SlowBrainTaskStatus status,
            @Nullable String activeToolName,
            @Nullable String progressSummary,
            int stepCount) {
        synchronized (this) {
            long now = clock.nowMs();
            WorkingBeliefSnapshot.ActiveTaskBrief prev = tasks.get(taskId);
            long startedAt = prev != null ? prev.startedAtMs() : now;
            String effectiveSid = sessionId != null ? sessionId : (prev != null ? prev.sessionId() : null);
            tasks.put(taskId, new WorkingBeliefSnapshot.ActiveTaskBrief(
                    taskId,
                    effectiveSid,
                    clip(goal, 140),
                    status,
                    activeToolName,
                    progressSummary != null && !progressSummary.isBlank() ? clip(progressSummary.trim(), 120) : null,
                    Math.max(stepCount, prev != null ? prev.stepCount() : 0),
                    startedAt,
                    now));
            while (tasks.size() > MAX_TASKS) {
                String oldest = tasks.keySet().iterator().next();
                tasks.remove(oldest);
            }
            touchAndPersist(now);
        }
        notifyChanged();
    }

    public void addInsight(
            @NonNull String insightId,
            @NonNull String source,
            @NonNull String summary,
            int urgency) {
        if (summary.isBlank()) {
            return;
        }
        synchronized (this) {
            long now = clock.nowMs();
            insights.put(insightId, new WorkingBeliefSnapshot.InsightItem(
                    insightId, source, clip(summary.trim(), 240), urgency, now));
            while (insights.size() > MAX_INSIGHTS) {
                String oldest = insights.keySet().iterator().next();
                insights.remove(oldest);
            }
            touchAndPersist(now);
        }
        notifyChanged();
    }

    public void consumeInsight(@NonNull String insightId) {
        boolean removed;
        synchronized (this) {
            removed = insights.remove(insightId) != null;
            if (removed) {
                touchAndPersist(clock.nowMs());
            }
        }
        if (removed) {
            notifyChanged();
        }
    }

    public void recordPerceptionNote(@NonNull String note) {
        if (note.isBlank()) {
            return;
        }
        synchronized (this) {
            String clipped = clip(note.trim(), 160);
            if (perceptionNotes.size() >= MAX_PERCEPTION_NOTES) {
                perceptionNotes.pollFirst();
            }
            perceptionNotes.addLast(clipped);
            touchAndPersist(clock.nowMs());
        }
        notifyChanged();
    }

    public void clear() {
        synchronized (this) {
            tasks.clear();
            insights.clear();
            perceptionNotes.clear();
            touchAndPersist(clock.nowMs());
        }
        notifyChanged();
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
                sb.append("\n- [").append(t.status().name()).append("] ").append(t.goal());
                if (t.activeToolName() != null && !t.activeToolName().isBlank()) {
                    sb.append(" (tool=").append(t.activeToolName()).append(')');
                }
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
        if (snapshotStore == null) {
            return;
        }
        if (persistExecutor == null) {
            snapshotStore.save(snapshot());
            return;
        }
        dirty.set(true);
        if (debounceScheduler != null && debounceMs > 0L) {
            synchronized (persistLock) {
                if (scheduledFlush == null || scheduledFlush.isDone()) {
                    scheduledFlush = debounceScheduler.schedule(
                            () -> persistExecutor.execute(this::flushIfDirty),
                            debounceMs,
                            TimeUnit.MILLISECONDS);
                }
            }
        } else {
            persistExecutor.execute(this::flushIfDirty);
        }
    }

    private void flushIfDirty() {
        if (snapshotStore == null || !dirty.compareAndSet(true, false)) {
            return;
        }
        WorkingBeliefSnapshot toWrite = snapshot();
        snapshotStore.save(toWrite);
    }

    private void notifyChanged() {
        Runnable listener = this.changeListener;
        if (listener != null) {
            listener.run();
        }
    }

    @NonNull
    private static String clip(@NonNull String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 3) + "...";
    }
}
