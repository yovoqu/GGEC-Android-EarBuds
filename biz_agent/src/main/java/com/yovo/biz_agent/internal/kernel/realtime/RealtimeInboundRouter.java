package com.yovo.biz_agent.internal.kernel.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.kernel.model.ModelRouter;
import com.yovo.biz_agent.internal.kernel.perception.MediaPerceptionPort;
import com.yovo.biz_agent.internal.kernel.pipeline.AudioUplinkPipeline;
import com.yovo.biz_agent.internal.kernel.pipeline.PcmResampler;
import com.yovo.biz_agent.internal.kernel.security.GuardrailChain;
import com.yovo.biz_agent.internal.kernel.security.SecretRedactor;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.internal.port.ToolPort;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelDescriptor;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentTurnState;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;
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

        @Nullable
        Set<ModelCapability> resolveRealtimeCapabilities(@NonNull String baseUrl, @NonNull String modelId);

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
    private final ModelRouter modelRouter;
    private final ToolPort toolPort;
    private final GuardrailChain guardrailChain;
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
            @NonNull ModelRouter modelRouter,
            @NonNull ToolPort toolPort,
            @NonNull GuardrailChain guardrailChain,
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
            state.turnHadServerCommit = false;
            state.awaitingPairedResponseAfterCommit = false;
            state.goAwayDrainPending = false;
            state.pendingOrphanedResponses = 0;
            state.lastError = null;
            state.activeResponseId = null;
            state.activeResponseItemId = null;
            state.activeResponseEpoch = -1L;
            state.inFlightToolCallIds.clear();
            state.activeToolName = null;
            state.turnSilenced = false;
            state.turnHadResponse = false;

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
                for (AgentMessage m : replayTurns) {
                    String txt = m.plainText().trim();
                    if (!txt.isEmpty()
                            && (m.role() == AgentMessage.Role.USER || m.role() == AgentMessage.Role.ASSISTANT)) {
                        state.channel.sendText(m.role() == AgentMessage.Role.USER ? "user" : "assistant", txt);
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
                state.ambientStagingBuffer.setLength(0);
                logger.i(TAG, "Ambient background speech started (keeping silent observing UI)");
                return;
            }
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
                state.turnHadServerCommit = true;
            } else if (state.isSilentAmbientObservation() && itemId != null && !itemId.isBlank()) {
                state.pendingAmbientItemIds.add(itemId);
            }
            logger.i(TAG, "Server committed input_audio_buffer prevBytes=" + prevBytes
                    + " turn=" + state.turnEngine.turnState()
                    + " origin=" + state.turnEngine.origin()
                    + (itemId != null ? " itemId=" + itemId : ""));
            if (state.turnEngine.turnState() == AgentTurnState.THINKING
                    && !state.turnEngine.isExplicitHoldActive()) {
                state.turnEngine.armGenerationWatchdog(actions::onGenerationWatchdogTimeout);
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
                state.turnSilenced = true;
                state.activeResponseId = null;
                state.activeResponseEpoch = -1L;
                if (state.isTransportOpened() && state.channel != null) {
                    state.channel.cancelResponse();
                }
                return;
            }
            if (state.pendingOrphanedResponses > 0
                    && state.turnEngine.origin() == TurnEngine.TurnOrigin.NONE) {
                state.pendingOrphanedResponses--;
                state.turnSilenced = true;
                state.activeResponseId = null;
                state.activeResponseEpoch = -1L;
                if (state.isTransportOpened() && state.channel != null) {
                    state.channel.cancelResponse();
                }
                logger.w(TAG, "Discarded orphaned late response after watchdog timeout responseId=" + responseId);
                return;
            }
            if (state.isSilentAmbientObservation()) {
                state.turnSilenced = true;
                state.activeResponseId = null;
                state.activeResponseEpoch = -1L;
                state.liveAssistantText = null;
                state.assistantTextBuffer.setLength(0);
                if (state.isTransportOpened() && state.channel != null) {
                    state.channel.cancelResponse();
                }
                logger.i(TAG, "Cancelled unsolicited ambient response (awaiting core semantic arbitration)");
                return;
            }
            if (state.ambientBackgroundStream && !state.isExplicitInstantTurn()
                    && !state.ambientTurnPromoted
                    && !actions.allowProactiveResponse()) {
                state.turnSilenced = true;
                state.activeResponseId = null;
                state.activeResponseEpoch = -1L;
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
            state.activeResponseId = responseId;
            state.activeResponseEpoch = state.currentTurnEpoch();
            state.turnHadResponse = true;
            state.awaitingPairedResponseAfterCommit = false;
            state.turnSilenced = false;
            state.lastError = null;
            state.proactiveUtteranceRecordedForTurn = false;
            drainController.onResponseStarted();
            state.assistantTextBuffer.setLength(0);
            state.liveAssistantText = null;
            state.activeResponseItemId = null;
            state.turnEngine.onGenerating("response_created", "responseId=" + responseId);
            state.turnEngine.armGenerationWatchdog(actions::onGenerationWatchdogTimeout);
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
                    || state.turnSilenced
                    || state.logicalSession.isPaused()
                    || state.isSilentAmbientObservation()) {
                return;
            }
            if (isStaleResponseFrame(responseId)) {
                return;
            }
            if (state.nativeFullDuplexChannel) {
                if (!state.turnEngine.isResponseActive()) {
                    if (state.ambientBackgroundStream && !state.isExplicitInstantTurn()
                            && !state.ambientTurnPromoted
                            && !actions.allowProactiveResponse()) {
                        state.turnSilenced = true;
                        return;
                    }
                    state.activeResponseEpoch = state.currentTurnEpoch();
                    state.turnHadResponse = true;
                    drainController.onResponseStarted();
                } else if (state.activeResponseEpoch == -1L) {
                    // 原生全双工通道在 ActivityEnd 进入 THINKING 后可能省略 onResponseCreated 直接推音频帧
                    state.activeResponseEpoch = state.currentTurnEpoch();
                    state.turnHadResponse = true;
                    drainController.onResponseStarted();
                }
            }
            if (state.activeResponseEpoch != state.currentTurnEpoch()) {
                return;
            }
            if (state.ambientBackgroundStream && !state.isExplicitInstantTurn()
                    && !state.proactiveUtteranceRecordedForTurn) {
                state.proactiveUtteranceRecordedForTurn = true;
                actions.recordProactiveUtterance();
            }
            state.activeResponseItemId = itemId;
            state.activeResponseContentIndex = contentIndex;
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
                    || state.turnSilenced
                    || state.logicalSession.isPaused()
                    || state.isSilentAmbientObservation()) {
                return;
            }
            if (isStaleResponseFrame(responseId)) {
                return;
            }
            if (state.activeResponseEpoch != -1L && state.activeResponseEpoch != state.currentTurnEpoch()) {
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
                    || state.turnSilenced
                    || state.logicalSession.isPaused()
                    || state.isSilentAmbientObservation()) {
                return;
            }
            if (state.activeResponseEpoch != -1L && state.activeResponseEpoch != state.currentTurnEpoch()) {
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
                state.ambientStagingBuffer.append(delta);
                return;
            }
            state.userTextBuffer.append(delta);
            state.liveUserText = SecretRedactor.redact(state.userTextBuffer.toString());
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
            if (itemId != null && state.suppressedAmbientItemIds.contains(itemId)) {
                return;
            }
            if (state.isSilentAmbientObservation()) {
                state.ambientStagingBuffer.setLength(0);
                String clean = SecretRedactor.redact(fullText.trim());
                if (clean.isEmpty()) {
                    actions.deleteAmbientServerItem(itemId);
                } else {
                    actions.onSilentAmbientTranscriptCompleted(clean, itemId);
                }
                return;
            }
            state.userTextBuffer.setLength(0);
            state.liveUserText = null;
            String clean = SecretRedactor.redact(fullText.trim());
            if (!clean.isEmpty()) {
                state.lastTurnUserText = clean;
                actions.recordFinalizedTurn(AgentMessage.Role.USER, clean);
            }
            actions.publishSnapshot();
        });
    }

    private boolean isStaleResponseFrame(@Nullable String responseId) {
        if (responseId != null && state.activeResponseId != null && !responseId.equals(state.activeResponseId)) {
            return true;
        }
        return !state.turnEngine.isResponseActive() && state.activeResponseId != null;
    }

    @NonNull
    private String sanitizeOutput(@NonNull String raw) {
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
                        true,
                        true));
        if (outCheck instanceof Guardrail.Result.Allow allow && allow.sanitizedText() != null) {
            return allow.sanitizedText();
        }
        if (outCheck instanceof Guardrail.Result.Block) {
            return "";
        }
        return redacted;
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

            for (ToolSpec candidate : visibleTools) {
                if (candidate.name().equals(name) && candidate.asyncBackground()) {
                    if (actions.dispatchAsyncBackgroundTool(candidate, request, execCtx)) {
                        if (state.channel != null) {
                            state.channel.sendToolOutput(callId,
                                    "{\"accepted\":true,\"status\":\"running_in_background\","
                                            + "\"note\":\"Task dispatched to background loop; briefly acknowledge and continue.\"}");
                            state.channel.createResponse(null);
                        }
                        return;
                    }
                    break;
                }
            }

            state.inFlightToolCallIds.add(callId);
            state.activeToolName = name;
            state.activeResponseEpoch = capturedEpoch;
            state.turnEngine.onGenerating("tool_call_started", "callId=" + callId + ",tool=" + name);
            actions.publishSnapshot();

            toolPort.executeSingle(request, execCtx, (ToolCallOutput toolOutput) ->
                    actorExecutor.execute(() -> {
                        if (!reconnectPolicy.isCurrent(gen)
                                || capturedEpoch != state.currentTurnEpoch()
                                || state.channel == null
                                || state.activePlugin == null) {
                            return;
                        }
                        state.inFlightToolCallIds.remove(callId);
                        if (state.inFlightToolCallIds.isEmpty()) {
                            state.activeToolName = null;
                        }
                        ToolOutcome outcome = toolOutput.outcome();
                        if (outcome instanceof ToolOutcome.Silence silence) {
                            state.channel.sendToolOutput(callId, silence.resultJson());
                            actions.recordSilentAmbientObservation(
                                    state.liveUserText != null ? state.liveUserText : state.lastTurnUserText);
                            state.turnSilenced = true;
                            state.ambientTurnPromoted = false;
                            state.activeResponseId = null;
                            state.activeResponseEpoch = -1L;
                            state.liveAssistantText = null;
                            state.liveUserText = null;
                            state.assistantTextBuffer.setLength(0);
                            drainController.cancelPlaybackPoll();
                            mediaPerception.onAssistantSpeakingChanged(false);
                            if (state.inFlightToolCallIds.isEmpty()) {
                                state.turnEngine.onTurnSettled("tool_stay_silent", "");
                            }
                            actions.publishSnapshot();
                        } else if (outcome instanceof ToolOutcome.EscalateToReasoner esc) {
                            String taskId = actions.escalateToReasoner(esc.goal(), esc.extraContext(), esc.urgency());
                            String replyJson = taskId != null && !taskId.isBlank()
                                    ? "{\"accepted\":true,\"status\":\"running_in_background\",\"task_id\":\""
                                            + taskId + "\",\"note\":\"System 2 reasoning started asynchronously; briefly reassure the user and continue.\"}"
                                    : "{\"accepted\":false,\"error\":\"REASONER_UNAVAILABLE\"}";
                            state.channel.sendToolOutput(callId, replyJson);
                            if (state.inFlightToolCallIds.isEmpty()) {
                                state.turnEngine.onGenerating("tool_escalated_to_reasoner",
                                        "callId=" + callId + ",taskId=" + taskId);
                                state.turnEngine.armGenerationWatchdog(actions::onGenerationWatchdogTimeout);
                                state.channel.createResponse(null);
                                actions.publishSnapshot();
                            }
                        } else if (outcome instanceof ToolOutcome.Handoff handoff) {
                            state.channel.sendToolOutput(callId, "{\"handoff\":true}");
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
                            if (state.inFlightToolCallIds.isEmpty()) {
                                state.turnEngine.onGenerating("tool_output_submitted",
                                        "callId=" + callId + ",tool=" + name);
                                state.turnEngine.armGenerationWatchdog(actions::onGenerationWatchdogTimeout);
                                state.channel.createResponse(null);
                                actions.publishSnapshot();
                            }
                        } else if (outcome instanceof ToolOutcome.Failure failure) {
                            state.channel.sendToolOutput(callId, encodeToolFailureJson(failure));
                            if (state.inFlightToolCallIds.isEmpty()) {
                                state.turnEngine.onGenerating("tool_failure_submitted",
                                        "callId=" + callId + ",error=" + failure.errorCode());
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
    public void onResponseDone(@NonNull AgentUsage usage) {
        final long capturedEpoch = state.currentTurnEpoch();
        actorExecutor.execute(() -> {
            if (!reconnectPolicy.isCurrent(gen)
                    || capturedEpoch != state.currentTurnEpoch()
                    || state.activePlugin == null) {
                return;
            }
            actions.recordActualUsage(usage);
            if (!state.inFlightToolCallIds.isEmpty()) {
                state.activeResponseId = null;
                logger.i(TAG, "Response done with in-flight tools=" + state.inFlightToolCallIds.size()
                        + " (active=" + state.activeToolName + "), keeping turn in THINKING");
                return;
            }
            finishModelResponseOutput("response_done");
        });
    }

    private void finishModelResponseOutput(@NonNull String event) {
        state.turnEngine.cancelAllWatchdogs();
        state.activeResponseId = null;
        state.activeResponseEpoch = -1L;
        if (state.turnSilenced) {
            state.ambientTurnPromoted = false;
            mediaPerception.onAssistantSpeakingChanged(false);
            if (drainController.shouldScheduleDrainOnResponseDone()) {
                actions.closeAfterDrain();
                return;
            }
            state.turnEngine.onTurnSettled(event + "_silenced", "");
            if (state.goAwayDrainPending) {
                actions.onGoAwayTurnDrained();
                return;
            }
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
                        state.ambientTurnPromoted = false;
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
                        state.ambientTurnPromoted = false;
                        mediaPerception.onAssistantSpeakingChanged(false);
                        if (state.turnEngine.isDrainingPlayback() && state.activePlugin != null) {
                            state.turnEngine.onTurnSettled("playback_drained", "");
                            if (state.goAwayDrainPending) {
                                actions.onGoAwayTurnDrained();
                                return;
                            }
                            actions.publishSnapshot();
                        }
                    });
            return;
        }
        state.ambientTurnPromoted = false;
        mediaPerception.onAssistantSpeakingChanged(false);
        state.turnEngine.onTurnSettled(event, "");
        if (state.goAwayDrainPending) {
            actions.onGoAwayTurnDrained();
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
            if (error.kind() == AgentError.Kind.TURN_REJECTED
                    && state.isTransportOpened()
                    && state.activePlugin != null) {
                boolean pairedResponseStillInFlight = state.awaitingPairedResponseAfterCommit
                        && state.turnEngine.turnState() == AgentTurnState.THINKING
                        && state.isExplicitInstantTurn()
                        && state.activeTurnDetection != RealtimeBehaviorHook.TurnDetectionPreference.MANUAL_COMMIT
                        && isEmptyCommitBufferError(error.detail());
                if (pairedResponseStillInFlight) {
                    state.awaitingPairedResponseAfterCommit = false;
                    logger.i(TAG, "Ignoring empty-buffer commit rejection while paired response.create is in flight: "
                            + error.detail());
                    return;
                }
                state.awaitingPairedResponseAfterCommit = false;
                logger.w(TAG, "Recoverable realtime turn error (keeping channel open): " + error.detail());
                state.activeResponseId = null;
                state.activeResponseEpoch = -1L;
                state.turnEngine.cancelAllWatchdogs();
                mediaPerception.onAssistantSpeakingChanged(false);
                if (state.transportFsm.isDrainClosePending() || drainController.isAwaitingDrainClose()) {
                    actions.closeAfterDrain();
                    return;
                }
                state.turnEngine.onTurnSettled("turn_rejected_recover", "");
                actions.publishSnapshot();
                return;
            }
            if (error.retryable() && state.activeEndpoint != null) {
                modelRouter.recordFailure(state.activeEndpoint.descriptor().ref());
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
