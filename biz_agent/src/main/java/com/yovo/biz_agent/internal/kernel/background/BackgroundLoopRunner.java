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
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/**
 * Async Background Loop 执行器与 Heartbeat / Cron Routine 调度中心（纯 Java 21）：
 * <ul>
 *   <li>接收 Fast Realtime Loop 或宿主提交的慢任务，在 IO 线程池异步运行，绝不阻塞实时对话；</li>
 *   <li>任务完成后通过 {@link Listener#onTaskCompleted} 回注至主内核（由 ProactivityEngine 决定播报或静默沉淀）；</li>
 *   <li>{@code timerExecutor} 仅负责定时派发，绝不直接执行任何例程业务逻辑——全部统一投递到 {@code backgroundExecutor}；</li>
 *   <li>支持 Heartbeat 语义（{@link #HEARTBEAT_OK} 静默抑制与 {@code skipWhenBusy} 忙时跳过）及 Cron 隔离执行元数据。</li>
 * </ul>
 */
public final class BackgroundLoopRunner {

    private static final String TAG = "BackgroundLoopRunner";
    private static final int MAX_RETAINED_TASKS = 50;

    /** Heartbeat 探活无异常/无需打扰用户时的标准静默响应标记。 */
    public static final String HEARTBEAT_OK = "HEARTBEAT_OK";

    /** 例程调度语义分类。 */
    public enum RoutineKind {
        HEARTBEAT,
        CRON
    }

    /** Cron / Heartbeat 隔离执行元数据（每次触发分配独立 runId 与会话隔离标识）。 */
    public record RoutineExecutionMetadata(
            @NonNull String executionId,
            @NonNull RoutineKind kind,
            @NonNull String isolatedSessionId,
            @NonNull String routineId,
            long triggeredAtMs) {
        public RoutineExecutionMetadata {
            Objects.requireNonNull(executionId, "executionId");
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(isolatedSessionId, "isolatedSessionId");
            Objects.requireNonNull(routineId, "routineId");
        }
    }

    public interface Listener {
        void onTaskCompleted(@NonNull BackgroundTask task, int urgency);

        void onRoutineTriggered(@NonNull RoutineSpec routine);

        /** 带隔离执行元数据的例程触发回调（默认委托给 {@link #onRoutineTriggered(RoutineSpec)}）。 */
        default void onRoutineTriggered(@NonNull RoutineSpec routine, @NonNull RoutineExecutionMetadata metadata) {
            onRoutineTriggered(routine);
        }
    }

    private final AgentClock clock;
    private final AgentLogger logger;
    private final Executor backgroundExecutor;
    private final ScheduledExecutorService timerExecutor;
    private final Listener listener;

    private final Map<String, BackgroundTask> tasks = new LinkedHashMap<>();
    private final Map<String, RoutineSpec> routines = new ConcurrentHashMap<>();
    private final Map<String, RoutineKind> routineKinds = new ConcurrentHashMap<>();
    private final Map<String, ScheduledFuture<?>> scheduledRoutines = new ConcurrentHashMap<>();
    private final Set<String> inFlightRoutines = ConcurrentHashMap.newKeySet();
    private volatile BooleanSupplier skipWhenBusyPredicate = () -> false;

    public BackgroundLoopRunner(
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @NonNull Executor backgroundExecutor,
            @NonNull ScheduledExecutorService timerExecutor,
            @NonNull Listener listener) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.backgroundExecutor = Objects.requireNonNull(backgroundExecutor, "backgroundExecutor");
        this.timerExecutor = Objects.requireNonNull(timerExecutor, "timerExecutor");
        this.listener = Objects.requireNonNull(listener, "listener");
    }

    /** 配置 Heartbeat 忙时跳过谓词（返回 {@code true} 时本次 Heartbeat 自动跳过）。 */
    public void setSkipWhenBusyPredicate(@NonNull BooleanSupplier predicate) {
        this.skipWhenBusyPredicate = Objects.requireNonNull(predicate, "predicate");
    }

    /** 判断例程输出是否为可静默抑制的 {@link #HEARTBEAT_OK}（忽略首尾空白与大小写差异）。 */
    public static boolean isHeartbeatOk(@Nullable String output) {
        if (output == null) {
            return false;
        }
        String trimmed = output.trim();
        return trimmed.equalsIgnoreCase(HEARTBEAT_OK)
                || trimmed.startsWith(HEARTBEAT_OK + " ")
                || trimmed.endsWith(" " + HEARTBEAT_OK);
    }

    @NonNull
    public String submitTask(
            @Nullable String sessionId,
            @NonNull String agentId,
            @NonNull String description,
            int urgency,
            @NonNull Callable<String> work) {
        String taskId = "bg_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        return submitTask(taskId, sessionId, agentId, description, urgency, work);
    }

    /** 提交指定 {@code taskId} 的后台任务，便于调用方在执行前与信念板保持单一任务标识且零竞态。 */
    @NonNull
    public String submitTask(
            @NonNull String taskId,
            @Nullable String sessionId,
            @NonNull String agentId,
            @NonNull String description,
            int urgency,
            @NonNull Callable<String> work) {
        return submitTask(taskId, sessionId, agentId, description, urgency, true, work);
    }

    /**
     * 提交指定 {@code taskId} 的后台任务，支持显式控制 {@code proactivePush}：
     * <ul>
     *   <li>{@code true}：任务完成后经由 {@link Listener#onTaskCompleted} 走主动推送链路；</li>
     *   <li>{@code false}：调用方直接等待句柄结果（如文本 ReasoningLoop 升级），绝不二次主动推送。</li>
     * </ul>
     */
    @NonNull
    public String submitTask(
            @NonNull String taskId,
            @Nullable String sessionId,
            @NonNull String agentId,
            @NonNull String description,
            int urgency,
            boolean proactivePush,
            @NonNull Callable<String> work) {
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(agentId, "agentId");
        Objects.requireNonNull(description, "description");
        Objects.requireNonNull(work, "work");
        if (taskId.isBlank()) {
            throw new IllegalArgumentException("taskId must not be blank");
        }
        long now = clock.nowMs();
        BackgroundTask queued = new BackgroundTask(
                taskId, sessionId, agentId, description, BackgroundTask.Status.QUEUED, null, now, now);
        putTask(queued);

        backgroundExecutor.execute(() -> {
            BackgroundTask running = queued.withStatus(BackgroundTask.Status.RUNNING, null, clock.nowMs());
            putTask(running);
            try {
                String summary = work.call();
                BackgroundTask done = running.withStatus(
                        BackgroundTask.Status.COMPLETED, summary != null ? summary : "", clock.nowMs());
                putTask(done);
                if (proactivePush) {
                    listener.onTaskCompleted(done, urgency);
                }
            } catch (Exception ex) {
                logger.w(TAG, "Background task failed id=" + taskId + " reason=" + ex.getMessage());
                BackgroundTask failed = running.withStatus(
                        BackgroundTask.Status.FAILED,
                        ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName(),
                        clock.nowMs());
                putTask(failed);
                if (proactivePush) {
                    listener.onTaskCompleted(failed, Math.max(1, urgency - 2));
                }
            }
        });
        return taskId;
    }

    @NonNull
    public synchronized List<BackgroundTask> listTasks() {
        return List.copyOf(tasks.values());
    }

    public void registerRoutine(@NonNull RoutineSpec spec) {
        registerRoutineInternal(spec, RoutineKind.HEARTBEAT);
    }

    /** 注册 Heartbeat 周期例程（支持 {@code skipWhenBusy} 与 {@link #HEARTBEAT_OK} 静默抑制）。 */
    public void registerHeartbeat(@NonNull RoutineSpec spec) {
        registerRoutineInternal(spec, RoutineKind.HEARTBEAT);
    }

    /** 注册 Cron 定时例程（每次触发携带独立隔离会话元数据）。 */
    public void registerCron(@NonNull RoutineSpec spec) {
        registerRoutineInternal(spec, RoutineKind.CRON);
    }

    private void registerRoutineInternal(@NonNull RoutineSpec spec, @NonNull RoutineKind kind) {
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(kind, "kind");
        unregisterRoutine(spec.routineId());
        routines.put(spec.routineId(), spec);
        routineKinds.put(spec.routineId(), kind);
        if (!spec.enabled()) {
            return;
        }
        // timerExecutor 仅负责投递到 backgroundExecutor，绝不在单线程定时器上执行业务逻辑
        ScheduledFuture<?> future = timerExecutor.scheduleWithFixedDelay(
                () -> dispatchRoutineAsync(spec, kind),
                spec.intervalMs(),
                spec.intervalMs(),
                TimeUnit.MILLISECONDS);
        scheduledRoutines.put(spec.routineId(), future);
    }

    public void unregisterRoutine(@NonNull String routineId) {
        routines.remove(routineId);
        routineKinds.remove(routineId);
        inFlightRoutines.remove(routineId);
        ScheduledFuture<?> existing = scheduledRoutines.remove(routineId);
        if (existing != null) {
            existing.cancel(false);
        }
    }

    public void triggerHeartbeatNow() {
        List<RoutineSpec> snapshot = new ArrayList<>(routines.values());
        for (RoutineSpec spec : snapshot) {
            if (spec.enabled()) {
                RoutineKind kind = routineKinds.getOrDefault(spec.routineId(), RoutineKind.HEARTBEAT);
                dispatchRoutineAsync(spec, kind);
            }
        }
    }

    public void shutdown() {
        for (ScheduledFuture<?> future : scheduledRoutines.values()) {
            future.cancel(false);
        }
        scheduledRoutines.clear();
        routines.clear();
        routineKinds.clear();
        inFlightRoutines.clear();
    }

    private void dispatchRoutineAsync(@NonNull RoutineSpec spec, @NonNull RoutineKind kind) {
        if (kind == RoutineKind.HEARTBEAT && safeShouldSkipWhenBusy()) {
            logger.d(TAG, "Skipping heartbeat routine=" + spec.routineId() + " because runtime is busy");
            return;
        }
        if (!inFlightRoutines.add(spec.routineId())) {
            logger.d(TAG, "Skipping overlapping routine=" + spec.routineId());
            return;
        }
        try {
            backgroundExecutor.execute(() -> {
                try {
                    fireRoutine(spec, kind);
                } finally {
                    inFlightRoutines.remove(spec.routineId());
                }
            });
        } catch (RuntimeException ex) {
            inFlightRoutines.remove(spec.routineId());
            logger.w(TAG, "Failed to dispatch routine id=" + spec.routineId() + " err=" + ex.getMessage());
        }
    }

    private void fireRoutine(@NonNull RoutineSpec spec, @NonNull RoutineKind kind) {
        try {
            String execId = "rtn_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
            String isolatedSessionId = (kind == RoutineKind.CRON ? "cron:" : "heartbeat:")
                    + spec.routineId() + ":" + execId;
            RoutineExecutionMetadata metadata = new RoutineExecutionMetadata(
                    execId, kind, isolatedSessionId, spec.routineId(), clock.nowMs());
            listener.onRoutineTriggered(spec, metadata);
        } catch (RuntimeException ex) {
            logger.w(TAG, "Routine trigger error id=" + spec.routineId() + " err=" + ex.getMessage());
        }
    }

    private boolean safeShouldSkipWhenBusy() {
        try {
            return skipWhenBusyPredicate.getAsBoolean();
        } catch (RuntimeException ex) {
            logger.w(TAG, "skipWhenBusy predicate threw: " + ex.getMessage());
            return false;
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
