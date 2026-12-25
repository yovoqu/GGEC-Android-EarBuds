package com.yovo.biz_agent.internal.kernel.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AudioInputStream;
import com.yovo.biz_agent.api.ModelPoolPort;
import com.yovo.biz_agent.api.RealtimeSessionRequest;
import com.yovo.biz_agent.api.SessionSignal;
import com.yovo.biz_agent.api.VisualInputStream;
import com.yovo.biz_agent.internal.kernel.context.ContextAssembler;
import com.yovo.biz_agent.internal.kernel.model.ModelRouter;
import com.yovo.biz_agent.internal.kernel.pipeline.AdaptiveImageSampler;
import com.yovo.biz_agent.internal.kernel.pipeline.AudioUplinkPipeline;
import com.yovo.biz_agent.internal.kernel.security.ToolDispatcher;
import com.yovo.biz_agent.internal.kernel.telemetry.AgentTracer;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.KeepAlivePort;
import com.yovo.biz_agent.internal.port.MemoryService;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.internal.port.ResourceRegistry;
import com.yovo.biz_agent.internal.port.ToolRegistry;
import com.yovo.biz_agent.model.agent.Modality;
import com.yovo.biz_agent.model.memory.MemoryEpisode;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ModelResolution;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.session.AgentActivityState;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentLifecycleState;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentSessionSnapshot;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.session.HandoffOptions;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.AgentPlugin;
import com.yovo.biz_agent.spi.AgentSpec;
import com.yovo.biz_agent.spi.RealtimeBehaviorHook;
import com.yovo.biz_agent.spi.ToolExecutor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;

/**
 * 实时双向流协调器（高内聚重构版：状态、重连退避、播报排空、服务端下行事件均拆分至同包协作者）：
 * <ul>
 *   <li>同活连接零断连热交接（{@link #hotSwapPlugin}）</li>
 *   <li>弱网/断网优雅挂起（{@link #onNetworkChanged}），网络恢复自动续连并回放上下文</li>
 *   <li>CONNECTING 期间音频帧有界缓冲与松手自动补发 commit（零丢问）</li>
 * </ul>
 */
public final class RealtimeRunner {

    private static final String TAG = "RealtimeRunner";
    private static final int DEFAULT_REALTIME_SAMPLE_RATE_HZ = 24_000;

    public interface Callback {
        void onRealtimeSnapshot(@Nullable AgentSessionSnapshot snapshot);

        void onFinalizedTurns(@NonNull String agentId, @NonNull List<AgentMessage> messages);

        void onHandoffRequested(@NonNull String sessionId, @NonNull String targetCapabilityOrAgentId);
    }

    private final ModelRouter modelRouter;
    private final ModelPoolPort modelPool;
    private final ModelGatewayPort modelGateway;
    private final ToolRegistry toolRegistry;
    private final ToolDispatcher toolDispatcher;
    private final ContextAssembler contextAssembler;
    private final MemoryService memoryService;
    private final KeepAlivePort keepAlivePort;
    private final AgentTracer tracer;
    private final AgentClock clock;
    private final AgentLogger logger;
    private final Executor actorExecutor;
    private final Callback callback;

    private final RealtimeSessionState state = new RealtimeSessionState();
    private final RealtimeReconnectPolicy reconnectPolicy;
    private final RealtimeDrainController drainController;
    private final AudioUplinkPipeline audioPipeline;
    private final AdaptiveImageSampler imageSampler;

    public RealtimeRunner(
            @NonNull ModelRouter modelRouter,
            @NonNull ModelPoolPort modelPool,
            @NonNull ModelGatewayPort modelGateway,
            @NonNull ToolRegistry toolRegistry,
            @NonNull ToolDispatcher toolDispatcher,
            @NonNull ResourceRegistry resourceRegistry,
            @NonNull ContextAssembler contextAssembler,
            @NonNull MemoryService memoryService,
            @NonNull KeepAlivePort keepAlivePort,
            @NonNull AgentTracer tracer,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @NonNull Executor actorExecutor,
            @NonNull ScheduledExecutorService timerExecutor,
            @NonNull Callback callback) {
        this.modelRouter = Objects.requireNonNull(modelRouter, "modelRouter");
        this.modelPool = Objects.requireNonNull(modelPool, "modelPool");
        this.modelGateway = Objects.requireNonNull(modelGateway, "modelGateway");
        this.toolRegistry = Objects.requireNonNull(toolRegistry, "toolRegistry");
        this.toolDispatcher = Objects.requireNonNull(toolDispatcher, "toolDispatcher");
        this.contextAssembler = Objects.requireNonNull(contextAssembler, "contextAssembler");
        this.memoryService = Objects.requireNonNull(memoryService, "memoryService");
        this.keepAlivePort = Objects.requireNonNull(keepAlivePort, "keepAlivePort");
        this.tracer = Objects.requireNonNull(tracer, "tracer");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.actorExecutor = Objects.requireNonNull(actorExecutor, "actorExecutor");
        this.callback = Objects.requireNonNull(callback, "callback");
        this.reconnectPolicy = new RealtimeReconnectPolicy(actorExecutor, timerExecutor);
        this.drainController = new RealtimeDrainController(actorExecutor, timerExecutor);
        this.audioPipeline = new AudioUplinkPipeline(clock);
        this.imageSampler = new AdaptiveImageSampler(clock);
        Objects.requireNonNull(resourceRegistry, "resourceRegistry").register(this.imageSampler);
    }

    @Nullable
    public String activeSessionId() {
        return state.sessionId;
    }

    @Nullable
    public AgentPlugin activePlugin() {
        return state.activePlugin;
    }

    public boolean isRunning() {
        return state.isRunning();
    }

    @NonNull
    public String open(
            @NonNull AgentPlugin plugin,
            @NonNull RealtimeSessionRequest request,
            @NonNull List<AgentMessage> seedContext) {
        closeInternal(false);

        state.sessionId = request.reuseSessionId() != null && !request.reuseSessionId().isBlank()
                ? request.reuseSessionId()
                : "rt_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        state.traceId = tracer.newTraceId();
        state.activePlugin = plugin;
        state.audioSink = request.audioOutputSink();
        state.outputProfile = request.outputProfile();
        state.duplex = request.initialDuplex();
        state.ambientBackgroundStream = request.ambientBackgroundStream();
        state.autoCloseAfterSingleTurn = request.autoCloseAfterSingleTurn();
        state.explicitTurnActive = request.autoCloseAfterSingleTurn();
        state.startedAtMs = clock.nowMs();
        state.sessionMessages.addAll(seedContext);
        reconnectPolicy.resetAttempts();
        drainController.reset();

        if (request.audioInputStream() != null) {
            attachAudioStreamInternal(request.audioInputStream(), DEFAULT_REALTIME_SAMPLE_RATE_HZ);
        }
        if (request.visualInputStream() != null) {
            attachVisualStreamInternal(request.visualInputStream(), true);
        }

        keepAlivePort.acquire(state.sessionId, plugin.spec().descriptor().displayName(),
                request.audioInputStream() != null && request.audioInputStream().descriptor().vadEmbedded());

        connectTransport(request.modelOverride(), false);
        return state.sessionId;
    }

    public void hotSwapPlugin(@NonNull AgentPlugin nextPlugin, @NonNull HandoffOptions options) {
        if (state.sessionId == null || state.activePlugin == null) {
            return;
        }
        state.activePlugin = nextPlugin;
        if (options.duplexOverride() != null) {
            state.duplex = options.duplexOverride();
        }
        state.autoCloseAfterSingleTurn = false;
        drainController.reset();
        keepAlivePort.update(state.sessionId, nextPlugin.spec().descriptor().displayName());

        if (options.modelOverride() != null
                && (state.activeEndpoint == null || !state.activeEndpoint.descriptor().ref().equals(options.modelOverride()))) {
            connectTransport(options.modelOverride(), true);
            return;
        }
        if (state.channel != null && state.channelOpened && state.activeEndpoint != null) {
            applyCurrentPluginToLiveChannel();
            refreshLocalGatePolicy();
            if (!state.muted && !state.responseActive) {
                state.activity = state.explicitTurnActive
                        ? AgentActivityState.LISTENING
                        : nextPlugin.realtimeBehavior().idleReadyState();
            }
            publishSnapshot();
        } else {
            connectTransport(options.modelOverride(), false);
        }
    }

    /** 断网自动挂起并停止音频上行，恢复联网后无感重连并回放上下文（不丢活跃会话）。 */
    public void onNetworkChanged(boolean online) {
        if (!state.isRunning()) {
            return;
        }
        if (!online) {
            state.suspendedByNetwork = true;
            reconnectPolicy.cancelAll();
            closeChannelOnly();
            audioPipeline.setPaused(true);
            state.activity = AgentActivityState.SUSPENDED;
            publishSnapshot();
        } else if (state.suspendedByNetwork) {
            state.suspendedByNetwork = false;
            audioPipeline.setPaused(false);
            reconnectPolicy.resetAttempts();
            connectTransport(null, true);
        }
    }

    public void handleSignal(@NonNull SessionSignal signal) {
        if (state.sessionId == null || state.activePlugin == null) {
            return;
        }
        if (signal instanceof SessionSignal.AttachAudioStream attach) {
            attachAudioStreamInternal(attach.stream(), DEFAULT_REALTIME_SAMPLE_RATE_HZ);
            publishSnapshot();
        } else if (signal instanceof SessionSignal.DetachAudioStream) {
            audioPipeline.detach();
            publishSnapshot();
        } else if (signal instanceof SessionSignal.AttachVisualStream attach) {
            boolean supported = state.activeEndpoint == null
                    || state.activeEndpoint.descriptor().supports(ModelCapability.VISION_IMAGE);
            attachVisualStreamInternal(attach.stream(), supported);
            publishSnapshot();
        } else if (signal instanceof SessionSignal.DetachVisualStream) {
            imageSampler.detach();
            publishSnapshot();
        } else if (signal instanceof SessionSignal.BeginExplicitTurn) {
            drainController.reset();
            interruptPlaybackAndModel();
            state.explicitTurnActive = true;
            state.beginFreshTurn();
            // 清空服务端残留的历史环境音缓冲，避免松手提交时连带数十秒静音/噪音导致回复极慢。
            if (state.channel != null && state.channelOpened) {
                state.channel.clearAudio();
                state.audioBytesSinceLastCommit = 0L;
            }
            // 显式提问按键按下时绝不允许因历史音频焦点丢失而暂停音频上行。
            audioPipeline.setPaused(false);
            refreshLocalGatePolicy();
            logger.i(TAG, "BeginExplicitTurn seq=" + state.turnSeq
                    + " channelOpened=" + state.channelOpened
                    + " clearedBuffer=" + (state.channel != null && state.channelOpened)
                    + " localGate=" + audioPipeline.isLocalGateEnabled()
                    + " muted=" + state.muted
                    + " paused=" + audioPipeline.isPaused());
            if (state.channelOpened && !state.muted) {
                state.activity = AgentActivityState.LISTENING;
            }
            publishSnapshot();
        } else if (signal instanceof SessionSignal.EndExplicitTurn end) {
            state.explicitTurnActive = false;
            refreshLocalGatePolicy();
            Set<ModelCapability> caps = state.activeEndpoint != null
                    ? state.activeEndpoint.descriptor().capabilities() : Set.of();
            String override = state.activePlugin.realtimeBehavior().explicitTurnCommitInstructions(caps);
            boolean shouldAutoClose = end.autoCloseAfterReply()
                    || state.autoCloseAfterSingleTurn
                    || state.activePlugin.realtimeBehavior().autoCloseAfterExplicitTurnReply(state.ambientBackgroundStream);
            if (shouldAutoClose) {
                state.lifecycle = AgentLifecycleState.DRAINING;
                long gen = reconnectPolicy.currentGeneration();
                drainController.arm(gen, () -> reconnectPolicy.isCurrent(gen), () -> closeInternal(true));
            }
            commitOrQueueTurn(override);
            publishSnapshot();
        } else if (signal instanceof SessionSignal.CommitTurn commit) {
            commitOrQueueTurn(commit.instructionsOverride());
            publishSnapshot();
        } else if (signal instanceof SessionSignal.Interrupt) {
            interruptPlaybackAndModel();
            publishSnapshot();
        } else if (signal instanceof SessionSignal.SetMuted setMuted) {
            state.muted = setMuted.muted();
            audioPipeline.setMuted(state.muted);
            if (state.channel != null && state.channelOpened) {
                state.channel.muteInput(state.muted);
            }
            if (state.muted) {
                state.inputAudioLevel = 0f;
                state.activity = AgentActivityState.MUTED;
            } else if (state.channelOpened && !state.responseActive) {
                state.activity = state.explicitTurnActive
                        ? AgentActivityState.LISTENING
                        : state.activePlugin.realtimeBehavior().idleReadyState();
            }
            publishSnapshot();
        } else if (signal instanceof SessionSignal.SetDuplex setDuplex) {
            state.duplex = setDuplex.duplex();
            if (state.channel != null && state.channelOpened && state.activeEndpoint != null) {
                RealtimeBehaviorHook.TurnDetectionPreference pref = state.activePlugin.realtimeBehavior()
                        .turnDetectionPreference(state.duplex, state.activeEndpoint.descriptor().capabilities());
                state.channel.updateSession(pref, null, null);
            }
            publishSnapshot();
        } else if (signal instanceof SessionSignal.SubmitText submit) {
            if (!submit.text().isBlank() && state.channel != null && state.channelOpened) {
                interruptPlaybackAndModel();
                long now = clock.nowMs();
                state.sessionMessages.add(new AgentMessage(
                        "rtm_" + UUID.randomUUID().toString().substring(0, 8),
                        AgentMessage.Role.USER,
                        List.of(new ContentPart.Text(submit.text())),
                        AgentMessage.Status.COMPLETE,
                        state.activePlugin.spec().descriptor().id(),
                        null, AgentUsage.EMPTY, null, null, now, now));
                state.channel.sendText("user", submit.text());
                state.channel.createResponse(null);
                state.activity = AgentActivityState.THINKING;
                publishSnapshot();
            }
        } else if (signal instanceof SessionSignal.SwitchModel sw) {
            connectTransport(sw.modelRef(), true);
        } else if (signal instanceof SessionSignal.AudioFocusChanged focus) {
            logger.i(TAG, "AudioFocusChanged focused=" + focus.focused());
            AudioInputStream current = audioPipeline.currentStream();
            boolean localMicStream = current != null && current.descriptor().vadEmbedded();
            if (localMicStream) {
                audioPipeline.setPaused(!focus.focused());
            }
            if (!focus.focused()) {
                if (state.audioSink != null) {
                    state.audioSink.clearBuffer();
                }
                if (localMicStream && state.channelOpened) {
                    state.activity = AgentActivityState.SUSPENDED;
                }
            } else if (state.channelOpened && !state.responseActive) {
                state.activity = state.muted ? AgentActivityState.MUTED
                        : (state.explicitTurnActive
                        ? AgentActivityState.LISTENING
                        : state.activePlugin.realtimeBehavior().idleReadyState());
            }
            publishSnapshot();
        } else if (signal instanceof SessionSignal.PowerModeChanged power) {
            imageSampler.setLowPowerMode(power.lowPower());
        }
    }

    public void close() {
        closeInternal(true);
    }

    private void connectTransport(@Nullable ModelRef modelOverride, boolean replayHistory) {
        if (state.activePlugin == null || state.sessionId == null) {
            return;
        }
        closeChannelOnly();
        AgentSpec spec = state.activePlugin.spec();
        ModelResolution resolution = modelRouter.resolve(
                spec.descriptor().id(), spec.primaryModelRequirement(), modelOverride);
        if (resolution instanceof ModelResolution.NotConfigured nc) {
            failSession(AgentError.of(AgentError.Kind.MODEL_NOT_CONFIGURED, nc.reason()));
            return;
        }
        if (resolution instanceof ModelResolution.MissingCapability mc) {
            failSession(AgentError.of(AgentError.Kind.MODEL_INCOMPATIBLE, mc.reason()));
            return;
        }

        ResolvedModelEndpoint endpoint = ((ModelResolution.Resolved) resolution).endpoint();
        state.activeEndpoint = endpoint;
        state.lifecycle = AgentLifecycleState.INITIALIZING;
        state.activity = AgentActivityState.CONNECTING;
        state.channelOpened = false;
        state.responseActive = false;
        state.audioBytesSinceLastCommit = 0L;
        state.turnHadServerCommit = false;
        state.lastError = null;
        imageSampler.setVisualSupported(endpoint.descriptor().supports(ModelCapability.VISION_IMAGE));

        ContextAssembler.AssembledContext assembled = contextAssembler.assemble(
                spec, endpoint.descriptor().capabilities(), endpoint.descriptor().contextWindow(),
                modelPool.userCustomInstructions(), null, state.sessionMessages, Map.of());
        List<ToolSpec> toolSpecs = collectToolSpecs(spec, endpoint);
        RealtimeBehaviorHook.TurnDetectionPreference tdPref = state.activePlugin.realtimeBehavior()
                .turnDetectionPreference(state.duplex, endpoint.descriptor().capabilities());

        long gen = reconnectPolicy.nextGeneration();
        reconnectPolicy.armConnectTimeout(gen, () -> {
            if (!state.channelOpened && state.lifecycle == AgentLifecycleState.INITIALIZING) {
                failSession(AgentError.of(AgentError.Kind.UPSTREAM_UNAVAILABLE, "Connection timed out"));
            }
        });
        publishSnapshot();

        ModelGatewayPort.RealtimeOpenRequest openReq = new ModelGatewayPort.RealtimeOpenRequest(
                assembled.systemPrompt(), toolSpecs, tdPref, endpoint.voice());
        RealtimeInboundRouter router = new RealtimeInboundRouter(
                gen, endpoint, replayHistory, assembled.trimmedWorkingTurns(),
                state, reconnectPolicy, drainController, audioPipeline, imageSampler,
                modelRouter, toolRegistry, toolDispatcher, logger, actorExecutor,
                new RealtimeInboundRouter.Actions() {
                    @Override
                    public void refreshLocalGatePolicy() {
                        RealtimeRunner.this.refreshLocalGatePolicy();
                    }

                    @Override
                    public void commitQueuedTurn(@Nullable String instructionsOverride) {
                        commitOrQueueTurn(instructionsOverride);
                    }

                    @Override
                    public void sendCreateResponseWithNegotiation(@Nullable String instructionsOverride) {
                        sendCreateResponseWithCapabilityNegotiation(instructionsOverride);
                    }

                    @Override
                    public void interruptPlaybackAndModel() {
                        RealtimeRunner.this.interruptPlaybackAndModel();
                    }

                    @Override
                    public void recordFinalizedTurn(@NonNull AgentMessage.Role role, @NonNull String text) {
                        RealtimeRunner.this.recordFinalizedTurn(role, text);
                    }

                    @Override
                    public void onHandoffRequested(@NonNull String sid, @NonNull String target) {
                        callback.onHandoffRequested(sid, target);
                    }

                    @Override
                    public void scheduleReconnect(long g) {
                        state.activity = AgentActivityState.CONNECTING;
                        publishSnapshot();
                        reconnectPolicy.scheduleReconnect(g, () -> {
                            if (state.isRunning() && !state.suspendedByNetwork) {
                                connectTransport(null, true);
                            }
                        });
                    }

                    @Override
                    public void failSession(@NonNull AgentError error) {
                        RealtimeRunner.this.failSession(error);
                    }

                    @Override
                    public void closeAfterDrain() {
                        closeInternal(true);
                    }

                    @Override
                    public void publishSnapshot() {
                        RealtimeRunner.this.publishSnapshot();
                    }
                });
        state.channel = modelGateway.openRealtime(endpoint, openReq, router);
    }

    private void applyCurrentPluginToLiveChannel() {
        if (state.activePlugin == null || state.activeEndpoint == null || state.channel == null) {
            return;
        }
        AgentSpec spec = state.activePlugin.spec();
        ContextAssembler.AssembledContext assembled = contextAssembler.assemble(
                spec, state.activeEndpoint.descriptor().capabilities(),
                state.activeEndpoint.descriptor().contextWindow(),
                modelPool.userCustomInstructions(), null, state.sessionMessages, Map.of());
        RealtimeBehaviorHook.TurnDetectionPreference tdPref = state.activePlugin.realtimeBehavior()
                .turnDetectionPreference(state.duplex, state.activeEndpoint.descriptor().capabilities());
        state.channel.updateSession(tdPref, assembled.systemPrompt(), collectToolSpecs(spec, state.activeEndpoint));
    }

    private List<ToolSpec> collectToolSpecs(@NonNull AgentSpec spec, @NonNull ResolvedModelEndpoint endpoint) {
        if (!endpoint.descriptor().supports(ModelCapability.TOOL_CALLING)) {
            return List.of();
        }
        List<ToolExecutor> allowed = toolRegistry.resolveFor(spec.toolPolicy(), spec.privateTools());
        List<ToolSpec> specs = new ArrayList<>(allowed.size());
        for (ToolExecutor exec : allowed) {
            specs.add(exec.spec());
        }
        return specs;
    }

    private void attachAudioStreamInternal(@NonNull AudioInputStream stream, int targetRate) {
        boolean useGate = state.activePlugin != null
                && state.activePlugin.realtimeBehavior().shouldUseLocalSpeechGate(stream.descriptor(), state.explicitTurnActive);
        audioPipeline.attach(stream, targetRate, useGate, new AudioUplinkPipeline.OutputConsumer() {
            @Override
            public void onAudioFrame(@NonNull byte[] resampledPcm16) {
                actorExecutor.execute(() -> {
                    if (state.channel != null && state.channelOpened) {
                        state.channel.sendAudio(resampledPcm16);
                        state.audioBytesSinceLastCommit += resampledPcm16.length;
                        state.turnAudioBytesSent += resampledPcm16.length;
                        state.totalAudioFramesSent++;
                        if (state.totalAudioFramesSent == 1 || (state.totalAudioFramesSent % 100) == 0) {
                            logger.i(TAG, "Uplink audio frames=" + state.totalAudioFramesSent
                                    + " bytesSinceCommit=" + state.audioBytesSinceLastCommit
                                    + " explicitTurn=" + state.explicitTurnActive);
                        }
                    } else if (state.isRunning() && !state.channelOpened) {
                        state.bufferAudioFrame(resampledPcm16);
                    }
                });
            }

            @Override
            public void onAudioLevel(float normalizedLevel) {
                actorExecutor.execute(() -> {
                    if (Math.abs(normalizedLevel - state.inputAudioLevel) >= 0.04f) {
                        state.inputAudioLevel = normalizedLevel;
                        publishSnapshot();
                    }
                });
            }

            @Override
            public void onStreamError(@NonNull AgentError error) {
                actorExecutor.execute(() -> {
                    state.lastError = error;
                    publishSnapshot();
                });
            }
        });
    }

    private void attachVisualStreamInternal(@NonNull VisualInputStream stream, boolean supported) {
        imageSampler.attach(stream, supported, (data, mimeType, timestampMs) ->
                actorExecutor.execute(() -> {
                    // 显式按键提问期间暂停大图上行，避免 200KB+ Base64 帧堵塞单条 WebSocket 导致语音首字延迟飙升。
                    if (state.channel != null && state.channelOpened && !state.explicitTurnActive) {
                        state.channel.sendImage(data, mimeType);
                    }
                }));
    }

    private void refreshLocalGatePolicy() {
        AudioInputStream current = audioPipeline.currentStream();
        if (current == null || state.activePlugin == null) {
            return;
        }
        audioPipeline.setLocalGateEnabled(state.activePlugin.realtimeBehavior()
                .shouldUseLocalSpeechGate(current.descriptor(), state.explicitTurnActive));
    }

    private void commitOrQueueTurn(@Nullable String instructionsOverride) {
        if (state.channel != null && state.channelOpened) {
            long minBytes = state.minCommitBytes();
            long buffered = state.audioBytesSinceLastCommit;
            logger.i(TAG, "commitOrQueueTurn bufferedBytes=" + buffered
                    + " minBytes=" + minBytes
                    + " turnBytes=" + state.turnAudioBytesSent
                    + " totalFrames=" + state.totalAudioFramesSent
                    + " responseActive=" + state.responseActive
                    + " turnHadResponse=" + state.turnHadResponse
                    + " serverCommitted=" + state.turnHadServerCommit);
            if (state.responseActive || state.turnHadResponse) {
                // 本轮已经由服务端 VAD 或前次触发进入回复，绝不补发重复 commit/response.create。
                state.turnHadServerCommit = false;
                return;
            }
            if (buffered >= minBytes) {
                state.channel.commitAudio();
                state.audioBytesSinceLastCommit = 0L;
                state.turnHadServerCommit = false;
                sendCreateResponseWithCapabilityNegotiation(instructionsOverride);
                state.activity = AgentActivityState.THINKING;
            } else if (state.turnHadServerCommit) {
                // 服务端已在按键期间提交音频（可能此前选择了 stay_silent），直接补发 response.create 保障必答。
                state.turnHadServerCommit = false;
                sendCreateResponseWithCapabilityNegotiation(instructionsOverride);
                state.activity = AgentActivityState.THINKING;
            } else {
                logger.w(TAG, "Skip empty input_audio_buffer.commit (bufferedBytes=" + buffered
                        + " < minBytes=" + minBytes + ")");
                if (drainController.isAwaitingDrainClose()) {
                    closeInternal(true);
                    return;
                }
                if (!state.muted && state.activePlugin != null) {
                    state.activity = state.activePlugin.realtimeBehavior().idleReadyState();
                }
            }
        } else if (state.isRunning() && !state.channelOpened) {
            state.pendingCommit = true;
            state.pendingCommitInstructions = instructionsOverride;
        }
    }

    private void sendCreateResponseWithCapabilityNegotiation(@Nullable String instructionsOverride) {
        if (state.channel == null) {
            return;
        }
        if (instructionsOverride == null || instructionsOverride.isBlank()) {
            state.channel.createResponse(null);
            return;
        }
        boolean supportsOverride = state.activeEndpoint != null
                && state.activeEndpoint.descriptor().supports(ModelCapability.PER_TURN_INSTRUCTION_OVERRIDE);
        if (supportsOverride) {
            state.channel.createResponse(instructionsOverride);
        } else {
            state.channel.sendText("system", instructionsOverride);
            state.channel.createResponse(null);
        }
    }

    private void interruptPlaybackAndModel() {
        drainController.cancelPlaybackPoll();
        int playedMs = 0;
        if (state.audioSink != null && state.audioSinkStarted) {
            playedMs = state.audioSink.playedDurationMs();
            state.audioSink.clearBuffer();
        }
        imageSampler.setModelSpeaking(false);
        if (state.channel != null && state.channelOpened && state.responseActive) {
            state.channel.cancelResponse();
            if (state.activeResponseItemId != null) {
                state.channel.truncateItem(state.activeResponseItemId, state.activeResponseContentIndex, playedMs);
            }
        }
        state.responseActive = false;
        state.activeResponseItemId = null;
    }

    private void recordFinalizedTurn(@NonNull AgentMessage.Role role, @NonNull String text) {
        if (state.activePlugin == null || state.sessionId == null) {
            return;
        }
        long now = clock.nowMs();
        AgentMessage msg = new AgentMessage(
                "rtm_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10),
                role,
                List.of(new ContentPart.AudioTranscript(text, true)),
                AgentMessage.Status.COMPLETE,
                state.activePlugin.spec().descriptor().id(),
                state.activeEndpoint != null ? state.activeEndpoint.descriptor().displayName() : null,
                AgentUsage.EMPTY, null, AgentMessage.FinishReason.STOP, now, now);
        state.sessionMessages.add(msg);
        if (state.activePlugin.spec().memoryPolicy().recordEpisodes() && memoryService.isEnabled()) {
            memoryService.recordEpisode(new MemoryEpisode(
                    "ep_" + msg.id(), state.sessionId, state.activePlugin.spec().descriptor().id(),
                    Modality.AUDIO, role.name().toLowerCase(), text, 0.6, false, now));
        }
    }

    private void failSession(@NonNull AgentError error) {
        logger.w(TAG, "Realtime session failed kind=" + error.kind() + " detail=" + error.detail());
        reconnectPolicy.cancelAll();
        drainController.reset();
        closeChannelOnly();
        state.lastError = error;
        state.lifecycle = AgentLifecycleState.FAILED;
        state.activity = AgentActivityState.ERROR;
        publishSnapshot();
    }

    private void closeChannelOnly() {
        reconnectPolicy.nextGeneration();
        state.channelOpened = false;
        state.responseActive = false;
        state.audioBytesSinceLastCommit = 0L;
        state.turnHadServerCommit = false;
        ModelGatewayPort.RealtimeChannel ch = state.channel;
        state.channel = null;
        if (ch != null) {
            ch.close();
        }
    }

    private void closeInternal(boolean emitSnapshot) {
        reconnectPolicy.cancelAll();
        drainController.reset();
        closeChannelOnly();
        audioPipeline.detach();
        imageSampler.detach();
        if (state.audioSink != null && state.audioSinkStarted) {
            state.audioSink.stop();
        }
        state.audioSinkStarted = false;
        String closingId = state.sessionId;
        String closingAgentId = state.activePlugin != null ? state.activePlugin.spec().descriptor().id() : null;
        List<AgentMessage> finalized = List.copyOf(state.sessionMessages);
        if (closingId != null) {
            keepAlivePort.release(closingId);
        }
        if (closingAgentId != null && !finalized.isEmpty()) {
            callback.onFinalizedTurns(closingAgentId, finalized);
        }
        state.resetAll();
        if (emitSnapshot) {
            callback.onRealtimeSnapshot(null);
        }
    }

    private void publishSnapshot() {
        callback.onRealtimeSnapshot(state.toSnapshot(imageSampler.isAttached(), clock.nowMs()));
    }
}
