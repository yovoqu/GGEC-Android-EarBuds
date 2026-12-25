package com.yovo.biz_agent.internal.kernel.background;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.model.background.BackgroundTask;
import com.yovo.biz_agent.model.background.RoutineSpec;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Async Background Loop 执行器与 Heartbeat / Routine 调度中心（纯 Java 21）：
 * <ul>
 *   <li>接收 Fast Realtime Loop 或宿主提交的慢任务，在 IO 线程池异步运行，绝不阻塞实时对话；</li>
 *   <li>任务完成后通过 {@link Listener#onTaskCompleted} 回注至主内核（由 ProactivityEngine 决定播报或静默沉淀）；</li>
 *   <li>周期性触发注册的 {@link RoutineSpec} 心跳例程（例如记忆巩固、提醒检查）。</li>
 * </ul>
 */
public final class BackgroundLoopRunner {

    private static final String TAG = "BackgroundLoopRunner";
    private static final int MAX_RETAINED_TASKS = 50;

    public interface Listener {
        void onTaskCompleted(@NonNull BackgroundTask task, int urgency);

        void onRoutineTriggered(@NonNull RoutineSpec routine);
    }

    private final AgentClock clock;
    private final AgentLogger logger;
    private final Executor ioExecutor;
    private final ScheduledExecutorService timerExecutor;
    private final Listener listener;

    private final Map<String, BackgroundTask> tasks = new LinkedHashMap<>();
    private final Map<String, RoutineSpec> routines = new ConcurrentHashMap<>();
    private final Map<String, ScheduledFuture<?>> scheduledRoutines = new ConcurrentHashMap<>();

    public BackgroundLoopRunner(
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @NonNull Executor ioExecutor,
            @NonNull ScheduledExecutorService timerExecutor,
            @NonNull Listener listener) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.ioExecutor = Objects.requireNonNull(ioExecutor, "ioExecutor");
        this.timerExecutor = Objects.requireNonNull(timerExecutor, "timerExecutor");
        this.listener = Objects.requireNonNull(listener, "listener");
    }

    @NonNull
    public String submitTask(
            @Nullable String sessionId,
            @NonNull String agentId,
            @NonNull String description,
            int urgency,
            @NonNull Callable<String> work) {
        Objects.requireNonNull(agentId, "agentId");
        Objects.requireNonNull(description, "description");
        Objects.requireNonNull(work, "work");
        String taskId = "bg_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        long now = clock.nowMs();
        BackgroundTask queued = new BackgroundTask(
                taskId, sessionId, agentId, description, BackgroundTask.Status.QUEUED, null, now, now);
        putTask(queued);

        ioExecutor.execute(() -> {
            BackgroundTask running = queued.withStatus(BackgroundTask.Status.RUNNING, null, clock.nowMs());
            putTask(running);
            try {
                String summary = work.call();
                BackgroundTask done = running.withStatus(
                        BackgroundTask.Status.COMPLETED, summary != null ? summary : "", clock.nowMs());
                putTask(done);
                listener.onTaskCompleted(done, urgency);
            } catch (Exception ex) {
                logger.w(TAG, "Background task failed id=" + taskId + " reason=" + ex.getMessage());
                BackgroundTask failed = running.withStatus(
                        BackgroundTask.Status.FAILED,
                        ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName(),
                        clock.nowMs());
                putTask(failed);
                listener.onTaskCompleted(failed, Math.max(1, urgency - 2));
            }
        });
        return taskId;
    }

    @NonNull
    public synchronized List<BackgroundTask> listTasks() {
        return List.copyOf(tasks.values());
    }

    public void registerRoutine(@NonNull RoutineSpec spec) {
        Objects.requireNonNull(spec, "spec");
        unregisterRoutine(spec.routineId());
        routines.put(spec.routineId(), spec);
        if (!spec.enabled()) {
            return;
        }
        ScheduledFuture<?> future = timerExecutor.scheduleWithFixedDelay(
                () -> fireRoutine(spec),
                spec.intervalMs(),
                spec.intervalMs(),
                TimeUnit.MILLISECONDS);
        scheduledRoutines.put(spec.routineId(), future);
    }

    public void unregisterRoutine(@NonNull String routineId) {
        routines.remove(routineId);
        ScheduledFuture<?> existing = scheduledRoutines.remove(routineId);
        if (existing != null) {
            existing.cancel(false);
        }
    }

    public void triggerHeartbeatNow() {
        List<RoutineSpec> snapshot = new ArrayList<>(routines.values());
        for (RoutineSpec spec : snapshot) {
            if (spec.enabled()) {
                fireRoutine(spec);
            }
        }
    }

    public void shutdown() {
        for (ScheduledFuture<?> future : scheduledRoutines.values()) {
            future.cancel(false);
        }
        scheduledRoutines.clear();
        routines.clear();
    }

    private void fireRoutine(@NonNull RoutineSpec spec) {
        try {
            listener.onRoutineTriggered(spec);
        } catch (RuntimeException ex) {
            logger.w(TAG, "Routine trigger error id=" + spec.routineId() + " err=" + ex.getMessage());
        }
    }

    private synchronized void putTask(@NonNull BackgroundTask task) {
        tasks.put(task.taskId(), task);
        while (tasks.size() > MAX_RETAINED_TASKS) {
            String oldest = tasks.keySet().iterator().next();
            tasks.remove(oldest);
        }
    }
}
