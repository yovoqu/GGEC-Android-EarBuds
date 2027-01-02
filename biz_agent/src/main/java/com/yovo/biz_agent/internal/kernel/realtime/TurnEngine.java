package com.yovo.biz_agent.internal.kernel.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.model.session.ActiveToolExecution;
import com.yovo.biz_agent.model.session.AgentTurnState;
import com.yovo.biz_agent.model.session.AudioGateState;
import com.yovo.biz_agent.model.session.MediaTransferState;
import com.yovo.biz_agent.model.session.SessionActivitySnapshot;
import com.yovo.biz_agent.model.session.SessionPhase;
import com.yovo.biz_agent.model.session.TurnActivityStage;
import com.yovo.biz_agent.model.tool.PendingApproval;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * 实时回合引擎（内核层 3 · 粗粒度 {@link AgentTurnState} × 细粒度 {@link TurnActivityStage} × {@link AudioGateState}）：
 * <ul>
 *   <li>对外保留 3 态粗粒度回合主轴与 4 态派生音频门控，同时通过 {@link SessionActivitySnapshot} 暴露强类型过程态；</li>
 *   <li>将上行提交竞态收拢为 {@link UplinkCommitState}，取代散落在会话容器中的提交布尔汤；</li>
 *   <li>工具执行与 HITL 人工审批期间支持挂起生成看门狗，杜绝 25s 看门狗误杀长工具或 60s 审批窗口。</li>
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
        EXPLICIT_TEXT,
        SYSTEM2_INSIGHT,
        PROACTIVE_COMPANION
    }

    enum UplinkCommitState {
        EMPTY,
        SERVER_COMMITTED,
        CLIENT_COMMITTED_AWAITING_RESPONSE,
        RESPONDING
    }

    private final AgentLogger logger;
    private final Executor actorExecutor;
    private final ScheduledExecutorService timerExecutor;
    private AgentClock clock;

    private AgentTurnState turnState = AgentTurnState.IDLE;
    private TurnActivityStage activityStage = TurnActivityStage.IDLE;
    @Nullable
    private String activityDetail;
    private long stageEnteredAtMs;
    private MediaTransferState mediaTransfer = MediaTransferState.IDLE;

    private TurnOrigin origin = TurnOrigin.NONE;
    private UplinkCommitState uplinkCommitState = UplinkCommitState.EMPTY;
    private long turnSeq;
    @Nullable
    private String activeTurnSource;
    @Nullable
    private String activeTurnToken;

    private boolean explicitHoldActive;
    private boolean commitQueuedPreConnect;
    private boolean serverUserSpeaking;
    private boolean drainingPlayback;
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
        this(logger, actorExecutor, timerExecutor, System::currentTimeMillis);
    }

    TurnEngine(
            @NonNull AgentLogger logger,
            @NonNull Executor actorExecutor,
            @NonNull ScheduledExecutorService timerExecutor,
            @NonNull AgentClock clock) {
        this.logger = Objects.requireNonNull(logger, "logger");
        this.actorExecutor = Objects.requireNonNull(actorExecutor, "actorExecutor");
        this.timerExecutor = Objects.requireNonNull(timerExecutor, "timerExecutor");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    void setClock(@NonNull AgentClock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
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
    TurnActivityStage activityStage() {
        return activityStage;
    }

    @NonNull
    TurnOrigin origin() {
        return origin;
    }

    @NonNull
    UplinkCommitState uplinkCommitState() {
        return uplinkCommitState;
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

    boolean isServerUserSpeaking() {
        return serverUserSpeaking;
    }

    boolean isExplicitOrigin() {
        return origin == TurnOrigin.EXPLICIT_AUDIO || origin == TurnOrigin.EXPLICIT_TEXT;
    }

    boolean isNonConversationalDelivery() {
        return origin == TurnOrigin.SYSTEM2_INSIGHT || origin == TurnOrigin.PROACTIVE_COMPANION;
    }

    boolean hasTurnReceivedResponse() {
        return uplinkCommitState == UplinkCommitState.RESPONDING;
    }

    boolean isServerCommitted() {
        return uplinkCommitState == UplinkCommitState.SERVER_COMMITTED;
    }

    boolean isAwaitingPairedResponseAfterCommit() {
        return uplinkCommitState == UplinkCommitState.CLIENT_COMMITTED_AWAITING_RESPONSE;
    }

    void markServerAudioCommitted() {
        if (uplinkCommitState != UplinkCommitState.RESPONDING) {
            uplinkCommitState = UplinkCommitState.SERVER_COMMITTED;
        }
    }

    void markClientCommitSent() {
        uplinkCommitState = UplinkCommitState.CLIENT_COMMITTED_AWAITING_RESPONSE;
    }

    void clearUplinkCommitState() {
        uplinkCommitState = UplinkCommitState.EMPTY;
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
            boolean gateUplinkDuringPlayback,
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
        if (playbackOrGenerating && gateUplinkDuringPlayback) {
            return AudioGateState.GATED;
        }
        return AudioGateState.OPEN;
    }

    void updateMediaTransfer(@NonNull MediaTransferState transferState) {
        this.mediaTransfer = Objects.requireNonNull(transferState, "transferState");
        if (transferState.isActive() && turnState != AgentTurnState.SPEAKING) {
            setActivityStage(TurnActivityStage.UPLOADING_MEDIA, transferState.label());
        } else if (!transferState.isActive() && activityStage == TurnActivityStage.UPLOADING_MEDIA) {
            setActivityStage(turnState == AgentTurnState.THINKING
                    ? TurnActivityStage.TRANSCRIBING
                    : (isUserSpeaking() ? TurnActivityStage.LISTENING : TurnActivityStage.IDLE), null);
        }
    }

    void setActivityStage(@NonNull TurnActivityStage nextStage, @Nullable String detail) {
        if (this.activityStage != nextStage || !Objects.equals(this.activityDetail, detail)) {
            this.activityStage = nextStage;
            this.activityDetail = detail;
            this.stageEnteredAtMs = clock.nowMs();
        }
    }

    long beginExplicitHold(
            @NonNull String sourceId,
            @Nullable String turnToken,
            @NonNull String detail) {
        cancelAllWatchdogs();
        this.turnSeq++;
        this.origin = TurnOrigin.EXPLICIT_AUDIO;
        this.uplinkCommitState = UplinkCommitState.EMPTY;
        this.activeTurnSource = sourceId;
        this.activeTurnToken = turnToken;
        this.explicitHoldActive = true;
        this.commitQueuedPreConnect = false;
        this.serverUserSpeaking = false;
        this.drainingPlayback = false;
        setActivityStage(TurnActivityStage.LISTENING, sourceId);
        transitionTurn(AgentTurnState.IDLE, "activity_start",
                "seq=" + turnSeq + ",src=" + sourceId + (detail.isEmpty() ? "" : "," + detail));
        return turnSeq;
    }

    void endExplicitHoldToThinking(@NonNull String event, @NonNull String detail) {
        this.explicitHoldActive = false;
        this.commitQueuedPreConnect = false;
        this.serverUserSpeaking = false;
        setActivityStage(TurnActivityStage.TRANSCRIBING, null);
        transitionTurn(AgentTurnState.THINKING, event, detail);
    }

    void queuePreConnectCommit(@NonNull String detail) {
        this.explicitHoldActive = false;
        this.commitQueuedPreConnect = true;
        setActivityStage(TurnActivityStage.TRANSCRIBING, "pre_connect");
        transitionTurn(AgentTurnState.THINKING, "commit_queued_pre_connect", detail);
    }

    void cancelExplicitHold(@NonNull String detail) {
        this.explicitHoldActive = false;
        this.commitQueuedPreConnect = false;
        if (turnState == AgentTurnState.IDLE) {
            this.origin = TurnOrigin.NONE;
            this.activeTurnSource = null;
            this.activeTurnToken = null;
            setActivityStage(TurnActivityStage.IDLE, null);
        }
        logger.i(TAG, "[TurnEngine] activity_cancel | turn=" + turnState
                + (detail.isEmpty() ? "" : " | " + detail));
    }

    long beginExplicitText(@NonNull String sourceId) {
        cancelAllWatchdogs();
        this.turnSeq++;
        this.origin = TurnOrigin.EXPLICIT_TEXT;
        this.uplinkCommitState = UplinkCommitState.EMPTY;
        this.activeTurnSource = sourceId;
        this.activeTurnToken = null;
        this.explicitHoldActive = false;
        this.commitQueuedPreConnect = false;
        this.serverUserSpeaking = false;
        this.drainingPlayback = false;
        setActivityStage(TurnActivityStage.THINKING_FAST, sourceId);
        transitionTurn(AgentTurnState.THINKING, "send_content", "seq=" + turnSeq + ",src=" + sourceId);
        return turnSeq;
    }

    long beginSystem2InsightDelivery(@NonNull String taskId) {
        cancelAllWatchdogs();
        this.turnSeq++;
        this.origin = TurnOrigin.SYSTEM2_INSIGHT;
        this.uplinkCommitState = UplinkCommitState.EMPTY;
        this.activeTurnSource = "system2:" + taskId;
        this.activeTurnToken = null;
        this.explicitHoldActive = false;
        this.commitQueuedPreConnect = false;
        this.serverUserSpeaking = false;
        this.drainingPlayback = false;
        setActivityStage(TurnActivityStage.THINKING_FAST, taskId);
        transitionTurn(AgentTurnState.THINKING, "system2_insight_delivery", "seq=" + turnSeq + ",taskId=" + taskId);
        return turnSeq;
    }

    long beginProactiveCompanionDelivery(@NonNull String eventId) {
        cancelAllWatchdogs();
        this.turnSeq++;
        this.origin = TurnOrigin.PROACTIVE_COMPANION;
        this.uplinkCommitState = UplinkCommitState.EMPTY;
        this.activeTurnSource = "proactive:" + eventId;
        this.activeTurnToken = null;
        this.explicitHoldActive = false;
        this.commitQueuedPreConnect = false;
        this.serverUserSpeaking = false;
        this.drainingPlayback = false;
        setActivityStage(TurnActivityStage.THINKING_FAST, eventId);
        transitionTurn(AgentTurnState.THINKING, "proactive_companion_delivery",
                "seq=" + turnSeq + ",eventId=" + eventId);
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
        if (turnState == AgentTurnState.IDLE) {
            setActivityStage(TurnActivityStage.LISTENING, null);
        }
        logger.i(TAG, "[TurnEngine] server_speech_started | seq=" + turnSeq);
    }

    void onServerSpeechStopped() {
        this.serverUserSpeaking = false;
        if (!explicitHoldActive && turnState == AgentTurnState.IDLE) {
            setActivityStage(TurnActivityStage.TRANSCRIBING, null);
            transitionTurn(AgentTurnState.THINKING, "server_speech_stopped", "");
        }
    }

    void onGenerating(@NonNull String event, @NonNull String detail) {
        onGenerating(event, detail, TurnActivityStage.THINKING_FAST);
    }

    void onGenerating(@NonNull String event, @NonNull String detail, @NonNull TurnActivityStage stage) {
        this.commitQueuedPreConnect = false;
        this.serverUserSpeaking = false;
        this.drainingPlayback = false;
        if (origin == TurnOrigin.NONE) {
            this.turnSeq++;
            this.origin = TurnOrigin.SERVER_VAD;
            this.activeTurnSource = "server_response";
            this.activeTurnToken = null;
        }
        if ("response_created".equals(event)) {
            this.uplinkCommitState = UplinkCommitState.RESPONDING;
        }
        setActivityStage(stage, detail.isEmpty() ? null : detail);
        transitionTurn(AgentTurnState.THINKING, event, detail);
    }

    void onSpeaking(@NonNull String event, @NonNull String detail) {
        this.drainingPlayback = false;
        this.uplinkCommitState = UplinkCommitState.RESPONDING;
        if (origin == TurnOrigin.NONE) {
            this.turnSeq++;
            this.origin = TurnOrigin.SERVER_VAD;
            this.activeTurnSource = "live_audio";
            this.activeTurnToken = null;
        }
        setActivityStage(TurnActivityStage.SPEAKING, null);
        transitionTurn(AgentTurnState.SPEAKING, event, detail);
    }

    void onDrainingPlayback(@NonNull String detail) {
        cancelAllWatchdogs();
        this.drainingPlayback = true;
        setActivityStage(TurnActivityStage.DRAINING_PLAYBACK, null);
        // 排空阶段对外仍保持 SPEAKING，确保一问一答/无AEC不提前开麦，且前端不提前切离播报态。
        transitionTurn(AgentTurnState.SPEAKING, "draining_playback", detail);
    }

    void onTurnSettled(@NonNull String event, @NonNull String detail) {
        cancelAllWatchdogs();
        this.drainingPlayback = false;
        this.commitQueuedPreConnect = false;
        this.serverUserSpeaking = false;
        this.uplinkCommitState = UplinkCommitState.EMPTY;
        this.mediaTransfer = MediaTransferState.IDLE;
        if (!explicitHoldActive) {
            this.origin = TurnOrigin.NONE;
            this.activeTurnSource = null;
            this.activeTurnToken = null;
            setActivityStage(TurnActivityStage.IDLE, null);
        } else {
            setActivityStage(TurnActivityStage.LISTENING, activeTurnSource);
        }
        transitionTurn(AgentTurnState.IDLE, event, detail);
    }

    void onAtomicInterrupt(@NonNull String event, @NonNull String detail) {
        cancelAllWatchdogs();
        this.drainingPlayback = false;
        this.commitQueuedPreConnect = false;
        this.serverUserSpeaking = false;
        this.uplinkCommitState = UplinkCommitState.EMPTY;
        this.mediaTransfer = MediaTransferState.IDLE;
        if (!explicitHoldActive) {
            this.origin = TurnOrigin.NONE;
            this.activeTurnSource = null;
            this.activeTurnToken = null;
            setActivityStage(TurnActivityStage.IDLE, null);
        } else {
            setActivityStage(TurnActivityStage.LISTENING, activeTurnSource);
        }
        transitionTurn(AgentTurnState.IDLE, event, detail);
    }

    void setAudioFocusLost(boolean lost) {
        this.audioFocusLost = lost;
    }

    /** 工具执行或 HITL 审批期间挂起生成看门狗，避免 25s 看门狗误杀长工具或 60s 审批窗口。 */
    void suspendWatchdogsForTools() {
        watchdogGen++;
        cancelWatchdog(commitWatchdogTask);
        commitWatchdogTask = null;
        cancelWatchdog(generationWatchdogTask);
        generationWatchdogTask = null;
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

    /** 构建不可变细粒度活动快照（合并工具进度、审批态、委派态、环境仲裁与媒体传输状态）。 */
    @NonNull
    SessionActivitySnapshot buildActivitySnapshot(
            @NonNull List<ActiveToolExecution> activeTools,
            @Nullable PendingApproval pendingApproval,
            boolean ambientArbitrating) {
        return buildActivitySnapshot(activeTools, pendingApproval, ambientArbitrating, false);
    }

    /** 构建不可变细粒度活动快照（合并工具进度、审批态、委派态、环境仲裁与媒体传输状态）。 */
    @NonNull
    SessionActivitySnapshot buildActivitySnapshot(
            @NonNull List<ActiveToolExecution> activeTools,
            @Nullable PendingApproval pendingApproval,
            boolean ambientArbitrating,
            boolean hasActiveDelegations) {
        TurnActivityStage effectiveStage;
        if (pendingApproval != null) {
            effectiveStage = TurnActivityStage.AWAITING_APPROVAL;
        } else if (!activeTools.isEmpty()) {
            effectiveStage = TurnActivityStage.EXECUTING_TOOL;
        } else if (hasActiveDelegations) {
            effectiveStage = TurnActivityStage.DELEGATING;
        } else if (ambientArbitrating && turnState == AgentTurnState.IDLE) {
            effectiveStage = TurnActivityStage.ARBITRATING;
        } else if (mediaTransfer.isActive() && turnState != AgentTurnState.SPEAKING) {
            effectiveStage = TurnActivityStage.UPLOADING_MEDIA;
        } else if (drainingPlayback) {
            effectiveStage = TurnActivityStage.DRAINING_PLAYBACK;
        } else if (turnState == AgentTurnState.SPEAKING) {
            effectiveStage = TurnActivityStage.SPEAKING;
        } else if (turnState == AgentTurnState.THINKING) {
            effectiveStage = activityStage.isProcessingStage()
                    ? activityStage : TurnActivityStage.THINKING_FAST;
        } else if (isUserSpeaking()) {
            effectiveStage = TurnActivityStage.LISTENING;
        } else {
            effectiveStage = TurnActivityStage.IDLE;
        }
        return new SessionActivitySnapshot(
                effectiveStage,
                activeTools,
                mediaTransfer,
                null,
                activityDetail,
                stageEnteredAtMs);
    }

    void reset() {
        cancelAllWatchdogs();
        turnState = AgentTurnState.IDLE;
        activityStage = TurnActivityStage.IDLE;
        activityDetail = null;
        stageEnteredAtMs = 0L;
        mediaTransfer = MediaTransferState.IDLE;
        origin = TurnOrigin.NONE;
        uplinkCommitState = UplinkCommitState.EMPTY;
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
                    + " | stage=" + activityStage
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
