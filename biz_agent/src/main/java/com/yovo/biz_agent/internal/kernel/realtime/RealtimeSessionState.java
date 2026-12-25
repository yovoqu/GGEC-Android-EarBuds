package com.yovo.biz_agent.internal.kernel.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AudioOutputSink;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.model.agent.AgentArchetype;
import com.yovo.biz_agent.model.media.AudioOutputProfile;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.session.AgentActivityState;
import com.yovo.biz_agent.model.session.AgentDuplex;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentLifecycleState;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentSessionSnapshot;
import com.yovo.biz_agent.model.session.ExecutionChannel;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;
import com.yovo.biz_agent.spi.AgentPlugin;
import com.yovo.biz_agent.spi.RealtimeBehaviorHook;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * 实时双向会话可变状态容器（仅由 actorExecutor 单线程访问，负责快照投影与有界缓冲管理）。
 */
final class RealtimeSessionState {

    static final int MAX_PENDING_AUDIO_CHUNKS = 300;

    record PendingAudioChunk(@NonNull byte[] pcm16, int sampleRateHz) {
    }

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
    AgentLifecycleState lifecycle = AgentLifecycleState.STOPPED;
    AgentActivityState activity = AgentActivityState.IDLE;

    boolean muted;
    boolean suspendedByNetwork;
    boolean explicitTurnActive;
    boolean ambientBackgroundStream;
    boolean autoCloseAfterSingleTurn;
    boolean pendingCommit;
    @Nullable
    String pendingCommitInstructions;
    boolean channelOpened;
    boolean responseActive;
    int inputSampleRateHz = 24_000;
    int outputSampleRateHz = 24_000;
    boolean audioSinkStarted;
    long audioBytesSinceLastCommit;
    long turnAudioBytesSent;
    long totalAudioFramesSent;
    boolean turnHadServerCommit;
    boolean turnHadResponse;
    boolean turnSilenced;
    boolean proactiveUtteranceRecordedForTurn;
    long turnSeq;
    float inputAudioLevel;
    @Nullable
    String liveUserText;
    @Nullable
    String liveAssistantText;
    @Nullable
    String lastTurnUserText;
    final StringBuilder userTextBuffer = new StringBuilder();
    final StringBuilder assistantTextBuffer = new StringBuilder();
    @Nullable
    String activeResponseId;
    @Nullable
    String activeResponseItemId;
    int activeResponseContentIndex;
    @Nullable
    AgentError lastError;
    long startedAtMs;
    int seedContextCount;

    final Deque<PendingAudioChunk> pendingAudioFrames = new ArrayDeque<>(MAX_PENDING_AUDIO_CHUNKS);
    final List<AgentMessage> sessionMessages = new ArrayList<>();

    boolean isRunning() {
        return sessionId != null
                && (lifecycle == AgentLifecycleState.INITIALIZING
                || lifecycle == AgentLifecycleState.ACTIVE
                || lifecycle == AgentLifecycleState.DRAINING);
    }

    long minCommitBytes() {
        int rate = Math.max(8_000, inputSampleRateHz);
        // 120ms PCM16 mono safety floor above OpenAI Realtime's 100ms minimum commit window.
        return (long) rate * 2L * 120L / 1000L;
    }

    void beginFreshTurn() {
        turnSeq++;
        turnAudioBytesSent = 0L;
        turnHadServerCommit = false;
        turnHadResponse = false;
        turnSilenced = false;
        proactiveUtteranceRecordedForTurn = false;
        liveUserText = null;
        liveAssistantText = null;
        lastTurnUserText = null;
        userTextBuffer.setLength(0);
        assistantTextBuffer.setLength(0);
    }

    void bufferAudioFrame(@NonNull byte[] frame, int sampleRateHz) {
        if (pendingAudioFrames.size() >= MAX_PENDING_AUDIO_CHUNKS) {
            pendingAudioFrames.pollFirst();
        }
        pendingAudioFrames.addLast(new PendingAudioChunk(frame, sampleRateHz));
    }

    void resetAll() {
        sessionId = null;
        traceId = null;
        activePlugin = null;
        activeEndpoint = null;
        activeModelOverride = null;
        channel = null;
        audioSink = null;
        lifecycle = AgentLifecycleState.STOPPED;
        activity = AgentActivityState.IDLE;
        mode = RealtimeSessionMode.INTERACTIVE_CALL;
        activeTurnDetection = RealtimeBehaviorHook.TurnDetectionPreference.SERVER_VAD_BARGE_IN;
        muted = false;
        suspendedByNetwork = false;
        explicitTurnActive = false;
        ambientBackgroundStream = false;
        autoCloseAfterSingleTurn = false;
        pendingCommit = false;
        pendingCommitInstructions = null;
        channelOpened = false;
        responseActive = false;
        inputSampleRateHz = 24_000;
        outputSampleRateHz = 24_000;
        audioSinkStarted = false;
        audioBytesSinceLastCommit = 0L;
        turnAudioBytesSent = 0L;
        totalAudioFramesSent = 0L;
        turnHadServerCommit = false;
        turnHadResponse = false;
        turnSilenced = false;
        proactiveUtteranceRecordedForTurn = false;
        turnSeq = 0L;
        inputAudioLevel = 0f;
        liveUserText = null;
        liveAssistantText = null;
        lastTurnUserText = null;
        userTextBuffer.setLength(0);
        assistantTextBuffer.setLength(0);
        activeResponseId = null;
        activeResponseItemId = null;
        activeResponseContentIndex = 0;
        lastError = null;
        startedAtMs = 0L;
        seedContextCount = 0;
        pendingAudioFrames.clear();
        sessionMessages.clear();
    }

    @Nullable
    AgentSessionSnapshot toSnapshot(boolean visualAttached, long nowMs) {
        if (sessionId == null || activePlugin == null) {
            return null;
        }
        return new AgentSessionSnapshot(
                sessionId,
                activePlugin.spec().descriptor().id(),
                AgentArchetype.REALTIME_STREAM,
                ExecutionChannel.AUDIO_REALTIME,
                mode,
                lifecycle,
                activity,
                activeEndpoint != null ? activeEndpoint.descriptor().displayName() : null,
                activeEndpoint != null ? activeEndpoint.descriptor().ref() : null,
                duplex,
                muted,
                visualAttached,
                explicitTurnActive,
                inputAudioLevel,
                liveUserText,
                liveAssistantText,
                List.copyOf(sessionMessages),
                null,
                lastError,
                startedAtMs,
                nowMs);
    }
}
