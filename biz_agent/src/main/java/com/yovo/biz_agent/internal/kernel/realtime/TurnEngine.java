package com.yovo.biz_agent.internal.kernel.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.model.session.AgentTurnState;
import com.yovo.biz_agent.model.session.AudioGateState;
import com.yovo.biz_agent.model.session.SessionPhase;

import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * 极简实时回合引擎（内核层 3 · LiveKit v1 双正交范式）：
 * <ul>
 *   <li>对外仅暴露 3 态 {@link AgentTurnState}（{@code IDLE / THINKING / SPEAKING}）与 4 态派生 {@link AudioGateState}；</li>
 *   <li>将建连预缓冲提交、空缓冲保护、播报硬件排空、打断清理、在途工具计数全部内聚为私有工程机制，彻底消灭 16 态过渡膨胀；</li>
 *   <li>保留单调递增 {@code turnSeq}、{@code turnToken} 防乱序与三类代际围栏 Watchdog。</li>
 * </ul>
 */
final class TurnEngine {

    private static final String TAG = "RealtimeFSM";
    static final long DEFAULT_COMMIT_WATCHDOG_MS = 20_000L;
    static final long DEFAULT_GENERATION_WATCHDOG_MS = 25_000L;
    static final long DEFAULT_LIVE_AUDIO_IDLE_MS = 1_200L;

    enum TurnOrigin {
        NONE,
        SERVER_VAD,
        EXPLICIT_AUDIO,
        EXPLICIT_TEXT
    }

    private final AgentLogger logger;
    private final Executor actorExecutor;
    private final ScheduledExecutorService timerExecutor;

    private AgentTurnState turnState = AgentTurnState.IDLE;
    private TurnOrigin origin = TurnOrigin.NONE;
    private long turnSeq;
    @Nullable
    private String activeTurnSource;
    @Nullable
    private String activeTurnToken;

    /** 显式按住/物理键语音活动采集是否正在进行（与 AgentTurnState 严格正交）。 */
    private boolean explicitHoldActive;
    /** 建连期间用户已松手提交，等待 onTransportOpened 后自动 flush + commit。 */
    private boolean commitQueuedPreConnect;
    /** 服务端 VAD 检测到用户开口说话。 */
    private boolean serverUserSpeaking;
    /** 服务端回复流已结束但本地 AudioTrack 硬件队列仍在排空（期间保持 SPEAKING 态）。 */
    private boolean drainingPlayback;
    /** 系统音频焦点丢失标志。 */
    private boolean audioFocusLost;

    private long watchdogGen;
    @Nullable
    private ScheduledFuture<?> commitWatchdogTask;
    @Nullable
    private ScheduledFuture<?> generationWatchdogTask;
    @Nullable
    private ScheduledFuture<?> liveAudioIdleTask;

    private long commitWatchdogMs = DEFAULT_COMMIT_WATCHDOG_MS;
    private long generationWatchdogMs = DEFAULT_GENERATION_WATCHDOG_MS;
    private long liveAudioIdleMs = DEFAULT_LIVE_AUDIO_IDLE_MS;

    TurnEngine(
            @NonNull AgentLogger logger,
            @NonNull Executor actorExecutor,
            @NonNull ScheduledExecutorService timerExecutor) {
        this.logger = Objects.requireNonNull(logger, "logger");
        this.actorExecutor = Objects.requireNonNull(actorExecutor, "actorExecutor");
        this.timerExecutor = Objects.requireNonNull(timerExecutor, "timerExecutor");
    }

    void setWatchdogTimeoutsForTest(long commitMs, long generationMs, long liveAudioIdleMs) {
        this.commitWatchdogMs = Math.max(20L, commitMs);
        this.generationWatchdogMs = Math.max(20L, generationMs);
        this.liveAudioIdleMs = Math.max(20L, liveAudioIdleMs);
    }

    @NonNull
    AgentTurnState turnState() {
        return turnState;
    }

    @NonNull
    TurnOrigin origin() {
        return origin;
    }

    long turnSeq() {
        return turnSeq;
    }

    @Nullable
    String activeTurnToken() {
        return activeTurnToken;
    }

    boolean isExplicitHoldActive() {
        return explicitHoldActive;
    }

    boolean isCommitQueuedPreConnect() {
        return commitQueuedPreConnect;
    }

    boolean isDrainingPlayback() {
        return drainingPlayback;
    }

    boolean isAudioFocusLost() {
        return audioFocusLost;
    }

    boolean isUserSpeaking() {
        return explicitHoldActive || serverUserSpeaking;
    }

    boolean isExplicitOrigin() {
        return origin == TurnOrigin.EXPLICIT_AUDIO || origin == TurnOrigin.EXPLICIT_TEXT;
    }

    boolean isResponseActive() {
        return !commitQueuedPreConnect
                && (turnState == AgentTurnState.THINKING || turnState == AgentTurnState.SPEAKING);
    }

    boolean isTurnInFlight() {
        return explicitHoldActive
                || commitQueuedPreConnect
                || serverUserSpeaking
                || turnState != AgentTurnState.IDLE;
    }

    boolean matchesTurnToken(@Nullable String token) {
        if (token == null || token.isBlank() || activeTurnToken == null || activeTurnToken.isBlank()) {
            return true;
        }
        return activeTurnToken.equals(token);
    }

    /** 确定性派生音频上行闸门状态（严格优先级：MUTED > HOLDING > GATED > OPEN）。 */
    @NonNull
    AudioGateState resolveAudioGate(
            @NonNull SessionPhase sessionPhase,
            boolean userMuted,
            boolean manualHoldOnlyMode,
            boolean halfDuplexOrNoAec,
            boolean sinkPlaying) {
        if (sessionPhase != SessionPhase.RUNNING || userMuted || audioFocusLost) {
            return AudioGateState.MUTED;
        }
        if (explicitHoldActive) {
            return AudioGateState.HOLDING;
        }
        if (manualHoldOnlyMode) {
            return AudioGateState.GATED;
        }
        boolean playbackOrGenerating = turnState == AgentTurnState.THINKING
                || turnState == AgentTurnState.SPEAKING
                || drainingPlayback
                || sinkPlaying;
        if (playbackOrGenerating && halfDuplexOrNoAec) {
            return AudioGateState.GATED;
        }
        return AudioGateState.OPEN;
    }

    long beginExplicitHold(
            @NonNull String sourceId,
            @Nullable String turnToken,
            @NonNull String detail) {
        cancelAllWatchdogs();
        this.turnSeq++;
        this.origin = TurnOrigin.EXPLICIT_AUDIO;
        this.activeTurnSource = sourceId;
        this.activeTurnToken = turnToken;
        this.explicitHoldActive = true;
        this.commitQueuedPreConnect = false;
        this.serverUserSpeaking = false;
        this.drainingPlayback = false;
        transitionTurn(AgentTurnState.IDLE, "activity_start",
                "seq=" + turnSeq + ",src=" + sourceId + (detail.isEmpty() ? "" : "," + detail));
        return turnSeq;
    }

    void endExplicitHoldToThinking(@NonNull String event, @NonNull String detail) {
        this.explicitHoldActive = false;
        this.commitQueuedPreConnect = false;
        this.serverUserSpeaking = false;
        transitionTurn(AgentTurnState.THINKING, event, detail);
    }

    void queuePreConnectCommit(@NonNull String detail) {
        this.explicitHoldActive = false;
        this.commitQueuedPreConnect = true;
        transitionTurn(AgentTurnState.THINKING, "commit_queued_pre_connect", detail);
    }

    void cancelExplicitHold(@NonNull String detail) {
        this.explicitHoldActive = false;
        this.commitQueuedPreConnect = false;
        if (turnState == AgentTurnState.IDLE) {
            this.origin = TurnOrigin.NONE;
            this.activeTurnSource = null;
            this.activeTurnToken = null;
        }
        logger.i(TAG, "[TurnEngine] activity_cancel | turn=" + turnState
                + (detail.isEmpty() ? "" : " | " + detail));
    }

    long beginExplicitText(@NonNull String sourceId) {
        cancelAllWatchdogs();
        this.turnSeq++;
        this.origin = TurnOrigin.EXPLICIT_TEXT;
        this.activeTurnSource = sourceId;
        this.activeTurnToken = null;
        this.explicitHoldActive = false;
        this.commitQueuedPreConnect = false;
        this.serverUserSpeaking = false;
        this.drainingPlayback = false;
        transitionTurn(AgentTurnState.THINKING, "send_content", "seq=" + turnSeq + ",src=" + sourceId);
        return turnSeq;
    }

    void onServerSpeechStarted() {
        if (explicitHoldActive) {
            return;
        }
        this.serverUserSpeaking = true;
        if (origin == TurnOrigin.NONE) {
            this.turnSeq++;
            this.origin = TurnOrigin.SERVER_VAD;
            this.activeTurnSource = "server_vad";
            this.activeTurnToken = null;
        }
        logger.i(TAG, "[TurnEngine] server_speech_started | seq=" + turnSeq);
    }

    void onServerSpeechStopped() {
        this.serverUserSpeaking = false;
        if (!explicitHoldActive && turnState == AgentTurnState.IDLE) {
            transitionTurn(AgentTurnState.THINKING, "server_speech_stopped", "");
        }
    }

    void onGenerating(@NonNull String event, @NonNull String detail) {
        this.commitQueuedPreConnect = false;
        this.serverUserSpeaking = false;
        this.drainingPlayback = false;
        if (origin == TurnOrigin.NONE) {
            this.turnSeq++;
            this.origin = TurnOrigin.SERVER_VAD;
            this.activeTurnSource = "server_response";
            this.activeTurnToken = null;
        }
        transitionTurn(AgentTurnState.THINKING, event, detail);
    }

    void onSpeaking(@NonNull String event, @NonNull String detail) {
        this.drainingPlayback = false;
        if (origin == TurnOrigin.NONE) {
            this.turnSeq++;
            this.origin = TurnOrigin.SERVER_VAD;
            this.activeTurnSource = "live_audio";
            this.activeTurnToken = null;
        }
        transitionTurn(AgentTurnState.SPEAKING, event, detail);
    }

    void onDrainingPlayback(@NonNull String detail) {
        cancelAllWatchdogs();
        this.drainingPlayback = true;
        // 排空阶段对外仍保持 SPEAKING，确保半双工/无AEC不提前开麦，且前端不提前切离播报态。
        transitionTurn(AgentTurnState.SPEAKING, "draining_playback", detail);
    }

    void onTurnSettled(@NonNull String event, @NonNull String detail) {
        cancelAllWatchdogs();
        this.drainingPlayback = false;
        this.commitQueuedPreConnect = false;
        this.serverUserSpeaking = false;
        if (!explicitHoldActive) {
            this.origin = TurnOrigin.NONE;
            this.activeTurnSource = null;
            this.activeTurnToken = null;
        }
        transitionTurn(AgentTurnState.IDLE, event, detail);
    }

    void onAtomicInterrupt(@NonNull String event, @NonNull String detail) {
        cancelAllWatchdogs();
        this.drainingPlayback = false;
        this.commitQueuedPreConnect = false;
        this.serverUserSpeaking = false;
        if (!explicitHoldActive) {
            this.origin = TurnOrigin.NONE;
            this.activeTurnSource = null;
            this.activeTurnToken = null;
        }
        transitionTurn(AgentTurnState.IDLE, event, detail);
    }

    void setAudioFocusLost(boolean lost) {
        this.audioFocusLost = lost;
    }

    void armCommitWatchdog(@NonNull Runnable onTimeout) {
        cancelWatchdog(commitWatchdogTask);
        long gen = ++watchdogGen;
        commitWatchdogTask = timerExecutor.schedule(() -> actorExecutor.execute(() -> {
            if (gen == watchdogGen && turnState == AgentTurnState.THINKING) {
                logger.w(TAG, "[TurnEngine] Commit watchdog expired (" + commitWatchdogMs
                        + "ms) seq=" + turnSeq + " -> settling to IDLE");
                onTimeout.run();
            }
        }), commitWatchdogMs, TimeUnit.MILLISECONDS);
    }

    void armGenerationWatchdog(@NonNull Runnable onTimeout) {
        cancelWatchdog(commitWatchdogTask);
        commitWatchdogTask = null;
        cancelWatchdog(generationWatchdogTask);
        long gen = ++watchdogGen;
        generationWatchdogTask = timerExecutor.schedule(() -> actorExecutor.execute(() -> {
            if (gen == watchdogGen && turnState == AgentTurnState.THINKING) {
                logger.w(TAG, "[TurnEngine] Generation watchdog expired (" + generationWatchdogMs
                        + "ms) seq=" + turnSeq + " -> settling to IDLE");
                onTimeout.run();
            }
        }), generationWatchdogMs, TimeUnit.MILLISECONDS);
    }

    void touchLiveAudioIdleDetector(@NonNull Runnable onIdleComplete) {
        cancelWatchdog(generationWatchdogTask);
        generationWatchdogTask = null;
        cancelWatchdog(liveAudioIdleTask);
        long gen = ++watchdogGen;
        liveAudioIdleTask = timerExecutor.schedule(() -> actorExecutor.execute(() -> {
            if (gen == watchdogGen && turnState == AgentTurnState.SPEAKING && !drainingPlayback) {
                logger.i(TAG, "[TurnEngine] Native live audio idle (" + liveAudioIdleMs
                        + "ms) -> completing turn");
                onIdleComplete.run();
            }
        }), liveAudioIdleMs, TimeUnit.MILLISECONDS);
    }

    void cancelAllWatchdogs() {
        watchdogGen++;
        cancelWatchdog(commitWatchdogTask);
        commitWatchdogTask = null;
        cancelWatchdog(generationWatchdogTask);
        generationWatchdogTask = null;
        cancelWatchdog(liveAudioIdleTask);
        liveAudioIdleTask = null;
    }

    void reset() {
        cancelAllWatchdogs();
        turnState = AgentTurnState.IDLE;
        origin = TurnOrigin.NONE;
        activeTurnSource = null;
        activeTurnToken = null;
        explicitHoldActive = false;
        commitQueuedPreConnect = false;
        serverUserSpeaking = false;
        drainingPlayback = false;
        audioFocusLost = false;
    }

    private void transitionTurn(@NonNull AgentTurnState next, @NonNull String event, @NonNull String detail) {
        AgentTurnState prev = this.turnState;
        this.turnState = next;
        if (prev != next) {
            logger.i(TAG, "[TurnEngine] " + prev + " -> " + next
                    + " | event=" + event
                    + " | seq=" + turnSeq
                    + " | origin=" + origin
                    + (activeTurnToken != null ? " | token=" + activeTurnToken : "")
                    + (detail.isEmpty() ? "" : " | " + detail));
        }
    }

    private static void cancelWatchdog(@Nullable ScheduledFuture<?> task) {
        if (task != null) {
            task.cancel(false);
        }
    }
}
