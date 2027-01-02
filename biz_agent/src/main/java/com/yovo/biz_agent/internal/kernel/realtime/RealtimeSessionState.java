package com.yovo.biz_agent.internal.kernel.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.AudioOutputSink;
import com.yovo.biz_agent.api.SessionSignal;
import com.yovo.biz_agent.internal.kernel.tool.ToolExecutionEvent;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.internal.port.ToolPort;
import com.yovo.biz_agent.model.agent.AgentArchetype;
import com.yovo.biz_agent.model.media.AudioOutputProfile;
import com.yovo.biz_agent.model.media.MediaPerceptionSnapshot;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.session.ActiveToolExecution;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentSessionSnapshot;
import com.yovo.biz_agent.model.session.AgentTurnPolicy;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.AudioGateState;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.session.ExecutionChannel;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;
import com.yovo.biz_agent.model.session.SessionActivitySnapshot;
import com.yovo.biz_agent.model.session.ToolTraceStatus;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.tool.ToolInvocationState;
import com.yovo.biz_agent.spi.AgentPlugin;
import com.yovo.biz_agent.spi.RealtimeBehaviorHook;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
    static final int MAX_PENDING_PROACTIVE_COMPANIONS = 8;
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
    AgentTurnPolicy turnPolicy = AgentTurnPolicy.BARGE_IN;
    RealtimeSessionMode mode = RealtimeSessionMode.INTERACTIVE_CALL;
    RealtimeBehaviorHook.TurnDetectionPreference activeTurnDetection =
            RealtimeBehaviorHook.TurnDetectionPreference.SERVER_VAD_BARGE_IN;

    boolean muted;
    boolean networkAvailable = true;
    boolean closeAfterSingleTurnOverride;
    boolean pendingFollowupResponseOnOpen;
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
    @Nullable
    byte[] activeProactiveImageBytes;
    @Nullable
    String activeProactiveImageMimeType;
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
    final Deque<SessionSignal.DeliverProactiveCompanion> pendingProactiveCompanions =
            new ArrayDeque<>(MAX_PENDING_PROACTIVE_COMPANIONS);
    final Set<String> ownedMediaSourceIds = new LinkedHashSet<>();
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

    /** 当前是否处于静默陪伴观察态（仅在通道支持手动轮次与转写控制、非显式按住/文本提问、非已授权系统主动播报且未经核心语义仲裁放行时生效）。 */
    boolean isSilentAmbientObservation() {
        return isAmbientCompanionMode()
                && supportsManualTurnControl()
                && !isExplicitInstantTurn()
                && !turnEngine.isNonConversationalDelivery()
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

    /** 为当前用户语音回合写入最终转写文本消息。 */
    @NonNull
    AgentMessage upsertTurnUserTranscript(
            @NonNull String text,
            @NonNull String agentId,
            @Nullable String modelLabel,
            long nowMs) {
        ContentPart.AudioTranscript transcriptPart = new ContentPart.AudioTranscript(text, true);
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

    /**
     * 在落盘或更新 {@link AgentMessage.Role#TOOL} 轨迹前，确保会话历史中存在成对的
     * {@link AgentMessage.Role#ASSISTANT}（{@link ContentPart.ToolInvocation}）记录，
     * 防止实时回合与文本回合共享历史时因孤立 {@code role=tool} 触发模型 400 拒签。
     */
    void recordAssistantToolInvocation(
            @NonNull String callId,
            @NonNull String toolName,
            @NonNull String argumentsJson,
            @NonNull String agentId,
            @Nullable String modelLabel,
            long nowMs) {
        String safeArgs = argumentsJson == null || argumentsJson.isBlank() ? "{}" : argumentsJson;
        // 幂等去重：若该 callId 已存在于历史 ASSISTANT(ToolInvocation) 中则不重复追加
        for (int i = sessionMessages.size() - 1; i >= 0; i--) {
            AgentMessage msg = sessionMessages.get(i);
            if (msg.role() == AgentMessage.Role.ASSISTANT && hasToolInvocation(msg, callId)) {
                return;
            }
        }
        // 合并同批次并行工具调用：跳过尾部仍在执行的当前批次 TOOL 消息，检查其紧邻前驱是否为 ASSISTANT(TOOL_CALLS)
        int candidateIdx = sessionMessages.size() - 1;
        while (candidateIdx >= 0
                && sessionMessages.get(candidateIdx).role() == AgentMessage.Role.TOOL
                && sessionMessages.get(candidateIdx).status() == AgentMessage.Status.STREAMING) {
            candidateIdx--;
        }
        ContentPart.ToolInvocation invocation = new ContentPart.ToolInvocation(callId, toolName, safeArgs);
        if (candidateIdx >= 0) {
            AgentMessage prev = sessionMessages.get(candidateIdx);
            if (prev.role() == AgentMessage.Role.ASSISTANT
                    && prev.finishReason() == AgentMessage.FinishReason.TOOL_CALLS) {
                List<ContentPart> nextParts = new ArrayList<>(prev.parts().size() + 1);
                nextParts.addAll(prev.parts());
                nextParts.add(invocation);
                sessionMessages.set(candidateIdx, new AgentMessage(
                        prev.id(),
                        prev.role(),
                        nextParts,
                        prev.status(),
                        prev.agentId() != null ? prev.agentId() : agentId,
                        prev.modelLabel() != null ? prev.modelLabel() : modelLabel,
                        prev.usage(),
                        prev.error(),
                        AgentMessage.FinishReason.TOOL_CALLS,
                        prev.createdAtMs(),
                        nowMs));
                sessionMessagesVersion++;
                return;
            }
        }
        String id = "rta_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        AgentMessage created = new AgentMessage(
                id,
                AgentMessage.Role.ASSISTANT,
                List.of(invocation),
                AgentMessage.Status.COMPLETE,
                agentId,
                modelLabel,
                AgentUsage.EMPTY,
                null,
                AgentMessage.FinishReason.TOOL_CALLS,
                nowMs,
                nowMs);
        appendSessionMessage(created);
    }

    private static boolean hasToolInvocation(@NonNull AgentMessage message, @NonNull String callId) {
        for (ContentPart part : message.parts()) {
            if (part instanceof ContentPart.ToolInvocation inv && callId.equals(inv.callId())) {
                return true;
            }
        }
        return false;
    }

    /**
     * 按 {@code callId} 原地创建或演化单条 {@link AgentMessage.Role#TOOL} 过程轨迹消息：
     * <ul>
     *   <li>保留同一 {@code id} 与 {@code createdAtMs}，避免“开始一条、完成又一条”的碎片；</li>
     *   <li>同步挂载 {@link ContentPart.ToolTrace}、可选 {@link ContentPart.ToolOutput} 与图片附件。</li>
     * </ul>
     */
    void upsertToolTraceMessage(
            @NonNull ContentPart.ToolTrace trace,
            @Nullable ContentPart.ToolOutput output,
            @NonNull List<ContentPart.Image> attachments,
            @NonNull String agentId,
            long nowMs) {
        List<ContentPart> parts = new ArrayList<>(2 + attachments.size());
        parts.add(trace);
        if (output != null) {
            parts.add(output);
        }
        parts.addAll(attachments);
        AgentMessage.Status msgStatus = trace.status().isActive()
                ? AgentMessage.Status.STREAMING
                : AgentMessage.Status.COMPLETE;
        for (int i = sessionMessages.size() - 1; i >= 0; i--) {
            AgentMessage existing = sessionMessages.get(i);
            if (existing.role() != AgentMessage.Role.TOOL) {
                continue;
            }
            ContentPart.ToolTrace existingTrace = findToolTrace(existing);
            if (existingTrace != null && trace.callId().equals(existingTrace.callId())) {
                AgentMessage updated = new AgentMessage(
                        existing.id(),
                        AgentMessage.Role.TOOL,
                        parts,
                        msgStatus,
                        existing.agentId() != null ? existing.agentId() : agentId,
                        existing.modelLabel(),
                        existing.usage(),
                        existing.error(),
                        msgStatus == AgentMessage.Status.COMPLETE ? AgentMessage.FinishReason.STOP : null,
                        existing.createdAtMs(),
                        nowMs);
                sessionMessages.set(i, updated);
                sessionMessagesVersion++;
                return;
            }
        }
        String id = "rtt_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        AgentMessage created = new AgentMessage(
                id,
                AgentMessage.Role.TOOL,
                parts,
                msgStatus,
                agentId,
                null,
                AgentUsage.EMPTY,
                null,
                msgStatus == AgentMessage.Status.COMPLETE ? AgentMessage.FinishReason.STOP : null,
                nowMs,
                nowMs);
        appendSessionMessage(created);
    }

    /**
     * 消费来自 {@code AgentEventBus(TopicId.TOOL)} 的 16 态引擎细粒度事件，原地刷新对应 {@code callId} 的运行中轨迹。
     *
     * @return 若匹配并发生可见字段变更则返回 {@code true}
     */
    boolean updateToolTraceFromBusEvent(@NonNull ToolExecutionEvent event, long nowMs) {
        for (int i = sessionMessages.size() - 1; i >= 0; i--) {
            AgentMessage existing = sessionMessages.get(i);
            if (existing.role() != AgentMessage.Role.TOOL) {
                continue;
            }
            ContentPart.ToolTrace current = findToolTrace(existing);
            if (current == null || !event.callId().equals(current.callId())) {
                continue;
            }
            if (current.status().isTerminal()) {
                return false;
            }
            ToolTraceStatus nextStatus = switch (event.state()) {
                case RECEIVED, VALIDATING, CIRCUIT_CHECK, HITL_EVAL -> ToolTraceStatus.PREPARING;
                case AWAITING_HUMAN -> ToolTraceStatus.AWAITING_APPROVAL;
                case EXECUTING, POST_PROCESSING -> ToolTraceStatus.EXECUTING;
                case RETRY_BACKOFF -> ToolTraceStatus.RETRYING;
                case CANCELLED -> ToolTraceStatus.CANCELLED;
                default -> current.status();
            };
            long elapsed = event.durationMs() > 0L
                    ? event.durationMs()
                    : Math.max(0L, nowMs - current.metrics().startedAtMs());
            ContentPart.ToolTrace nextTrace = current.withStatus(
                    nextStatus,
                    elapsed,
                    event.retryCount());
            if (nextTrace.status() == current.status()
                    && nextTrace.metrics().retryCount() == current.metrics().retryCount()) {
                return false;
            }
            List<ContentPart> nextParts = new ArrayList<>(existing.parts().size());
            nextParts.add(nextTrace);
            for (ContentPart part : existing.parts()) {
                if (!(part instanceof ContentPart.ToolTrace)) {
                    nextParts.add(part);
                }
            }
            AgentMessage.Status msgStatus = nextTrace.status().isActive()
                    ? AgentMessage.Status.STREAMING
                    : AgentMessage.Status.COMPLETE;
            AgentMessage updated = new AgentMessage(
                    existing.id(),
                    existing.role(),
                    nextParts,
                    msgStatus,
                    existing.agentId(),
                    existing.modelLabel(),
                    existing.usage(),
                    existing.error(),
                    msgStatus == AgentMessage.Status.COMPLETE ? AgentMessage.FinishReason.STOP : null,
                    existing.createdAtMs(),
                    nowMs);
            sessionMessages.set(i, updated);
            sessionMessagesVersion++;
            return true;
        }
        return false;
    }

    /** 移除静默仲裁工具的临时轨迹及其配对 {@code ASSISTANT(ToolInvocation)}，确保不污染可见对话时间线且零悬空调用。 */
    void removeToolTraceMessage(@NonNull String callId) {
        boolean changed = false;
        for (int i = sessionMessages.size() - 1; i >= 0; i--) {
            AgentMessage existing = sessionMessages.get(i);
            if (existing.role() == AgentMessage.Role.TOOL) {
                ContentPart.ToolTrace trace = findToolTrace(existing);
                if (trace != null && callId.equals(trace.callId())) {
                    sessionMessages.remove(i);
                    changed = true;
                }
            } else if (existing.role() == AgentMessage.Role.ASSISTANT && hasToolInvocation(existing, callId)) {
                List<ContentPart> remaining = new ArrayList<>(existing.parts().size());
                for (ContentPart part : existing.parts()) {
                    if (!(part instanceof ContentPart.ToolInvocation inv && callId.equals(inv.callId()))) {
                        remaining.add(part);
                    }
                }
                if (remaining.isEmpty()) {
                    sessionMessages.remove(i);
                } else {
                    sessionMessages.set(i, new AgentMessage(
                            existing.id(),
                            existing.role(),
                            remaining,
                            existing.status(),
                            existing.agentId(),
                            existing.modelLabel(),
                            existing.usage(),
                            existing.error(),
                            existing.finishReason(),
                            existing.createdAtMs(),
                            existing.updatedAtMs()));
                }
                changed = true;
            }
        }
        if (changed) {
            sessionMessagesVersion++;
        }
    }

    /** 在用户打断或通道关闭时将所有仍在运行的工具轨迹收敛为 {@link ToolTraceStatus#CANCELLED} 并补齐配对 {@link ContentPart.ToolOutput}，杜绝 UI 永久转圈或悬空调用。 */
    void cancelActiveToolTraces(long nowMs) {
        boolean changed = false;
        for (int i = sessionMessages.size() - 1; i >= 0; i--) {
            AgentMessage existing = sessionMessages.get(i);
            if (existing.role() != AgentMessage.Role.TOOL) {
                continue;
            }
            ContentPart.ToolTrace current = findToolTrace(existing);
            if (current == null || current.status().isTerminal()) {
                continue;
            }
            long elapsed = Math.max(0L, nowMs - current.metrics().startedAtMs());
            ContentPart.ToolTrace cancelled = current.withStatus(
                    ToolTraceStatus.CANCELLED,
                    elapsed,
                    current.metrics().retryCount());
            List<ContentPart> nextParts = new ArrayList<>(existing.parts().size() + 1);
            nextParts.add(cancelled);
            boolean hasToolOutput = false;
            for (ContentPart part : existing.parts()) {
                if (!(part instanceof ContentPart.ToolTrace)) {
                    nextParts.add(part);
                    if (part instanceof ContentPart.ToolOutput out && current.callId().equals(out.callId())) {
                        hasToolOutput = true;
                    }
                }
            }
            if (!hasToolOutput) {
                nextParts.add(new ContentPart.ToolOutput(
                        current.callId(),
                        current.toolName(),
                        "{\"ok\":false,\"error\":{\"code\":\"CANCELLED_BY_USER\",\"category\":\"PRECONDITION\","
                                + "\"retryable\":false,\"message\":\"User interrupted tool execution\"}}",
                        true));
            }
            sessionMessages.set(i, new AgentMessage(
                    existing.id(),
                    existing.role(),
                    nextParts,
                    AgentMessage.Status.COMPLETE,
                    existing.agentId(),
                    existing.modelLabel(),
                    existing.usage(),
                    existing.error(),
                    AgentMessage.FinishReason.CANCELLED,
                    existing.createdAtMs(),
                    nowMs));
            changed = true;
        }
        if (changed) {
            sessionMessagesVersion++;
        }
    }

    @Nullable
    private static ContentPart.ToolTrace findToolTrace(@NonNull AgentMessage message) {
        for (ContentPart part : message.parts()) {
            if (part instanceof ContentPart.ToolTrace trace) {
                return trace;
            }
        }
        return null;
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
        return turnPolicy == AgentTurnPolicy.BARGE_IN
                && outputProfile == AudioOutputProfile.VOICE_COMMUNICATION;
    }

    boolean requiresPlaybackUplinkGate() {
        return turnPolicy == AgentTurnPolicy.TURN_BY_TURN || !hasTrueHardwareAec();
    }

    boolean requiresManualHoldGate() {
        return activePlugin != null
                && activePlugin.realtimeBehavior().requiresManualHoldUplinkGate(mode, turnPolicy);
    }

    @NonNull
    AudioGateState currentAudioGate() {
        boolean sinkPlaying = audioSink != null && audioSink.isPlaying();
        return turnEngine.resolveAudioGate(
                logicalSession.phase(),
                muted,
                requiresManualHoldGate(),
                requiresPlaybackUplinkGate(),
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
        activeProactiveImageBytes = null;
        activeProactiveImageMimeType = null;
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

    void enqueueProactiveCompanion(@NonNull SessionSignal.DeliverProactiveCompanion proactive) {
        while (pendingProactiveCompanions.size() >= MAX_PENDING_PROACTIVE_COMPANIONS) {
            pendingProactiveCompanions.pollFirst();
        }
        pendingProactiveCompanions.addLast(proactive);
    }

    @NonNull
    RealtimeRuntimeStateView toRuntimeStateView() {
        if (sessionId == null) {
            return RealtimeRuntimeStateView.IDLE;
        }
        boolean visionUplinkActive = logicalSession.isRunning()
                && isTransportOpened()
                && activeEndpoint != null
                && activeEndpoint.descriptor().supports(ModelCapability.VISION_IMAGE)
                && !isAmbientCompanionMode()
                && (channel == null || channel.supportsInlineToolImageDelivery());
        return new RealtimeRuntimeStateView(
                logicalSession.isAlive(),
                logicalSession.isRunning(),
                logicalSession.isPaused(),
                logicalSession.isRunning() && turnEngine.isTurnInFlight(),
                sessionId,
                visionUplinkActive);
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
        pendingFollowupResponseOnOpen = false;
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
        activeProactiveImageBytes = null;
        activeProactiveImageMimeType = null;
        userTextBuffer.setLength(0);
        assistantTextBuffer.setLength(0);
        lastError = null;
        startedAtMs = 0L;
        seedContextCount = 0;
        pendingAudioFrames.clear();
        pendingSendContents.clear();
        pendingSystem2Insights.clear();
        pendingProactiveCompanions.clear();
        ownedMediaSourceIds.clear();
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
                turnPolicy,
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
