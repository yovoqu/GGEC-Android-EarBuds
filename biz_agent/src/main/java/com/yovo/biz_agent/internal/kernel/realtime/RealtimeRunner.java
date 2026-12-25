package com.yovo.biz_agent.internal.kernel.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AudioInputStream;
import com.yovo.biz_agent.api.InstantMessageSignal;
import com.yovo.biz_agent.api.ModelPoolPort;
import com.yovo.biz_agent.api.RealtimeSessionRequest;
import com.yovo.biz_agent.api.SessionSignal;
import com.yovo.biz_agent.api.VisualInputStream;
import com.yovo.biz_agent.internal.kernel.background.BackgroundLoopRunner;
import com.yovo.biz_agent.internal.kernel.context.ContextAssembler;
import com.yovo.biz_agent.internal.kernel.model.ModelRouter;
import com.yovo.biz_agent.internal.kernel.pipeline.AdaptiveImageSampler;
import com.yovo.biz_agent.internal.kernel.pipeline.AudioUplinkPipeline;
import com.yovo.biz_agent.internal.kernel.security.GuardrailChain;
import com.yovo.biz_agent.internal.kernel.security.ToolDispatcher;
import com.yovo.biz_agent.internal.kernel.telemetry.AgentTracer;
import com.yovo.biz_agent.internal.kernel.wakeup.ProactivityEngine;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.KeepAlivePort;
import com.yovo.biz_agent.internal.port.MemoryService;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.internal.port.ResourceRegistry;
import com.yovo.biz_agent.internal.port.ToolRegistry;
import com.yovo.biz_agent.model.agent.HostPersonaOverride;
import com.yovo.biz_agent.model.agent.Modality;
import com.yovo.biz_agent.model.media.AudioOutputProfile;
import com.yovo.biz_agent.model.memory.MemoryEpisode;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ModelResolution;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.session.AgentActivityState;
import com.yovo.biz_agent.model.session.AgentDuplex;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentLifecycleState;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentSessionSnapshot;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.session.HandoffOptions;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOutcome;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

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
    private final GuardrailChain guardrailChain;
    private final MemoryService memoryService;
    private final KeepAlivePort keepAlivePort;
    private final HostPersonaOverride hostPersona;
    @Nullable
    private final ProactivityEngine proactivityEngine;
    @Nullable
    private final BackgroundLoopRunner backgroundLoop;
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
            @NonNull GuardrailChain guardrailChain,
            @NonNull MemoryService memoryService,
            @NonNull KeepAlivePort keepAlivePort,
            @NonNull HostPersonaOverride hostPersona,
            @NonNull AgentTracer tracer,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @NonNull Executor actorExecutor,
            @NonNull ScheduledExecutorService timerExecutor,
            @NonNull Callback callback) {
        this(modelRouter, modelPool, modelGateway, toolRegistry, toolDispatcher,
                resourceRegistry, contextAssembler, guardrailChain, memoryService, keepAlivePort,
                hostPersona, null, null, tracer, clock, logger, actorExecutor, timerExecutor, callback);
    }

    public RealtimeRunner(
            @NonNull ModelRouter modelRouter,
            @NonNull ModelPoolPort modelPool,
            @NonNull ModelGatewayPort modelGateway,
            @NonNull ToolRegistry toolRegistry,
            @NonNull ToolDispatcher toolDispatcher,
            @NonNull ResourceRegistry resourceRegistry,
            @NonNull ContextAssembler contextAssembler,
            @NonNull GuardrailChain guardrailChain,
            @NonNull MemoryService memoryService,
            @NonNull KeepAlivePort keepAlivePort,
            @NonNull HostPersonaOverride hostPersona,
            @Nullable ProactivityEngine proactivityEngine,
            @Nullable BackgroundLoopRunner backgroundLoop,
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
        this.guardrailChain = Objects.requireNonNull(guardrailChain, "guardrailChain");
        this.memoryService = Objects.requireNonNull(memoryService, "memoryService");
        this.keepAlivePort = Objects.requireNonNull(keepAlivePort, "keepAlivePort");
        this.hostPersona = Objects.requireNonNull(hostPersona, "hostPersona");
        this.proactivityEngine = proactivityEngine;
        this.backgroundLoop = backgroundLoop;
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
        state.mode = request.mode();
        state.ambientBackgroundStream = request.mode() == RealtimeSessionMode.AMBIENT_COMPANION
                || request.ambientBackgroundStream();
        state.autoCloseAfterSingleTurn = request.mode() == RealtimeSessionMode.SINGLE_TURN_QA
                || request.autoCloseAfterSingleTurn();
        state.explicitTurnActive = state.autoCloseAfterSingleTurn;
        state.startedAtMs = clock.nowMs();
        state.activeModelOverride = request.modelOverride();
        state.sessionMessages.addAll(seedContext);
        state.seedContextCount = seedContext.size();
        reconnectPolicy.resetAttempts();
        drainController.reset();

        // 若由两级 VAD 唤醒携带 Pre-roll 预缓冲音频，先写入建连待发队列，onOpened 后自动对齐采样率 flush（零吞首字）
        if (request.initialPreRollPcm16() != null && request.initialPreRollPcm16().length > 0) {
            int preRollRate = request.initialPreRollSampleRateHz() > 0
                    ? request.initialPreRollSampleRateHz() : 16_000;
            state.bufferAudioFrame(request.initialPreRollPcm16(), preRollRate);
        }

        if (request.audioInputStream() != null) {
            attachAudioStreamInternal(request.audioInputStream(), DEFAULT_REALTIME_SAMPLE_RATE_HZ);
        }
        if (request.visualInputStream() != null) {
            attachVisualStreamInternal(request.visualInputStream(), true);
        }

        String displayTitle = resolveDisplayName(plugin);
        keepAlivePort.acquire(state.sessionId, displayTitle,
                request.audioInputStream() != null && request.audioInputStream().descriptor().vadEmbedded());

        connectTransport(state.activeModelOverride, false);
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
        keepAlivePort.update(state.sessionId, resolveDisplayName(nextPlugin));

        if (options.modelOverride() != null) {
            state.activeModelOverride = options.modelOverride();
        }
        if (options.modelOverride() != null
                && (state.activeEndpoint == null || !state.activeEndpoint.descriptor().ref().equals(options.modelOverride()))) {
            connectTransport(state.activeModelOverride, true);
            return;
        }
        if (state.channel != null && state.channelOpened && state.activeEndpoint != null) {
            applyCurrentPluginToLiveChannel();
            refreshLocalGatePolicy();
            if (!state.muted && !state.responseActive) {
                state.activity = state.explicitTurnActive
                        ? AgentActivityState.LISTENING
                        : nextPlugin.realtimeBehavior().idleReadyState(state.mode, state.duplex);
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
            connectTransport(state.activeModelOverride, true);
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
        } else if (signal instanceof SessionSignal.InstantMessage im) {
            handleInstantMessageSignal(im.signal());
        } else if (signal instanceof SessionSignal.BeginExplicitTurn) {
            beginInstantAudioTurn("explicit_turn", InstantMessageSignal.Priority.HIGH_INTERRUPT);
        } else if (signal instanceof SessionSignal.EndExplicitTurn end) {
            commitInstantAudioTurn("explicit_turn", null, end.autoCloseAfterReply());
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
                        : state.activePlugin.realtimeBehavior().idleReadyState(state.mode, state.duplex);
            }
            publishSnapshot();
        } else if (signal instanceof SessionSignal.SwitchMode sw) {
            state.mode = sw.mode();
            if (sw.duplexOverride() != null) {
                state.duplex = sw.duplexOverride();
            }
            state.ambientBackgroundStream = sw.mode() == RealtimeSessionMode.AMBIENT_COMPANION;
            state.autoCloseAfterSingleTurn = sw.mode() == RealtimeSessionMode.SINGLE_TURN_QA;
            if (!state.autoCloseAfterSingleTurn) {
                drainController.reset();
            }
            logger.i(TAG, "SwitchMode mode=" + state.mode + " duplex=" + state.duplex
                    + " channelOpened=" + state.channelOpened);
            if (state.channel != null && state.channelOpened && state.activeEndpoint != null) {
                applyCurrentPluginToLiveChannel();
                refreshLocalGatePolicy();
                if (!state.muted && !state.responseActive) {
                    state.activity = state.explicitTurnActive
                            ? AgentActivityState.LISTENING
                            : state.activePlugin.realtimeBehavior().idleReadyState(state.mode, state.duplex);
                }
            } else {
                refreshLocalGatePolicy();
            }
            publishSnapshot();
        } else if (signal instanceof SessionSignal.SetDuplex setDuplex) {
            state.duplex = setDuplex.duplex();
            refreshLocalGatePolicy();
            if (state.channel != null && state.channelOpened && state.activeEndpoint != null) {
                RealtimeBehaviorHook.TurnDetectionPreference pref = resolveTurnDetectionPreference(
                        state.activePlugin, state.activeEndpoint.descriptor().capabilities());
                state.activeTurnDetection = pref;
                state.channel.updateSession(pref, null, null);
                if (!state.muted && !state.responseActive && !state.explicitTurnActive) {
                    state.activity = state.activePlugin.realtimeBehavior().idleReadyState(state.mode, state.duplex);
                }
            }
            publishSnapshot();
        } else if (signal instanceof SessionSignal.SubmitText submit) {
            submitInstantTextTurn("submit_text", submit.text());
        } else if (signal instanceof SessionSignal.SwitchModel sw) {
            state.activeModelOverride = sw.modelRef();
            connectTransport(state.activeModelOverride, true);
        } else if (signal instanceof SessionSignal.SwitchAudioOutput swOut) {
            if (state.audioSink != null && state.audioSinkStarted) {
                state.audioSink.stop();
            }
            state.audioSinkStarted = false;
            state.outputProfile = swOut.profile();
            state.audioSink = swOut.sink();
            publishSnapshot();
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
                        : state.activePlugin.realtimeBehavior().idleReadyState(state.mode, state.duplex));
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
        String effectivePrompt = appendModeDirective(
                assembled.systemPrompt(), state.activePlugin, endpoint.descriptor().capabilities());
        List<ToolSpec> toolSpecs = collectToolSpecs(state.activePlugin, endpoint);
        RealtimeBehaviorHook.TurnDetectionPreference tdPref = resolveTurnDetectionPreference(
                state.activePlugin, endpoint.descriptor().capabilities());
        state.activeTurnDetection = tdPref;

        long gen = reconnectPolicy.nextGeneration();
        reconnectPolicy.armConnectTimeout(gen, () -> {
            if (!state.channelOpened && state.lifecycle == AgentLifecycleState.INITIALIZING) {
                failSession(AgentError.of(AgentError.Kind.UPSTREAM_UNAVAILABLE, "Connection timed out"));
            }
        });
        publishSnapshot();

        ModelGatewayPort.RealtimeOpenRequest openReq = new ModelGatewayPort.RealtimeOpenRequest(
                effectivePrompt, toolSpecs, tdPref, endpoint.voice());
        RealtimeInboundRouter router = new RealtimeInboundRouter(
                gen, endpoint, replayHistory, assembled.trimmedWorkingTurns(),
                state, reconnectPolicy, drainController, audioPipeline, imageSampler,
                modelRouter, toolRegistry, toolDispatcher, guardrailChain, logger, actorExecutor,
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
                    public boolean allowProactiveResponse() {
                        if (proactivityEngine == null) {
                            return true;
                        }
                        return proactivityEngine.evaluate(5, false, true) instanceof ProactivityEngine.Decision.Allow;
                    }

                    @Override
                    public void recordProactiveUtterance() {
                        if (proactivityEngine != null) {
                            proactivityEngine.recordProactiveUtterance();
                        }
                    }

                    @Override
                    public void recordSilentAmbientObservation(@Nullable String text) {
                        if (text == null || text.isBlank() || state.activePlugin == null || state.sessionId == null) {
                            return;
                        }
                        if (state.activePlugin.spec().memoryPolicy().recordEpisodes() && memoryService.isEnabled()) {
                            memoryService.recordEpisode(new MemoryEpisode(
                                    "ep_amb_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10),
                                    state.sessionId,
                                    state.activePlugin.spec().descriptor().id(),
                                    Modality.AUDIO,
                                    "ambient_silent",
                                    text.trim(),
                                    0.4,
                                    false,
                                    clock.nowMs()));
                        }
                    }

                    @Override
                    public boolean dispatchAsyncBackgroundTool(
                            @NonNull ToolExecutor tool,
                            @NonNull ToolInvocationContext ctx,
                            @NonNull String argumentsJson) {
                        if (backgroundLoop == null) {
                            return false;
                        }
                        backgroundLoop.submitTask(
                                ctx.sessionId(),
                                ctx.agentId(),
                                "Async tool: " + tool.spec().name(),
                                7,
                                () -> {
                                    CountDownLatch latch = new CountDownLatch(1);
                                    AtomicReference<String> summaryRef = new AtomicReference<>("");
                                    tool.execute(ctx, argumentsJson, outcome -> {
                                        if (outcome instanceof ToolOutcome.Respond r) {
                                            summaryRef.set(r.resultJson());
                                        } else if (outcome instanceof ToolOutcome.Failure f) {
                                            summaryRef.set("error:" + f.errorCode() + ":" + f.message());
                                        } else if (outcome instanceof ToolOutcome.Silence s) {
                                            summaryRef.set(s.resultJson());
                                        }
                                        latch.countDown();
                                    });
                                    long waitMs = Math.max(5_000L, tool.spec().timeoutMs());
                                    latch.await(waitMs, TimeUnit.MILLISECONDS);
                                    return summaryRef.get();
                                });
                        return true;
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
                                connectTransport(state.activeModelOverride, true);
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
        String effectivePrompt = appendModeDirective(
                assembled.systemPrompt(), state.activePlugin, state.activeEndpoint.descriptor().capabilities());
        RealtimeBehaviorHook.TurnDetectionPreference tdPref = resolveTurnDetectionPreference(
                state.activePlugin, state.activeEndpoint.descriptor().capabilities());
        state.activeTurnDetection = tdPref;
        state.channel.updateSession(tdPref, effectivePrompt, collectToolSpecs(state.activePlugin, state.activeEndpoint));
    }

    @NonNull
    private String appendModeDirective(
            @NonNull String basePrompt,
            @NonNull AgentPlugin plugin,
            @NonNull Set<ModelCapability> capabilities) {
        String directive = plugin.realtimeBehavior().modeInstructionDirective(state.mode, capabilities);
        if (directive == null || directive.isBlank()) {
            return basePrompt;
        }
        return basePrompt + "\n\n" + directive.trim();
    }

    @NonNull
    private RealtimeBehaviorHook.TurnDetectionPreference resolveTurnDetectionPreference(
            @NonNull AgentPlugin plugin,
            @NonNull Set<ModelCapability> capabilities) {
        if (state.autoCloseAfterSingleTurn || state.mode == RealtimeSessionMode.SINGLE_TURN_QA) {
            return RealtimeBehaviorHook.TurnDetectionPreference.MANUAL_COMMIT;
        }
        return plugin.realtimeBehavior().turnDetectionPreference(state.mode, state.duplex, capabilities);
    }

    private List<ToolSpec> collectToolSpecs(@NonNull AgentPlugin plugin, @NonNull ResolvedModelEndpoint endpoint) {
        if (!endpoint.descriptor().supports(ModelCapability.TOOL_CALLING)) {
            return List.of();
        }
        AgentSpec spec = plugin.spec();
        List<ToolExecutor> allowed = toolRegistry.resolveFor(spec.toolPolicy(), spec.privateTools());
        List<ToolSpec> specs = new ArrayList<>(allowed.size());
        for (ToolExecutor exec : allowed) {
            if (plugin.realtimeBehavior().shouldExposeTool(state.mode, exec.spec())) {
                specs.add(exec.spec());
            }
        }
        return specs;
    }

    private void attachAudioStreamInternal(@NonNull AudioInputStream stream, int targetRate) {
        boolean useGate = state.activePlugin != null
                && state.activePlugin.realtimeBehavior().shouldUseLocalSpeechGate(
                        stream.descriptor(), state.mode, state.explicitTurnActive);
        audioPipeline.attach(stream, targetRate, useGate, new AudioUplinkPipeline.OutputConsumer() {
            @Override
            public void onAudioFrame(@NonNull byte[] resampledPcm16) {
                actorExecutor.execute(() -> {
                    if (state.channel != null && state.channelOpened) {
                        boolean instantGateRequired = state.activePlugin != null
                                && state.activePlugin.realtimeBehavior()
                                        .requiresInstantMessageUplinkGate(state.mode, state.duplex);
                        if (instantGateRequired && !state.explicitTurnActive) {
                            // 长连热备按压即时消息模式（半双工）：未按压时闭合音频上行闸门，零底噪误触发
                            return;
                        }
                        boolean playbackActive = state.responseActive
                                || (state.audioSink != null && state.audioSink.isPlaying());
                        boolean hasTrueAec = state.duplex == AgentDuplex.FULL_DUPLEX
                                && state.outputProfile == AudioOutputProfile.VOICE_COMMUNICATION;
                        if (playbackActive && !hasTrueAec && !state.explicitTurnActive) {
                            // 无硬件 AEC（MEDIA_STREAM）播报期间暂停音频上行，
                            // 防止扬声器回声触发服务端 VAD 误打断或自问自答循环，播报排空后自动恢复多轮聆听。
                            return;
                        }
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
                        state.bufferAudioFrame(resampledPcm16, audioPipeline.targetSampleRateHz());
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
                        // Qwen Omni 等实时多模态模型严格要求在 append_image 之前先有音频输入帧；
                        // 若本地静音门限静默导致当前尚未发过音频，先注入 100ms 静音 PCM16 帧以满足协议时序。
                        if (state.audioBytesSinceLastCommit <= 0L) {
                            int rate = state.inputSampleRateHz > 0 ? state.inputSampleRateHz : 16_000;
                            byte[] silentPrimer = new byte[(rate / 10) * 2];
                            state.channel.sendAudio(silentPrimer);
                            state.audioBytesSinceLastCommit += silentPrimer.length;
                            state.turnAudioBytesSent += silentPrimer.length;
                            state.totalAudioFramesSent++;
                        }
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
                .shouldUseLocalSpeechGate(current.descriptor(), state.mode, state.explicitTurnActive));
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
                    state.activity = state.activePlugin.realtimeBehavior().idleReadyState(state.mode, state.duplex);
                }
            }
        } else if (state.isRunning() && !state.channelOpened) {
            state.pendingCommit = true;
            state.pendingCommitInstructions = instructionsOverride;
        }
    }

    private void handleInstantMessageSignal(@NonNull InstantMessageSignal signal) {
        if (signal instanceof InstantMessageSignal.BeginAudio begin) {
            beginInstantAudioTurn(begin.sourceId(), begin.priority());
        } else if (signal instanceof InstantMessageSignal.CommitAudio commit) {
            commitInstantAudioTurn(commit.sourceId(), commit.directiveOverride(), commit.autoStopStreamAfterReply());
        } else if (signal instanceof InstantMessageSignal.Cancel cancel) {
            cancelInstantAudioTurn(cancel.sourceId());
        } else if (signal instanceof InstantMessageSignal.SubmitText submit) {
            submitInstantTextTurn(submit.sourceId(), submit.text());
        }
    }

    private void beginInstantAudioTurn(
            @NonNull String sourceId,
            @NonNull InstantMessageSignal.Priority priority) {
        drainController.reset();
        if (priority == InstantMessageSignal.Priority.HIGH_INTERRUPT) {
            interruptPlaybackAndModel();
        }
        state.explicitTurnActive = true;
        state.beginFreshTurn();
        if (state.channel != null && state.channelOpened
                && state.activeTurnDetection == RealtimeBehaviorHook.TurnDetectionPreference.MANUAL_COMMIT) {
            state.channel.clearAudio();
            state.audioBytesSinceLastCommit = 0L;
        }
        audioPipeline.setPaused(false);
        refreshLocalGatePolicy();
        logger.i(TAG, "InstantMessage.BeginAudio source=" + sourceId
                + " seq=" + state.turnSeq
                + " channelOpened=" + state.channelOpened
                + " localGate=" + audioPipeline.isLocalGateEnabled()
                + " muted=" + state.muted);
        if (state.channelOpened && !state.muted) {
            state.activity = AgentActivityState.LISTENING;
        }
        publishSnapshot();
    }

    private void commitInstantAudioTurn(
            @NonNull String sourceId,
            @Nullable String explicitOverride,
            boolean autoCloseAfterReply) {
        state.explicitTurnActive = false;
        refreshLocalGatePolicy();
        Set<ModelCapability> caps = state.activeEndpoint != null
                ? state.activeEndpoint.descriptor().capabilities() : Set.of();
        String override = (explicitOverride != null && !explicitOverride.isBlank())
                ? explicitOverride
                : (state.activePlugin != null
                        ? state.activePlugin.realtimeBehavior().explicitTurnCommitInstructions(caps) : null);
        boolean shouldAutoClose = autoCloseAfterReply
                || state.autoCloseAfterSingleTurn
                || (state.activePlugin != null
                        && state.activePlugin.realtimeBehavior().autoCloseAfterExplicitTurnReply(state.mode));
        logger.i(TAG, "InstantMessage.CommitAudio source=" + sourceId
                + " autoClose=" + shouldAutoClose
                + " bufferedBytes=" + state.audioBytesSinceLastCommit);
        if (shouldAutoClose) {
            state.lifecycle = AgentLifecycleState.DRAINING;
            long gen = reconnectPolicy.currentGeneration();
            drainController.arm(gen, () -> reconnectPolicy.isCurrent(gen), () -> closeInternal(true));
        }
        commitOrQueueTurn(override);
        publishSnapshot();
    }

    private void cancelInstantAudioTurn(@NonNull String sourceId) {
        state.explicitTurnActive = false;
        state.pendingCommit = false;
        state.pendingCommitInstructions = null;
        refreshLocalGatePolicy();
        if (state.channel != null && state.channelOpened
                && state.activeTurnDetection == RealtimeBehaviorHook.TurnDetectionPreference.MANUAL_COMMIT) {
            state.channel.clearAudio();
            state.audioBytesSinceLastCommit = 0L;
        }
        logger.i(TAG, "InstantMessage.Cancel source=" + sourceId);
        if (state.channelOpened && !state.muted && !state.responseActive && state.activePlugin != null) {
            state.activity = state.activePlugin.realtimeBehavior().idleReadyState(state.mode, state.duplex);
        }
        publishSnapshot();
    }

    private void submitInstantTextTurn(@NonNull String sourceId, @NonNull String text) {
        if (text.isBlank() || state.channel == null || !state.channelOpened || state.activePlugin == null) {
            return;
        }
        interruptPlaybackAndModel();
        long now = clock.nowMs();
        state.sessionMessages.add(new AgentMessage(
                "rtm_" + UUID.randomUUID().toString().substring(0, 8),
                AgentMessage.Role.USER,
                List.of(new ContentPart.Text(text)),
                AgentMessage.Status.COMPLETE,
                state.activePlugin.spec().descriptor().id(),
                null, AgentUsage.EMPTY, null, null, now, now));
        logger.i(TAG, "InstantMessage.SubmitText source=" + sourceId);
        state.channel.sendText("user", text);
        state.channel.createResponse(null);
        state.activity = AgentActivityState.THINKING;
        publishSnapshot();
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
        state.activeResponseId = null;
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
        int startIdx = Math.min(state.seedContextCount, state.sessionMessages.size());
        List<AgentMessage> finalized = startIdx < state.sessionMessages.size()
                ? List.copyOf(state.sessionMessages.subList(startIdx, state.sessionMessages.size()))
                : List.of();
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

    @NonNull
    private String resolveDisplayName(@NonNull AgentPlugin plugin) {
        return hostPersona.hasDisplayName()
                ? hostPersona.displayName().trim()
                : plugin.spec().descriptor().displayName();
    }

    private void publishSnapshot() {
        callback.onRealtimeSnapshot(state.toSnapshot(imageSampler.isAttached(), clock.nowMs()));
    }
}
