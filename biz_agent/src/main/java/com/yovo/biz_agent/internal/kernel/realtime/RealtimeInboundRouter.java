package com.yovo.biz_agent.internal.kernel.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.kernel.model.ModelRouter;
import com.yovo.biz_agent.internal.kernel.pipeline.AdaptiveImageSampler;
import com.yovo.biz_agent.internal.kernel.pipeline.AudioUplinkPipeline;
import com.yovo.biz_agent.internal.kernel.pipeline.PcmResampler;
import com.yovo.biz_agent.internal.kernel.security.GuardrailChain;
import com.yovo.biz_agent.internal.kernel.security.SecretRedactor;
import com.yovo.biz_agent.internal.kernel.security.ToolDispatcher;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.internal.port.ToolRegistry;
import com.yovo.biz_agent.model.media.AudioOutputProfile;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelDescriptor;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.session.AgentActivityState;
import com.yovo.biz_agent.model.session.AgentDuplex;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentLifecycleState;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.spi.Guardrail;
import com.yovo.biz_agent.spi.ToolExecutor;

import java.util.List;
import java.util.concurrent.Executor;

/**
 * 实时通道下行事件路由器（从原 1053 行 RealtimeRunner 拆解而来的高内聚服务端事件处理器）。
 */
final class RealtimeInboundRouter implements ModelGatewayPort.RealtimeListener {

    private static final String TAG = "RealtimeInboundRouter";

    interface Actions {
        void refreshLocalGatePolicy();

        void commitQueuedTurn(@Nullable String instructionsOverride);

        void sendCreateResponseWithNegotiation(@Nullable String instructionsOverride);

        void interruptPlaybackAndModel();

        void recordFinalizedTurn(@NonNull AgentMessage.Role role, @NonNull String text);

        boolean allowProactiveResponse();

        void recordProactiveUtterance();

        void recordSilentAmbientObservation(@Nullable String text);

        boolean dispatchAsyncBackgroundTool(
                @NonNull ToolExecutor tool,
                @NonNull ToolInvocationContext ctx,
                @NonNull String argumentsJson);

        void onHandoffRequested(@NonNull String sessionId, @NonNull String targetCapabilityOrAgentId);

        void scheduleReconnect(long gen);

        void failSession(@NonNull AgentError error);

        void closeAfterDrain();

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
    private final AdaptiveImageSampler imageSampler;
    private final ModelRouter modelRouter;
    private final ToolRegistry toolRegistry;
    private final ToolDispatcher toolDispatcher;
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
            @NonNull AdaptiveImageSampler imageSampler,
            @NonNull ModelRouter modelRouter,
            @NonNull ToolRegistry toolRegistry,
            @NonNull ToolDispatcher toolDispatcher,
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
        this.imageSampler = imageSampler;
        this.modelRouter = modelRouter;
        this.toolRegistry = toolRegistry;
        this.toolDispatcher = toolDispatcher;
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
            state.channelOpened = true;
            state.suspendedByNetwork = false;
            state.inputSampleRateHz = inputSampleRateHz > 0 ? inputSampleRateHz : 24_000;
            state.outputSampleRateHz = outputSampleRateHz > 0 ? outputSampleRateHz : 24_000;
            state.audioBytesSinceLastCommit = 0L;
            state.turnHadServerCommit = false;
            state.lifecycle = drainController.isAwaitingDrainClose()
                    ? AgentLifecycleState.DRAINING : AgentLifecycleState.ACTIVE;
            audioPipeline.setTargetSampleRateHz(inputSampleRateHz);
            actions.refreshLocalGatePolicy();
            if (state.muted && state.channel != null) {
                state.channel.muteInput(true);
            }
            if (replayHistory && state.channel != null && !replayTurns.isEmpty()) {
                for (AgentMessage m : replayTurns) {
                    String txt = m.plainText().trim();
                    if (!txt.isEmpty()
                            && (m.role() == AgentMessage.Role.USER || m.role() == AgentMessage.Role.ASSISTANT)) {
                        state.channel.sendText(m.role() == AgentMessage.Role.USER ? "user" : "assistant", txt);
                    }
                }
            }
            int flushedFrames = 0;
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
            logger.i(TAG, "Realtime opened inRate=" + state.inputSampleRateHz
                    + " outRate=" + outputSampleRateHz
                    + " flushedFrames=" + flushedFrames
                    + " flushedBytes=" + state.audioBytesSinceLastCommit
                    + " pendingCommit=" + state.pendingCommit);
            if (state.pendingCommit && state.channel != null) {
                String instr = state.pendingCommitInstructions;
                state.pendingCommit = false;
                state.pendingCommitInstructions = null;
                actions.commitQueuedTurn(instr);
            } else {
                state.activity = state.muted ? AgentActivityState.MUTED
                        : (state.explicitTurnActive
                        ? AgentActivityState.LISTENING
                        : state.activePlugin.realtimeBehavior().idleReadyState(state.mode, state.duplex));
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
            ModelRef updatedRef = new ModelRef(cur.ref().providerId(), effectiveModelId);
            ModelDescriptor updatedDesc = new ModelDescriptor(
                    updatedRef,
                    cur.displayName(),
                    effectiveModelId,
                    cur.transportKind(),
                    cur.tier(),
                    cur.capabilities(),
                    cur.contextWindow(),
                    cur.maxOutputTokens(),
                    cur.configured());
            state.activeEndpoint = new ResolvedModelEndpoint(
                    updatedDesc,
                    state.activeEndpoint.baseUrl(),
                    state.activeEndpoint.apiKey(),
                    state.activeEndpoint.protocolId(),
                    state.activeEndpoint.voice());
            actions.publishSnapshot();
        });
    }

    @Override
    public void onSpeechStarted() {
        actorExecutor.execute(() -> {
            if (!reconnectPolicy.isCurrent(gen)) {
                return;
            }
            boolean playbackActive = state.responseActive
                    || (state.audioSink != null && state.audioSink.isPlaying());
            boolean hasTrueAec = state.duplex == AgentDuplex.FULL_DUPLEX
                    && state.outputProfile == AudioOutputProfile.VOICE_COMMUNICATION;
            if (playbackActive && !hasTrueAec) {
                // 无硬件回声消除（MEDIA_STREAM / 半双工）时，绝不允许扬声器回声或环境音触发自打断。
                logger.i(TAG, "Ignoring speech_started during playback (duplex=" + state.duplex
                        + " profile=" + state.outputProfile + ")");
                return;
            }
            drainController.cancelPlaybackPoll();
            if (hasTrueAec && state.responseActive) {
                actions.interruptPlaybackAndModel();
            }
            if (!state.explicitTurnActive && !state.responseActive) {
                state.beginFreshTurn();
            }
            if (!state.muted) {
                state.activity = AgentActivityState.LISTENING;
            }
            actions.publishSnapshot();
        });
    }

    @Override
    public void onSpeechStopped() {
        actorExecutor.execute(() -> {
            if (!reconnectPolicy.isCurrent(gen)) {
                return;
            }
            boolean playbackActive = state.responseActive
                    || (state.audioSink != null && state.audioSink.isPlaying());
            if (!state.muted && !playbackActive) {
                state.activity = AgentActivityState.THINKING;
                actions.publishSnapshot();
            }
        });
    }

    @Override
    public void onInputCommitted() {
        actorExecutor.execute(() -> {
            if (!reconnectPolicy.isCurrent(gen)) {
                return;
            }
            long prevBytes = state.audioBytesSinceLastCommit;
            state.audioBytesSinceLastCommit = 0L;
            if (state.explicitTurnActive) {
                state.turnHadServerCommit = true;
            }
            logger.i(TAG, "Server committed input_audio_buffer prevBytes=" + prevBytes
                    + " explicitTurn=" + state.explicitTurnActive);
        });
    }

    @Override
    public void onResponseCreated() {
        onResponseCreated(null);
    }

    @Override
    public void onResponseCreated(@Nullable String responseId) {
        actorExecutor.execute(() -> {
            if (!reconnectPolicy.isCurrent(gen)) {
                return;
            }
            if (state.ambientBackgroundStream && !state.explicitTurnActive
                    && !actions.allowProactiveResponse()) {
                // 持续陪伴流处于非显式提问态且 ProactivityEngine 抑制开口（冷却/小时预算/免打扰）：
                // 取消本次发言并静默沉淀当前环境转写至 Episodic Memory。
                state.turnSilenced = true;
                state.responseActive = false;
                state.activeResponseId = null;
                if (state.channel != null && state.channelOpened) {
                    state.channel.cancelResponse();
                }
                actions.recordSilentAmbientObservation(
                        state.liveUserText != null ? state.liveUserText : state.lastTurnUserText);
                state.liveAssistantText = null;
                state.assistantTextBuffer.setLength(0);
                if (!state.muted && state.activePlugin != null) {
                    state.activity = state.activePlugin.realtimeBehavior().idleReadyState(state.mode, state.duplex);
                }
                actions.publishSnapshot();
                return;
            }
            state.responseActive = true;
            state.activeResponseId = responseId;
            state.turnHadResponse = true;
            state.turnSilenced = false;
            state.proactiveUtteranceRecordedForTurn = false;
            drainController.onResponseStarted();
            state.assistantTextBuffer.setLength(0);
            state.liveAssistantText = null;
            state.activeResponseItemId = null;
            state.activity = AgentActivityState.THINKING;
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
        actorExecutor.execute(() -> {
            if (!reconnectPolicy.isCurrent(gen) || state.turnSilenced) {
                return;
            }
            if (isStaleResponseFrame(responseId)) {
                return;
            }
            if (state.ambientBackgroundStream && !state.explicitTurnActive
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
            imageSampler.setModelSpeaking(true);
            if (state.activity != AgentActivityState.SPEAKING) {
                state.activity = AgentActivityState.SPEAKING;
                actions.publishSnapshot();
            }
        });
    }

    @Override
    public void onAssistantTranscriptDelta(@NonNull String delta) {
        onAssistantTranscriptDelta(null, delta);
    }

    @Override
    public void onAssistantTranscriptDelta(@Nullable String responseId, @NonNull String delta) {
        actorExecutor.execute(() -> {
            if (!reconnectPolicy.isCurrent(gen) || state.turnSilenced) {
                return;
            }
            if (isStaleResponseFrame(responseId)) {
                return;
            }
            state.assistantTextBuffer.append(delta);
            state.liveAssistantText = sanitizeOutput(state.assistantTextBuffer.toString());
            actions.publishSnapshot();
        });
    }

    @Override
    public void onAssistantTranscriptDone(@NonNull String fullText) {
        actorExecutor.execute(() -> {
            if (!reconnectPolicy.isCurrent(gen) || state.turnSilenced) {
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
            if (!reconnectPolicy.isCurrent(gen) || delta.isEmpty()) {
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
        actorExecutor.execute(() -> {
            if (!reconnectPolicy.isCurrent(gen)) {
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
        return !state.responseActive && state.activeResponseId != null;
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
        actorExecutor.execute(() -> {
            if (!reconnectPolicy.isCurrent(gen) || state.activePlugin == null || state.sessionId == null) {
                return;
            }
            List<ToolExecutor> currentAllowed = toolRegistry.resolveFor(
                    state.activePlugin.spec().toolPolicy(), state.activePlugin.spec().privateTools());
            ToolInvocationContext ctx = new ToolInvocationContext(
                    state.traceId != null ? state.traceId : "",
                    state.sessionId,
                    state.activePlugin.spec().descriptor().id(),
                    callId,
                    state.activeEndpoint != null ? state.activeEndpoint.descriptor().ref().key() : null);

            // Fast/Async 双循环分流：若命中标记为 asyncBackground 的慢工具，立即派发后台异步循环并口头确认，零阻塞语音对话
            for (ToolExecutor candidate : currentAllowed) {
                if (candidate.spec().name().equals(name) && candidate.spec().asyncBackground()) {
                    if (actions.dispatchAsyncBackgroundTool(candidate, ctx, argumentsJson)) {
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

            toolDispatcher.dispatch(currentAllowed, ctx, name, argumentsJson, outcome ->
                    actorExecutor.execute(() -> {
                        if (!reconnectPolicy.isCurrent(gen) || state.channel == null || state.activePlugin == null) {
                            return;
                        }
                        if (outcome instanceof ToolOutcome.Silence silence) {
                            state.channel.sendToolOutput(callId, silence.resultJson());
                            actions.recordSilentAmbientObservation(
                        state.liveUserText != null ? state.liveUserText : state.lastTurnUserText);
                            state.turnSilenced = true;
                            state.responseActive = false;
                            state.liveAssistantText = null;
                            state.liveUserText = null;
                            state.assistantTextBuffer.setLength(0);
                            drainController.cancelPlaybackPoll();
                            imageSampler.setModelSpeaking(false);
                            if (!state.muted) {
                                state.activity = state.activePlugin.realtimeBehavior().idleReadyState(state.mode, state.duplex);
                            }
                            actions.publishSnapshot();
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
                            state.channel.createResponse(null);
                        } else if (outcome instanceof ToolOutcome.Failure failure) {
                            state.channel.sendToolOutput(callId,
                                    "{\"ok\":false,\"error\":\"" + failure.errorCode()
                                            + "\",\"message\":\"" + failure.message() + "\"}");
                            state.channel.createResponse(null);
                        }
                    }));
        });
    }

    @Override
    public void onResponseDone(@NonNull AgentUsage usage) {
        actorExecutor.execute(() -> {
            if (!reconnectPolicy.isCurrent(gen) || state.activePlugin == null) {
                return;
            }
            state.responseActive = false;
            if (state.turnSilenced) {
                imageSampler.setModelSpeaking(false);
                if (drainController.shouldScheduleDrainOnResponseDone()) {
                    actions.closeAfterDrain();
                    return;
                }
                if (!state.muted) {
                    state.activity = state.explicitTurnActive
                            ? AgentActivityState.LISTENING
                            : state.activePlugin.realtimeBehavior().idleReadyState(state.mode, state.duplex);
                }
                actions.publishSnapshot();
                return;
            }
            if (drainController.shouldScheduleDrainOnResponseDone()) {
                drainController.pollUntilDrained(
                        () -> reconnectPolicy.isCurrent(gen),
                        () -> state.audioSink,
                        () -> {
                            imageSampler.setModelSpeaking(false);
                            actions.closeAfterDrain();
                        });
                return;
            }
            if (state.audioSink != null && state.audioSink.isPlaying()) {
                // 等待真实 AudioTrack 硬件播放队列排空后再退出 SPEAKING，确保气泡跟随语音完整结束。
                state.activity = AgentActivityState.SPEAKING;
                actions.publishSnapshot();
                drainController.pollPlaybackFinished(
                        () -> reconnectPolicy.isCurrent(gen),
                        () -> state.audioSink,
                        () -> {
                            imageSampler.setModelSpeaking(false);
                            if (!state.responseActive && !state.muted && state.activePlugin != null) {
                                state.activity = state.explicitTurnActive
                                        ? AgentActivityState.LISTENING
                                        : state.activePlugin.realtimeBehavior().idleReadyState(state.mode, state.duplex);
                                actions.publishSnapshot();
                            }
                        });
                return;
            }
            imageSampler.setModelSpeaking(false);
            if (!state.muted) {
                state.activity = state.explicitTurnActive
                        ? AgentActivityState.LISTENING
                        : state.activePlugin.realtimeBehavior().idleReadyState(state.mode, state.duplex);
            }
            actions.publishSnapshot();
        });
    }

    @Override
    public void onError(@NonNull AgentError error) {
        actorExecutor.execute(() -> {
            if (!reconnectPolicy.isCurrent(gen)) {
                return;
            }
            // 回合级可恢复服务端拒绝（如 buffer too small / 重复提交等）绝不撕毁健康长连接。
            if (error.kind() == AgentError.Kind.TURN_REJECTED
                    && state.channel != null
                    && state.channelOpened
                    && state.activePlugin != null) {
                logger.w(TAG, "Recoverable realtime turn error (keeping channel open): " + error.detail());
                state.lastError = error;
                state.responseActive = false;
                imageSampler.setModelSpeaking(false);
                if (drainController.isAwaitingDrainClose()) {
                    actions.closeAfterDrain();
                    return;
                }
                if (!state.muted) {
                    state.activity = state.explicitTurnActive
                            ? AgentActivityState.LISTENING
                            : state.activePlugin.realtimeBehavior().idleReadyState(state.mode, state.duplex);
                }
                actions.publishSnapshot();
                return;
            }
            if (error.retryable() && state.activeEndpoint != null) {
                modelRouter.recordFailure(state.activeEndpoint.descriptor().ref());
            }
            if (error.retryable() && reconnectPolicy.canRetry()) {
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
            if (!normal && reconnectPolicy.canRetry() && state.isRunning() && !state.suspendedByNetwork) {
                actions.scheduleReconnect(gen);
            } else if (!normal && !state.suspendedByNetwork) {
                actions.failSession(AgentError.of(AgentError.Kind.TRANSPORT_DROPPED, reason));
            }
        });
    }
}
