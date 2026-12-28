package com.yovo.biz_agent.internal.kernel.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.model.session.SessionPhase;

import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * 逻辑会话生命周期控制器（内核层 1 · 3 态：{@code STANDBY / RUNNING / PAUSED}）：
 * <ul>
 *   <li>与物理通道 {@link TransportChannelFsm} 彻底解耦：暂停或物理连接休眠期间逻辑会话依然存活，保留 {@code resumptionHandle}；</li>
 *   <li>内置 Pause 热保温计时器（默认 90s）：热保温期内秒级恢复，超时后自动休眠物理连接实现零电量/零 Token 消耗。</li>
 * </ul>
 */
final class LogicalSessionController {

    private static final String TAG = "RealtimeFSM";
    static final long DEFAULT_PAUSE_WARM_WINDOW_MS = 90_000L;

    private final AgentLogger logger;
    private final Executor actorExecutor;
    private final ScheduledExecutorService timerExecutor;

    private SessionPhase phase = SessionPhase.STANDBY;
    @Nullable
    private String resumptionHandle;
    private long pauseWarmWindowMs = DEFAULT_PAUSE_WARM_WINDOW_MS;
    private long pauseTimerGen;
    @Nullable
    private ScheduledFuture<?> pauseWarmTimer;

    LogicalSessionController(
            @NonNull AgentLogger logger,
            @NonNull Executor actorExecutor,
            @NonNull ScheduledExecutorService timerExecutor) {
        this.logger = Objects.requireNonNull(logger, "logger");
        this.actorExecutor = Objects.requireNonNull(actorExecutor, "actorExecutor");
        this.timerExecutor = Objects.requireNonNull(timerExecutor, "timerExecutor");
    }

    void setPauseWarmWindowMsForTest(long warmWindowMs) {
        this.pauseWarmWindowMs = Math.max(20L, warmWindowMs);
    }

    @NonNull
    SessionPhase phase() {
        return phase;
    }

    boolean isAlive() {
        return phase == SessionPhase.RUNNING || phase == SessionPhase.PAUSED;
    }

    boolean isRunning() {
        return phase == SessionPhase.RUNNING;
    }

    boolean isPaused() {
        return phase == SessionPhase.PAUSED;
    }

    @Nullable
    String resumptionHandle() {
        return resumptionHandle;
    }

    void updateResumptionHandle(@Nullable String handle) {
        if (handle != null && !handle.isBlank()) {
            this.resumptionHandle = handle.trim();
        }
    }

    void onOpen(@NonNull String detail) {
        cancelPauseWarmTimer();
        transition(SessionPhase.RUNNING, "session_open", detail);
    }

    void onPause(@NonNull String detail, @NonNull Runnable onWarmWindowExpired) {
        if (phase != SessionPhase.RUNNING) {
            return;
        }
        transition(SessionPhase.PAUSED, "session_pause", detail);
        armPauseWarmTimer(onWarmWindowExpired);
    }

    void onResume(@NonNull String detail) {
        if (phase != SessionPhase.PAUSED) {
            return;
        }
        cancelPauseWarmTimer();
        transition(SessionPhase.RUNNING, "session_resume", detail);
    }

    void onStandby(@NonNull String event, @Nullable String detail) {
        cancelPauseWarmTimer();
        transition(SessionPhase.STANDBY, event, detail != null ? detail : "");
    }

    void reset() {
        cancelPauseWarmTimer();
        phase = SessionPhase.STANDBY;
        resumptionHandle = null;
    }

    private void armPauseWarmTimer(@NonNull Runnable onExpired) {
        cancelPauseWarmTimer();
        long gen = ++pauseTimerGen;
        pauseWarmTimer = timerExecutor.schedule(() -> actorExecutor.execute(() -> {
            if (gen == pauseTimerGen && phase == SessionPhase.PAUSED) {
                logger.i(TAG, "[LogicalSession] Pause warm window (" + pauseWarmWindowMs
                        + "ms) expired -> sleeping transport while retaining PAUSED logical session");
                onExpired.run();
            }
        }), pauseWarmWindowMs, TimeUnit.MILLISECONDS);
    }

    void cancelPauseWarmTimer() {
        pauseTimerGen++;
        ScheduledFuture<?> task = pauseWarmTimer;
        pauseWarmTimer = null;
        if (task != null) {
            task.cancel(false);
        }
    }

    private void transition(@NonNull SessionPhase next, @NonNull String event, @NonNull String detail) {
        SessionPhase prev = this.phase;
        this.phase = next;
        if (prev != next) {
            logger.i(TAG, "[LogicalSession] " + prev + " -> " + next
                    + " | event=" + event + (detail.isEmpty() ? "" : " | " + detail));
        }
    }
}
