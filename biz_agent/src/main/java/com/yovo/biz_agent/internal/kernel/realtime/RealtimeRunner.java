package com.yovo.biz_agent.internal.kernel.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.AudioInputStream;
import com.yovo.biz_agent.api.MediaInputSource;
import com.yovo.biz_agent.api.ModelPoolPort;
import com.yovo.biz_agent.api.RealtimeSessionRequest;
import com.yovo.biz_agent.api.SessionSignal;
import com.yovo.biz_agent.internal.kernel.background.BackgroundLoopRunner;
import com.yovo.biz_agent.internal.kernel.cognition.DualBrainCoordinator;
import com.yovo.biz_agent.internal.kernel.context.ContextAssembler;
import com.yovo.biz_agent.internal.kernel.model.ModelRouter;
import com.yovo.biz_agent.internal.kernel.perception.MediaPerceptionPort;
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
import com.yovo.biz_agent.model.media.MediaModality;
import com.yovo.biz_agent.model.media.PerceivedMediaFrame;
import com.yovo.biz_agent.model.memory.MemoryEpisode;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ModelRequirement;
import com.yovo.biz_agent.model.model.ModelResolution;
import com.yovo.biz_agent.model.model.ModelRole;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentSessionSnapshot;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.AudioGateState;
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
 * 实时双向流协调器（三层解耦内核架构）：
 * <ul>
 *   <li>层 1 逻辑会话：{@link LogicalSessionController}（{@code STANDBY / RUNNING / PAUSED} + 90s Pause 热保温与续传句柄）；</li>
 *   <li>层 2 物理通道：{@link TransportChannelFsm}（{@code DISCONNECTED / CONNECTING / CONNECTED / RECONNECTING} + GoAway 无感换轨）；</li>
 *   <li>层 3 实时回合：{@link TurnEngine}（{@code AgentTurnState} 3 态 × {@code AudioGateState} 4 态）；</li>
 *   <li>对外统一响应四平面原子原语 {@link SessionSignal}。</li>
 * </ul>
 */
public final class RealtimeRunner {

    private static final String TAG = "RealtimeRunner";
    private static final int DEFAULT_REALTIME_SAMPLE_RATE_HZ = 24_000;
    /** 原生全双工流（如 OpenAI Live）松手提交时补发的尾静音分片参数（3 × 200ms = 600ms）。 */
    private static final int LIVE_SILENCE_TAIL_CHUNKS = 3;
    private static final int LIVE_SILENCE_CHUNK_MS = 200;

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
    @Nullable
    private final DualBrainCoordinator dualBrainCoordinator;
    private final AgentTracer tracer;
    private final AgentClock clock;
    private final AgentLogger logger;
    private final Executor actorExecutor;
    private final Callback callback;

    private final RealtimeSessionState state;
    private final RealtimeReconnectPolicy reconnectPolicy;
    private final RealtimeDrainController drainController;
    private final AudioUplinkPipeline audioPipeline;
    private final MediaPerceptionPort mediaPerception;
    private final ResourceRegistry resourceRegistry;
    private final AmbientCoreArbiter ambientCoreArbiter;
    @Nullable
    private AgentSubscription perceptionResourceSub;

    public RealtimeRunner(
            @NonNull ModelRouter modelRouter,
            @NonNull ModelPoolPort modelPool,
            @NonNull ModelGatewayPort modelGateway,
            @NonNull ToolRegistry toolRegistry,
            @NonNull ToolDispatcher toolDispatcher,
            @NonNull ResourceRegistry resourceRegistry,
            @NonNull MediaPerceptionPort mediaPerception,
            @NonNull ContextAssembler contextAssembler,
            @NonNull GuardrailChain guardrailChain,
            @NonNull MemoryService memoryService,
            @NonNull KeepAlivePort keepAlivePort,
            @NonNull HostPersonaOverride hostPersona,
            @Nullable ProactivityEngine proactivityEngine,
            @Nullable BackgroundLoopRunner backgroundLoop,
            @Nullable DualBrainCoordinator dualBrainCoordinator,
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
        this.mediaPerception = Objects.requireNonNull(mediaPerception, "mediaPerception");
        this.contextAssembler = Objects.requireNonNull(contextAssembler, "contextAssembler");
        this.guardrailChain = Objects.requireNonNull(guardrailChain, "guardrailChain");
        this.memoryService = Objects.requireNonNull(memoryService, "memoryService");
        this.keepAlivePort = Objects.requireNonNull(keepAlivePort, "keepAlivePort");
        this.hostPersona = Objects.requireNonNull(hostPersona, "hostPersona");
        this.proactivityEngine = proactivityEngine;
        this.backgroundLoop = backgroundLoop;
        this.dualBrainCoordinator = dualBrainCoordinator;
        this.tracer = Objects.requireNonNull(tracer, "tracer");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.actorExecutor = Objects.requireNonNull(actorExecutor, "actorExecutor");
        this.callback = Objects.requireNonNull(callback, "callback");
        this.state = new RealtimeSessionState(logger, actorExecutor, timerExecutor);
        this.reconnectPolicy = new RealtimeReconnectPolicy(actorExecutor, timerExecutor);
        this.drainController = new RealtimeDrainController(actorExecutor, timerExecutor);
        this.audioPipeline = new AudioUplinkPipeline(clock);
        this.resourceRegistry = Objects.requireNonNull(resourceRegistry, "resourceRegistry");
        this.ambientCoreArbiter = new AmbientCoreArbiter(
                this.modelRouter, this.modelGateway, this.proactivityEngine, this.logger);
    }

    /** 仅限包内单测注入短 Watchdog 超时以做确定性验证。 */
    void setWatchdogTimeoutsForTest(long commitMs, long generationMs, long liveAudioIdleMs) {
        state.turnEngine.setWatchdogTimeoutsForTest(commitMs, generationMs, liveAudioIdleMs);
    }

    /** 仅限包内单测注入短 Pause 热保温超时窗口。 */
    void setPauseWarmWindowMsForTest(long warmWindowMs) {
        state.logicalSession.setPauseWarmWindowMsForTest(warmWindowMs);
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

    /** 逻辑会话是否正处于活跃 RUNNING 态（不含 PAUSED 暂停态）。 */
    public boolean isActivelyRunning() {
        return state.sessionId != null && state.logicalSession.isRunning();
    }

    public boolean isPaused() {
        return state.sessionId != null && state.logicalSession.isPaused();
    }

    public boolean isTurnInFlight() {
        return state.logicalSession.isRunning() && state.turnEngine.isTurnInFlight();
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
        state.startedAtMs = clock.nowMs();
        state.activeModelOverride = request.modelOverride();
        state.sessionMessages.addAll(seedContext);
        state.seedContextCount = seedContext.size();
        reconnectPolicy.resetAttempts();
        drainController.reset();

        state.logicalSession.onOpen("sessionId=" + state.sessionId + ",mode=" + state.mode);

        // 单轮短问答建连即进入显式按住采集，建连期间音频写入 PreConnectAudioBuffer，握手后自动 flush 并提交
        if (state.autoCloseAfterSingleTurn) {
            state.turnEngine.beginExplicitHold("single_turn_open", null, "mode=" + state.mode);
        }

        if (request.initialPreRollPcm16() != null && request.initialPreRollPcm16().length > 0) {
            int preRollRate = request.initialPreRollSampleRateHz() > 0
                    ? request.initialPreRollSampleRateHz() : 16_000;
            state.bufferAudioFrame(request.initialPreRollPcm16(), preRollRate);
        }

        if (request.audioInputStream() != null) {
            attachAudioStreamInternal(request.audioInputStream(), DEFAULT_REALTIME_SAMPLE_RATE_HZ);
        }
        for (MediaInputSource source : request.mediaSources()) {
            attachMediaSourceInternal(source);
        }
        this.perceptionResourceSub = resourceRegistry.register(this.mediaPerception);

        String displayTitle = resolveDisplayName(plugin);
        keepAlivePort.acquire(state.sessionId, displayTitle,
                request.audioInputStream() != null && request.audioInputStream().descriptor().vadEmbedded());

        connectTransport(state.activeModelOverride, false, false);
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
        state.transportFsm.cancelDrainClose("hot_swap");
        drainController.reset();
        keepAlivePort.update(state.sessionId, resolveDisplayName(nextPlugin));

        if (options.modelOverride() != null) {
            state.activeModelOverride = options.modelOverride();
        }
        if (options.modelOverride() != null
                && (state.activeEndpoint == null || !state.activeEndpoint.descriptor().ref().equals(options.modelOverride()))) {
            connectTransport(state.activeModelOverride, true, false);
            return;
        }
        if (state.isTransportOpened() && state.activeEndpoint != null) {
            applyCurrentPluginToLiveChannel();
            refreshLocalGatePolicy();
            publishSnapshot();
        } else if (state.logicalSession.isRunning()) {
            connectTransport(options.modelOverride(), false, false);
        }
    }

    /** 断网自动挂起物理通道并停止音频上行，恢复联网后无感重连并续传/回放上下文（不丢逻辑会话）。 */
    public void onNetworkChanged(boolean online) {
        if (!state.isRunning()) {
            return;
        }
        if (!online) {
            reconnectPolicy.cancelAll();
            state.turnEngine.cancelAllWatchdogs();
            closeChannelOnly();
            audioPipeline.setPaused(true);
            state.transportFsm.onSuspendOffline("sessionId=" + state.sessionId);
            if (state.turnEngine.isTurnInFlight()) {
                state.turnEngine.onTurnSettled("network_offline_reset_turn", "");
            }
            publishSnapshot();
        } else if (state.transportFsm.isSuspendedOffline() && state.logicalSession.isRunning()) {
            audioPipeline.setPaused(false);
            reconnectPolicy.resetAttempts();
            connectTransport(state.activeModelOverride, true, true);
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
        } else if (signal instanceof SessionSignal.AttachMediaSource attach) {
            attachMediaSourceInternal(attach.source());
            publishSnapshot();
        } else if (signal instanceof SessionSignal.DetachMediaSource detach) {
            mediaPerception.detachSource(detach.sourceId());
            publishSnapshot();
        } else if (signal instanceof SessionSignal.SwitchAudioOutput swOut) {
            if (state.audioSink != null && state.audioSinkStarted) {
                state.audioSink.stop();
            }
            state.audioSinkStarted = false;
            state.outputProfile = swOut.profile();
            state.audioSink = swOut.sink();
            publishSnapshot();
        } else if (signal instanceof SessionSignal.ActivityStart start) {
            handleActivityStart(start);
        } else if (signal instanceof SessionSignal.ActivityEnd end) {
            handleActivityEnd(end);
        } else if (signal instanceof SessionSignal.ActivityCancel cancel) {
            handleActivityCancel(cancel);
        } else if (signal instanceof SessionSignal.SendContent content) {
            handleSendContent(content);
        } else if (signal instanceof SessionSignal.Interrupt) {
            interruptPlaybackAndModel();
            state.turnEngine.onAtomicInterrupt("user_interrupt", "");
            publishSnapshot();
        } else if (signal instanceof SessionSignal.SetMuted setMuted) {
            state.muted = setMuted.muted();
            audioPipeline.setMuted(state.muted);
            syncLiveMuteGateIfNeeded();
            if (state.muted) {
                state.inputAudioLevel = 0f;
            }
            publishSnapshot();
        } else if (signal instanceof SessionSignal.SetPaused setPaused) {
            handleSetPaused(setPaused.paused());
        } else if (signal instanceof SessionSignal.SwitchMode sw) {
            state.cancelAmbientArbitration();
            purgePendingAmbientServerItems(null);
            state.ambientTurnPromoted = false;
            state.ambientStagingBuffer.setLength(0);
            state.mode = sw.mode();
            if (sw.duplexOverride() != null) {
                state.duplex = sw.duplexOverride();
            }
            state.ambientBackgroundStream = sw.mode() == RealtimeSessionMode.AMBIENT_COMPANION;
            state.autoCloseAfterSingleTurn = sw.mode() == RealtimeSessionMode.SINGLE_TURN_QA;
            if (!state.autoCloseAfterSingleTurn) {
                state.transportFsm.cancelDrainClose("switch_mode");
                drainController.reset();
            }
            logger.i(TAG, "SwitchMode mode=" + state.mode + " duplex=" + state.duplex
                    + " channelOpened=" + state.isTransportOpened());
            if (state.isTransportOpened() && state.activeEndpoint != null) {
                applyCurrentPluginToLiveChannel();
                refreshLocalGatePolicy();
                syncLiveMuteGateIfNeeded();
            } else {
                refreshLocalGatePolicy();
            }
            publishSnapshot();
        } else if (signal instanceof SessionSignal.SetDuplex setDuplex) {
            state.duplex = setDuplex.duplex();
            refreshLocalGatePolicy();
            if (state.isTransportOpened() && state.activeEndpoint != null && state.channel != null) {
                RealtimeBehaviorHook.TurnDetectionPreference pref = resolveTurnDetectionPreference(
                        state.activePlugin, state.activeEndpoint.descriptor().capabilities());
                state.activeTurnDetection = pref;
                state.channel.updateSession(pref, null, null);
                syncLiveMuteGateIfNeeded();
            }
            publishSnapshot();
        } else if (signal instanceof SessionSignal.SwitchModel sw) {
            state.activeModelOverride = sw.modelRef();
            if (state.logicalSession.isRunning()) {
                connectTransport(state.activeModelOverride, true, false);
            } else {
                publishSnapshot();
            }
        } else if (signal instanceof SessionSignal.AudioFocusChanged focus) {
            logger.i(TAG, "AudioFocusChanged focused=" + focus.focused());
            state.turnEngine.setAudioFocusLost(!focus.focused());
            AudioInputStream current = audioPipeline.currentStream();
            boolean localMicStream = current != null && current.descriptor().vadEmbedded();
            if (localMicStream) {
                audioPipeline.setPaused(!focus.focused() || state.logicalSession.isPaused());
            }
            if (!focus.focused() && state.audioSink != null) {
                state.audioSink.clearBuffer();
            }
            publishSnapshot();
        } else if (signal instanceof SessionSignal.PowerModeChanged power) {
            mediaPerception.onLowPowerChanged(power.lowPower());
            publishSnapshot();
        }
    }

    /** 运行期工具/设备技能注册中心发生动态增删时，向活连接增量同步远端指令与工具清单（零断连）。 */
    public void onToolsChanged() {
        if (!state.isTransportOpened() || state.channel == null || state.activePlugin == null
                || state.activeEndpoint == null) {
            return;
        }
        if (!state.channel.supportsDynamicSessionUpdate()) {
            return;
        }
        AgentSpec spec = state.activePlugin.spec();
        ContextAssembler.AssembledContext assembled = contextAssembler.assemble(
                spec, state.activeEndpoint.descriptor().capabilities(),
                state.activeEndpoint.descriptor().contextWindow(),
                modelPool.userCustomInstructions(), null, state.sessionMessages, Map.of());
        String effectivePrompt = appendModeDirective(
                assembled.systemPrompt(), state.activePlugin, state.activeEndpoint.descriptor().capabilities());
        List<ToolSpec> nextTools = collectToolSpecs(state.activePlugin, state.activeEndpoint);
        logger.i(TAG, "Dynamic tool/skill registry changed -> syncing live session instructions & tools count="
                + nextTools.size());
        state.channel.updateSession(null, effectivePrompt, nextTools);
    }

    public void close() {
        closeInternal(true);
    }

    private void handleSetPaused(boolean paused) {
        if (paused) {
            if (state.logicalSession.isPaused()) {
                return;
            }
            interruptPlaybackAndModel();
            state.turnEngine.onAtomicInterrupt("session_paused", "");
            state.inputAudioLevel = 0f;
            audioPipeline.setPaused(true);
            mediaPerception.onLowPowerChanged(true);
            if (state.isTransportOpened() && state.channel != null) {
                state.channel.muteInput(true);
            }
            state.logicalSession.onPause("sessionId=" + state.sessionId, () -> {
                // 热保温超时：优雅休眠断开物理连接，零电量/零长连接占用，但保留 PAUSED 逻辑会话与续传句柄
                reconnectPolicy.cancelAll();
                closeChannelOnly();
                state.transportFsm.onDisconnected("pause_warm_timeout_sleep",
                        "handle=" + (state.logicalSession.resumptionHandle() != null));
                publishSnapshot();
            });
            publishSnapshot();
        } else {
            if (!state.logicalSession.isPaused()) {
                return;
            }
            state.logicalSession.onResume("sessionId=" + state.sessionId);
            audioPipeline.setPaused(state.turnEngine.isAudioFocusLost());
            mediaPerception.onLowPowerChanged(false);
            if (state.isTransportOpened() && state.channel != null) {
                syncLiveMuteGateIfNeeded();
                publishSnapshot();
            } else {
                // 物理通道已休眠或断连：自动热重连并携带 resumptionHandle / 历史摘要恢复对话
                reconnectPolicy.resetAttempts();
                connectTransport(state.activeModelOverride, true, false);
            }
        }
    }

    private void connectTransport(@Nullable ModelRef modelOverride, boolean replayHistory, boolean isReconnect) {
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
        state.audioBytesSinceLastCommit = 0L;
        state.turnHadServerCommit = false;
        state.lastError = null;
        mediaPerception.updateModelCapabilities(endpoint.descriptor().capabilities());

        state.transportFsm.onConnecting(isReconnect,
                "model=" + endpoint.descriptor().ref().key() + ",mode=" + state.mode);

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
            if (!state.transportFsm.isTransportOpened() && state.logicalSession.isRunning()) {
                failSession(AgentError.of(AgentError.Kind.UPSTREAM_UNAVAILABLE, "Connection timed out"));
            }
        });
        publishSnapshot();

        // 若持有服务端续传句柄（Grok/Gemini Live），优先传给网关，无需手工回放全部历史
        String resumptionHandle = state.logicalSession.resumptionHandle();
        boolean shouldReplay = replayHistory && (resumptionHandle == null || resumptionHandle.isBlank());
        ModelGatewayPort.RealtimeOpenRequest openReq = new ModelGatewayPort.RealtimeOpenRequest(
                effectivePrompt, toolSpecs, tdPref, endpoint.voice(), resumptionHandle);
        RealtimeInboundRouter router = new RealtimeInboundRouter(
                gen, endpoint, shouldReplay, assembled.trimmedWorkingTurns(),
                state, reconnectPolicy, drainController, audioPipeline, mediaPerception,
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
                    public void onSilentAmbientTranscriptCompleted(@NonNull String transcript, @Nullable String itemId) {
                        handleSilentAmbientTranscript(gen, transcript, itemId);
                    }

                    @Override
                    public void deleteAmbientServerItem(@Nullable String itemId) {
                        deleteAmbientServerItemInternal(itemId);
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

                    @Nullable
                    @Override
                    public String escalateToReasoner(
                            @NonNull String goal,
                            @Nullable String extraContext,
                            int urgency) {
                        if (dualBrainCoordinator == null || state.activePlugin == null) {
                            return null;
                        }
                        return dualBrainCoordinator.escalateGoal(
                                state.sessionId,
                                state.activePlugin.spec().descriptor().id(),
                                goal,
                                extraContext,
                                state.activePlugin.spec().reasonerModelRequirement(),
                                urgency);
                    }

                    @Override
                    public void onHandoffRequested(@NonNull String sid, @NonNull String target) {
                        callback.onHandoffRequested(sid, target);
                    }

                    @Override
                    public void onGoAwayReceived(long g, long timeLeftMs) {
                        if (state.logicalSession.isPaused()) {
                            // 暂停期间收到 GoAway：立即优雅休眠物理连接，保留 PAUSED 逻辑态和续传句柄
                            reconnectPolicy.cancelAll();
                            closeChannelOnly();
                            state.transportFsm.onDisconnected("pause_go_away_sleep", "timeLeftMs=" + timeLeftMs);
                            publishSnapshot();
                            return;
                        }
                        if (state.logicalSession.isRunning()) {
                            // 活跃期收到 GoAway：主动无感换轨重建连接（携带最新 resumptionHandle 或上下文）
                            connectTransport(state.activeModelOverride, true, true);
                        }
                    }

                    @Override
                    public void scheduleReconnect(long g) {
                        state.turnEngine.cancelAllWatchdogs();
                        state.transportFsm.onReconnectScheduled("gen=" + g);
                        publishSnapshot();
                        reconnectPolicy.scheduleReconnect(g, () -> {
                            if (state.logicalSession.isRunning() && !state.transportFsm.isSuspendedOffline()) {
                                connectTransport(state.activeModelOverride, true, true);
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
                    public void onCommitWatchdogTimeout() {
                        RealtimeRunner.this.onCommitWatchdogTimeout();
                    }

                    @Override
                    public void onGenerationWatchdogTimeout() {
                        RealtimeRunner.this.onGenerationWatchdogTimeout();
                    }

                    @Nullable
                    @Override
                    public Set<ModelCapability> resolveRealtimeCapabilities(
                            @NonNull String baseUrl,
                            @NonNull String modelId) {
                        return modelGateway.resolveRealtimeCapabilities(baseUrl, modelId);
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

    private void syncLiveMuteGateIfNeeded() {
        if (!state.isTransportOpened() || state.channel == null) {
            return;
        }
        boolean shouldMute = state.muted
                || state.logicalSession.isPaused()
                || (!state.supportsManualTurnControl()
                && state.requiresManualHoldGate()
                && !state.turnEngine.isExplicitHoldActive());
        state.channel.muteInput(shouldMute);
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
        if (state.autoCloseAfterSingleTurn
                || state.mode == RealtimeSessionMode.SINGLE_TURN_QA
                || state.mode == RealtimeSessionMode.TOUCH_TO_TALK) {
            return RealtimeBehaviorHook.TurnDetectionPreference.MANUAL_COMMIT;
        }
        return plugin.realtimeBehavior().turnDetectionPreference(state.mode, state.duplex, capabilities);
    }

    private void handleSilentAmbientTranscript(
            long expectedGen,
            @NonNull String transcript,
            @Nullable String itemId) {
        if (!reconnectPolicy.isCurrent(expectedGen)
                || !state.logicalSession.isRunning()
                || !state.isSilentAmbientObservation()
                || state.activePlugin == null
                || state.sessionId == null) {
            deleteAmbientServerItemInternal(itemId);
            return;
        }
        state.cancelAmbientArbitration();
        // 先清理此前已落盘但未升格的旧环境人声，仅保留本次待仲裁条目
        purgePendingAmbientServerItems(itemId);
        if (itemId != null && !itemId.isBlank()) {
            state.pendingAmbientItemIds.add(itemId);
        }
        String agentId = state.activePlugin.spec().descriptor().id();
        String personaName = resolveDisplayName(state.activePlugin);
        ModelRequirement utilityReq = state.activePlugin.spec().modelSlots().get(ModelRole.UTILITY_FAST);
        AgentSubscription sub = ambientCoreArbiter.evaluate(
                transcript,
                agentId,
                personaName,
                utilityReq,
                decision -> actorExecutor.execute(() -> {
                    state.activeAmbientArbitration = null;
                    if (!reconnectPolicy.isCurrent(expectedGen)
                            || !state.logicalSession.isRunning()
                            || !state.isTransportOpened()
                            || state.channel == null
                            || !state.isSilentAmbientObservation()
                            || state.turnEngine.isResponseActive()
                            || state.turnEngine.isExplicitHoldActive()) {
                        deleteAmbientServerItemInternal(itemId);
                        return;
                    }
                    if (decision instanceof AmbientCoreArbiter.Decision.Promote promote) {
                        if (itemId != null && !itemId.isBlank()) {
                            state.pendingAmbientItemIds.remove(itemId);
                        }
                        purgePendingAmbientServerItems(itemId);
                        logger.i(TAG, "Ambient core promoted urgency=" + promote.urgency()
                                + " reason=" + promote.reason());
                        state.ambientTurnPromoted = true;
                        state.turnSilenced = false;
                        state.proactiveUtteranceRecordedForTurn = true;
                        if (proactivityEngine != null) {
                            proactivityEngine.recordProactiveUtterance();
                        }
                        state.lastTurnUserText = transcript;
                        recordFinalizedTurn(AgentMessage.Role.USER, transcript);
                        state.turnEngine.onGenerating("ambient_core_promoted",
                                "reason=" + promote.reason() + ",urgency=" + promote.urgency());
                        state.turnEngine.armGenerationWatchdog(this::onGenerationWatchdogTimeout);
                        if (state.supportsManualTurnControl()) {
                            sendCreateResponseWithCapabilityNegotiation(promote.responseDirective());
                        } else {
                            state.channel.sendText("user", transcript);
                            state.channel.createResponse(null);
                        }
                        publishSnapshot();
                    } else if (decision instanceof AmbientCoreArbiter.Decision.Drop drop) {
                        deleteAmbientServerItemInternal(itemId);
                        logger.i(TAG, "Ambient speech silently dropped (not core): reason=" + drop.reason()
                                + (itemId != null ? " deletedItemId=" + itemId : ""));
                        if (state.activePlugin != null
                                && state.activePlugin.spec().memoryPolicy().recordEpisodes()
                                && memoryService.isEnabled()) {
                            memoryService.recordEpisode(new MemoryEpisode(
                                    "ep_amb_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10),
                                    state.sessionId,
                                    state.activePlugin.spec().descriptor().id(),
                                    Modality.AUDIO,
                                    "ambient_silent",
                                    transcript,
                                    0.35,
                                    false,
                                    clock.nowMs()));
                        }
                    }
                }));
        if (sub != null) {
            state.activeAmbientArbitration = sub;
        }
    }

    private void deleteAmbientServerItemInternal(@Nullable String itemId) {
        if (itemId == null || itemId.isBlank()) {
            return;
        }
        state.pendingAmbientItemIds.remove(itemId);
        if (state.isTransportOpened() && state.channel != null) {
            state.channel.deleteConversationItem(itemId);
        }
    }

    private void purgePendingAmbientServerItems(@Nullable String keepItemId) {
        if (state.pendingAmbientItemIds.isEmpty()) {
            return;
        }
        List<String> toDelete = new ArrayList<>();
        for (String id : state.pendingAmbientItemIds) {
            if (keepItemId == null || !keepItemId.equals(id)) {
                toDelete.add(id);
            }
        }
        for (String id : toDelete) {
            deleteAmbientServerItemInternal(id);
        }
    }

    private List<ToolSpec> collectToolSpecs(@NonNull AgentPlugin plugin, @NonNull ResolvedModelEndpoint endpoint) {
        Set<ModelCapability> activeCaps = endpoint.descriptor().capabilities();
        if (!activeCaps.contains(ModelCapability.TOOL_CALLING)) {
            return List.of();
        }
        AgentSpec spec = plugin.spec();
        List<ToolExecutor> allowed = toolRegistry.resolveFor(
                spec.toolPolicy(), spec.privateTools(), activeCaps);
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
                        stream.descriptor(), state.mode, state.turnEngine.isExplicitHoldActive());
        audioPipeline.attach(stream, targetRate, useGate, new AudioUplinkPipeline.OutputConsumer() {
            @Override
            public void onAudioFrame(@NonNull byte[] resampledPcm16) {
                actorExecutor.execute(() -> {
                    AudioGateState gate = state.currentAudioGate();
                    if (gate == AudioGateState.MUTED || gate == AudioGateState.GATED) {
                        return;
                    }
                    if (state.isTransportOpened() && state.channel != null) {
                        state.channel.sendAudio(resampledPcm16);
                        state.audioBytesSinceLastCommit += resampledPcm16.length;
                        state.turnAudioBytesSent += resampledPcm16.length;
                        state.totalAudioFramesSent++;
                        if (state.totalAudioFramesSent == 1 || (state.totalAudioFramesSent % 100) == 0) {
                            logger.i(TAG, "Uplink audio frames=" + state.totalAudioFramesSent
                                    + " bytesSinceCommit=" + state.audioBytesSinceLastCommit
                                    + " gate=" + gate
                                    + " turn=" + state.turnEngine.turnState());
                        }
                    } else if (state.logicalSession.isRunning() && !state.transportFsm.isTransportOpened()) {
                        state.bufferAudioFrame(resampledPcm16, audioPipeline.targetSampleRateHz());
                    }
                });
            }

            @Override
            public void onAudioLevel(float normalizedLevel) {
                actorExecutor.execute(() -> {
                    if (state.logicalSession.isPaused() || state.muted) {
                        return;
                    }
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

    private void attachMediaSourceInternal(@NonNull MediaInputSource source) {
        mediaPerception.attachSource(source, this::onPerceivedMediaFrame);
    }

    private void onPerceivedMediaFrame(@NonNull PerceivedMediaFrame frame) {
        actorExecutor.execute(() -> {
            if (!state.logicalSession.isRunning()
                    || !state.isTransportOpened()
                    || state.channel == null
                    || state.turnEngine.isExplicitHoldActive()) {
                return;
            }
            if (frame.modality() == MediaModality.IMAGE
                    || (frame.modality() == MediaModality.VIDEO && frame.mimeType().startsWith("image/"))) {
                if (state.audioBytesSinceLastCommit <= 0L) {
                    int rate = state.inputSampleRateHz > 0 ? state.inputSampleRateHz : 16_000;
                    byte[] silentPrimer = new byte[(rate / 10) * 2];
                    state.channel.sendAudio(silentPrimer);
                    state.audioBytesSinceLastCommit += silentPrimer.length;
                    state.turnAudioBytesSent += silentPrimer.length;
                    state.totalAudioFramesSent++;
                }
                state.channel.sendImage(frame.payload(), frame.mimeType());
            } else if (frame.textSummary() != null && !frame.textSummary().isBlank()) {
                state.channel.sendText("system",
                        "[Perceived " + frame.modality().name().toLowerCase() + "] " + frame.textSummary());
            }
        });
    }

    private void refreshLocalGatePolicy() {
        AudioInputStream current = audioPipeline.currentStream();
        if (current == null || state.activePlugin == null) {
            return;
        }
        audioPipeline.setLocalGateEnabled(state.activePlugin.realtimeBehavior()
                .shouldUseLocalSpeechGate(current.descriptor(), state.mode, state.turnEngine.isExplicitHoldActive()));
    }

    private void handleActivityStart(@NonNull SessionSignal.ActivityStart start) {
        // 若用户处于 Pause 态直接按住物理键/UI 发起活动，自动唤醒恢复 RUNNING
        if (state.logicalSession.isPaused()) {
            handleSetPaused(false);
        }
        drainController.reset();
        state.transportFsm.cancelDrainClose("activity_start");
        if (start.interruptIfSpeaking()) {
            interruptPlaybackAndModel();
        }
        // 进入显式按住提问前，先清理所有未升格的静默环境条目，彻底杜绝环境人声污染本轮提问上下文
        purgePendingAmbientServerItems(null);

        state.resetTurnCountersAndLiveText();
        state.pendingCommitInstructions = null;
        long seq = state.turnEngine.beginExplicitHold(
                start.sourceId(),
                start.turnToken(),
                "channelOpened=" + state.isTransportOpened() + ",manualTurn=" + state.supportsManualTurnControl());

        if (state.isTransportOpened() && state.channel != null) {
            if (state.supportsManualTurnControl()) {
                if (state.activeTurnDetection == RealtimeBehaviorHook.TurnDetectionPreference.MANUAL_COMMIT
                        || state.activeTurnDetection == RealtimeBehaviorHook.TurnDetectionPreference.AMBIENT_SILENT_OBSERVE) {
                    state.channel.clearAudio();
                    state.audioBytesSinceLastCommit = 0L;
                }
            } else {
                state.audioBytesSinceLastCommit = 0L;
                if (!state.muted) {
                    state.channel.muteInput(false);
                }
            }
        }
        audioPipeline.setPaused(false);
        mediaPerception.onUserCaptureActiveChanged(true);
        refreshLocalGatePolicy();
        logger.i(TAG, "ActivityStart source=" + start.sourceId()
                + " seq=" + seq
                + (start.turnToken() != null ? " token=" + start.turnToken() : "")
                + " channelOpened=" + state.isTransportOpened()
                + " localGate=" + audioPipeline.isLocalGateEnabled()
                + " muted=" + state.muted);
        publishSnapshot();
    }

    private void handleActivityEnd(@NonNull SessionSignal.ActivityEnd end) {
        if (!state.turnEngine.matchesTurnToken(end.turnToken())) {
            logger.w(TAG, "Ignored stale ActivityEnd source=" + end.sourceId()
                    + " token=" + end.turnToken() + " activeToken=" + state.turnEngine.activeTurnToken());
            return;
        }
        if (!state.turnEngine.isExplicitHoldActive()
                && !state.turnEngine.isCommitQueuedPreConnect()
                && !state.turnEngine.isResponseActive()
                && !state.turnHadResponse
                && state.audioBytesSinceLastCommit < state.minCommitBytes()) {
            logger.w(TAG, "Ignored orphaned ActivityEnd source=" + end.sourceId()
                    + " turn=" + state.turnEngine.turnState());
            return;
        }

        Set<ModelCapability> caps = state.activeEndpoint != null
                ? state.activeEndpoint.descriptor().capabilities() : Set.of();
        String override = (end.instructionsOverride() != null && !end.instructionsOverride().isBlank())
                ? end.instructionsOverride()
                : (state.activePlugin != null
                        ? state.activePlugin.realtimeBehavior().explicitTurnCommitInstructions(caps) : null);
        boolean shouldAutoClose = end.closeAfterReply()
                || state.autoCloseAfterSingleTurn
                || (state.activePlugin != null
                        && state.activePlugin.realtimeBehavior().autoCloseAfterExplicitTurnReply(state.mode));
        logger.i(TAG, "ActivityEnd source=" + end.sourceId()
                + (end.turnToken() != null ? " token=" + end.turnToken() : "")
                + " autoClose=" + shouldAutoClose
                + " bufferedBytes=" + state.audioBytesSinceLastCommit
                + " turnBytes=" + state.turnAudioBytesSent);
        if (shouldAutoClose) {
            state.transportFsm.armDrainClose("activity_end_auto_close");
            long gen = reconnectPolicy.currentGeneration();
            drainController.arm(gen, () -> reconnectPolicy.isCurrent(gen), () -> closeInternal(true));
        }
        commitOrQueueTurn(override);
        mediaPerception.onUserCaptureActiveChanged(false);
        refreshLocalGatePolicy();
        publishSnapshot();
    }

    private void handleActivityCancel(@NonNull SessionSignal.ActivityCancel cancel) {
        if (!state.turnEngine.matchesTurnToken(cancel.turnToken())) {
            logger.w(TAG, "Ignored stale ActivityCancel source=" + cancel.sourceId()
                    + " token=" + cancel.turnToken() + " activeToken=" + state.turnEngine.activeTurnToken());
            return;
        }
        state.pendingCommitInstructions = null;
        if (state.isTransportOpened() && state.channel != null) {
            if (state.supportsManualTurnControl()
                    && state.activeTurnDetection == RealtimeBehaviorHook.TurnDetectionPreference.MANUAL_COMMIT) {
                state.channel.clearAudio();
                state.audioBytesSinceLastCommit = 0L;
            } else if (!state.supportsManualTurnControl() && state.requiresManualHoldGate()) {
                state.channel.muteInput(true);
            }
        }
        logger.i(TAG, "ActivityCancel source=" + cancel.sourceId()
                + (cancel.turnToken() != null ? " token=" + cancel.turnToken() : ""));
        state.turnEngine.cancelExplicitHold("source=" + cancel.sourceId());
        mediaPerception.onUserCaptureActiveChanged(false);
        refreshLocalGatePolicy();
        publishSnapshot();
    }

    private void handleSendContent(@NonNull SessionSignal.SendContent content) {
        if (content.text().isBlank() || state.activePlugin == null) {
            return;
        }
        if (state.logicalSession.isPaused()) {
            handleSetPaused(false);
        }
        if (!state.isTransportOpened() || state.channel == null) {
            return;
        }
        interruptPlaybackAndModel();
        purgePendingAmbientServerItems(null);
        state.resetTurnCountersAndLiveText();
        long now = clock.nowMs();
        state.sessionMessages.add(new AgentMessage(
                "rtm_" + UUID.randomUUID().toString().substring(0, 8),
                AgentMessage.Role.USER,
                List.of(new ContentPart.Text(content.text())),
                AgentMessage.Status.COMPLETE,
                state.activePlugin.spec().descriptor().id(),
                null, AgentUsage.EMPTY, null, null, now, now));
        logger.i(TAG, "SendContent source=" + content.sourceId());
        state.channel.sendText("user", content.text());
        state.channel.createResponse(null);
        state.turnEngine.beginExplicitText(content.sourceId());
        state.turnEngine.armCommitWatchdog(this::onCommitWatchdogTimeout);
        publishSnapshot();
    }

    private void commitOrQueueTurn(@Nullable String instructionsOverride) {
        if (state.isTransportOpened() && state.channel != null) {
            long minBytes = state.minCommitBytes();
            long buffered = state.audioBytesSinceLastCommit;
            boolean manualTurnSupported = state.supportsManualTurnControl();
            logger.i(TAG, "commitOrQueueTurn bufferedBytes=" + buffered
                    + " minBytes=" + minBytes
                    + " turnBytes=" + state.turnAudioBytesSent
                    + " totalFrames=" + state.totalAudioFramesSent
                    + " turn=" + state.turnEngine.turnState()
                    + " turnHadResponse=" + state.turnHadResponse
                    + " serverCommitted=" + state.turnHadServerCommit
                    + " manualTurnSupported=" + manualTurnSupported);

            if (state.turnEngine.isResponseActive() || state.turnHadResponse) {
                state.turnHadServerCommit = false;
                state.turnEngine.cancelExplicitHold("already_responding");
                return;
            }

            if (manualTurnSupported) {
                if (buffered >= minBytes) {
                    state.channel.commitAudio();
                    state.audioBytesSinceLastCommit = 0L;
                    state.turnHadServerCommit = false;
                    state.awaitingPairedResponseAfterCommit = true;
                    sendCreateResponseWithCapabilityNegotiation(instructionsOverride);
                    state.turnEngine.endExplicitHoldToThinking("manual_commit_sent",
                            "bufferedBytes=" + buffered);
                    state.turnEngine.armCommitWatchdog(this::onCommitWatchdogTimeout);
                } else if (state.turnHadServerCommit) {
                    state.turnHadServerCommit = false;
                    sendCreateResponseWithCapabilityNegotiation(instructionsOverride);
                    state.turnEngine.endExplicitHoldToThinking("server_committed_create_response", "");
                    state.turnEngine.armCommitWatchdog(this::onCommitWatchdogTimeout);
                } else {
                    handleEmptyOrTooShortCommit(buffered, minBytes);
                }
            } else {
                long effectiveBytes = Math.max(state.turnAudioBytesSent, buffered);
                if (effectiveBytes >= minBytes) {
                    sendTrailingSilenceForLiveEndpoint(state.channel, state.inputSampleRateHz);
                    state.audioBytesSinceLastCommit = 0L;
                    state.turnHadServerCommit = false;
                    if (state.requiresManualHoldGate() || state.transportFsm.isDrainClosePending()) {
                        state.channel.muteInput(true);
                    }
                    state.turnEngine.endExplicitHoldToThinking("live_silence_tail_committed",
                            "turnBytes=" + effectiveBytes);
                    state.turnEngine.armCommitWatchdog(this::onCommitWatchdogTimeout);
                } else {
                    if (state.requiresManualHoldGate() || state.transportFsm.isDrainClosePending()) {
                        state.channel.muteInput(true);
                    }
                    handleEmptyOrTooShortCommit(effectiveBytes, minBytes);
                }
            }
        } else if (state.logicalSession.isRunning() && !state.transportFsm.isTransportOpened()) {
            state.pendingCommitInstructions = instructionsOverride;
            state.turnEngine.queuePreConnectCommit("pending_until_open");
        }
    }

    private void handleEmptyOrTooShortCommit(long actualBytes, long minBytes) {
        logger.w(TAG, "Skip empty/short turn commit (bytes=" + actualBytes + " < minBytes=" + minBytes + ")");
        state.turnEngine.cancelExplicitHold("commit_skipped_too_short");
        if (state.transportFsm.isDrainClosePending() || drainController.isAwaitingDrainClose()) {
            closeInternal(true);
            return;
        }
        state.turnEngine.onTurnSettled("commit_skipped_too_short", "bytes=" + actualBytes);
    }

    private static void sendTrailingSilenceForLiveEndpoint(
            @NonNull ModelGatewayPort.RealtimeChannel channel,
            int sampleRateHz) {
        int rate = Math.max(8_000, sampleRateHz);
        int chunkBytes = (rate * 2 * LIVE_SILENCE_CHUNK_MS) / 1_000;
        byte[] silence = new byte[chunkBytes];
        for (int i = 0; i < LIVE_SILENCE_TAIL_CHUNKS; i++) {
            channel.sendAudio(silence);
        }
    }

    private void onCommitWatchdogTimeout() {
        state.activeResponseId = null;
        if (state.transportFsm.isDrainClosePending() || drainController.isAwaitingDrainClose()) {
            closeInternal(true);
            return;
        }
        state.turnEngine.onTurnSettled("commit_watchdog_timeout", "");
        publishSnapshot();
    }

    private void onGenerationWatchdogTimeout() {
        if (state.isTransportOpened() && state.channel != null && state.supportsManualTurnControl()) {
            state.channel.cancelResponse();
        }
        state.activeResponseId = null;
        mediaPerception.onAssistantSpeakingChanged(false);
        if (state.transportFsm.isDrainClosePending() || drainController.isAwaitingDrainClose()) {
            closeInternal(true);
            return;
        }
        state.turnEngine.onTurnSettled("generation_watchdog_timeout", "");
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
        state.turnEngine.cancelAllWatchdogs();
        int playedMs = 0;
        if (state.audioSink != null && state.audioSinkStarted) {
            playedMs = state.audioSink.playedDurationMs();
            state.audioSink.clearBuffer();
        }
        mediaPerception.onAssistantSpeakingChanged(false);
        if (state.isTransportOpened() && state.channel != null && state.turnEngine.isResponseActive()) {
            state.channel.cancelResponse();
            if (state.activeResponseItemId != null) {
                state.channel.truncateItem(state.activeResponseItemId, state.activeResponseContentIndex, playedMs);
            }
        }
        state.activeResponseId = null;
        state.activeResponseItemId = null;
        state.inFlightToolCallIds.clear();
        state.activeToolName = null;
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
        state.turnEngine.cancelAllWatchdogs();
        closeChannelOnly();
        state.lastError = error;
        state.transportFsm.onDisconnected("session_failed", "kind=" + error.kind());
        state.turnEngine.onTurnSettled("session_failed", "kind=" + error.kind());
        state.logicalSession.onStandby("session_failed", "kind=" + error.kind());
        publishSnapshot();
    }

    private void closeChannelOnly() {
        reconnectPolicy.nextGeneration();
        state.audioBytesSinceLastCommit = 0L;
        state.turnHadServerCommit = false;
        state.activeResponseId = null;
        state.activeResponseItemId = null;
        state.inFlightToolCallIds.clear();
        state.activeToolName = null;
        ModelGatewayPort.RealtimeChannel ch = state.channel;
        state.channel = null;
        if (ch != null) {
            ch.close();
        }
    }

    private void closeInternal(boolean emitSnapshot) {
        reconnectPolicy.cancelAll();
        drainController.reset();
        state.turnEngine.cancelAllWatchdogs();
        closeChannelOnly();
        audioPipeline.detach();
        mediaPerception.detachAll();
        if (perceptionResourceSub != null) {
            perceptionResourceSub.cancel();
            perceptionResourceSub = null;
        }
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
            state.transportFsm.onDisconnected("close_internal", "sessionId=" + closingId);
            state.logicalSession.onStandby("close_internal", "sessionId=" + closingId);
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
        callback.onRealtimeSnapshot(state.toSnapshot(mediaPerception.snapshot(), clock.nowMs()));
    }
}
