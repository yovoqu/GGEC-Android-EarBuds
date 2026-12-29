package com.yovo.biz_agent.internal.kernel.core;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.AgentLogger;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;

/**
 * 按 {@code sessionId} 隔离的单写者会话泳道队列（纯 Java 21）：
 * <ul>
 *   <li>同会话严格 FIFO 单写者串行，消除并发覆盖会话记录与悬空工具调用；</li>
 *   <li>跨会话并发独立执行，绝不互相阻塞；</li>
 *   <li>显式支持三种入队策略：{@link LanePolicy#INTERRUPT}、{@link LanePolicy#STEER}、{@link LanePolicy#FOLLOWUP}；</li>
 *   <li>队列排空时原子退休并移除空泳道，防止内存泄漏与并发丢任务竞态。</li>
 * </ul>
 */
public final class SessionLaneQueue {

    private static final String TAG = "SessionLaneQueue";

    /** 会话泳道并发控制策略。 */
    public enum LanePolicy {
        /** 打断当前在途任务并清空未开始排队任务，立即调度最新任务。 */
        INTERRUPT,
        /** 若当前有在途任务则将纠偏指令注入活跃任务（零取消），否则直接按普通任务调度。 */
        STEER,
        /** 严格按 FIFO 顺序排队等待前序任务完成。 */
        FOLLOWUP
    }

    /** 可取消的泳道任务契约。 */
    public interface LaneTask {
        /** 在泳道单写者工作线程中执行任务主体。 */
        void run();

        /** 取消尚未开始或正在执行的任务（用于 {@link LanePolicy#INTERRUPT} 抢占）。 */
        void cancel(@NonNull String reason);

        /** 可选接收来自 {@link LanePolicy#STEER} 的运行中纠偏文本；返回 {@code true} 表示已被在途任务消费。 */
        default boolean steer(@NonNull String steeringInstruction) {
            return false;
        }
    }

    private static final class Lane {
        final Deque<LaneTask> pending = new ArrayDeque<>();
        @Nullable
        LaneTask active;
        boolean draining;
        boolean retired;
    }

    private final Executor workerExecutor;
    private final AgentLogger logger;
    private final Map<String, Lane> lanes = new ConcurrentHashMap<>();

    public SessionLaneQueue(@NonNull Executor workerExecutor, @NonNull AgentLogger logger) {
        this.workerExecutor = Objects.requireNonNull(workerExecutor, "workerExecutor");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    /** 按 {@link LanePolicy#FOLLOWUP} 策略入队。 */
    public void enqueue(@NonNull String sessionId, @NonNull LaneTask task) {
        enqueue(sessionId, LanePolicy.FOLLOWUP, task, null);
    }

    /**
     * 按显式策略提交任务至指定会话泳道。
     *
     * @return {@code true} 表示任务已入队/调度；{@code false} 表示被 {@link LanePolicy#STEER} 直接吸收到当前在途任务
     */
    public boolean enqueue(
            @NonNull String sessionId,
            @NonNull LanePolicy policy,
            @NonNull LaneTask task,
            @Nullable String steeringInstruction) {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(policy, "policy");
        Objects.requireNonNull(task, "task");

        Deque<LaneTask> toCancel = null;
        LaneTask activeToCancel = null;
        Lane scheduledLane = null;

        while (true) {
            Lane lane = lanes.computeIfAbsent(sessionId, k -> new Lane());
            synchronized (lane) {
                if (lane.retired) {
                    continue;
                }
                if (policy == LanePolicy.STEER && lane.active != null && steeringInstruction != null) {
                    if (lane.active.steer(steeringInstruction)) {
                        return false;
                    }
                }
                if (policy == LanePolicy.INTERRUPT) {
                    if (!lane.pending.isEmpty()) {
                        toCancel = new ArrayDeque<>(lane.pending);
                        lane.pending.clear();
                    }
                    activeToCancel = lane.active;
                }
                lane.pending.addLast(task);
                if (!lane.draining) {
                    lane.draining = true;
                    scheduledLane = lane;
                }
                break;
            }
        }

        // 在锁外执行取消，防止回调重入死锁
        if (toCancel != null) {
            while (!toCancel.isEmpty()) {
                LaneTask dropped = toCancel.pollFirst();
                try {
                    dropped.cancel("Interrupted by newer run on session lane");
                } catch (RuntimeException ex) {
                    logger.w(TAG, "Failed to cancel queued lane task: " + ex.getMessage());
                }
            }
        }
        if (activeToCancel != null) {
            try {
                activeToCancel.cancel("Interrupted by newer run on session lane");
            } catch (RuntimeException ex) {
                logger.w(TAG, "Failed to cancel active lane task: " + ex.getMessage());
            }
        }
        if (scheduledLane != null) {
            scheduleDrain(sessionId, scheduledLane);
        }
        return true;
    }

    /** 尝试向当前活跃任务投递纠偏指令（不入队新任务）。 */
    public boolean steerActive(@NonNull String sessionId, @NonNull String steeringInstruction) {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(steeringInstruction, "steeringInstruction");
        Lane lane = lanes.get(sessionId);
        if (lane == null) {
            return false;
        }
        LaneTask active;
        synchronized (lane) {
            active = lane.active;
        }
        return active != null && active.steer(steeringInstruction);
    }

    /** 取消指定会话下所有正在执行与排队中的任务。 */
    public int cancelSession(@NonNull String sessionId, @NonNull String reason) {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(reason, "reason");
        Lane lane = lanes.get(sessionId);
        if (lane == null) {
            return 0;
        }
        Deque<LaneTask> dropped;
        LaneTask active;
        synchronized (lane) {
            dropped = new ArrayDeque<>(lane.pending);
            lane.pending.clear();
            active = lane.active;
        }
        int count = 0;
        while (!dropped.isEmpty()) {
            dropped.pollFirst().cancel(reason);
            count++;
        }
        if (active != null) {
            active.cancel(reason);
            count++;
        }
        return count;
    }

    /** 查询指定会话当前是否仍有在途或排队任务。 */
    public boolean isBusy(@NonNull String sessionId) {
        Objects.requireNonNull(sessionId, "sessionId");
        Lane lane = lanes.get(sessionId);
        if (lane == null) {
            return false;
        }
        synchronized (lane) {
            return lane.active != null || !lane.pending.isEmpty();
        }
    }

    /** 返回当前活跃会话泳道数（供诊断与测试验证无泄漏）。 */
    public int activeLaneCount() {
        return lanes.size();
    }

    private void scheduleDrain(@NonNull String sessionId, @NonNull Lane lane) {
        workerExecutor.execute(() -> {
            while (true) {
                LaneTask next;
                synchronized (lane) {
                    next = lane.pending.pollFirst();
                    if (next == null) {
                        lane.active = null;
                        lane.draining = false;
                        lane.retired = true;
                        lanes.remove(sessionId, lane);
                        return;
                    }
                    lane.active = next;
                }
                try {
                    next.run();
                } catch (RuntimeException ex) {
                    logger.e(TAG, "Session lane task failed: session=" + sessionId, ex);
                } finally {
                    synchronized (lane) {
                        if (lane.active == next) {
                            lane.active = null;
                        }
                    }
                }
            }
        });
    }
}
