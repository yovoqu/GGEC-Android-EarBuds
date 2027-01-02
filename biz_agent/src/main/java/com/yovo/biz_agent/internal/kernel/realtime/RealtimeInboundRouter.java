package com.yovo.biz_agent.internal.kernel.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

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
import com.yovo.biz_agent.model.session.TurnActivityStage;
import com.yovo.biz_agent.model.tool.ToolCallRequest;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.Guardrail;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Executor;

/**
 * 实时通道下行事件路由器：
 * <ul>
 *   <li>基于 {@code activeTurnEpoch} 与通道代数严格隔离打断后迟到帧与过期回调；</li>
 *   <li>将工具执行与客户端委派分别委托至高内聚协作者 {@link RealtimeToolExecutionHandler} 与 {@link RealtimeDelegationHandler}；</li>
 *   <li>统一在 {@link Actions#onTurnSettledIdle()} 收敛 GoAway 换轨与 System 2 洞见排空。</li>
 * </ul>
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

        void sleepTransportWhilePaused(@NonNull String event, @Nullable String detail);

        void reportTransportFault(@NonNull AgentError error, boolean recovered);

        void scheduleReconnect(long gen);

        void failSession(@NonNull AgentError error);

        void closeAfterDrain();

        void onCommitWatchdogTimeout();

        void onGenerationWatchdogTimeout();

        /**
         * 统一回合空闲收敛钩子：优先处理挂起的 GoAway 排空换轨，再尝试派发待播 System 2 洞见。
         *
         * @return {@code true} 表示已触发 GoAway 换轨并接管后续快照发布
         */
        boolean onTurnSettledIdle();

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
    private final GuardrailChain guardrailChain;
    @Nullable
    private final PolicyPort policyPort;
    private final AgentLogger logger;
    private final Executor actorExecutor;
    private final Actions actions;
    private final RealtimeToolExecutionHandler toolHandler;
    private final RealtimeDelegationHandler delegationHandler;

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
            @Nullable ToolImageVisualGrounder visualGrounder,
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
        this.guardrailChain = guardrailChain;
        this.policyPort = policyPort;
        this.logger = logger;
        this.actorExecutor = actorExecutor;
        this.actions = actions;
        this.toolHandler = new RealtimeToolExecutionHandler(
                gen, state, reconnectPolicy, drainController, mediaPerception, toolPort,
                visualGrounder, actorExecutor, actions);
        this.delegationHandler = new RealtimeDelegationHandler(
                gen, state, reconnectPolicy, drainController, delegationPort, logger, actorExecutor, actions,
                this::sanitizeOutput, this::redactText);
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
                    String silentSummary = RealtimeContextBuilder.buildCompactReplaySummary(replayTurns);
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

            boolean triggerFollowupOnOpen = state.pendingFollowupResponseOnOpen;
            state.pendingFollowupResponseOnOpen = false;
            if (state.turnEngine.isCommitQueuedPreConnect() && state.channel != null
                    && state.logicalSession.isRunning()) {
                String instr = state.pendingCommitInstructions;
                state.pendingCommitInstructions = null;
                actions.commitQueuedTurn(instr);
            } else if (state.logicalSession.isRunning()
                    && !state.pendingSendContents.isEmpty()) {
                actions.flushPendingSendContents();
            } else if (triggerFollowupOnOpen && state.channel != null
                    && state.logicalSession.isRunning()) {
                if (state.supportsManualTurnControl()) {
                    state.responseLedger.transitionToAwaitingToolFollowup(state.currentTurnEpoch());
                    drainController.resetResponseSeenForFollowup();
                    state.turnEngine.onGenerating(
                            "tool_handoff_reconnected",
                            "target=" + state.activePlugin.spec().descriptor().id(),
                            TurnActivityStage.THINKING_FAST);
                    state.turnEngine.armGenerationWatchdog(actions::onGenerationWatchdogTimeout);
                    state.channel.createResponse(null);
                }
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
            if (state.toolBridge.hasInFlightTools() || state.hasActiveDelegations()) {
                logger.i(TAG, "Ignoring transient speech_started while tools/delegations in flight tools="
                        + state.toolBridge.inFlightCount() + " delegations=" + state.activeDelegations.size());
                return;
            }
            boolean playbackActive = state.turnEngine.isResponseActive()
                    || state.turnEngine.isDrainingPlayback()
                    || (state.audioSink != null && state.audioSink.isPlaying());
            boolean hasTrueAec = state.hasTrueHardwareAec();
            if (playbackActive && !hasTrueAec) {
                logger.i(TAG, "Ignoring speech_started during playback (turn=" + state.turnEngine.turnState()
                        + " turnPolicy=" + state.turnPolicy + " profile=" + state.outputProfile + ")");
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
        final long capturedEpoch = state.currentTurnEpoch();
        actorExecutor.execute(() -> {
            if (!reconnectPolicy.isCurrent(gen)
                    || capturedEpoch != state.currentTurnEpoch()
                    || state.logicalSession.isPaused()) {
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
        final long capturedEpoch = state.currentTurnEpoch();
        actorExecutor.execute(() -> {
            if (!reconnectPolicy.isCurrent(gen) || capturedEpoch != state.currentTurnEpoch()) {
                return;
            }
            long prevBytes = state.audioBytesSinceLastCommit;
            state.audioBytesSinceLastCommit = 0L;
            if (state.turnEngine.isExplicitHoldActive()) {
                state.turnEngine.markServerAudioCommitted();
            } else if (state.isSilentAmbientObservation()) {
                state.ambientController.trackCommittedAmbientItem(itemId);
            }
            logger.i(TAG, "Server committed input_audio_buffer prevBytes=" + prevBytes
                    + " turn=" + state.turnEngine.turnState()
                    + " origin=" + state.turnEngine.origin()
                    + (itemId != null ? " itemId=" + itemId : ""));
            if (state.turnEngine.turnState() == AgentTurnState.THINKING
                    && !state.turnEngine.isExplicitHoldActive()
                    && !state.toolBridge.hasInFlightTools()
                    && !state.hasActiveDelegations()) {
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
                state.ambientController.markAutoResponseCancelled();
                state.responseLedger.markDisposed(ActiveResponseLedger.ResponseDisposition.SUPPRESSED_AMBIENT);
                state.liveAssistantText = null;
                state.assistantTextBuffer.setLength(0);
                if (state.isTransportOpened() && state.channel != null) {
                    state.channel.cancelResponse();
                }
                logger.i(TAG, "Cancelled unsolicited ambient response (awaiting core semantic arbitration)");
                return;
            }
            if (state.toolBridge.hasInFlightTools() || state.hasActiveDelegations()) {
                state.responseLedger.markUnsolicitedResponseCancelled();
                state.liveAssistantText = null;
                state.assistantTextBuffer.setLength(0);
                if (state.isTransportOpened() && state.channel != null) {
                    state.channel.cancelResponse();
                }
                logger.i(TAG, "Cancelled unsolicited response arriving while tools/delegations in flight responseId="
                        + responseId + " tools=" + state.toolBridge.inFlightCount()
                        + " delegations=" + state.activeDelegations.size());
                return;
            }
            if (state.turnEngine.isDrainingPlayback()
                    && !state.toolBridge.hasInFlightTools()
                    && !state.hasActiveDelegations()
                    && !state.responseLedger.hasPendingToolContinuationAfterResponseDone()) {
                state.responseLedger.markUnsolicitedResponseCancelled();
                state.liveAssistantText = null;
                state.assistantTextBuffer.setLength(0);
                if (state.isTransportOpened() && state.channel != null) {
                    state.channel.cancelResponse();
                }
                logger.i(TAG, "Cancelled duplicate/unsolicited response arriving during playback drain responseId="
                        + responseId);
                return;
            }
            if (state.isAmbientCompanionMode() && !state.isExplicitInstantTurn()
                    && !state.turnEngine.isNonConversationalDelivery()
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
                if (!actions.onTurnSettledIdle()) {
                    actions.publishSnapshot();
                }
                return;
            }
            state.responseLedger.beginActive(state.currentTurnEpoch(), responseId);
            state.lastError = null;
            drainController.onResponseStarted();
            state.assistantTextBuffer.setLength(0);
            state.liveAssistantText = null;
            state.turnEngine.onGenerating("response_created", "responseId=" + responseId);
            if (!state.toolBridge.hasInFlightTools() && !state.hasActiveDelegations()) {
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
                    || state.isSilentAmbientObservation()
                    || state.toolBridge.hasInFlightTools()
                    || state.hasActiveDelegations()
                    || state.responseLedger.isDiscardingUnsolicitedResponse()) {
                return;
            }
            long nowMs = actions.nowMs();
            if (state.nativeFullDuplexChannel
                    && (state.responseLedger.isLiveInterruptSuppressed(nowMs)
                    || state.responseLedger.isLiveAmbientSuppressed(nowMs))) {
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
                            && !state.turnEngine.isNonConversationalDelivery()
                            && !state.ambientController.isPromotedForTurn()
                            && !actions.allowProactiveResponse()) {
                        if (continuousLiveStream) {
                            // 原生全双工通道无 response.done，使用有界静默窗而非永久 SUPPRESSED_AMBIENT 锁死
                            state.responseLedger.armLiveAmbientSuppression(
                                    nowMs, ActiveResponseLedger.LIVE_AMBIENT_SUPPRESS_WINDOW_MS);
                        } else {
                            state.responseLedger.markDisposed(
                                    ActiveResponseLedger.ResponseDisposition.SUPPRESSED_AMBIENT);
                        }
                        return;
                    }
                    state.responseLedger.adoptLiveStreamIfUnbound(state.currentTurnEpoch());
                    drainController.onResponseStarted();
                } else if (!state.responseLedger.hasActiveResponse()) {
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
                    || state.logicalSession.isPaused()
                    || state.isSilentAmbientObservation()
                    || state.toolBridge.hasInFlightTools()
                    || state.hasActiveDelegations()
                    || state.responseLedger.isDiscardingUnsolicitedResponse()) {
                return;
            }
            long nowMs = actions.nowMs();
            if (state.nativeFullDuplexChannel
                    && (state.responseLedger.isLiveInterruptSuppressed(nowMs)
                    || state.responseLedger.isLiveAmbientSuppressed(nowMs))) {
                return;
            }
            if (state.responseLedger.isSuppressedOrSilenced()) {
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
                    || state.logicalSession.isPaused()
                    || state.isSilentAmbientObservation()
                    || state.toolBridge.hasInFlightTools()
                    || state.hasActiveDelegations()
                    || state.responseLedger.isDiscardingUnsolicitedResponse()) {
                return;
            }
            long nowMs = actions.nowMs();
            if (state.nativeFullDuplexChannel
                    && (state.responseLedger.isLiveInterruptSuppressed(nowMs)
                    || state.responseLedger.isLiveAmbientSuppressed(nowMs))) {
                return;
            }
            if (state.responseLedger.isSuppressedOrSilenced()) {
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
                if (state.isTransportOpened() && state.channel != null) {
                    state.channel.cancelResponse();
                }
            }
            actions.publishSnapshot();
        });
    }

    @Override
    public void onToolCall(@NonNull String callId, @NonNull String name, @NonNull String argumentsJson) {
        toolHandler.handleToolCall(callId, name, argumentsJson);
    }

    @Override
    public void onDelegationCreated(
            @NonNull String delegationId,
            @NonNull String delegationType,
            @Nullable String target,
            @Nullable String payloadJson) {
        delegationHandler.handleDelegationCreated(delegationId, delegationType, target, payloadJson);
    }

    @Override
    public void onDelegationCompleted(@NonNull String delegationId) {
        delegationHandler.handleDelegationCompleted(delegationId);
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
            if (state.responseLedger.consumeCancelledUnsolicitedResponseDone()) {
                logger.i(TAG, "Cleared cancelled unsolicited response.done while tools="
                        + state.toolBridge.inFlightCount()
                        + " delegations=" + state.activeDelegations.size()
                        + " draining=" + state.turnEngine.isDrainingPlayback());
                return;
            }
            if (state.toolBridge.hasInFlightTools() || state.hasActiveDelegations()) {
                if (state.responseLedger.isSuppressedOrSilenced()) {
                    state.responseLedger.clearAfterResponseDone();
                    logger.i(TAG, "Cleared suppressed response.done while tools/delegations in flight tools="
                            + state.toolBridge.inFlightCount()
                            + " delegations=" + state.activeDelegations.size());
                } else {
                    state.responseLedger.markToolBatchResponseDone();
                    drainController.resetResponseSeenForFollowup();
                    logger.i(TAG, "Response done with in-flight tools=" + state.toolBridge.inFlightCount()
                            + " delegations=" + state.activeDelegations.size() + ", keeping turn in THINKING");
                }
                return;
            }
            if (state.responseLedger.consumePendingToolContinuationAfterResponseDone()) {
                drainController.resetResponseSeenForFollowup();
                state.turnEngine.onGenerating(
                        "tool_continuation_after_response_done",
                        "epoch=" + state.currentTurnEpoch(),
                        TurnActivityStage.THINKING_FAST);
                state.turnEngine.armGenerationWatchdog(actions::onGenerationWatchdogTimeout);
                if (state.channel != null && state.supportsManualTurnControl()) {
                    state.channel.createResponse(null);
                }
                logger.i(TAG, "Response #1 done after fast tool completion -> triggered coalesced followup response.create");
                actions.publishSnapshot();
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
        if (wasSilenced) {
            state.responseLedger.clearAfterResponseDone();
            if (state.turnEngine.isDrainingPlayback()) {
                // The prior valid response is still draining playback while this cancelled duplicate's
                // response.done arrived; keep playback drain intact without settling prematurely.
                return;
            }
            state.ambientController.settleTurn();
            mediaPerception.onAssistantSpeakingChanged(false);
            if (drainController.shouldScheduleDrainOnResponseDone()) {
                actions.closeAfterDrain();
                return;
            }
            state.turnEngine.onTurnSettled(event + "_silenced", "");
            if (actions.onTurnSettledIdle()) {
                return;
            }
            actions.publishSnapshot();
            return;
        }
        state.responseLedger.clearActive();
        if (state.turnEngine.isExplicitHoldActive()) {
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
                            if (actions.onTurnSettledIdle()) {
                                return;
                            }
                            actions.publishSnapshot();
                        }
                    });
            return;
        }
        state.ambientController.settleTurn();
        mediaPerception.onAssistantSpeakingChanged(false);
        state.turnEngine.onTurnSettled(event, "");
        if (actions.onTurnSettledIdle()) {
            return;
        }
        actions.publishSnapshot();
    }

    @Override
    public void onError(@NonNull AgentError error) {
        actorExecutor.execute(() -> {
            if (!reconnectPolicy.isCurrent(gen)) {
                return;
            }
            if (state.logicalSession.isPaused()) {
                logger.i(TAG, "Realtime transport error while paused -> sleeping transport kind="
                        + error.kind() + " detail=" + error.detail());
                actions.sleepTransportWhilePaused("paused_transport_error", error.detail());
                return;
            }
            if (error.kind() == AgentError.Kind.TURN_REJECTED
                    && state.isTransportOpened()
                    && state.activePlugin != null) {
                boolean emptyCommit = isEmptyCommitBufferError(error.detail());
                boolean activeResponseHealthy = emptyCommit
                        && state.turnEngine.isResponseActive()
                        && state.responseLedger.hasActiveResponse();
                boolean pairedResponseStillInFlight = emptyCommit
                        && state.turnEngine.isAwaitingPairedResponseAfterCommit()
                        && state.turnEngine.turnState() == AgentTurnState.THINKING
                        && state.isExplicitInstantTurn()
                        && state.turnCommitOwnership() != TurnCommitOwnership.CLIENT_MANUAL;
                if (activeResponseHealthy || pairedResponseStillInFlight) {
                    if (!activeResponseHealthy) {
                        state.turnEngine.clearUplinkCommitState();
                    }
                    logger.i(TAG, "Ignoring stale empty-buffer commit rejection while response is healthy/in-flight: "
                            + error.detail());
                    return;
                }
                actions.reportTransportFault(error, true);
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
                if (actions.onTurnSettledIdle()) {
                    return;
                }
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
                actions.reportTransportFault(error, true);
                logger.w(TAG, "Realtime retryable error kind=" + error.kind()
                        + " detail=" + error.detail() + " -> scheduling reconnect");
                actions.scheduleReconnect(gen);
                return;
            }
            actions.failSession(error);
        });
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

    private boolean isStaleResponseFrame(@Nullable String responseId) {
        if (state.responseLedger.isStaleFrame(responseId)) {
            return true;
        }
        return !state.turnEngine.isResponseActive() && state.responseLedger.responseId() != null;
    }

    static boolean isEmptyCommitBufferError(@Nullable String detail) {
        if (detail == null || detail.isBlank()) {
            return false;
        }
        String lower = detail.toLowerCase(Locale.ROOT);
        return lower.contains("buffer too small")
                || lower.contains("commit_empty")
                || (lower.contains("committing input audio buffer") && lower.contains("0.00ms"));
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
}
