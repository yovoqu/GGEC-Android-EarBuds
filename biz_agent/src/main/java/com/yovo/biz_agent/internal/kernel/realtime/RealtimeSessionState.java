package com.yovo.biz_agent.internal.kernel.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.AudioOutputSink;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.model.agent.AgentArchetype;
import com.yovo.biz_agent.model.media.AudioOutputProfile;
import com.yovo.biz_agent.model.media.MediaPerceptionSnapshot;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.session.AgentDuplex;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentSessionSnapshot;
import com.yovo.biz_agent.model.session.AudioGateState;
import com.yovo.biz_agent.model.session.ExecutionChannel;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;
import com.yovo.biz_agent.spi.AgentPlugin;
import com.yovo.biz_agent.spi.RealtimeBehaviorHook;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;

/**
 * 实时双向会话可变数据容器（仅由 actorExecutor 单线程访问）：
 * <ul>
 *   <li>层 1 逻辑会话归口至 {@link LogicalSessionController}；</li>
 *   <li>层 2 物理通道归口至 {@link TransportChannelFsm}；</li>
 *   <li>层 3 实时回合归口至 {@link TurnEngine}；</li>
 *   <li>仅保留会话元数据、音频统计、转写缓冲与有界建连预缓冲（PreConnectAudioBuffer）。</li>
 * </ul>
 */
final class RealtimeSessionState {

    static final int MAX_PENDING_AUDIO_CHUNKS = 300;

    record PendingAudioChunk(@NonNull byte[] pcm16, int sampleRateHz) {
    }

    final LogicalSessionController logicalSession;
    final TransportChannelFsm transportFsm;
    final TurnEngine turnEngine;

    @Nullable
    String sessionId;
    @Nullable
    String traceId;
    @Nullable
    AgentPlugin activePlugin;
    @Nullable
    ResolvedModelEndpoint activeEndpoint;
    @Nullable
    ModelRef activeModelOverride;
    @Nullable
    ModelGatewayPort.RealtimeChannel channel;
    @Nullable
    AudioOutputSink audioSink;
    AudioOutputProfile outputProfile = AudioOutputProfile.MEDIA_STREAM;
    AgentDuplex duplex = AgentDuplex.FULL_DUPLEX;
    RealtimeSessionMode mode = RealtimeSessionMode.INTERACTIVE_CALL;
    RealtimeBehaviorHook.TurnDetectionPreference activeTurnDetection =
            RealtimeBehaviorHook.TurnDetectionPreference.SERVER_VAD_BARGE_IN;

    boolean muted;
    boolean ambientBackgroundStream;
    boolean autoCloseAfterSingleTurn;
    @Nullable
    String pendingCommitInstructions;
    int inputSampleRateHz = 24_000;
    int outputSampleRateHz = 24_000;
    boolean nativeFullDuplexChannel;
    boolean audioSinkStarted;
    long audioBytesSinceLastCommit;
    long turnAudioBytesSent;
    long totalAudioFramesSent;
    boolean turnHadServerCommit;
    boolean awaitingPairedResponseAfterCommit;
    boolean turnHadResponse;
    boolean turnSilenced;
    boolean ambientTurnPromoted;
    boolean proactiveUtteranceRecordedForTurn;
    float inputAudioLevel;
    @Nullable
    String liveUserText;
    @Nullable
    String liveAssistantText;
    @Nullable
    String lastTurnUserText;
    final StringBuilder userTextBuffer = new StringBuilder();
    final StringBuilder ambientStagingBuffer = new StringBuilder();
    final StringBuilder assistantTextBuffer = new StringBuilder();
    @Nullable
    AgentSubscription activeAmbientArbitration;
    /** 静默陪伴观察期间服务端已提交但尚未经核心语义仲裁放行的远端 itemId，丢弃或切换时统一发 conversation.item.delete 清理。 */
    final Set<String> pendingAmbientItemIds = new LinkedHashSet<>();
    @Nullable
    String activeResponseId;
    @Nullable
    String activeResponseItemId;
    int activeResponseContentIndex;
    /** 当前在途未回写的异步工具调用 callId 集合（非空时禁止 response.done 提前回落 IDLE 或关闭单轮会话）。 */
    final Set<String> inFlightToolCallIds = new LinkedHashSet<>();
    @Nullable
    String activeToolName;
    @Nullable
    AgentError lastError;
    long startedAtMs;
    int seedContextCount;

    final Deque<PendingAudioChunk> pendingAudioFrames = new ArrayDeque<>(MAX_PENDING_AUDIO_CHUNKS);
    final List<AgentMessage> sessionMessages = new ArrayList<>();

    RealtimeSessionState(
            @NonNull AgentLogger logger,
            @NonNull Executor actorExecutor,
            @NonNull ScheduledExecutorService timerExecutor) {
        this.logicalSession = new LogicalSessionController(logger, actorExecutor, timerExecutor);
        this.transportFsm = new TransportChannelFsm(logger);
        this.turnEngine = new TurnEngine(logger, actorExecutor, timerExecutor);
    }

    boolean isRunning() {
        return sessionId != null && logicalSession.isAlive();
    }

    boolean isTransportOpened() {
        return channel != null && transportFsm.isTransportOpened();
    }

    boolean isExplicitInstantTurn() {
        return turnEngine.isExplicitOrigin();
    }

    /** 当前是否处于静默陪伴观察态（非显式按住/文本提问，且未经核心语义仲裁放行）：严禁泄漏任何转写或音频至 UI/上下文。 */
    boolean isSilentAmbientObservation() {
        return ambientBackgroundStream && !isExplicitInstantTurn() && !ambientTurnPromoted;
    }

    void cancelAmbientArbitration() {
        AgentSubscription sub = activeAmbientArbitration;
        activeAmbientArbitration = null;
        if (sub != null) {
            sub.cancel();
        }
    }

    boolean supportsManualTurnControl() {
        return channel == null || channel.supportsManualTurnControl();
    }

    boolean hasTrueHardwareAec() {
        return duplex == AgentDuplex.FULL_DUPLEX
                && outputProfile == AudioOutputProfile.VOICE_COMMUNICATION;
    }

    boolean isHalfDuplexOrNoAec() {
        return duplex == AgentDuplex.HALF_DUPLEX || !hasTrueHardwareAec();
    }

    boolean requiresManualHoldGate() {
        return activePlugin != null
                && activePlugin.realtimeBehavior().requiresManualHoldUplinkGate(mode, duplex);
    }

    @NonNull
    AudioGateState currentAudioGate() {
        boolean sinkPlaying = audioSink != null && audioSink.isPlaying();
        return turnEngine.resolveAudioGate(
                logicalSession.phase(),
                muted,
                requiresManualHoldGate(),
                isHalfDuplexOrNoAec(),
                sinkPlaying);
    }

    long minCommitBytes() {
        int rate = Math.max(8_000, inputSampleRateHz);
        // 120ms PCM16 mono safety floor above OpenAI Realtime's 100ms minimum commit window.
        return (long) rate * 2L * 120L / 1000L;
    }

    void resetTurnCountersAndLiveText() {
        cancelAmbientArbitration();
        turnAudioBytesSent = 0L;
        turnHadServerCommit = false;
        awaitingPairedResponseAfterCommit = false;
        turnHadResponse = false;
        turnSilenced = false;
        ambientTurnPromoted = false;
        proactiveUtteranceRecordedForTurn = false;
        liveUserText = null;
        liveAssistantText = null;
        lastTurnUserText = null;
        userTextBuffer.setLength(0);
        ambientStagingBuffer.setLength(0);
        assistantTextBuffer.setLength(0);
        pendingAmbientItemIds.clear();
    }

    void bufferAudioFrame(@NonNull byte[] frame, int sampleRateHz) {
        if (pendingAudioFrames.size() >= MAX_PENDING_AUDIO_CHUNKS) {
            pendingAudioFrames.pollFirst();
        }
        pendingAudioFrames.addLast(new PendingAudioChunk(frame, sampleRateHz));
    }

    void resetAll() {
        cancelAmbientArbitration();
        logicalSession.reset();
        transportFsm.reset();
        turnEngine.reset();
        sessionId = null;
        traceId = null;
        activePlugin = null;
        activeEndpoint = null;
        activeModelOverride = null;
        channel = null;
        audioSink = null;
        mode = RealtimeSessionMode.INTERACTIVE_CALL;
        activeTurnDetection = RealtimeBehaviorHook.TurnDetectionPreference.SERVER_VAD_BARGE_IN;
        muted = false;
        ambientBackgroundStream = false;
        autoCloseAfterSingleTurn = false;
        pendingCommitInstructions = null;
        inputSampleRateHz = 24_000;
        outputSampleRateHz = 24_000;
        nativeFullDuplexChannel = false;
        audioSinkStarted = false;
        audioBytesSinceLastCommit = 0L;
        turnAudioBytesSent = 0L;
        totalAudioFramesSent = 0L;
        turnHadServerCommit = false;
        awaitingPairedResponseAfterCommit = false;
        turnHadResponse = false;
        turnSilenced = false;
        ambientTurnPromoted = false;
        proactiveUtteranceRecordedForTurn = false;
        inputAudioLevel = 0f;
        liveUserText = null;
        liveAssistantText = null;
        lastTurnUserText = null;
        userTextBuffer.setLength(0);
        ambientStagingBuffer.setLength(0);
        assistantTextBuffer.setLength(0);
        pendingAmbientItemIds.clear();
        activeResponseId = null;
        activeResponseItemId = null;
        activeResponseContentIndex = 0;
        inFlightToolCallIds.clear();
        activeToolName = null;
        lastError = null;
        startedAtMs = 0L;
        seedContextCount = 0;
        pendingAudioFrames.clear();
        sessionMessages.clear();
    }

    @Nullable
    AgentSessionSnapshot toSnapshot(@NonNull MediaPerceptionSnapshot mediaPerception, long nowMs) {
        if (sessionId == null || activePlugin == null) {
            return null;
        }
        return new AgentSessionSnapshot(
                sessionId,
                activePlugin.spec().descriptor().id(),
                AgentArchetype.REALTIME_STREAM,
                ExecutionChannel.AUDIO_REALTIME,
                mode,
                logicalSession.phase(),
                transportFsm.state(),
                turnEngine.turnState(),
                currentAudioGate(),
                activeEndpoint != null ? activeEndpoint.descriptor().displayName() : null,
                activeEndpoint != null ? activeEndpoint.descriptor().ref() : null,
                duplex,
                muted,
                mediaPerception,
                turnEngine.isUserSpeaking(),
                inputAudioLevel,
                liveUserText,
                liveAssistantText,
                List.copyOf(sessionMessages),
                null,
                lastError,
                startedAtMs,
                nowMs,
                activeToolName,
                logicalSession.resumptionHandle());
    }
}
