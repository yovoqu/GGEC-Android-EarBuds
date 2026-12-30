package com.yovo.biz_agent.internal.kernel.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.AudioOutputSink;
import com.yovo.biz_agent.api.SessionSignal;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.internal.port.ToolPort;
import com.yovo.biz_agent.model.agent.AgentArchetype;
import com.yovo.biz_agent.model.media.AudioOutputProfile;
import com.yovo.biz_agent.model.media.MediaPerceptionSnapshot;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.session.ActiveToolExecution;
import com.yovo.biz_agent.model.session.AgentDuplex;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentSessionSnapshot;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.AudioGateState;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.session.ExecutionChannel;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;
import com.yovo.biz_agent.model.session.SessionActivitySnapshot;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.spi.AgentPlugin;
import com.yovo.biz_agent.spi.RealtimeBehaviorHook;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 实时双向会话运行时容器（主状态仅由 {@code actorExecutor} 单线程访问）：
 * <ul>
 *   <li>层 1 逻辑会话归口至 {@link LogicalSessionController}；</li>
 *   <li>层 2 物理通道与 GoAway 换轨归口至 {@link TransportChannelFsm}；</li>
 *   <li>层 3 实时回合、上行提交与细粒度过程态归口至 {@link TurnEngine}；</li>
 *   <li>响应代际、处置语义与过期围栏归口至 {@link ActiveResponseLedger}；</li>
 *   <li>静默陪伴观察与语义仲裁归口至 {@link AmbientObservationController}；</li>
 *   <li>在途工具进度与 HITL 审批状态归口至 {@link RealtimeToolBridge}。</li>
 * </ul>
 */
final class RealtimeSessionState {

    static final int MAX_PENDING_AUDIO_CHUNKS = 300;
    static final int MAX_PENDING_SYSTEM2_INSIGHTS = 8;
    static final int MAX_IN_MEMORY_MESSAGES = 200;

    record PendingAudioChunk(@NonNull byte[] pcm16, int sampleRateHz) {
    }

    record PendingSendContent(@NonNull String sourceId, @NonNull String text) {
    }

    final LogicalSessionController logicalSession;
    final TransportChannelFsm transportFsm;
    final TurnEngine turnEngine;
    final ActiveResponseLedger responseLedger = new ActiveResponseLedger();
    final AmbientObservationController ambientController = new AmbientObservationController();
    final RealtimeToolBridge toolBridge = new RealtimeToolBridge();
    private final AtomicLong activeTurnEpoch = new AtomicLong(0L);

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
    boolean networkAvailable = true;
    boolean closeAfterSingleTurnOverride;
    @Nullable
    String pendingCommitInstructions;
    int inputSampleRateHz = 24_000;
    int outputSampleRateHz = 24_000;
    boolean nativeFullDuplexChannel;
    boolean audioSinkStarted;
    long audioBytesSinceLastCommit;
    long turnAudioBytesSent;
    long totalAudioFramesSent;
    float inputAudioLevel;
    long lastAudioLevelPublishMs;
    int lastEstimatedInputTokens;
    @Nullable
    String liveUserText;
    @Nullable
    String liveAssistantText;
    @Nullable
    String lastTurnUserText;
    @Nullable
    String currentTurnUserMessageId;
    long lastRecordedVisualTimestampMs = -1L;
    final StringBuilder userTextBuffer = new StringBuilder();
    final StringBuilder assistantTextBuffer = new StringBuilder();
    @Nullable
    AgentError lastError;
    long startedAtMs;
    int seedContextCount;

    final Deque<PendingAudioChunk> pendingAudioFrames = new ArrayDeque<>(MAX_PENDING_AUDIO_CHUNKS);
    final Deque<PendingSendContent> pendingSendContents = new ArrayDeque<>();
    final Deque<SessionSignal.DeliverSystem2Insight> pendingSystem2Insights =
            new ArrayDeque<>(MAX_PENDING_SYSTEM2_INSIGHTS);
    final List<AgentMessage> sessionMessages = new ArrayList<>();
    private long sessionMessagesVersion;
    private long cachedMessagesVersion = -1L;
    private List<AgentMessage> cachedMessagesCopy = List.of();
    final Map<String, AgentSubscription> activeDelegations = new LinkedHashMap<>();

    RealtimeSessionState(
            @NonNull AgentLogger logger,
            @NonNull Executor actorExecutor,
            @NonNull ScheduledExecutorService timerExecutor) {
        this.logicalSession = new LogicalSessionController(logger, actorExecutor, timerExecutor);
        this.transportFsm = new TransportChannelFsm(logger);
        this.turnEngine = new TurnEngine(logger, actorExecutor, timerExecutor);
    }

    long currentTurnEpoch() {
        return activeTurnEpoch.get();
    }

    long bumpTurnEpoch() {
        responseLedger.clearActive();
        return activeTurnEpoch.incrementAndGet();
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

    boolean isAmbientCompanionMode() {
        return mode == RealtimeSessionMode.AMBIENT_COMPANION;
    }

    boolean isAutoCloseSingleTurn() {
        return mode == RealtimeSessionMode.SINGLE_TURN_QA || closeAfterSingleTurnOverride;
    }

    /** 当前是否处于静默陪伴观察态（仅在通道支持手动轮次与转写控制、非显式按住/文本提问且未经核心语义仲裁放行时生效）。 */
    boolean isSilentAmbientObservation() {
        return isAmbientCompanionMode()
                && supportsManualTurnControl()
                && !isExplicitInstantTurn()
                && !ambientController.isPromotedForTurn();
    }

    @NonNull
    TurnCommitOwnership turnCommitOwnership() {
        return TurnCommitOwnership.resolve(supportsManualTurnControl(), activeTurnDetection);
    }

    boolean supportsManualTurnControl() {
        return channel == null || channel.supportsManualTurnControl();
    }

    boolean supportsLiveContextInjection() {
        return channel != null && channel.supportsLiveContextInjection();
    }

    boolean supportsClientDelegation() {
        return channel != null && channel.supportsClientDelegation();
    }

    void registerDelegation(@NonNull String delegationId, @NonNull AgentSubscription subscription) {
        AgentSubscription prior = activeDelegations.put(delegationId, subscription);
        if (prior != null) {
            prior.cancel();
        }
    }

    void finishDelegation(@NonNull String delegationId) {
        activeDelegations.remove(delegationId);
        toolBridge.clearDelegatedApproval(delegationId);
    }

    boolean hasActiveDelegations() {
        return !activeDelegations.isEmpty();
    }

    void cancelAllDelegations() {
        toolBridge.clearAllDelegatedApprovals();
        if (activeDelegations.isEmpty()) {
            return;
        }
        List<AgentSubscription> subs = new ArrayList<>(activeDelegations.values());
        activeDelegations.clear();
        for (AgentSubscription sub : subs) {
            sub.cancel();
        }
    }

    void seedSessionMessages(@NonNull List<AgentMessage> seed) {
        sessionMessages.clear();
        if (seed.size() > MAX_IN_MEMORY_MESSAGES) {
            sessionMessages.addAll(seed.subList(seed.size() - MAX_IN_MEMORY_MESSAGES, seed.size()));
        } else {
            sessionMessages.addAll(seed);
        }
        seedContextCount = sessionMessages.size();
        sessionMessagesVersion++;
    }

    void appendSessionMessage(@NonNull AgentMessage message) {
        sessionMessages.add(message);
        while (sessionMessages.size() > MAX_IN_MEMORY_MESSAGES) {
            sessionMessages.remove(0);
            if (seedContextCount > 0) {
                seedContextCount--;
            }
        }
        sessionMessagesVersion++;
    }

    /**
     * 为当前用户显式即时消息回合写入或原地合并图片附件：
     * <ul>
     *   <li>若本轮转写尚未到达，则立即追加一条带图的 {@link AgentMessage.Role#USER} 消息，使 UI 即时可见；</li>
     *   <li>若本轮 {@link #upsertTurnUserTranscript} 已先落盘，则原地补入 {@link ContentPart.Image}，避免裂成两条消息。</li>
     * </ul>
     */
    @NonNull
    AgentMessage upsertTurnUserImage(
            @NonNull byte[] imageBytes,
            @NonNull String mimeType,
            long capturedAtMs,
            @NonNull String agentId,
            @Nullable String modelLabel,
            long nowMs) {
        ContentPart.Image imagePart = new ContentPart.Image(imageBytes, mimeType, capturedAtMs);
        if (currentTurnUserMessageId != null) {
            for (int i = sessionMessages.size() - 1; i >= 0; i--) {
                AgentMessage existing = sessionMessages.get(i);
                if (existing.role() == AgentMessage.Role.USER
                        && currentTurnUserMessageId.equals(existing.id())) {
                    boolean alreadyHasImage = false;
                    for (ContentPart part : existing.parts()) {
                        if (part instanceof ContentPart.Image) {
                            alreadyHasImage = true;
                            break;
                        }
                    }
                    if (alreadyHasImage) {
                        return existing;
                    }
                    List<ContentPart> mergedParts = new ArrayList<>(existing.parts().size() + 1);
                    mergedParts.add(imagePart);
                    mergedParts.addAll(existing.parts());
                    AgentMessage merged = new AgentMessage(
                            existing.id(),
                            existing.role(),
                            mergedParts,
                            existing.status(),
                            existing.agentId(),
                            existing.modelLabel(),
                            existing.usage(),
                            existing.error(),
                            existing.finishReason(),
                            existing.createdAtMs(),
                            nowMs);
                    sessionMessages.set(i, merged);
                    sessionMessagesVersion++;
                    if (capturedAtMs > 0L) {
                        lastRecordedVisualTimestampMs = capturedAtMs;
                    }
                    return merged;
                }
            }
        }
        String id = "rtm_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        AgentMessage created = new AgentMessage(
                id,
                AgentMessage.Role.USER,
                List.of(imagePart),
                AgentMessage.Status.COMPLETE,
                agentId,
                modelLabel,
                AgentUsage.EMPTY,
                null,
                AgentMessage.FinishReason.STOP,
                nowMs,
                nowMs);
        appendSessionMessage(created);
        currentTurnUserMessageId = id;
        if (capturedAtMs > 0L) {
            lastRecordedVisualTimestampMs = capturedAtMs;
        }
        return created;
    }

    /**
     * 为当前用户回合写入或原地合并转写文本：若本轮即时消息已先写入纯图 {@code USER} 消息，
     * 则在同一 {@code id} 上补齐转写文本，形成单条完整图文消息。
     */
    @NonNull
    AgentMessage upsertTurnUserTranscript(
            @NonNull String text,
            @NonNull String agentId,
            @Nullable String modelLabel,
            long nowMs) {
        ContentPart.AudioTranscript transcriptPart = new ContentPart.AudioTranscript(text, true);
        if (currentTurnUserMessageId != null) {
            for (int i = sessionMessages.size() - 1; i >= 0; i--) {
                AgentMessage existing = sessionMessages.get(i);
                if (existing.role() == AgentMessage.Role.USER
                        && currentTurnUserMessageId.equals(existing.id())
                        && existing.plainText().isBlank()) {
                    List<ContentPart> mergedParts = new ArrayList<>(existing.parts().size() + 1);
                    mergedParts.addAll(existing.parts());
                    mergedParts.add(transcriptPart);
                    AgentMessage merged = new AgentMessage(
                            existing.id(),
                            existing.role(),
                            mergedParts,
                            existing.status(),
                            existing.agentId(),
                            existing.modelLabel(),
                            existing.usage(),
                            existing.error(),
                            existing.finishReason(),
                            existing.createdAtMs(),
                            nowMs);
                    sessionMessages.set(i, merged);
                    sessionMessagesVersion++;
                    return merged;
                }
            }
        }
        String id = "rtm_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        AgentMessage created = new AgentMessage(
                id,
                AgentMessage.Role.USER,
                List.of(transcriptPart),
                AgentMessage.Status.COMPLETE,
                agentId,
                modelLabel,
                AgentUsage.EMPTY,
                null,
                AgentMessage.FinishReason.STOP,
                nowMs,
                nowMs);
        appendSessionMessage(created);
        currentTurnUserMessageId = id;
        return created;
    }

    /** 记录工具调用（如设备主动拍照）产生的图片附件，严格以 {@link AgentMessage.Role#TOOL} 与用户消息区分。 */
    void appendToolImageMessage(
            @NonNull String callId,
            @NonNull String toolName,
            @NonNull String resultJson,
            @NonNull ContentPart.Image imagePart,
            @NonNull String agentId,
            long nowMs) {
        String id = "rtt_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        AgentMessage toolMsg = new AgentMessage(
                id,
                AgentMessage.Role.TOOL,
                List.of(new ContentPart.ToolOutput(callId, toolName, resultJson, false), imagePart),
                AgentMessage.Status.COMPLETE,
                agentId,
                null,
                AgentUsage.EMPTY,
                null,
                AgentMessage.FinishReason.STOP,
                nowMs,
                nowMs);
        appendSessionMessage(toolMsg);
    }

    @NonNull
    List<AgentMessage> snapshotSessionMessages() {
        if (cachedMessagesVersion != sessionMessagesVersion) {
            cachedMessagesCopy = sessionMessages.isEmpty() ? List.of() : List.copyOf(sessionMessages);
            cachedMessagesVersion = sessionMessagesVersion;
        }
        return cachedMessagesCopy;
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
        return (long) rate * 2L * 120L / 1000L;
    }

    void resetTurnCountersAndLiveText() {
        ambientController.resetForNewTurn();
        responseLedger.resetForNewTurn();
        turnEngine.clearUplinkCommitState();
        turnAudioBytesSent = 0L;
        liveUserText = null;
        liveAssistantText = null;
        lastTurnUserText = null;
        currentTurnUserMessageId = null;
        userTextBuffer.setLength(0);
        assistantTextBuffer.setLength(0);
    }

    void bufferAudioFrame(@NonNull byte[] frame, int sampleRateHz) {
        if (pendingAudioFrames.size() >= MAX_PENDING_AUDIO_CHUNKS) {
            pendingAudioFrames.pollFirst();
        }
        pendingAudioFrames.addLast(new PendingAudioChunk(frame, sampleRateHz));
    }

    void enqueueSystem2Insight(@NonNull SessionSignal.DeliverSystem2Insight insight) {
        while (pendingSystem2Insights.size() >= MAX_PENDING_SYSTEM2_INSIGHTS) {
            pendingSystem2Insights.pollFirst();
        }
        pendingSystem2Insights.addLast(insight);
    }

    @NonNull
    RealtimeRuntimeStateView toRuntimeStateView() {
        if (sessionId == null) {
            return RealtimeRuntimeStateView.IDLE;
        }
        return new RealtimeRuntimeStateView(
                logicalSession.isAlive(),
                logicalSession.isRunning(),
                logicalSession.isPaused(),
                logicalSession.isRunning() && turnEngine.isTurnInFlight(),
                sessionId);
    }

    void resetAll() {
        ambientController.resetAll();
        responseLedger.resetAll();
        toolBridge.clear();
        cancelAllDelegations();
        logicalSession.reset();
        transportFsm.reset();
        turnEngine.reset();
        bumpTurnEpoch();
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
        networkAvailable = true;
        closeAfterSingleTurnOverride = false;
        pendingCommitInstructions = null;
        inputSampleRateHz = 24_000;
        outputSampleRateHz = 24_000;
        nativeFullDuplexChannel = false;
        audioSinkStarted = false;
        audioBytesSinceLastCommit = 0L;
        turnAudioBytesSent = 0L;
        totalAudioFramesSent = 0L;
        inputAudioLevel = 0f;
        lastAudioLevelPublishMs = 0L;
        lastEstimatedInputTokens = 0;
        liveUserText = null;
        liveAssistantText = null;
        lastTurnUserText = null;
        currentTurnUserMessageId = null;
        lastRecordedVisualTimestampMs = -1L;
        userTextBuffer.setLength(0);
        assistantTextBuffer.setLength(0);
        lastError = null;
        startedAtMs = 0L;
        seedContextCount = 0;
        pendingAudioFrames.clear();
        pendingSendContents.clear();
        pendingSystem2Insights.clear();
        sessionMessages.clear();
        sessionMessagesVersion++;
        cachedMessagesCopy = List.of();
        cachedMessagesVersion = sessionMessagesVersion;
    }

    @Nullable
    AgentSessionSnapshot toSnapshot(
            @NonNull MediaPerceptionSnapshot mediaPerception,
            @Nullable ToolPort toolPort,
            long nowMs) {
        if (sessionId == null || activePlugin == null) {
            return null;
        }
        PendingApproval pendingApproval = toolBridge.resolveSessionPendingApproval(toolPort, sessionId);
        List<ActiveToolExecution> activeTools = toolBridge.snapshotTools(pendingApproval);
        SessionActivitySnapshot activity = turnEngine.buildActivitySnapshot(
                activeTools,
                pendingApproval,
                ambientController.hasActiveArbitrations(),
                hasActiveDelegations());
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
                snapshotSessionMessages(),
                pendingApproval,
                lastError,
                startedAtMs,
                nowMs,
                activity,
                logicalSession.resumptionHandle());
    }
}
