package com.yovo.biz_agent.internal.kernel.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.internal.kernel.perception.MediaPerceptionPort;
import com.yovo.biz_agent.internal.kernel.pipeline.AudioUplinkPipeline;
import com.yovo.biz_agent.internal.kernel.pipeline.PcmResampler;
import com.yovo.biz_agent.internal.kernel.security.GuardrailChain;
import com.yovo.biz_agent.internal.kernel.security.SecretRedactor;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.internal.port.ModelRoutingPort;
import com.yovo.biz_agent.internal.port.PolicyPort;
import com.yovo.biz_agent.internal.port.RealtimeDelegationPort;
import com.yovo.biz_agent.internal.port.ToolPort;
import com.yovo.biz_agent.model.media.PerceivedMediaFrame;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelDescriptor;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.policy.PolicyVerdict;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentTurnState;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.session.TurnActivityStage;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.tool.ToolCallOutput;
import com.yovo.biz_agent.model.tool.ToolCallRequest;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.Guardrail;
import com.yovo.biz_agent.spi.RealtimeBehaviorHook;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Executor;

/**
 * 实时通道下行事件路由器（统一经由 {@link ToolPort} 执行全部工具，基于 {@code activeTurnEpoch} 精确拦截打断后迟到帧）。
 */
final class RealtimeInboundRouter implements ModelGatewayPort.RealtimeListener {

    private static final String TAG = "RealtimeInboundRouter";

    interface Actions {
        void refreshLocalGatePolicy();

        void commitQueuedTurn(@Nullable String instructionsOverride);

        void flushPendingSendContents();

        void interruptPlaybackAndModel();

        void recordFinalizedTurn(@NonNull AgentMessage.Role role, @NonNull String text);

        void recordActualUsage(@NonNull AgentUsage usage);

        boolean allowProactiveResponse();

        void recordProactiveUtterance();

        void recordSilentAmbientObservation(@Nullable String text);

        void onSilentAmbientTranscriptCompleted(@NonNull String transcript, @Nullable String itemId);

        void deleteAmbientServerItem(@Nullable String itemId);

        boolean dispatchAsyncBackgroundTool(
                @NonNull ToolSpec toolSpec,
                @NonNull ToolCallRequest request,
                @NonNull ToolPort.ExecutionContext context);

        @Nullable
        String escalateToReasoner(
                @NonNull String goal,
                @Nullable String extraContext,
                int urgency);

        void onHandoffRequested(@NonNull String sessionId, @NonNull String targetCapabilityOrAgentId);

        void onGoAwayReceived(long gen, long timeLeftMs);

        void onGoAwayTurnDrained();

        void scheduleReconnect(long gen);

        void failSession(@NonNull AgentError error);

        void closeAfterDrain();

        void onCommitWatchdogTimeout();

        void onGenerationWatchdogTimeout();

        void onTurnSettledIdle();

        long nowMs();

        @Nullable
        Set<ModelCapability> resolveRealtimeCapabilities(@NonNull String baseUrl, @NonNull String modelId);

        @Nullable
        PerceivedMediaFrame captureFreshVisualFrameForDelegation();

        @NonNull
        List<ToolSpec> collectDelegatableTools();

        void publishSnapshot();
    }

    private final long gen;
    private final ResolvedModelEndpoint endpoint;
    private final boolean replayHistory;
    private final List<AgentMessage> replayTurns;
    private final RealtimeSessionState state;
    private final RealtimeReconnectPolicy reconnectPolicy;
    private final RealtimeDrainController drainController;
    private final AudioUplinkPipeline audioPipeline;
    private final MediaPerceptionPort mediaPerception;
    private final ModelRoutingPort modelRouter;
    private final ToolPort toolPort;
    private final GuardrailChain guardrailChain;
    @Nullable
    private final PolicyPort policyPort;
    @Nullable
    private final RealtimeDelegationPort delegationPort;
    private final AgentLogger logger;
    private final Executor actorExecutor;
    private final Actions actions;

    RealtimeInboundRouter(
            long gen,
            @NonNull ResolvedModelEndpoint endpoint,
            boolean replayHistory,
            @NonNull List<AgentMessage> replayTurns,
            @NonNull RealtimeSessionState state,
            @NonNull RealtimeReconnectPolicy reconnectPolicy,
            @NonNull RealtimeDrainController drainController,
            @NonNull AudioUplinkPipeline audioPipeline,
            @NonNull MediaPerceptionPort mediaPerception,
            @NonNull ModelRoutingPort modelRouter,
            @NonNull ToolPort toolPort,
            @NonNull GuardrailChain guardrailChain,
            @Nullable PolicyPort policyPort,
            @Nullable RealtimeDelegationPort delegationPort,
            @NonNull AgentLogger logger,
            @NonNull Executor actorExecutor,
            @NonNull Actions actions) {
        this.gen = gen;
        this.endpoint = endpoint;
        this.replayHistory = replayHistory;
        this.replayTurns = replayTurns;
        this.state = state;
        this.reconnectPolicy = reconnectPolicy;
        this.drainController = drainController;
        this.audioPipeline = audioPipeline;
        this.mediaPerception = mediaPerception;
        this.modelRouter = modelRouter;
        this.toolPort = toolPort;
        this.guardrailChain = guardrailChain;
        this.policyPort = policyPort;
        this.delegationPort = delegationPort;
        this.logger = logger;
        this.actorExecutor = actorExecutor;
        this.actions = actions;
    }

    @Override
    public void onOpened(int inputSampleRateHz, int outputSampleRateHz, boolean nativeFullDuplex) {
        actorExecutor.execute(() -> {
            if (!reconnectPolicy.isCurrent(gen) || state.activePlugin == null) {
                return;
            }
            reconnectPolicy.cancelConnectTimeout();
            modelRouter.recordSuccess(endpoint.descriptor().ref());
            reconnectPolicy.resetAttempts();

            state.inputSampleRateHz = inputSampleRateHz > 0 ? inputSampleRateHz : 24_000;
            state.outputSampleRateHz = outputSampleRateHz > 0 ? outputSampleRateHz : 24_000;
            state.nativeFullDuplexChannel = nativeFullDuplex
                    || (state.channel != null && state.channel.nativeFullDuplex());
            state.audioBytesSinceLastCommit = 0L;
            state.turnEngine.clearUplinkCommitState();
            state.transportFsm.clearGoAwayDrain();
            state.responseLedger.resetAll();
            state.toolBridge.clear();
            state.lastError = null;

            // 重连/换轨后复位遗留的响应态，确保 TurnEngine 绝不会卡死在 SPEAKING/THINKING
            if (!state.turnEngine.isExplicitHoldActive() && !state.turnEngine.isCommitQueuedPreConnect()) {
                state.turnEngine.onTurnSettled("transport_opened", "mode=" + state.mode);
            }

            state.transportFsm.onTransportOpened("gen=" + gen
                    + ",inRate=" + state.inputSampleRateHz
                    + ",outRate=" + state.outputSampleRateHz
                    + ",manualTurn=" + state.supportsManualTurnControl()
                    + ",nativeFullDuplex=" + state.nativeFullDuplexChannel);

            audioPipeline.setTargetSampleRateHz(state.inputSampleRateHz);
            actions.refreshLocalGatePolicy();

            if (replayHistory && state.channel != null && !replayTurns.isEmpty()) {
                if (state.channel.supportsLiveContextInjection()) {
                    // 原生全双工通道重连历史通过 silent thinking 静默回注，绝不走 commentary 避免复述朗读旧对话
                    String silentSummary = buildCompactReplaySummary(replayTurns);
                    if (!silentSummary.isEmpty()) {
                        state.channel.appendThinking(silentSummary, null);
                    }
                } else {
                    for (AgentMessage m : replayTurns) {
                        String txt = m.plainText().trim();
                        if (!txt.isEmpty()
                                && (m.role() == AgentMessage.Role.USER || m.role() == AgentMessage.Role.ASSISTANT)) {
                            state.channel.sendText(m.role() == AgentMessage.Role.USER ? "user" : "assistant", txt);
                        }
                    }
                }
            }

            boolean gatedStandby = state.logicalSession.isPaused()
                    || (state.requiresManualHoldGate()
                    && !state.turnEngine.isExplicitHoldActive()
                    && !state.turnEngine.isCommitQueuedPreConnect());
            int flushedFrames = 0;
            int discardedFrames = 0;
            if (gatedStandby) {
                discardedFrames = state.pendingAudioFrames.size();
                state.pendingAudioFrames.clear();
                if (state.channel != null
                        && (state.muted || state.logicalSession.isPaused() || !state.supportsManualTurnControl())) {
                    state.channel.muteInput(true);
                }
            } else {
                if (state.muted && state.channel != null) {
                    state.channel.muteInput(true);
                } else if (!state.supportsManualTurnControl() && state.channel != null) {
                    state.channel.muteInput(false);
                }
                while (!state.pendingAudioFrames.isEmpty() && state.channel != null) {
                    RealtimeSessionState.PendingAudioChunk chunk = state.pendingAudioFrames.pollFirst();
                    if (chunk != null && chunk.pcm16().length > 0) {
                        byte[] aligned = chunk.sampleRateHz() == state.inputSampleRateHz
                                ? chunk.pcm16()
                                : PcmResampler.resampleMonoPcm16(
                                        chunk.pcm16(), chunk.sampleRateHz(), state.inputSampleRateHz);
                        if (aligned.length > 0) {
                            state.channel.sendAudio(aligned);
                            state.audioBytesSinceLastCommit += aligned.length;
                            state.turnAudioBytesSent += aligned.length;
                            state.totalAudioFramesSent++;
                            flushedFrames++;
                        }
                    }
                }
            }

            logger.i(TAG, "Realtime opened inRate=" + state.inputSampleRateHz
                    + " outRate=" + state.outputSampleRateHz
                    + " flushedFrames=" + flushedFrames
                    + " discardedFrames=" + discardedFrames
                    + " flushedBytes=" + state.audioBytesSinceLastCommit
                    + " turnState=" + state.turnEngine.turnState());

            if (state.turnEngine.isCommitQueuedPreConnect() && state.channel != null
                    && state.logicalSession.isRunning()) {
                String instr = state.pendingCommitInstructions;
                state.pendingCommitInstructions = null;
                actions.commitQueuedTurn(instr);
            } else if (state.logicalSession.isRunning() && !state.pendingSendContents.isEmpty()) {
                actions.flushPendingSendContents();
            }
            actions.publishSnapshot();
        });
    }

    @Override
    public void onEffectiveModelResolved(@NonNull String effectiveModelId) {
        actorExecutor.execute(() -> {
            if (!reconnectPolicy.isCurrent(gen) || state.activeEndpoint == null) {
                return;
            }
            ModelDescriptor cur = state.activeEndpoint.descriptor();
            if (effectiveModelId.equals(cur.ref().modelId())) {
                return;
            }
            Set<ModelCapability> refreshedCaps = actions.resolveRealtimeCapabilities(
                    state.activeEndpoint.baseUrl(), effectiveModelId);
            Set<ModelCapability> nextCaps = refreshedCaps != null && !refreshedCaps.isEmpty()
                    ? refreshedCaps : cur.capabilities();
            ModelRef updatedRef = new ModelRef(cur.ref().providerId(), effectiveModelId);
            ModelDescriptor updatedDesc = new ModelDescriptor(
                    updatedRef,
                    cur.displayName(),
                    effectiveModelId,
                    cur.transportKind(),
                    cur.tier(),
                    nextCaps,
                    cur.contextWindow(),
                    cur.maxOutputTokens(),
                    cur.configured());
            state.activeEndpoint = new ResolvedModelEndpoint(
                    updatedDesc,
                    state.activeEndpoint.baseUrl(),
                    state.activeEndpoint.apiKey(),
                    state.activeEndpoint.protocolId(),
                    state.activeEndpoint.voice());
            mediaPerception.updateModelCapabilities(nextCaps);
            actions.publishSnapshot();
        });
    }

    @Override
    public void onResumptionHandleUpdated(@NonNull String handle) {
        actorExecutor.execute(() -> {
            if (!reconnectPolicy.isCurrent(gen)) {
                return;
            }
            state.logicalSession.updateResumptionHandle(handle);
            actions.publishSnapshot();
        });
    }

    @Override
    public void onGoAway(long timeLeftMs) {
        actorExecutor.execute(() -> {
            if (!reconnectPolicy.isCurrent(gen)) {
                return;
            }
            logger.i(TAG, "Received server GoAway timeLeftMs=" + timeLeftMs);
            actions.onGoAwayReceived(gen, timeLeftMs);
        });
    }

    @Override
    public void onSpeechStarted() {
        actorExecutor.execute(() -> {
            if (!reconnectPolicy.isCurrent(gen) || state.logicalSession.isPaused()) {
                return;
            }
            boolean playbackActive = state.turnEngine.isResponseActive()
                    || state.turnEngine.isDrainingPlayback()
                    || (state.audioSink != null && state.audioSink.isPlaying());
            boolean hasTrueAec = state.hasTrueHardwareAec();
            if (playbackActive && !hasTrueAec) {
                logger.i(TAG, "Ignoring speech_started during playback (turn=" + state.turnEngine.turnState()
                        + " duplex=" + state.duplex + " profile=" + state.outputProfile + ")");
                return;
            }
            if (state.turnEngine.isExplicitHoldActive()) {
                return;
            }
            if (state.isSilentAmbientObservation()) {
                state.ambientController.stagingBuffer().setLength(0);
                logger.i(TAG, "Ambient background speech started (keeping silent observing UI)");
                return;
            }
            state.responseLedger.clearExpirationFence();
            drainController.cancelPlaybackPoll();
            if (hasTrueAec && playbackActive) {
                actions.interruptPlaybackAndModel();
                state.turnEngine.onAtomicInterrupt("barge_in_speech_started", "");
            }
            if (!state.turnEngine.isResponseActive()) {
                state.resetTurnCountersAndLiveText();
                if (!state.muted) {
                    state.turnEngine.onServerSpeechStarted();
                }
            }
            actions.publishSnapshot();
        });
    }

    @Override
    public void onSpeechStopped() {
        actorExecutor.execute(() -> {
            if (!reconnectPolicy.isCurrent(gen) || state.logicalSession.isPaused()) {
                return;
            }
            boolean playbackActive = state.turnEngine.isResponseActive()
                    || state.turnEngine.isDrainingPlayback()
                    || (state.audioSink != null && state.audioSink.isPlaying());
            if (state.isSilentAmbientObservation()) {
                logger.i(TAG, "Ambient background speech stopped (awaiting transcript for core arbitration)");
                return;
            }
            if (!state.muted && !playbackActive && !state.turnEngine.isExplicitHoldActive()) {
                state.turnEngine.onServerSpeechStopped();
                state.turnEngine.armCommitWatchdog(actions::onCommitWatchdogTimeout);
                actions.publishSnapshot();
            }
        });
    }

    @Override
    public void onInputCommitted() {
        onInputCommitted(null);
    }

    @Override
    public void onInputCommitted(@Nullable String itemId) {
        actorExecutor.execute(() -> {
            if (!reconnectPolicy.isCurrent(gen)) {
                return;
            }
            long prevBytes = state.audioBytesSinceLastCommit;
            state.audioBytesSinceLastCommit = 0L;
            if (state.turnEngine.isExplicitHoldActive()) {
                state.turnEngine.markServerAudioCommitted();
            } else if (state.isSilentAmbientObservation() && itemId != null && !itemId.isBlank()) {
                state.ambientController.trackPendingServerItem(itemId);
            }
            logger.i(TAG, "Server committed input_audio_buffer prevBytes=" + prevBytes
                    + " turn=" + state.turnEngine.turnState()
                    + " origin=" + state.turnEngine.origin()
                    + (itemId != null ? " itemId=" + itemId : ""));
            if (state.turnEngine.turnState() == AgentTurnState.THINKING
                    && !state.turnEngine.isExplicitHoldActive()
                    && !state.toolBridge.hasInFlightTools()) {
                state.turnEngine.setActivityStage(TurnActivityStage.THINKING_FAST, null);
                state.turnEngine.armGenerationWatchdog(actions::onGenerationWatchdogTimeout);
                actions.publishSnapshot();
            }
        });
    }

    @Override
    public void onResponseCreated() {
        onResponseCreated(null);
    }

    @Override
    public void onResponseCreated(@Nullable String responseId) {
        final long capturedEpoch = state.currentTurnEpoch();
        actorExecutor.execute(() -> {
            if (!reconnectPolicy.isCurrent(gen) || capturedEpoch != state.currentTurnEpoch()) {
                return;
            }
            if (state.logicalSession.isPaused()) {
                state.responseLedger.markDisposed(ActiveResponseLedger.ResponseDisposition.CANCELLED_BY_PAUSE);
                if (state.isTransportOpened() && state.channel != null) {
                    state.channel.cancelResponse();
                }
                return;
            }
            if (state.responseLedger.consumeMatchingExpirationFence(
                    actions.nowMs(),
                    state.turnEngine.turnSeq(),
                    state.turnEngine.origin() == TurnEngine.TurnOrigin.NONE)) {
                if (state.isTransportOpened() && state.channel != null) {
                    state.channel.cancelResponse();
                }
                logger.w(TAG, "Discarded expired late response via turn fence responseId=" + responseId);
                return;
            }
            if (state.isSilentAmbientObservation()) {
                state.responseLedger.markDisposed(ActiveResponseLedger.ResponseDisposition.SUPPRESSED_AMBIENT);
                state.liveAssistantText = null;
                state.assistantTextBuffer.setLength(0);
                if (state.isTransportOpened() && state.channel != null) {
                    state.channel.cancelResponse();
                }
                logger.i(TAG, "Cancelled unsolicited ambient response (awaiting core semantic arbitration)");
                return;
            }
            if (state.isAmbientCompanionMode() && !state.isExplicitInstantTurn()
                    && !state.ambientController.isPromotedForTurn()
                    && !actions.allowProactiveResponse()) {
                state.responseLedger.markDisposed(ActiveResponseLedger.ResponseDisposition.SUPPRESSED_AMBIENT);
                if (state.isTransportOpened() && state.channel != null) {
                    state.channel.cancelResponse();
                }
                actions.recordSilentAmbientObservation(
                        state.liveUserText != null ? state.liveUserText : state.lastTurnUserText);
                state.liveAssistantText = null;
                state.assistantTextBuffer.setLength(0);
                state.turnEngine.onTurnSettled("proactivity_suppressed", "");
                actions.publishSnapshot();
                return;
            }
            state.responseLedger.beginActive(state.currentTurnEpoch(), responseId);
            state.lastError = null;
            drainController.onResponseStarted();
            state.assistantTextBuffer.setLength(0);
            state.liveAssistantText = null;
            state.turnEngine.onGenerating("response_created", "responseId=" + responseId);
            if (!state.toolBridge.hasInFlightTools()) {
                state.turnEngine.armGenerationWatchdog(actions::onGenerationWatchdogTimeout);
            }
            actions.publishSnapshot();
        });
    }

    @Override
    public void onAudioDelta(@NonNull String itemId, int contentIndex, @NonNull byte[] pcm16) {
        onAudioDelta(null, itemId, contentIndex, pcm16);
    }

    @Override
    public void onAudioDelta(
            @Nullable String responseId,
            @NonNull String itemId,
            int contentIndex,
            @NonNull byte[] pcm16) {
        final long capturedEpoch = state.currentTurnEpoch();
        actorExecutor.execute(() -> {
            if (!reconnectPolicy.isCurrent(gen)
                    || capturedEpoch != state.currentTurnEpoch()
                    || state.logicalSession.isPaused()
                    || state.isSilentAmbientObservation()) {
                return;
            }
            if (state.nativeFullDuplexChannel
                    && state.responseLedger.isLiveInterruptSuppressed(actions.nowMs())) {
                return;
            }
            if (state.responseLedger.isSuppressedOrSilenced()) {
                return;
            }
            if (isStaleResponseFrame(responseId)) {
                return;
            }
            if (state.nativeFullDuplexChannel) {
                boolean continuousLiveStream = !state.supportsManualTurnControl();
                if (continuousLiveStream && !hasAudiblePcm16Energy(pcm16)) {
                    if (state.turnEngine.turnState() == AgentTurnState.SPEAKING && state.audioSink != null) {
                        // 正在播报期间的词间短停顿保持平滑写入，但不刷新 liveAudioIdle 定时器，
                        // 让连续数字静音帧在 1.2s 后自然触发 live_audio_idle 收敛回 IDLE 并重开麦克风闸门。
                        if (!state.audioSinkStarted) {
                            state.audioSink.start(state.outputSampleRateHz, state.outputProfile);
                            state.audioSinkStarted = true;
                        }
                        state.audioSink.writePcm16(pcm16, itemId, contentIndex);
                    }
                    return;
                }
                if (!state.turnEngine.isResponseActive()) {
                    if (state.isAmbientCompanionMode() && !state.isExplicitInstantTurn()
                            && !state.ambientController.isPromotedForTurn()
                            && !actions.allowProactiveResponse()) {
                        state.responseLedger.markDisposed(ActiveResponseLedger.ResponseDisposition.SUPPRESSED_AMBIENT);
                        return;
                    }
                    state.responseLedger.adoptLiveStreamIfUnbound(state.currentTurnEpoch());
                    drainController.onResponseStarted();
                } else if (!state.responseLedger.hasActiveResponse()) {
                    // 原生全双工通道在 ActivityEnd 进入 THINKING 后可能省略 onResponseCreated 直接推音频帧
                    state.responseLedger.adoptLiveStreamIfUnbound(state.currentTurnEpoch());
                    drainController.onResponseStarted();
                }
            }
            if (!state.responseLedger.matchesEpoch(state.currentTurnEpoch())) {
                return;
            }
            if (state.isAmbientCompanionMode() && !state.isExplicitInstantTurn()
                    && state.ambientController.tryDebitProactiveBudgetForTurn()) {
                actions.recordProactiveUtterance();
            }
            state.responseLedger.attachAudioItem(itemId, contentIndex);
            if (state.audioSink != null) {
                if (!state.audioSinkStarted) {
                    state.audioSink.start(state.outputSampleRateHz, state.outputProfile);
                    state.audioSinkStarted = true;
                }
                state.audioSink.writePcm16(pcm16, itemId, contentIndex);
            }
            mediaPerception.onAssistantSpeakingChanged(true);
            if (state.turnEngine.turnState() != AgentTurnState.SPEAKING) {
                state.turnEngine.onSpeaking("audio_delta_first", "itemId=" + itemId);
                actions.publishSnapshot();
            }
            if (state.nativeFullDuplexChannel) {
                final long idleEpoch = state.currentTurnEpoch();
                state.turnEngine.touchLiveAudioIdleDetector(() -> {
                    if (idleEpoch == state.currentTurnEpoch()) {
                        finishModelResponseOutput("live_audio_idle");
                    }
                });
            }
        });
    }

    @Override
    public void onAssistantTranscriptDelta(@NonNull String delta) {
        onAssistantTranscriptDelta(null, delta);
    }

    @Override
    public void onAssistantTranscriptDelta(@Nullable String responseId, @NonNull String delta) {
        final long capturedEpoch = state.currentTurnEpoch();
        actorExecutor.execute(() -> {
            if (!reconnectPolicy.isCurrent(gen)
                    || capturedEpoch != state.currentTurnEpoch()
                    || state.responseLedger.isSuppressedOrSilenced()
                    || state.logicalSession.isPaused()
                    || state.isSilentAmbientObservation()) {
                return;
            }
            if (isStaleResponseFrame(responseId)) {
                return;
            }
            if (state.responseLedger.responseEpoch() != -1L
                    && !state.responseLedger.matchesEpoch(state.currentTurnEpoch())) {
                return;
            }
            state.assistantTextBuffer.append(delta);
            state.liveAssistantText = sanitizeOutput(state.assistantTextBuffer.toString());
            actions.publishSnapshot();
        });
    }

    @Override
    public void onAssistantTranscriptDone(@NonNull String fullText) {
        final long capturedEpoch = state.currentTurnEpoch();
        actorExecutor.execute(() -> {
            if (!reconnectPolicy.isCurrent(gen)
                    || capturedEpoch != state.currentTurnEpoch()
                    || state.responseLedger.isSuppressedOrSilenced()
                    || state.logicalSession.isPaused()
                    || state.isSilentAmbientObservation()) {
                return;
            }
            if (state.responseLedger.responseEpoch() != -1L
                    && !state.responseLedger.matchesEpoch(state.currentTurnEpoch())) {
                return;
            }
            state.assistantTextBuffer.setLength(0);
            state.liveAssistantText = null;
            String clean = sanitizeOutput(fullText.trim());
            if (!clean.isEmpty()) {
                actions.recordFinalizedTurn(AgentMessage.Role.ASSISTANT, clean);
            }
            actions.publishSnapshot();
        });
    }

    @Override
    public void onUserTranscriptDelta(@NonNull String delta) {
        actorExecutor.execute(() -> {
            if (!reconnectPolicy.isCurrent(gen) || delta.isEmpty() || state.logicalSession.isPaused()) {
                return;
            }
            if (state.isSilentAmbientObservation()) {
                state.ambientController.stagingBuffer().append(delta);
                return;
            }
            state.responseLedger.clearLiveInterruptSuppression();
            state.userTextBuffer.append(delta);
            state.liveUserText = redactText(state.userTextBuffer.toString());
            state.lastTurnUserText = state.liveUserText;
            actions.publishSnapshot();
        });
    }

    @Override
    public void onUserTranscriptDone(@NonNull String fullText) {
        onUserTranscriptDone(fullText, null);
    }

    @Override
    public void onUserTranscriptDone(@NonNull String fullText, @Nullable String itemId) {
        actorExecutor.execute(() -> {
            if (!reconnectPolicy.isCurrent(gen) || state.logicalSession.isPaused()) {
                return;
            }
            if (state.ambientController.isSuppressedLocally(itemId)) {
                return;
            }
            if (state.isSilentAmbientObservation()) {
                state.ambientController.stagingBuffer().setLength(0);
                String evaluated = evaluateUserTranscriptInput(fullText.trim());
                if (evaluated == null || evaluated.isEmpty()) {
                    actions.deleteAmbientServerItem(itemId);
                } else {
                    actions.onSilentAmbientTranscriptCompleted(evaluated, itemId);
                }
                return;
            }
            state.responseLedger.clearLiveInterruptSuppression();
            state.userTextBuffer.setLength(0);
            state.liveUserText = null;
            String evaluated = evaluateUserTranscriptInput(fullText.trim());
            if (evaluated != null && !evaluated.isEmpty()) {
                state.lastTurnUserText = evaluated;
                actions.recordFinalizedTurn(AgentMessage.Role.USER, evaluated);
            } else if (!fullText.trim().isEmpty()) {
                // 输入策略阻断：撤销当前未落盘响应并保持实时会话安全
                if (state.isTransportOpened() && state.channel != null) {
                    state.channel.cancelResponse();
                }
            }
            actions.publishSnapshot();
        });
    }

    private boolean isStaleResponseFrame(@Nullable String responseId) {
        if (state.responseLedger.isStaleFrame(responseId)) {
            return true;
        }
        return !state.turnEngine.isResponseActive() && state.responseLedger.responseId() != null;
    }

    /**
     * 判定 16-bit LE PCM 帧是否包含有效语音能量，过滤全双工 Live 通道在静默期持续下发的数字静音/底噪帧。
     */
    static boolean hasAudiblePcm16Energy(@NonNull byte[] pcm16) {
        int samples = pcm16.length / 2;
        if (samples <= 0) {
            return false;
        }
        int peak = 0;
        long sumSq = 0L;
        for (int i = 0; i + 1 < pcm16.length; i += 2) {
            int s = (pcm16[i] & 0xFF) | (pcm16[i + 1] << 8);
            int abs = s < 0 ? -s : s;
            if (abs > peak) {
                peak = abs;
            }
            sumSq += (long) s * (long) s;
        }
        double rms = Math.sqrt((double) sumSq / samples);
        return peak >= 280 && rms >= 85.0;
    }

    @Nullable
    private String evaluateUserTranscriptInput(@NonNull String rawTrimmed) {
        if (rawTrimmed.isEmpty()) {
            return "";
        }
        if (policyPort != null && state.activePlugin != null && state.sessionId != null) {
            PolicyPort.PolicyContext ctx = new PolicyPort.PolicyContext(
                    state.traceId,
                    "rt_run_" + state.sessionId + "_" + state.currentTurnEpoch(),
                    state.sessionId,
                    state.activePlugin.spec().descriptor().id());
            PolicyVerdict verdict = policyPort.evaluateInput(
                    ctx,
                    rawTrimmed,
                    state.activePlugin.spec().guardrailIds());
            if (verdict instanceof PolicyVerdict.Deny deny) {
                logger.w(TAG, "Realtime user transcript blocked by policy: code=" + deny.ruleId());
                return null;
            }
            if (verdict instanceof PolicyVerdict.Allow allow && allow.sanitizedPayload() != null) {
                return policyPort.redactText(allow.sanitizedPayload());
            }
            return policyPort.redactText(rawTrimmed);
        }
        return SecretRedactor.redact(rawTrimmed);
    }

    @NonNull
    private String sanitizeOutput(@NonNull String raw) {
        if (policyPort != null && state.activePlugin != null && state.sessionId != null) {
            PolicyPort.PolicyContext ctx = new PolicyPort.PolicyContext(
                    state.traceId,
                    "rt_run_" + state.sessionId + "_" + state.currentTurnEpoch(),
                    state.sessionId,
                    state.activePlugin.spec().descriptor().id());
            PolicyVerdict verdict = policyPort.evaluateModelOutput(
                    ctx,
                    raw,
                    state.activePlugin.spec().guardrailIds());
            if (verdict instanceof PolicyVerdict.Deny) {
                return "";
            }
            if (verdict instanceof PolicyVerdict.Allow allow && allow.sanitizedPayload() != null) {
                return allow.sanitizedPayload();
            }
            return policyPort.redactText(raw);
        }
        String redacted = SecretRedactor.redact(raw);
        if (state.activePlugin == null || state.sessionId == null) {
            return redacted;
        }
        Guardrail.Result outCheck = guardrailChain.evaluateChain(
                state.activePlugin.spec().guardrailIds(),
                new Guardrail.Context(
                        Guardrail.Phase.OUTPUT,
                        state.activePlugin.spec().descriptor().id(),
                        state.sessionId,
                        redacted,
                        state.logicalSession.isAlive(),
                        state.networkAvailable));
        if (outCheck instanceof Guardrail.Result.Allow allow && allow.sanitizedText() != null) {
            return allow.sanitizedText();
        }
        if (outCheck instanceof Guardrail.Result.Block) {
            return "";
        }
        return redacted;
    }

    @NonNull
    private String redactText(@NonNull String raw) {
        return policyPort != null ? policyPort.redactText(raw) : SecretRedactor.redact(raw);
    }

    @Override
    public void onToolCall(@NonNull String callId, @NonNull String name, @NonNull String argumentsJson) {
        final long capturedEpoch = state.currentTurnEpoch();
        actorExecutor.execute(() -> {
            if (!reconnectPolicy.isCurrent(gen)
                    || capturedEpoch != state.currentTurnEpoch()
                    || state.activePlugin == null
                    || state.sessionId == null) {
                return;
            }
            Set<ModelCapability> activeCaps = state.activeEndpoint != null
                    ? state.activeEndpoint.descriptor().capabilities() : Set.of();
            List<ToolSpec> visibleTools = toolPort.listVisibleTools(
                    state.activePlugin.spec().toolPolicy(),
                    state.activePlugin.spec().privateTools(),
                    activeCaps);
            ToolCallRequest request = new ToolCallRequest(callId, name, argumentsJson);
            String runId = "rt_run_" + state.sessionId + "_" + capturedEpoch;
            ToolPort.ExecutionContext execCtx = new ToolPort.ExecutionContext(
                    state.traceId != null ? state.traceId : "",
                    runId,
                    state.sessionId,
                    state.activePlugin.spec().descriptor().id(),
                    state.activeEndpoint != null ? state.activeEndpoint.descriptor().ref().key() : null,
                    state.activePlugin.spec().toolPolicy(),
                    state.activePlugin.spec().privateTools(),
                    activeCaps,
                    state.activePlugin.spec().guardrailIds(),
                    () -> !reconnectPolicy.isCurrent(gen) || capturedEpoch != state.currentTurnEpoch());

            ToolSpec matchedSpec = null;
            for (ToolSpec candidate : visibleTools) {
                if (candidate.name().equals(name)) {
                    matchedSpec = candidate;
                    break;
                }
            }
            if (matchedSpec != null && matchedSpec.asyncBackground()) {
                if (actions.dispatchAsyncBackgroundTool(matchedSpec, request, execCtx)) {
                    if (state.channel != null) {
                        state.channel.sendToolOutput(callId,
                                "{\"accepted\":true,\"status\":\"running_in_background\","
                                        + "\"note\":\"Task dispatched to background loop; briefly acknowledge and continue.\"}");
                        state.channel.createResponse(null);
                    }
                    return;
                }
            }

            state.toolBridge.onToolStarted(callId, name, matchedSpec, actions.nowMs());
            state.responseLedger.adoptLiveStreamIfUnbound(capturedEpoch);
            // 工具与 HITL 审批期间挂起生成看门狗，防止 25s 看门狗误杀长工具或 60s 审批窗口
            state.turnEngine.suspendWatchdogsForTools();
            state.turnEngine.onGenerating(
                    "tool_call_started",
                    "callId=" + callId + ",tool=" + name,
                    TurnActivityStage.EXECUTING_TOOL);
            actions.publishSnapshot();

            toolPort.executeSingle(request, execCtx, (ToolCallOutput toolOutput) ->
                    actorExecutor.execute(() -> {
                        if (!reconnectPolicy.isCurrent(gen)
                                || capturedEpoch != state.currentTurnEpoch()
                                || state.channel == null
                                || state.activePlugin == null) {
                            return;
                        }
                        state.toolBridge.onToolFinished(callId);
                        ToolOutcome outcome = toolOutput.outcome();
                        if (outcome instanceof ToolOutcome.Silence silence) {
                            state.channel.sendToolOutput(callId, silence.resultJson());
                            actions.recordSilentAmbientObservation(
                                    state.liveUserText != null ? state.liveUserText : state.lastTurnUserText);
                            state.responseLedger.markDisposed(ActiveResponseLedger.ResponseDisposition.SILENCED_BY_TOOL);
                            state.ambientController.settleTurn();
                            state.liveAssistantText = null;
                            state.liveUserText = null;
                            state.assistantTextBuffer.setLength(0);
                            drainController.cancelPlaybackPoll();
                            mediaPerception.onAssistantSpeakingChanged(false);
                            if (!state.toolBridge.hasInFlightTools()) {
                                state.turnEngine.onTurnSettled("tool_stay_silent", "");
                                actions.onTurnSettledIdle();
                            }
                            actions.publishSnapshot();
                        } else if (outcome instanceof ToolOutcome.EscalateToReasoner esc) {
                            String taskId = actions.escalateToReasoner(esc.goal(), esc.extraContext(), esc.urgency());
                            String replyJson = taskId != null && !taskId.isBlank()
                                    ? "{\"accepted\":true,\"status\":\"running_in_background\",\"task_id\":\""
                                            + taskId + "\",\"note\":\"System 2 reasoning started asynchronously; briefly reassure the user and continue.\"}"
                                    : "{\"accepted\":false,\"error\":\"REASONER_UNAVAILABLE\"}";
                            state.channel.sendToolOutput(callId, replyJson);
                            if (!state.toolBridge.hasInFlightTools()) {
                                state.turnEngine.onGenerating(
                                        "tool_escalated_to_reasoner",
                                        "callId=" + callId + ",taskId=" + taskId,
                                        TurnActivityStage.DELEGATING);
                                state.turnEngine.armGenerationWatchdog(actions::onGenerationWatchdogTimeout);
                                state.channel.createResponse(null);
                                actions.publishSnapshot();
                            }
                        } else if (outcome instanceof ToolOutcome.Handoff handoff) {
                            state.channel.sendToolOutput(callId, "{\"handoff\":true}");
                            state.turnEngine.setActivityStage(TurnActivityStage.HANDING_OFF, handoff.targetCapabilityOrAgentId());
                            actions.publishSnapshot();
                            actions.onHandoffRequested(state.sessionId, handoff.targetCapabilityOrAgentId());
                        } else if (outcome instanceof ToolOutcome.Respond respond) {
                            for (ContentPart att : respond.attachments()) {
                                if (att instanceof ContentPart.Image img
                                        && state.activeEndpoint != null
                                        && state.activeEndpoint.descriptor().supports(ModelCapability.VISION_IMAGE)) {
                                    state.channel.sendImage(img.data(), img.mimeType());
                                }
                            }
                            state.channel.sendToolOutput(callId, respond.resultJson());
                            if (!state.toolBridge.hasInFlightTools()) {
                                state.turnEngine.onGenerating(
                                        "tool_output_submitted",
                                        "callId=" + callId + ",tool=" + name,
                                        TurnActivityStage.THINKING_FAST);
                                state.turnEngine.armGenerationWatchdog(actions::onGenerationWatchdogTimeout);
                                state.channel.createResponse(null);
                                actions.publishSnapshot();
                            }
                        } else if (outcome instanceof ToolOutcome.Failure failure) {
                            state.channel.sendToolOutput(callId, encodeToolFailureJson(failure));
                            if (!state.toolBridge.hasInFlightTools()) {
                                state.turnEngine.onGenerating(
                                        "tool_failure_submitted",
                                        "callId=" + callId + ",error=" + failure.errorCode(),
                                        TurnActivityStage.THINKING_FAST);
                                state.turnEngine.armGenerationWatchdog(actions::onGenerationWatchdogTimeout);
                                state.channel.createResponse(null);
                                actions.publishSnapshot();
                            }
                        }
                    }));
        });
    }

    @NonNull
    private static String encodeToolFailureJson(@NonNull ToolOutcome.Failure failure) {
        try {
            return new JSONObject()
                    .put("ok", false)
                    .put("error", failure.errorCode())
                    .put("message", failure.message())
                    .toString();
        } catch (JSONException ignored) {
            return "{\"ok\":false,\"error\":\"TOOL_ERROR\"}";
        }
    }

    @Override
    public void onDelegationCreated(
            @NonNull String delegationId,
            @NonNull String delegationType,
            @Nullable String target,
            @Nullable String payloadJson) {
        actorExecutor.execute(() -> {
            if (!reconnectPolicy.isCurrent(gen)
                    || state.activePlugin == null
                    || state.sessionId == null
                    || state.channel == null) {
                return;
            }
            // 仅接管客户端委派（OpenAI responses 托管委派由云端自行闭环，仅做状态观测）
            if ("responses".equalsIgnoreCase(target)) {
                logger.i(TAG, "Observed server-managed responses delegation id=" + delegationId);
                state.turnEngine.setActivityStage(TurnActivityStage.DELEGATING, delegationId);
                actions.publishSnapshot();
                return;
            }
            state.responseLedger.clearLiveInterruptSuppression();
            // 遵循全双工客户端委派规范：第一时间下发静默 thinking 确认，抑制快脑自行猜测或空口承诺
            if (state.channel.supportsLiveContextInjection()) {
                state.channel.appendThinking(
                        "Backend agent accepted this request and is checking available tools and context.",
                        delegationId);
            }
            state.turnEngine.setActivityStage(TurnActivityStage.DELEGATING, delegationId);
            actions.publishSnapshot();

            if (delegationPort == null) {
                // 未配置完整 Harness 委派端口时回退至慢脑升级，绝不把 target="client" 误当工具名调用
                String fallbackGoal = buildDelegationFallbackGoal(state, target, payloadJson);
                String taskId = actions.escalateToReasoner(fallbackGoal, payloadJson, 8);
                if (taskId == null && state.channel.supportsLiveContextInjection()) {
                    state.channel.appendCommentary(
                            "Sorry, my backend assistant is temporarily unavailable right now.",
                            delegationId);
                }
                return;
            }

            List<ToolSpec> delegatableTools = actions.collectDelegatableTools();
            PerceivedMediaFrame visualFrame = actions.captureFreshVisualFrameForDelegation();
            RealtimeDelegationPort.DelegationRequest req = new RealtimeDelegationPort.DelegationRequest(
                    delegationId,
                    state.sessionId,
                    state.activePlugin.spec().descriptor().id(),
                    delegationType,
                    target,
                    payloadJson,
                    List.copyOf(state.sessionMessages),
                    state.liveUserText != null ? state.liveUserText : state.lastTurnUserText,
                    visualFrame,
                    delegatableTools);

            logger.i(TAG, "Client delegation accepted id=" + delegationId
                    + " type=" + delegationType
                    + " target=" + target
                    + " visual=" + (visualFrame != null)
                    + " tools=" + delegatableTools.size());

            AgentSubscription sub = delegationPort.execute(req, new RealtimeDelegationPort.ProgressSink() {
                @Override
                public void onSilentProgress(@NonNull String id, @NonNull String statusText) {
                    actorExecutor.execute(() -> {
                        if (!reconnectPolicy.isCurrent(gen) || state.channel == null || state.logicalSession.isPaused()) {
                            return;
                        }
                        if (state.channel.supportsLiveContextInjection()) {
                            state.channel.appendThinking(statusText, id);
                        }
                    });
                }

                @Override
                public void onApprovalPrompt(@NonNull String id, @NonNull PendingApproval approval) {
                    actorExecutor.execute(() -> {
                        if (!reconnectPolicy.isCurrent(gen) || state.channel == null) {
                            return;
                        }
                        state.responseLedger.clearLiveInterruptSuppression();
                        String prompt = "Before executing " + approval.toolName()
                                + ", please confirm or deny the approval request on your screen.";
                        if (state.channel.supportsLiveContextInjection()) {
                            state.channel.appendCommentary(prompt, id);
                        }
                        actions.publishSnapshot();
                    });
                }

                @Override
                public void onCompleted(@NonNull String id, @NonNull String speakableResult) {
                    actorExecutor.execute(() -> {
                        state.finishDelegation(id);
                        if (!reconnectPolicy.isCurrent(gen) || state.channel == null) {
                            return;
                        }
                        state.responseLedger.clearLiveInterruptSuppression();
                        String safe = sanitizeOutput(speakableResult);
                        String delivery = safe.isBlank() ? "Done." : safe;
                        if (state.channel.supportsLiveContextInjection()) {
                            state.channel.appendCommentary(delivery, id);
                        } else {
                            state.channel.sendToolOutput(id, delivery);
                        }
                        if (!state.hasActiveDelegations() && !state.turnEngine.isResponseActive()) {
                            state.turnEngine.setActivityStage(TurnActivityStage.THINKING_FAST, null);
                        }
                        actions.publishSnapshot();
                    });
                }

                @Override
                public void onFailed(@NonNull String id, @NonNull String errorSummary) {
                    actorExecutor.execute(() -> {
                        state.finishDelegation(id);
                        if (!reconnectPolicy.isCurrent(gen) || state.channel == null) {
                            return;
                        }
                        state.responseLedger.clearLiveInterruptSuppression();
                        String safeErr = redactText(errorSummary);
                        if (state.channel.supportsLiveContextInjection()) {
                            state.channel.appendCommentary(
                                    "I could not complete that backend task: " + safeErr, id);
                        }
                        if (!state.hasActiveDelegations() && !state.turnEngine.isResponseActive()) {
                            state.turnEngine.onTurnSettled("delegation_failed", "id=" + id);
                        }
                        actions.publishSnapshot();
                    });
                }
            });
            state.registerDelegation(delegationId, sub);
        });
    }

    @Override
    public void onDelegationCompleted(@NonNull String delegationId) {
        actorExecutor.execute(() -> {
            if (!reconnectPolicy.isCurrent(gen)) {
                return;
            }
            logger.i(TAG, "Server acknowledged delegation completed id=" + delegationId);
            if (!state.hasActiveDelegations() && !state.turnEngine.isResponseActive()) {
                state.turnEngine.onTurnSettled("delegation_completed", "id=" + delegationId);
                actions.publishSnapshot();
            }
        });
    }

    @Override
    public void onUsageUpdated(@NonNull AgentUsage usage) {
        actorExecutor.execute(() -> {
            if (!reconnectPolicy.isCurrent(gen) || state.activePlugin == null) {
                return;
            }
            actions.recordActualUsage(usage);
        });
    }

    @NonNull
    private static String buildCompactReplaySummary(@NonNull List<AgentMessage> turns) {
        StringBuilder sb = new StringBuilder(
                "Silent background context from earlier in this conversation (do NOT read aloud):\n");
        int start = Math.max(0, turns.size() - 6);
        boolean any = false;
        for (int i = start; i < turns.size(); i++) {
            AgentMessage m = turns.get(i);
            if (m.role() != AgentMessage.Role.USER && m.role() != AgentMessage.Role.ASSISTANT) {
                continue;
            }
            String txt = m.plainText().trim();
            if (txt.isEmpty()) {
                continue;
            }
            if (txt.length() > 140) {
                txt = txt.substring(0, 140).trim() + "...";
            }
            sb.append(m.role() == AgentMessage.Role.USER ? "User: " : "Assistant: ")
                    .append(txt).append('\n');
            any = true;
        }
        return any ? sb.toString().trim() : "";
    }

    @NonNull
    private static String buildDelegationFallbackGoal(
            @NonNull RealtimeSessionState state,
            @Nullable String target,
            @Nullable String payloadJson) {
        if (state.liveUserText != null && !state.liveUserText.isBlank()) {
            return state.liveUserText.trim();
        }
        if (state.lastTurnUserText != null && !state.lastTurnUserText.isBlank()) {
            return state.lastTurnUserText.trim();
        }
        if (target != null && !target.isBlank() && !"client".equalsIgnoreCase(target)) {
            return target;
        }
        return payloadJson != null && !payloadJson.isBlank() ? payloadJson : "Fulfill live delegation";
    }

    @Override
    public void onResponseDone(@NonNull AgentUsage usage) {
        final long capturedEpoch = state.currentTurnEpoch();
        actorExecutor.execute(() -> {
            if (!reconnectPolicy.isCurrent(gen)
                    || capturedEpoch != state.currentTurnEpoch()
                    || state.activePlugin == null) {
                return;
            }
            actions.recordActualUsage(usage);
            if (state.toolBridge.hasInFlightTools()) {
                state.responseLedger.clearResponseIdOnly();
                logger.i(TAG, "Response done with in-flight tools=" + state.toolBridge.inFlightCount()
                        + " (active=" + state.toolBridge.primaryToolName() + "), keeping turn in THINKING");
                return;
            }
            boolean matchedActiveResponse = state.responseLedger.matchesEpoch(state.currentTurnEpoch());
            boolean matchedSuppressedResponse = state.responseLedger.isSuppressedOrSilenced();
            if (!matchedActiveResponse && !matchedSuppressedResponse) {
                logger.d(TAG, "Ignored stale/unmatched response.done (turn=" + state.turnEngine.turnState()
                        + " explicitHold=" + state.turnEngine.isExplicitHoldActive()
                        + " disposition=" + state.responseLedger.disposition() + ")");
                return;
            }
            if (!matchedSuppressedResponse && !state.turnEngine.isResponseActive()) {
                logger.d(TAG, "Ignored response.done while turn is not responding (turn="
                        + state.turnEngine.turnState() + ")");
                state.responseLedger.clearActive();
                return;
            }
            finishModelResponseOutput("response_done");
        });
    }

    private void finishModelResponseOutput(@NonNull String event) {
        state.turnEngine.cancelAllWatchdogs();
        boolean wasSilenced = state.responseLedger.isSuppressedOrSilenced();
        state.responseLedger.clearActive();
        if (wasSilenced) {
            state.ambientController.settleTurn();
            mediaPerception.onAssistantSpeakingChanged(false);
            if (drainController.shouldScheduleDrainOnResponseDone()) {
                actions.closeAfterDrain();
                return;
            }
            state.turnEngine.onTurnSettled(event + "_silenced", "");
            if (state.transportFsm.isGoAwayDrainPending()) {
                actions.onGoAwayTurnDrained();
                return;
            }
            actions.onTurnSettledIdle();
            actions.publishSnapshot();
            return;
        }
        if (state.turnEngine.isExplicitHoldActive()) {
            // 用户已进入新一轮显式按住发言，绝不可将新回合拉回 DRAINING_PLAYBACK
            mediaPerception.onAssistantSpeakingChanged(false);
            actions.publishSnapshot();
            return;
        }
        if (drainController.shouldScheduleDrainOnResponseDone()) {
            state.turnEngine.onDrainingPlayback(event + "_drain_close");
            actions.publishSnapshot();
            drainController.pollUntilDrained(
                    () -> reconnectPolicy.isCurrent(gen),
                    () -> state.audioSink,
                    () -> {
                        state.ambientController.settleTurn();
                        mediaPerception.onAssistantSpeakingChanged(false);
                        actions.closeAfterDrain();
                    });
            return;
        }
        if (state.audioSink != null && state.audioSink.isPlaying()) {
            state.turnEngine.onDrainingPlayback(event + "_await_playback");
            actions.publishSnapshot();
            drainController.pollPlaybackFinished(
                    () -> reconnectPolicy.isCurrent(gen),
                    () -> state.audioSink,
                    () -> {
                        state.ambientController.settleTurn();
                        mediaPerception.onAssistantSpeakingChanged(false);
                        if (state.turnEngine.isDrainingPlayback() && state.activePlugin != null) {
                            state.turnEngine.onTurnSettled("playback_drained", "");
                            if (state.transportFsm.isGoAwayDrainPending()) {
                                actions.onGoAwayTurnDrained();
                                return;
                            }
                            actions.onTurnSettledIdle();
                            actions.publishSnapshot();
                        }
                    });
            return;
        }
        state.ambientController.settleTurn();
        mediaPerception.onAssistantSpeakingChanged(false);
        state.turnEngine.onTurnSettled(event, "");
        if (state.transportFsm.isGoAwayDrainPending()) {
            actions.onGoAwayTurnDrained();
            return;
        }
        actions.onTurnSettledIdle();
        actions.publishSnapshot();
    }

    @Override
    public void onError(@NonNull AgentError error) {
        actorExecutor.execute(() -> {
            if (!reconnectPolicy.isCurrent(gen)) {
                return;
            }
            if (error.kind() == AgentError.Kind.TURN_REJECTED
                    && state.isTransportOpened()
                    && state.activePlugin != null) {
                boolean pairedResponseStillInFlight = state.turnEngine.isAwaitingPairedResponseAfterCommit()
                        && state.turnEngine.turnState() == AgentTurnState.THINKING
                        && state.isExplicitInstantTurn()
                        && state.activeTurnDetection != RealtimeBehaviorHook.TurnDetectionPreference.MANUAL_COMMIT
                        && isEmptyCommitBufferError(error.detail());
                if (pairedResponseStillInFlight) {
                    state.turnEngine.clearUplinkCommitState();
                    logger.i(TAG, "Ignoring empty-buffer commit rejection while paired response.create is in flight: "
                            + error.detail());
                    return;
                }
                state.turnEngine.clearUplinkCommitState();
                logger.w(TAG, "Recoverable realtime turn error (keeping channel open): " + error.detail());
                state.responseLedger.clearActive();
                state.turnEngine.cancelAllWatchdogs();
                mediaPerception.onAssistantSpeakingChanged(false);
                if (state.transportFsm.isDrainClosePending() || drainController.isAwaitingDrainClose()) {
                    actions.closeAfterDrain();
                    return;
                }
                state.turnEngine.onTurnSettled("turn_rejected_recover", "");
                actions.onTurnSettledIdle();
                actions.publishSnapshot();
                return;
            }
            if (error.retryable() && state.activeEndpoint != null) {
                if (error.kind() == AgentError.Kind.RATE_LIMITED) {
                    modelRouter.recordRateLimit(state.activeEndpoint.descriptor().ref(), error.retryAfterMs());
                } else {
                    modelRouter.recordFailure(state.activeEndpoint.descriptor().ref());
                }
            }
            if (error.retryable() && reconnectPolicy.canRetry() && state.logicalSession.isRunning()) {
                logger.w(TAG, "Realtime retryable error kind=" + error.kind()
                        + " detail=" + error.detail() + " -> scheduling reconnect");
                actions.scheduleReconnect(gen);
                return;
            }
            actions.failSession(error);
        });
    }

    private static boolean isEmptyCommitBufferError(@Nullable String detail) {
        if (detail == null || detail.isBlank()) {
            return false;
        }
        String lower = detail.toLowerCase(Locale.ROOT);
        return lower.contains("buffer too small")
                || lower.contains("commit_empty")
                || (lower.contains("committing input audio buffer") && lower.contains("0.00ms"));
    }

    @Override
    public void onClosed(boolean normal, @Nullable String reason) {
        actorExecutor.execute(() -> {
            if (!reconnectPolicy.isCurrent(gen)) {
                return;
            }
            if (state.logicalSession.isPaused()) {
                state.transportFsm.onDisconnected("paused_remote_closed", reason);
                actions.publishSnapshot();
                return;
            }
            if (!normal && reconnectPolicy.canRetry() && state.logicalSession.isRunning()
                    && !state.transportFsm.isSuspendedOffline()) {
                actions.scheduleReconnect(gen);
            } else if (!normal && !state.transportFsm.isSuspendedOffline()) {
                actions.failSession(AgentError.of(AgentError.Kind.TRANSPORT_DROPPED, reason));
            }
        });
    }
}
