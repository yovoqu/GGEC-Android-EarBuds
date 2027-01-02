package com.yovo.biz_agent.internal.kernel.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.AudioInputStream;
import com.yovo.biz_agent.api.MediaInputSource;
import com.yovo.biz_agent.api.RealtimeSessionRequest;
import com.yovo.biz_agent.api.SessionSignal;
import com.yovo.biz_agent.internal.kernel.background.BackgroundLoopRunner;
import com.yovo.biz_agent.internal.kernel.cognition.DualBrainCoordinator;
import com.yovo.biz_agent.internal.kernel.model.ModelRouter;
import com.yovo.biz_agent.internal.kernel.perception.MediaPerceptionPort;
import com.yovo.biz_agent.internal.kernel.pipeline.AudioUplinkPipeline;
import com.yovo.biz_agent.internal.kernel.security.GuardrailChain;
import com.yovo.biz_agent.internal.kernel.telemetry.AgentTracer;
import com.yovo.biz_agent.internal.kernel.tool.ToolExecutionEvent;
import com.yovo.biz_agent.internal.kernel.wakeup.ProactivityEngine;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentEventBus;
import com.yovo.biz_agent.internal.port.AgentFaultEvent;
import com.yovo.biz_agent.internal.port.AgentFaultPort;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.ContextPort;
import com.yovo.biz_agent.internal.port.KeepAlivePort;
import com.yovo.biz_agent.internal.port.MemoryService;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.internal.port.ModelRoutingPort;
import com.yovo.biz_agent.internal.port.PolicyPort;
import com.yovo.biz_agent.internal.port.RealtimeDelegationPort;
import com.yovo.biz_agent.internal.port.ResourceRegistry;
import com.yovo.biz_agent.internal.port.SkillPort;
import com.yovo.biz_agent.internal.port.ToolPort;
import com.yovo.biz_agent.model.agent.HostPersonaOverride;
import com.yovo.biz_agent.model.agent.Modality;
import com.yovo.biz_agent.model.cognition.SlowBrainTaskStatus;
import com.yovo.biz_agent.model.context.AssembledPrompt;
import com.yovo.biz_agent.model.media.MediaModality;
import com.yovo.biz_agent.model.media.PerceivedMediaFrame;
import com.yovo.biz_agent.model.memory.MemoryEpisode;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ModelRequirement;
import com.yovo.biz_agent.model.model.ModelResolution;
import com.yovo.biz_agent.model.model.ModelRole;
import com.yovo.biz_agent.model.model.RealtimeProtocolProfile;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentSessionSnapshot;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.AudioGateState;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.session.HandoffOptions;
import com.yovo.biz_agent.model.session.MediaTransferState;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;
import com.yovo.biz_agent.model.session.TurnActivityStage;
import com.yovo.biz_agent.model.telemetry.EventEnvelope;
import com.yovo.biz_agent.model.telemetry.TopicId;
import com.yovo.biz_agent.model.tool.ToolCallOutput;
import com.yovo.biz_agent.model.tool.ToolCallRequest;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.AgentPlugin;
import com.yovo.biz_agent.spi.AgentSpec;
import com.yovo.biz_agent.spi.AmbientPolicySpi;
import com.yovo.biz_agent.spi.RealtimeBehaviorHook;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * 实时双向流协调器（三层正交内核架构）：
 * <ul>
 *   <li>层 1 逻辑会话：{@link LogicalSessionController}（{@code STANDBY / RUNNING / PAUSED} + Pause 热保温与续传句柄）；</li>
 *   <li>层 2 物理通道：{@link TransportChannelFsm}（{@code DISCONNECTED / CONNECTING / CONNECTED / RECONNECTING} + GoAway 回合排空换轨）；</li>
 *   <li>层 3 实时回合：{@link TurnEngine} + {@link TurnCommitOwnership}（显式提交权归属，杜绝空缓冲 {@code BAD_REQUEST}）；</li>
 *   <li>上下文装配、工具治理与客户端委派分别由高内聚协作者 {@link RealtimeContextBuilder}、
 *       {@link RealtimeToolExecutionHandler} 与 {@link RealtimeDelegationHandler} 承载；</li>
 *   <li>跨线程状态通过不可变 {@code volatile} {@link RealtimeRuntimeStateView} 零锁发布，并将门控下推至 {@link AudioUplinkPipeline}。</li>
 * </ul>
 */
public final class RealtimeRunner {

    private static final String TAG = "RealtimeRunner";
    private static final int DEFAULT_REALTIME_SAMPLE_RATE_HZ = 24_000;
    private static final int LIVE_SILENCE_TAIL_CHUNKS = 3;
    private static final int LIVE_SILENCE_CHUNK_MS = 200;
    private static final long AUDIO_LEVEL_PUBLISH_INTERVAL_MS = 80L;
    private static final long MAX_TURN_VISUAL_AGE_MS = 15_000L;
    private static final long MAX_DELEGATION_VISUAL_AGE_MS = 30_000L;
    static final long GO_AWAY_IMMEDIATE_HANDOFF_THRESHOLD_MS = 2_500L;

    public interface Callback {
        void onRealtimeSnapshot(@Nullable AgentSessionSnapshot snapshot);

        void onFinalizedTurns(@NonNull String agentId, @NonNull List<AgentMessage> messages);

        void onHandoffRequested(@NonNull String sessionId, @NonNull String targetCapabilityOrAgentId);

        default void onSessionFailed(@NonNull String sessionId, @NonNull AgentError error) {
        }
    }

    private final ModelRoutingPort modelRouter;
    private final ModelGatewayPort modelGateway;
    private final ToolPort toolPort;
    private final ContextPort contextPort;
    @Nullable
    private final SkillPort skillPort;
    private final GuardrailChain guardrailChain;
    @Nullable
    private final PolicyPort policyPort;
    @Nullable
    private final RealtimeDelegationPort delegationPort;
    private final MemoryService memoryService;
    private final KeepAlivePort keepAlivePort;
    @Nullable
    private final ProactivityEngine proactivityEngine;
    @Nullable
    private final BackgroundLoopRunner backgroundLoop;
    @Nullable
    private final DualBrainCoordinator dualBrainCoordinator;
    @Nullable
    private final AgentEventBus eventBus;
    @Nullable
    private final AgentFaultPort faultPort;
    private final AgentTracer tracer;
    private final AgentClock clock;
    private final AgentLogger logger;
    private final Executor actorExecutor;
    private final ScheduledExecutorService timerExecutor;
    private final Callback callback;

    private final RealtimeSessionState state;
    private final RealtimeContextBuilder contextBuilder;
    private final RealtimeReconnectPolicy reconnectPolicy;
    private final RealtimeDrainController drainController;
    private final AudioUplinkPipeline audioPipeline;
    private final MediaPerceptionPort mediaPerception;
    private final ResourceRegistry resourceRegistry;
    @Nullable
    private final AmbientCoreArbiter ambientCoreArbiter;
    private final ToolImageVisualGrounder toolImageVisualGrounder;

    private volatile RealtimeRuntimeStateView runtimeStateView = RealtimeRuntimeStateView.IDLE;
    @Nullable
    private AgentSubscription toolEventSub;
    private long goAwayTimerGen;
    @Nullable
    private ScheduledFuture<?> goAwayHandoffTimer;

    public RealtimeRunner(
            @NonNull ModelRoutingPort modelRouter,
            @NonNull ModelGatewayPort modelGateway,
            @NonNull ToolPort toolPort,
            @NonNull ResourceRegistry resourceRegistry,
            @NonNull MediaPerceptionPort mediaPerception,
            @NonNull ContextPort contextPort,
            @NonNull GuardrailChain guardrailChain,
            @NonNull MemoryService memoryService,
            @NonNull KeepAlivePort keepAlivePort,
            @NonNull HostPersonaOverride hostPersona,
            @NonNull AmbientPolicySpi ambientPolicy,
            @Nullable ProactivityEngine proactivityEngine,
            @Nullable BackgroundLoopRunner backgroundLoop,
            @Nullable DualBrainCoordinator dualBrainCoordinator,
            @NonNull AgentTracer tracer,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @NonNull Executor actorExecutor,
            @NonNull ScheduledExecutorService timerExecutor,
            @NonNull Callback callback) {
        this(modelRouter, modelGateway, toolPort, resourceRegistry, mediaPerception, contextPort,
                null, guardrailChain, null, null, memoryService, keepAlivePort, hostPersona, ambientPolicy,
                proactivityEngine, backgroundLoop, dualBrainCoordinator, null, null, tracer, clock, logger,
                actorExecutor, timerExecutor, callback);
    }

    public RealtimeRunner(
            @NonNull ModelRoutingPort modelRouter,
            @NonNull ModelGatewayPort modelGateway,
            @NonNull ToolPort toolPort,
            @NonNull ResourceRegistry resourceRegistry,
            @NonNull MediaPerceptionPort mediaPerception,
            @NonNull ContextPort contextPort,
            @NonNull GuardrailChain guardrailChain,
            @Nullable PolicyPort policyPort,
            @NonNull MemoryService memoryService,
            @NonNull KeepAlivePort keepAlivePort,
            @NonNull HostPersonaOverride hostPersona,
            @NonNull AmbientPolicySpi ambientPolicy,
            @Nullable ProactivityEngine proactivityEngine,
            @Nullable BackgroundLoopRunner backgroundLoop,
            @Nullable DualBrainCoordinator dualBrainCoordinator,
            @NonNull AgentTracer tracer,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @NonNull Executor actorExecutor,
            @NonNull ScheduledExecutorService timerExecutor,
            @NonNull Callback callback) {
        this(modelRouter, modelGateway, toolPort, resourceRegistry, mediaPerception, contextPort,
                null, guardrailChain, policyPort, null, memoryService, keepAlivePort, hostPersona, ambientPolicy,
                proactivityEngine, backgroundLoop, dualBrainCoordinator, null, null, tracer, clock, logger,
                actorExecutor, timerExecutor, callback);
    }

    public RealtimeRunner(
            @NonNull ModelRoutingPort modelRouter,
            @NonNull ModelGatewayPort modelGateway,
            @NonNull ToolPort toolPort,
            @NonNull ResourceRegistry resourceRegistry,
            @NonNull MediaPerceptionPort mediaPerception,
            @NonNull ContextPort contextPort,
            @NonNull GuardrailChain guardrailChain,
            @Nullable PolicyPort policyPort,
            @Nullable RealtimeDelegationPort delegationPort,
            @NonNull MemoryService memoryService,
            @NonNull KeepAlivePort keepAlivePort,
            @NonNull HostPersonaOverride hostPersona,
            @NonNull AmbientPolicySpi ambientPolicy,
            @Nullable ProactivityEngine proactivityEngine,
            @Nullable BackgroundLoopRunner backgroundLoop,
            @Nullable DualBrainCoordinator dualBrainCoordinator,
            @NonNull AgentTracer tracer,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @NonNull Executor actorExecutor,
            @NonNull ScheduledExecutorService timerExecutor,
            @NonNull Callback callback) {
        this(modelRouter, modelGateway, toolPort, resourceRegistry, mediaPerception, contextPort,
                null, guardrailChain, policyPort, delegationPort, memoryService, keepAlivePort, hostPersona,
                ambientPolicy, proactivityEngine, backgroundLoop, dualBrainCoordinator, null, null, tracer,
                clock, logger, actorExecutor, timerExecutor, callback);
    }

    public RealtimeRunner(
            @NonNull ModelRoutingPort modelRouter,
            @NonNull ModelGatewayPort modelGateway,
            @NonNull ToolPort toolPort,
            @NonNull ResourceRegistry resourceRegistry,
            @NonNull MediaPerceptionPort mediaPerception,
            @NonNull ContextPort contextPort,
            @Nullable SkillPort skillPort,
            @NonNull GuardrailChain guardrailChain,
            @Nullable PolicyPort policyPort,
            @Nullable RealtimeDelegationPort delegationPort,
            @NonNull MemoryService memoryService,
            @NonNull KeepAlivePort keepAlivePort,
            @NonNull HostPersonaOverride hostPersona,
            @NonNull AmbientPolicySpi ambientPolicy,
            @Nullable ProactivityEngine proactivityEngine,
            @Nullable BackgroundLoopRunner backgroundLoop,
            @Nullable DualBrainCoordinator dualBrainCoordinator,
            @Nullable AgentEventBus eventBus,
            @Nullable AgentFaultPort faultPort,
            @NonNull AgentTracer tracer,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @NonNull Executor actorExecutor,
            @NonNull ScheduledExecutorService timerExecutor,
            @NonNull Callback callback) {
        this(modelRouter, modelGateway, toolPort, resourceRegistry, mediaPerception, contextPort,
                skillPort, guardrailChain, policyPort, delegationPort, memoryService, keepAlivePort,
                hostPersona, ambientPolicy, proactivityEngine, backgroundLoop, dualBrainCoordinator,
                eventBus, faultPort, tracer, clock, logger, actorExecutor, timerExecutor, callback, null);
    }

    public RealtimeRunner(
            @NonNull ModelRoutingPort modelRouter,
            @NonNull ModelGatewayPort modelGateway,
            @NonNull ToolPort toolPort,
            @NonNull ResourceRegistry resourceRegistry,
            @NonNull MediaPerceptionPort mediaPerception,
            @NonNull ContextPort contextPort,
            @Nullable SkillPort skillPort,
            @NonNull GuardrailChain guardrailChain,
            @Nullable PolicyPort policyPort,
            @Nullable RealtimeDelegationPort delegationPort,
            @NonNull MemoryService memoryService,
            @NonNull KeepAlivePort keepAlivePort,
            @NonNull HostPersonaOverride hostPersona,
            @NonNull AmbientPolicySpi ambientPolicy,
            @Nullable ProactivityEngine proactivityEngine,
            @Nullable BackgroundLoopRunner backgroundLoop,
            @Nullable DualBrainCoordinator dualBrainCoordinator,
            @Nullable AgentEventBus eventBus,
            @Nullable AgentFaultPort faultPort,
            @NonNull AgentTracer tracer,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @NonNull Executor actorExecutor,
            @NonNull ScheduledExecutorService timerExecutor,
            @NonNull Callback callback,
            @Nullable Supplier<String> userCustomInstructionsSupplier) {
        this.modelRouter = Objects.requireNonNull(modelRouter, "modelRouter");
        this.modelGateway = Objects.requireNonNull(modelGateway, "modelGateway");
        this.toolPort = Objects.requireNonNull(toolPort, "toolPort");
        this.resourceRegistry = Objects.requireNonNull(resourceRegistry, "resourceRegistry");
        this.mediaPerception = Objects.requireNonNull(mediaPerception, "mediaPerception");
        this.contextPort = Objects.requireNonNull(contextPort, "contextPort");
        this.skillPort = skillPort;
        this.guardrailChain = Objects.requireNonNull(guardrailChain, "guardrailChain");
        this.policyPort = policyPort;
        this.delegationPort = delegationPort;
        this.memoryService = Objects.requireNonNull(memoryService, "memoryService");
        this.keepAlivePort = Objects.requireNonNull(keepAlivePort, "keepAlivePort");
        Objects.requireNonNull(hostPersona, "hostPersona");
        Objects.requireNonNull(ambientPolicy, "ambientPolicy");
        this.proactivityEngine = proactivityEngine;
        this.backgroundLoop = backgroundLoop;
        this.dualBrainCoordinator = dualBrainCoordinator;
        this.eventBus = eventBus;
        this.faultPort = faultPort;
        this.tracer = Objects.requireNonNull(tracer, "tracer");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.actorExecutor = Objects.requireNonNull(actorExecutor, "actorExecutor");
        this.timerExecutor = Objects.requireNonNull(timerExecutor, "timerExecutor");
        this.callback = Objects.requireNonNull(callback, "callback");
        this.state = new RealtimeSessionState(logger, actorExecutor, timerExecutor);
        this.state.turnEngine.setClock(this.clock);
        this.contextBuilder = new RealtimeContextBuilder(
                this.contextPort, this.toolPort, hostPersona, userCustomInstructionsSupplier);
        this.reconnectPolicy = new RealtimeReconnectPolicy(actorExecutor, timerExecutor);
        this.drainController = new RealtimeDrainController(actorExecutor, timerExecutor);
        this.audioPipeline = new AudioUplinkPipeline(clock);
        this.ambientCoreArbiter = this.modelRouter instanceof ModelRouter concreteRouter
                ? new AmbientCoreArbiter(
                concreteRouter,
                this.modelGateway,
                this.proactivityEngine,
                ambientPolicy,
                this.clock,
                this.timerExecutor,
                this.logger)
                : null;
        this.toolImageVisualGrounder = new ToolImageVisualGrounder(
                this.modelRouter,
                this.modelGateway,
                this.clock,
                this.logger,
                this.actorExecutor,
                this.timerExecutor);
    }

    /** 仅限包内单测注入短 Watchdog 超时以做确定性验证。 */
    void setWatchdogTimeoutsForTest(long commitMs, long generationMs, long liveAudioIdleMs) {
        state.turnEngine.setWatchdogTimeoutsForTest(commitMs, generationMs, liveAudioIdleMs);
    }

    /** 仅限包内单测注入短 Pause 热保温超时窗口。 */
    void setPauseWarmWindowMsForTest(long warmWindowMs) {
        state.logicalSession.setPauseWarmWindowMsForTest(warmWindowMs);
    }

    /** 仅限包内单测注入短排空兜底超时窗口。 */
    void setDrainFallbackTimeoutMsForTest(long timeoutMs) {
        drainController.setFallbackTimeoutMsForTest(timeoutMs);
    }

    /** 获取不可变线程安全运行态快照（零锁读取）。 */
    @NonNull
    public RealtimeRuntimeStateView runtimeStateView() {
        return runtimeStateView;
    }

    @Nullable
    public String activeSessionId() {
        return runtimeStateView.activeSessionId();
    }

    @Nullable
    public AgentPlugin activePlugin() {
        return state.activePlugin;
    }

    public boolean isRunning() {
        return runtimeStateView.running();
    }

    public boolean isActivelyRunning() {
        return runtimeStateView.activelyRunning();
    }

    public boolean isPaused() {
        return runtimeStateView.paused();
    }

    public boolean isTurnInFlight() {
        return runtimeStateView.turnInFlight();
    }

    /** 当某张 HITL 审批票据（含委派临时会话内的票据）被裁决时即时刷新快照。 */
    public void onApprovalResolved(@NonNull String ticketId) {
        boolean cleared = state.toolBridge.onApprovalResolved(ticketId);
        if (cleared || state.isRunning()) {
            publishSnapshot();
        }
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
        state.turnPolicy = request.initialTurnPolicy();
        state.mode = request.ambientBackgroundStream()
                ? RealtimeSessionMode.AMBIENT_COMPANION
                : request.mode();
        state.closeAfterSingleTurnOverride = request.autoCloseAfterSingleTurn();
        state.startedAtMs = clock.nowMs();
        state.activeModelOverride = request.modelOverride();
        state.seedSessionMessages(seedContext);
        reconnectPolicy.resetAttempts();
        drainController.reset();

        state.logicalSession.onOpen("sessionId=" + state.sessionId + ",mode=" + state.mode);
        if (proactivityEngine != null) {
            proactivityEngine.setPaused(false);
        }

        if (state.isAutoCloseSingleTurn()) {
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
        if (this.eventBus != null) {
            this.toolEventSub = this.eventBus.subscribe(TopicId.TOOL, envelope -> {
                if (envelope.payload() instanceof ToolExecutionEvent ev) {
                    actorExecutor.execute(() -> {
                        if (state.sessionId != null
                                && state.sessionId.equals(envelope.sessionId())
                                && state.updateToolTraceFromBusEvent(ev, clock.nowMs())) {
                            publishSnapshot();
                        }
                    });
                }
            });
        }

        String displayTitle = contextBuilder.resolveDisplayName(plugin);
        keepAlivePort.acquire(
                state.sessionId,
                displayTitle,
                request.audioInputStream() != null && request.audioInputStream().descriptor().isLocalMicrophone());

        refreshRuntimeStateView();
        connectTransport(state.activeModelOverride, false, false);
        return state.sessionId;
    }

    /**
     * 运行期热切换插件。
     *
     * @return {@code true} 表示沿用当前已打开的活连接并完成增量更新；{@code false} 表示触发了底层重建连接或未处于已打开状态
     */
    public boolean hotSwapPlugin(@NonNull AgentPlugin nextPlugin, @NonNull HandoffOptions options) {
        if (state.sessionId == null || state.activePlugin == null) {
            return false;
        }
        state.activePlugin = nextPlugin;
        if (options.turnPolicyOverride() != null) {
            state.turnPolicy = options.turnPolicyOverride();
        }
        state.closeAfterSingleTurnOverride = false;
        state.transportFsm.cancelDrainClose("hot_swap");
        drainController.reset();
        cancelGoAwayTimer();
        state.transportFsm.clearGoAwayDrain();
        keepAlivePort.update(state.sessionId, contextBuilder.resolveDisplayName(nextPlugin));

        if (options.modelOverride() != null) {
            state.activeModelOverride = options.modelOverride();
        }
        if (options.modelOverride() != null
                && (state.activeEndpoint == null || !state.activeEndpoint.descriptor().ref().equals(options.modelOverride()))) {
            connectTransport(state.activeModelOverride, true, false);
            return false;
        }
        if (state.isTransportOpened() && state.activeEndpoint != null) {
            boolean keptLiveChannel = applyCurrentPluginToLiveChannel();
            if (!keptLiveChannel) {
                return false;
            }
            refreshLocalGatePolicy();
            publishSnapshot();
            return true;
        } else if (state.logicalSession.isRunning() && state.networkAvailable) {
            connectTransport(options.modelOverride(), false, false);
            return false;
        } else {
            refreshRuntimeStateView();
            return false;
        }
    }

    public void onNetworkChanged(boolean online) {
        state.networkAvailable = online;
        if (!state.isRunning()) {
            return;
        }
        if (!online) {
            reconnectPolicy.cancelAll();
            cancelGoAwayTimer();
            state.transportFsm.clearGoAwayDrain();
            state.turnEngine.cancelAllWatchdogs();
            closeChannelOnly();
            audioPipeline.setPaused(true);
            state.transportFsm.onSuspendOffline("sessionId=" + state.sessionId);
            if (state.turnEngine.isTurnInFlight()) {
                state.turnEngine.onTurnSettled("network_offline_reset_turn", "");
            }
            publishSnapshot();
        } else if (state.transportFsm.isSuspendedOffline() && state.logicalSession.isRunning()) {
            audioPipeline.setPaused(state.turnEngine.isAudioFocusLost());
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
            state.ownedMediaSourceIds.remove(detach.sourceId());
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
        } else if (signal instanceof SessionSignal.DeliverSystem2Insight insight) {
            handleDeliverSystem2Insight(insight);
        } else if (signal instanceof SessionSignal.DeliverProactiveCompanion proactive) {
            handleDeliverProactiveCompanion(proactive);
        } else if (signal instanceof SessionSignal.Interrupt) {
            state.pendingFollowupResponseOnOpen = false;
            interruptPlaybackAndModel();
            state.responseLedger.markDisposed(ActiveResponseLedger.ResponseDisposition.CANCELLED_BY_USER);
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
            var targetTurnPolicy = sw.turnPolicyOverride() != null ? sw.turnPolicyOverride() : state.turnPolicy;
            if (state.mode == sw.mode()
                    && state.turnPolicy == targetTurnPolicy
                    && !state.closeAfterSingleTurnOverride) {
                logger.d(TAG, "SwitchMode no-op (already mode=" + state.mode
                        + " turnPolicy=" + state.turnPolicy + ")");
                return;
            }
            state.ambientController.resetForNewTurn();
            state.responseLedger.clearLiveAmbientSuppression();
            purgePendingAmbientServerItems(null);
            state.mode = sw.mode();
            state.turnPolicy = targetTurnPolicy;
            state.closeAfterSingleTurnOverride = false;
            if (!state.isAutoCloseSingleTurn()) {
                state.transportFsm.cancelDrainClose("switch_mode");
                drainController.reset();
            }
            logger.i(TAG, "SwitchMode mode=" + state.mode + " turnPolicy=" + state.turnPolicy
                    + " channelOpened=" + state.isTransportOpened());
            if (state.isTransportOpened() && state.activeEndpoint != null) {
                refreshLocalGatePolicy();
                if (!applyCurrentPluginToLiveChannel()) {
                    return;
                }
                syncLiveMuteGateIfNeeded();
            } else if (state.transportFsm.isConnecting() && state.logicalSession.isRunning() && state.networkAvailable) {
                logger.i(TAG, "SwitchMode during CONNECTING -> restarting handshake with mode=" + state.mode);
                refreshLocalGatePolicy();
                connectTransport(state.activeModelOverride, true, false);
                return;
            } else {
                refreshLocalGatePolicy();
            }
            publishSnapshot();
        } else if (signal instanceof SessionSignal.SetTurnPolicy setTurnPolicy) {
            if (state.turnPolicy == setTurnPolicy.turnPolicy()) {
                logger.d(TAG, "SetTurnPolicy no-op (already turnPolicy=" + state.turnPolicy + ")");
                return;
            }
            state.turnPolicy = setTurnPolicy.turnPolicy();
            refreshLocalGatePolicy();
            if (state.isTransportOpened() && state.activeEndpoint != null && state.channel != null) {
                RealtimeBehaviorHook.TurnDetectionPreference pref = contextBuilder.resolveTurnDetectionPreference(
                        state, state.activePlugin, state.activeEndpoint.descriptor().capabilities());
                state.activeTurnDetection = pref;
                if (state.channel.supportsDynamicSessionUpdate()
                        && !state.channel.tryUpdateSession(pref, null, null)) {
                    logger.i(TAG, "SetTurnPolicy requires clean transport reconnect pref=" + pref);
                    connectTransport(state.activeModelOverride, true, false);
                    return;
                }
                syncLiveMuteGateIfNeeded();
            } else if (state.transportFsm.isConnecting() && state.logicalSession.isRunning() && state.networkAvailable) {
                logger.i(TAG, "SetTurnPolicy during CONNECTING -> restarting handshake with turnPolicy=" + state.turnPolicy);
                connectTransport(state.activeModelOverride, true, false);
                return;
            }
            publishSnapshot();
        } else if (signal instanceof SessionSignal.SwitchModel sw) {
            state.activeModelOverride = sw.modelRef();
            if (state.logicalSession.isRunning() && state.networkAvailable) {
                connectTransport(state.activeModelOverride, true, false);
            } else {
                publishSnapshot();
            }
        } else if (signal instanceof SessionSignal.AudioFocusChanged focus) {
            logger.i(TAG, "AudioFocusChanged focused=" + focus.focused());
            state.turnEngine.setAudioFocusLost(!focus.focused());
            AudioInputStream current = audioPipeline.currentStream();
            boolean localMicStream = current != null && current.descriptor().isLocalMicrophone();
            if (localMicStream) {
                audioPipeline.setPaused(!focus.focused() || state.logicalSession.isPaused() || !state.networkAvailable);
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

    /** 运行期工具目录变更时，向活连接增量同步远端指令与工具清单（零断连）。 */
    public void onToolsChanged() {
        if (!state.isTransportOpened() || state.channel == null || state.activePlugin == null
                || state.activeEndpoint == null) {
            return;
        }
        if (state.channel.supportsDynamicSessionUpdate()) {
            List<ToolSpec> nextTools = contextBuilder.collectToolSpecs(state, state.activePlugin, state.activeEndpoint);
            AssembledPrompt assembled = contextBuilder.assemblePrompt(
                    state, state.activePlugin, state.activeEndpoint, nextTools);
            String effectivePrompt = contextBuilder.appendModeDirective(
                    state, assembled.flatSystemPrompt(), state.activePlugin,
                    state.activeEndpoint.descriptor().capabilities());
            logger.i(TAG, "Dynamic tool registry changed -> syncing live session instructions & tools count="
                    + nextTools.size() + " names=" + summarizeToolNames(nextTools));
            state.channel.updateSession(null, effectivePrompt, nextTools);
        } else if (state.channel.supportsLiveContextInjection()
                && state.activeEndpoint.descriptor().supports(ModelCapability.CLIENT_DELEGATION)) {
            String summary = contextBuilder.buildDelegatableCapabilitiesDirective(state.activePlugin);
            if (!summary.isEmpty()) {
                logger.i(TAG, "Dynamic tool registry changed -> appending delegation capability update to live session");
                state.channel.appendInstructions(summary, null);
            }
        }
    }

    public void close() {
        closeInternal(true);
    }

    private void handleSetPaused(boolean paused) {
        if (paused) {
            if (state.logicalSession.isPaused()) {
                return;
            }
            state.pendingFollowupResponseOnOpen = false;
            interruptPlaybackAndModel();
            state.responseLedger.markDisposed(ActiveResponseLedger.ResponseDisposition.CANCELLED_BY_PAUSE);
            state.turnEngine.onAtomicInterrupt("session_paused", "");
            state.inputAudioLevel = 0f;
            if (proactivityEngine != null) {
                proactivityEngine.setPaused(true);
            }
            audioPipeline.setPaused(true);
            mediaPerception.onLowPowerChanged(true);
            cancelGoAwayTimer();
            state.transportFsm.clearGoAwayDrain();
            if (state.isTransportOpened() && state.channel != null) {
                state.channel.muteInput(true);
            }
            state.logicalSession.onPause("sessionId=" + state.sessionId, () ->
                    sleepTransportWhilePaused(
                            "pause_warm_timeout_sleep",
                            "handle=" + (state.logicalSession.resumptionHandle() != null)));
            publishSnapshot();
        } else {
            if (!state.logicalSession.isPaused()) {
                return;
            }
            state.logicalSession.onResume("sessionId=" + state.sessionId);
            // 清除暂停遗留的 CANCELLED_BY_PAUSE 处置态，确保原生全双工热恢复后正常播报后续下行音频
            state.responseLedger.resetForNewTurn();
            state.responseLedger.clearLiveInterruptSuppression();
            if (proactivityEngine != null) {
                proactivityEngine.setPaused(false);
            }
            audioPipeline.setPaused(state.turnEngine.isAudioFocusLost() || !state.networkAvailable);
            mediaPerception.onLowPowerChanged(false);
            if (state.isTransportOpened() && state.channel != null) {
                syncLiveMuteGateIfNeeded();
                if (!state.pendingSendContents.isEmpty()) {
                    flushPendingSendContents();
                } else {
                    drainPendingDeliveriesIfIdle();
                }
                publishSnapshot();
            } else if (!state.networkAvailable) {
                state.transportFsm.onSuspendOffline("resume_while_offline");
                publishSnapshot();
            } else {
                reconnectPolicy.resetAttempts();
                connectTransport(state.activeModelOverride, true, false);
            }
        }
    }

    private void sleepTransportWhilePaused(@NonNull String event, @Nullable String detail) {
        reconnectPolicy.cancelAll();
        cancelGoAwayTimer();
        state.transportFsm.clearGoAwayDrain();
        closeChannelOnly();
        state.transportFsm.onDisconnected(event, detail);
        publishSnapshot();
    }

    private void connectTransport(@Nullable ModelRef modelOverride, boolean replayHistory, boolean isReconnect) {
        if (state.activePlugin == null || state.sessionId == null) {
            return;
        }
        cancelGoAwayTimer();
        state.transportFsm.clearGoAwayDrain();
        closeChannelOnly();
        if (isReconnect && (state.turnEngine.isResponseActive() || state.turnEngine.isDrainingPlayback())) {
            state.turnEngine.onTurnSettled("reconnect_reset_active_response", "");
        }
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
        state.turnEngine.clearUplinkCommitState();
        state.lastError = null;
        mediaPerception.updateModelCapabilities(endpoint.descriptor().capabilities());

        state.transportFsm.onConnecting(isReconnect,
                "model=" + endpoint.descriptor().ref().key() + ",mode=" + state.mode);

        List<ToolSpec> toolSpecs = contextBuilder.collectToolSpecs(state, state.activePlugin, endpoint);
        logger.i(TAG, "connectTransport exposing tools count=" + toolSpecs.size()
                + " names=" + summarizeToolNames(toolSpecs));
        AssembledPrompt assembled = contextBuilder.assemblePrompt(state, state.activePlugin, endpoint, toolSpecs);
        String effectivePrompt = contextBuilder.appendModeDirective(
                state, assembled.flatSystemPrompt(), state.activePlugin, endpoint.descriptor().capabilities());
        RealtimeBehaviorHook.TurnDetectionPreference tdPref = contextBuilder.resolveTurnDetectionPreference(
                state, state.activePlugin, endpoint.descriptor().capabilities());
        state.activeTurnDetection = tdPref;

        long gen = reconnectPolicy.nextGeneration();
        reconnectPolicy.armConnectTimeout(gen, () -> {
            if (!state.transportFsm.isTransportOpened() && state.logicalSession.isRunning()) {
                failSession(AgentError.of(AgentError.Kind.UPSTREAM_UNAVAILABLE, "Connection timed out"));
            }
        });
        publishSnapshot();

        String resumptionHandle = state.logicalSession.resumptionHandle();
        boolean shouldReplay = replayHistory && (resumptionHandle == null || resumptionHandle.isBlank());
        ModelGatewayPort.RealtimeOpenRequest openReq = new ModelGatewayPort.RealtimeOpenRequest(
                effectivePrompt, toolSpecs, tdPref, endpoint.voice(), resumptionHandle);
        RealtimeInboundRouter router = new RealtimeInboundRouter(
                gen, endpoint, shouldReplay, assembled.messages(),
                state, reconnectPolicy, drainController, audioPipeline, mediaPerception,
                modelRouter, toolPort, toolImageVisualGrounder, guardrailChain, policyPort,
                delegationPort, logger, actorExecutor,
                buildRouterActions(gen));
        state.channel = modelGateway.openRealtime(endpoint, openReq, router);
    }

    @NonNull
    private static String summarizeToolNames(@NonNull List<ToolSpec> tools) {
        if (tools.isEmpty()) {
            return "[]";
        }
        StringBuilder sb = new StringBuilder(tools.size() * 32).append('[');
        for (int i = 0; i < tools.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(tools.get(i).name());
        }
        return sb.append(']').toString();
    }

    @NonNull
    private RealtimeInboundRouter.Actions buildRouterActions(long gen) {
        return new RealtimeInboundRouter.Actions() {
            @Override
            public void refreshLocalGatePolicy() {
                RealtimeRunner.this.refreshLocalGatePolicy();
            }

            @Override
            public void commitQueuedTurn(@Nullable String instructionsOverride) {
                commitOrQueueTurn(instructionsOverride);
            }

            @Override
            public void flushPendingSendContents() {
                RealtimeRunner.this.flushPendingSendContents();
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
            public void recordActualUsage(@NonNull AgentUsage usage) {
                if (state.lastEstimatedInputTokens > 0 && usage.inputTokens() > 0) {
                    contextPort.recordActualUsage(state.lastEstimatedInputTokens, usage);
                }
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
                    @NonNull ToolSpec toolSpec,
                    @NonNull ToolCallRequest request,
                    @NonNull ToolPort.ExecutionContext context) {
                if (backgroundLoop == null) {
                    return false;
                }
                String bgTaskId = "bg_tool_" + request.callId();
                if (dualBrainCoordinator != null) {
                    dualBrainCoordinator.recordBackgroundToolState(
                            bgTaskId, context.sessionId(), toolSpec.name(),
                            SlowBrainTaskStatus.QUEUED, "排队执行后台工具");
                }
                backgroundLoop.submitTask(
                        bgTaskId,
                        context.sessionId(),
                        context.agentId(),
                        "Async tool: " + toolSpec.name(),
                        7,
                        () -> {
                            if (dualBrainCoordinator != null) {
                                dualBrainCoordinator.recordBackgroundToolState(
                                        bgTaskId, context.sessionId(), toolSpec.name(),
                                        SlowBrainTaskStatus.EXECUTING_TOOL, "正在执行 " + toolSpec.name());
                            }
                            CountDownLatch latch = new CountDownLatch(1);
                            AtomicReference<String> summaryRef = new AtomicReference<>("");
                            AtomicReference<Boolean> failedRef = new AtomicReference<>(Boolean.FALSE);
                            ToolPort.ExecutionContext bgContext = new ToolPort.ExecutionContext(
                                    context.traceId(),
                                    context.runId(),
                                    context.sessionId(),
                                    context.agentId(),
                                    context.activeModelRef(),
                                    context.policy(),
                                    context.privateTools(),
                                    context.modelCapabilities(),
                                    context.outputGuardrailIds(),
                                    () -> !runtimeStateView.running());
                            toolPort.executeSingle(request, bgContext, (ToolCallOutput toolOutput) -> {
                                ToolOutcome outcome = toolOutput.outcome();
                                if (outcome instanceof ToolOutcome.Respond r) {
                                    summaryRef.set(r.resultJson());
                                } else if (outcome instanceof ToolOutcome.Failure f) {
                                    failedRef.set(Boolean.TRUE);
                                    summaryRef.set("error:" + f.errorCode() + ":" + f.message());
                                } else if (outcome instanceof ToolOutcome.Silence s) {
                                    summaryRef.set(s.resultJson());
                                }
                                latch.countDown();
                            });
                            long waitMs = Math.max(65_000L, toolSpec.timeoutMs());
                            boolean finished = latch.await(waitMs, TimeUnit.MILLISECONDS);
                            if (!finished) {
                                failedRef.set(Boolean.TRUE);
                                summaryRef.set("error:TOOL_TIMEOUT:background tool timed out");
                            }
                            if (dualBrainCoordinator != null) {
                                dualBrainCoordinator.recordBackgroundToolState(
                                        bgTaskId, context.sessionId(), toolSpec.name(),
                                        Boolean.TRUE.equals(failedRef.get())
                                                ? SlowBrainTaskStatus.FAILED
                                                : SlowBrainTaskStatus.AWAITING_DELIVERY,
                                        summaryRef.get());
                            }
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
                if (dualBrainCoordinator == null || state.activePlugin == null || state.sessionId == null) {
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
                handleGoAway(g, timeLeftMs);
            }

            @Override
            public void sleepTransportWhilePaused(@NonNull String event, @Nullable String detail) {
                RealtimeRunner.this.sleepTransportWhilePaused(event, detail);
            }

            @Override
            public void reportTransportFault(@NonNull AgentError error, boolean recovered) {
                publishFault(
                        recovered ? AgentFaultPort.Severity.WARN : AgentFaultPort.Severity.ERROR,
                        error);
            }

            @Override
            public void scheduleReconnect(long g) {
                state.turnEngine.cancelAllWatchdogs();
                cancelGoAwayTimer();
                state.transportFsm.clearGoAwayDrain();
                state.transportFsm.onReconnectScheduled("gen=" + g);
                publishSnapshot();
                reconnectPolicy.scheduleReconnect(g, () -> {
                    if (state.logicalSession.isRunning()
                            && state.networkAvailable
                            && !state.transportFsm.isSuspendedOffline()) {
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

            @Override
            public boolean onTurnSettledIdle() {
                return RealtimeRunner.this.onTurnSettledIdleInternal();
            }

            @Override
            public long nowMs() {
                return clock.nowMs();
            }

            @Nullable
            @Override
            public Set<ModelCapability> resolveRealtimeCapabilities(
                    @NonNull String baseUrl,
                    @NonNull String modelId) {
                return modelGateway.resolveRealtimeCapabilities(baseUrl, modelId);
            }

            @Nullable
            @Override
            public PerceivedMediaFrame captureFreshVisualFrameForDelegation() {
                return RealtimeRunner.this.captureFreshVisualFrame(MAX_DELEGATION_VISUAL_AGE_MS);
            }

            @NonNull
            @Override
            public List<ToolSpec> collectDelegatableTools() {
                return state.activePlugin != null
                        ? contextBuilder.collectDelegatableToolSpecs(state.activePlugin)
                        : List.of();
            }

            @Override
            public void publishSnapshot() {
                RealtimeRunner.this.publishSnapshot();
            }
        };
    }

    /** 统一回合空闲收敛钩子：优先执行挂起的 GoAway 换轨，再尝试排空待播主动陪伴提醒或 System 2 洞见。 */
    private boolean onTurnSettledIdleInternal() {
        if (state.transportFsm.isGoAwayDrainPending()) {
            performGoAwayHandoff();
            return true;
        }
        drainPendingDeliveriesIfIdle();
        return false;
    }

    private void handleGoAway(long g, long timeLeftMs) {
        if (!reconnectPolicy.isCurrent(g)) {
            return;
        }
        if (state.logicalSession.isPaused()) {
            sleepTransportWhilePaused("pause_go_away_sleep", "timeLeftMs=" + timeLeftMs);
            return;
        }
        if (!state.logicalSession.isRunning()) {
            return;
        }
        if (state.turnEngine.isTurnInFlight() && timeLeftMs > GO_AWAY_IMMEDIATE_HANDOFF_THRESHOLD_MS) {
            state.transportFsm.armGoAwayDrain("timeLeftMs=" + timeLeftMs);
            long delayMs = Math.max(50L, timeLeftMs - GO_AWAY_IMMEDIATE_HANDOFF_THRESHOLD_MS);
            cancelGoAwayTimer();
            long timerGen = ++goAwayTimerGen;
            logger.i(TAG, "GoAway mid-turn drain armed delayMs=" + delayMs + " timeLeftMs=" + timeLeftMs);
            goAwayHandoffTimer = timerExecutor.schedule(() -> actorExecutor.execute(() -> {
                if (timerGen == goAwayTimerGen
                        && state.transportFsm.isGoAwayDrainPending()
                        && state.logicalSession.isRunning()) {
                    logger.i(TAG, "GoAway drain threshold reached -> performing handoff");
                    performGoAwayHandoff();
                }
            }), delayMs, TimeUnit.MILLISECONDS);
            return;
        }
        performGoAwayHandoff();
    }

    private void performGoAwayHandoff() {
        cancelGoAwayTimer();
        state.transportFsm.clearGoAwayDrain();
        if (!state.logicalSession.isRunning() || !state.networkAvailable) {
            return;
        }
        state.turnEngine.cancelAllWatchdogs();
        state.responseLedger.resetAll();
        state.toolBridge.clear();
        state.cancelAllDelegations();
        mediaPerception.onAssistantSpeakingChanged(false);
        connectTransport(state.activeModelOverride, true, true);
    }

    private void cancelGoAwayTimer() {
        goAwayTimerGen++;
        ScheduledFuture<?> timer = goAwayHandoffTimer;
        goAwayHandoffTimer = null;
        if (timer != null) {
            timer.cancel(false);
        }
    }

    private boolean applyCurrentPluginToLiveChannel() {
        if (state.activePlugin == null || state.activeEndpoint == null || state.channel == null) {
            return false;
        }
        Set<ModelCapability> caps = state.activeEndpoint.descriptor().capabilities();
        RealtimeBehaviorHook.TurnDetectionPreference tdPref = contextBuilder.resolveTurnDetectionPreference(
                state, state.activePlugin, caps);
        state.activeTurnDetection = tdPref;
        if (state.channel.supportsDynamicSessionUpdate()) {
            List<ToolSpec> visibleTools = contextBuilder.collectToolSpecs(state, state.activePlugin, state.activeEndpoint);
            AssembledPrompt assembled = contextBuilder.assemblePrompt(
                    state, state.activePlugin, state.activeEndpoint, visibleTools);
            String effectivePrompt = contextBuilder.appendModeDirective(
                    state, assembled.flatSystemPrompt(), state.activePlugin, caps);
            if (!state.channel.tryUpdateSession(tdPref, effectivePrompt, visibleTools)) {
                logger.i(TAG, "SwitchMode requires clean transport reconnect mode=" + state.mode
                        + " td=" + tdPref);
                connectTransport(state.activeModelOverride, true, false);
                return false;
            }
        } else if (state.channel.supportsLiveContextInjection()) {
            String modeDelta = state.activePlugin.realtimeBehavior().modeInstructionDirective(state.mode, caps);
            if (modeDelta != null && !modeDelta.isBlank()) {
                state.channel.appendInstructions(modeDelta.trim(), null);
            }
        }
        return true;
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
        String arbitrationKey = (itemId != null && !itemId.isBlank())
                ? itemId
                : "anon_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        state.ambientController.trackPendingServerItem(itemId);
        state.ambientController.cancelArbitration(arbitrationKey);

        if (ambientCoreArbiter == null) {
            deleteAmbientServerItemInternal(itemId);
            publishSnapshot();
            return;
        }
        String agentId = state.activePlugin.spec().descriptor().id();
        String personaName = contextBuilder.resolveDisplayName(state.activePlugin);
        ModelRequirement utilityReq = state.activePlugin.spec().modelSlots().get(ModelRole.UTILITY_FAST);
        AgentSubscription sub = ambientCoreArbiter.evaluate(
                transcript,
                agentId,
                personaName,
                utilityReq,
                decision -> actorExecutor.execute(() -> {
                    state.ambientController.removeArbitration(arbitrationKey);
                    if (!reconnectPolicy.isCurrent(expectedGen)
                            || !state.logicalSession.isRunning()
                            || !state.isTransportOpened()
                            || state.channel == null
                            || !state.isSilentAmbientObservation()
                            || state.turnEngine.isResponseActive()
                            || state.turnEngine.isExplicitHoldActive()) {
                        deleteAmbientServerItemInternal(itemId);
                        publishSnapshot();
                        return;
                    }
                    if (decision instanceof AmbientCoreArbiter.Decision.Promote promote) {
                        boolean awaitInFlightAutoResponse =
                                state.channel.protocolProfile().vadAutoResponsePolicy()
                                        == RealtimeProtocolProfile.VadAutoResponsePolicy.ALWAYS_AUTO
                                && state.ambientController.hasPendingServerAutoResponseFor(itemId);
                        state.ambientController.cancelAllArbitrations();
                        state.ambientController.removePendingServerItem(itemId);
                        purgePendingAmbientServerItems(itemId);
                        logger.i(TAG, "Ambient core promoted urgency=" + promote.urgency()
                                + " reason=" + promote.reason()
                                + (awaitInFlightAutoResponse ? " (adopting in-flight server auto-VAD response)" : ""));
                        // ProactivityEngine 已由 AmbientCoreArbiter.tryAcquire 原子记账，此处仅标记本轮已扣减避免重复计次
                        state.ambientController.markPromoted(true);
                        state.responseLedger.resetForNewTurn();
                        state.lastTurnUserText = transcript;
                        recordFinalizedTurn(AgentMessage.Role.USER, transcript);
                        state.turnEngine.onGenerating(
                                "ambient_core_promoted",
                                "reason=" + promote.reason() + ",urgency=" + promote.urgency(),
                                TurnActivityStage.THINKING_FAST);
                        state.turnEngine.armGenerationWatchdog(this::onGenerationWatchdogTimeout);
                        if (!awaitInFlightAutoResponse) {
                            sendCreateResponseWithCapabilityNegotiation(promote.responseDirective());
                        }
                        publishSnapshot();
                    } else if (decision instanceof AmbientCoreArbiter.Decision.Drop drop) {
                        deleteAmbientServerItemInternal(itemId);
                        logger.i(TAG, "Ambient speech silently dropped: reason=" + drop.reason()
                                + (itemId != null ? " itemId=" + itemId : ""));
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
                        publishSnapshot();
                    }
                }));
        if (sub != null) {
            state.ambientController.registerArbitration(arbitrationKey, sub);
            publishSnapshot();
        }
    }

    private void deleteAmbientServerItemInternal(@Nullable String itemId) {
        if (itemId == null || itemId.isBlank()) {
            return;
        }
        state.ambientController.removePendingServerItem(itemId);
        if (!state.isTransportOpened() || state.channel == null) {
            state.ambientController.markSuppressedLocally(itemId);
            return;
        }
        if (!state.supportsManualTurnControl()) {
            state.ambientController.markSuppressedLocally(itemId);
            return;
        }
        state.channel.deleteConversationItem(itemId);
    }

    private void purgePendingAmbientServerItems(@Nullable String keepItemId) {
        for (String id : state.ambientController.drainPendingItemsExcept(keepItemId)) {
            deleteAmbientServerItemInternal(id);
        }
    }

    private void attachAudioStreamInternal(@NonNull AudioInputStream stream, int targetRate) {
        boolean useGate = state.activePlugin != null
                && state.activePlugin.realtimeBehavior().shouldUseLocalSpeechGate(
                        stream.descriptor(), state.mode, state.turnEngine.isExplicitHoldActive());
        syncAudioPipelineGate();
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
                    long now = clock.nowMs();
                    boolean significantDelta = Math.abs(normalizedLevel - state.inputAudioLevel) >= 0.04f;
                    boolean intervalReady = (now - state.lastAudioLevelPublishMs) >= AUDIO_LEVEL_PUBLISH_INTERVAL_MS
                            || normalizedLevel == 0f;
                    if (significantDelta && intervalReady) {
                        state.inputAudioLevel = normalizedLevel;
                        state.lastAudioLevelPublishMs = now;
                        publishSnapshot();
                    }
                });
            }

            @Override
            public void onStreamError(@NonNull AgentError error) {
                actorExecutor.execute(() -> {
                    if (state.logicalSession.isRunning()) {
                        failSession(error);
                    }
                });
            }
        });
    }

    private void attachMediaSourceInternal(@NonNull MediaInputSource source) {
        state.ownedMediaSourceIds.add(source.descriptor().sourceId());
        mediaPerception.attachSource(source, this::onPerceivedMediaFrame);
    }

    private void onPerceivedMediaFrame(@NonNull PerceivedMediaFrame frame) {
        actorExecutor.execute(() -> {
            if (!state.logicalSession.isRunning()
                    || state.logicalSession.isPaused()
                    || !state.isTransportOpened()
                    || state.channel == null
                    || state.turnEngine.isExplicitHoldActive()) {
                return;
            }
            if (frame.modality() == MediaModality.IMAGE
                    || (frame.modality() == MediaModality.VIDEO && frame.mimeType().startsWith("image/"))) {
                if (state.activeEndpoint == null
                        || !state.activeEndpoint.descriptor().supports(ModelCapability.VISION_IMAGE)) {
                    return;
                }
                if (state.isAmbientCompanionMode()
                        || state.channel.protocolProfile().toolImageDeliveryPolicy()
                        != RealtimeProtocolProfile.ToolImageDeliveryPolicy.INLINE_ATTACH) {
                    // Single Source of Truth: continuous ambient visual perception is owned by
                    // ContinuousVisualObserver (MediaPerceptionHub.observerHook -> RollingSceneBuffer).
                    // Do NOT passively flood unsolicited background frames into the Realtime WebSocket
                    // during ambient observation or on input_image_buffer dialects, which pollutes
                    // context with stale frames and causes image-vs-reply mismatch on tool calls.
                    return;
                }
                AudioGateState gate = state.currentAudioGate();
                if (gate != AudioGateState.OPEN) {
                    return;
                }
                if (state.channel.requiresAudioPrimerBeforeImage() && state.audioBytesSinceLastCommit <= 0L) {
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
        syncAudioPipelineGate();
        AudioInputStream current = audioPipeline.currentStream();
        if (current == null || state.activePlugin == null) {
            return;
        }
        audioPipeline.setLocalGateEnabled(state.activePlugin.realtimeBehavior()
                .shouldUseLocalSpeechGate(current.descriptor(), state.mode, state.turnEngine.isExplicitHoldActive()));
    }

    private void syncAudioPipelineGate() {
        AudioGateState gate = state.currentAudioGate();
        audioPipeline.setUplinkGated(gate == AudioGateState.MUTED || gate == AudioGateState.GATED);
    }

    private void handleActivityStart(@NonNull SessionSignal.ActivityStart start) {
        if (state.logicalSession.isPaused()) {
            handleSetPaused(false);
        }
        state.pendingFollowupResponseOnOpen = false;
        drainController.reset();
        state.transportFsm.cancelDrainClose("activity_start");
        state.responseLedger.clearExpirationFence();
        state.responseLedger.clearLiveInterruptSuppression();
        state.responseLedger.clearLiveAmbientSuppression();
        boolean wasResponseActive = state.turnEngine.isResponseActive() || state.turnEngine.isDrainingPlayback();
        if (start.interruptIfSpeaking()) {
            interruptPlaybackAndModel();
        }
        purgePendingAmbientServerItems(null);

        state.resetTurnCountersAndLiveText();
        state.lastError = null;
        if (!start.interruptIfSpeaking() || !wasResponseActive) {
            state.responseLedger.clearLiveInterruptSuppression();
        }
        state.pendingCommitInstructions = null;
        long seq = state.turnEngine.beginExplicitHold(
                start.sourceId(),
                start.turnToken(),
                "channelOpened=" + state.isTransportOpened() + ",manualTurn=" + state.supportsManualTurnControl());

        if (state.isTransportOpened() && state.channel != null) {
            if (state.supportsManualTurnControl()) {
                // 所有支持显式轮次控制的模式（含 Server VAD / Semantic VAD）在按住起音时一律清空旧缓冲，
                // 彻底消除历史残留字节误导 commitOrQueueTurn 发送空 commitAudio 导致 0.00ms BAD_REQUEST。
                state.channel.clearAudio();
                state.audioBytesSinceLastCommit = 0L;
            } else {
                state.audioBytesSinceLastCommit = 0L;
                if (!state.muted) {
                    state.channel.muteInput(false);
                }
            }
        }
        audioPipeline.setPaused(state.turnEngine.isAudioFocusLost() || !state.networkAvailable);
        mediaPerception.onUserCaptureActiveChanged(true);
        refreshLocalGatePolicy();
        logger.i(TAG, "ActivityStart source=" + start.sourceId()
                + " seq=" + seq
                + (start.turnToken() != null ? " token=" + start.turnToken() : "")
                + " ownership=" + state.turnCommitOwnership()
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
                && !state.turnEngine.hasTurnReceivedResponse()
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
                || state.isAutoCloseSingleTurn()
                || (state.activePlugin != null
                        && state.activePlugin.realtimeBehavior().autoCloseAfterExplicitTurnReply(state.mode));
        logger.i(TAG, "ActivityEnd source=" + end.sourceId()
                + (end.turnToken() != null ? " token=" + end.turnToken() : "")
                + " ownership=" + state.turnCommitOwnership()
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
            state.pendingSendContents.addLast(
                    new RealtimeSessionState.PendingSendContent(content.sourceId(), content.text()));
            logger.i(TAG, "Queued SendContent until transport opens source=" + content.sourceId()
                    + " queuedCount=" + state.pendingSendContents.size());
            publishSnapshot();
            return;
        }
        dispatchSendContentNow(content.sourceId(), content.text(), true);
        publishSnapshot();
    }

    private void flushPendingSendContents() {
        if (!state.isTransportOpened() || state.channel == null || state.activePlugin == null
                || state.pendingSendContents.isEmpty()) {
            return;
        }
        interruptPlaybackAndModel();
        purgePendingAmbientServerItems(null);
        state.resetTurnCountersAndLiveText();
        String lastSourceId = null;
        while (!state.pendingSendContents.isEmpty()) {
            RealtimeSessionState.PendingSendContent item = state.pendingSendContents.pollFirst();
            if (item == null || item.text().isBlank()) {
                continue;
            }
            lastSourceId = item.sourceId();
            appendUserMessage(item.text());
            state.channel.sendText("user", item.text());
        }
        if (lastSourceId != null) {
            state.responseLedger.clearExpirationFence();
            state.responseLedger.clearLiveInterruptSuppression();
            state.responseLedger.clearLiveAmbientSuppression();
            if (state.supportsManualTurnControl()) {
                sendCreateResponseWithCapabilityNegotiation(null);
            }
            state.turnEngine.beginExplicitText(lastSourceId);
            state.turnEngine.armCommitWatchdog(this::onCommitWatchdogTimeout);
            logger.i(TAG, "Flushed queued SendContent items after open source=" + lastSourceId);
        }
    }

    private void handleDeliverSystem2Insight(@NonNull SessionSignal.DeliverSystem2Insight insight) {
        if (insight.summary().isBlank() || state.activePlugin == null) {
            return;
        }
        state.enqueueSystem2Insight(insight);
        drainPendingDeliveriesIfIdle();
    }

    private void handleDeliverProactiveCompanion(@NonNull SessionSignal.DeliverProactiveCompanion proactive) {
        if (proactive.composedMessage().isBlank() || state.activePlugin == null) {
            return;
        }
        state.enqueueProactiveCompanion(proactive);
        drainPendingDeliveriesIfIdle();
    }

    private void drainPendingDeliveriesIfIdle() {
        if ((state.pendingProactiveCompanions.isEmpty() && state.pendingSystem2Insights.isEmpty())
                || !state.logicalSession.isRunning()
                || state.logicalSession.isPaused()
                || !state.isTransportOpened()
                || state.channel == null
                || state.activePlugin == null
                || state.turnEngine.isTurnInFlight()
                || state.toolBridge.hasInFlightTools()
                || state.hasActiveDelegations()) {
            return;
        }
        SessionSignal.DeliverProactiveCompanion nextProactive = state.pendingProactiveCompanions.pollFirst();
        if (nextProactive != null) {
            deliverProactiveCompanion(nextProactive);
            return;
        }
        SessionSignal.DeliverSystem2Insight nextInsight = state.pendingSystem2Insights.pollFirst();
        if (nextInsight != null) {
            deliverSystem2Insight(nextInsight);
        }
    }

    private void deliverProactiveCompanion(@NonNull SessionSignal.DeliverProactiveCompanion next) {
        if (state.channel == null) {
            return;
        }
        purgePendingAmbientServerItems(null);
        state.resetTurnCountersAndLiveText();
        state.activeProactiveImageBytes = next.triggerImageBytes();
        state.activeProactiveImageMimeType = next.triggerImageMimeType();
        state.responseLedger.clearExpirationFence();
        state.responseLedger.clearLiveInterruptSuppression();
        state.responseLedger.clearLiveAmbientSuppression();
        logger.i(TAG, "Delivering proactive companion whisper eventId=" + next.eventId()
                + " domain=" + next.domain() + " urgency=" + next.urgency());
        if (state.channel.supportsLiveContextInjection()) {
            String commentary = "Speak this pre-composed proactive companion whisper verbatim in the EXACT same language "
                    + "(do NOT translate into another language) in ONE brief, calm sentence "
                    + "(<= 40 Chinese chars / <= 22 English words), with no extra elaboration: "
                    + next.composedMessage();
            state.channel.appendCommentary(commentary, null);
        } else {
            String directive = "Speak the following pre-composed proactive companion whisper verbatim in the EXACT same language "
                    + "(do NOT translate or switch language) in ONE brief, calm sentence "
                    + "(strictly <= 40 Chinese characters or <= 22 English words). "
                    + "Do NOT add extra advice, elaboration, or follow-up questions:\n" + next.composedMessage();
            sendCreateResponseWithCapabilityNegotiation(directive);
        }
        state.turnEngine.beginProactiveCompanionDelivery(next.eventId());
        state.turnEngine.armGenerationWatchdog(this::onGenerationWatchdogTimeout);
        publishSnapshot();
    }

    private void deliverSystem2Insight(@NonNull SessionSignal.DeliverSystem2Insight next) {
        if (state.channel == null) {
            return;
        }
        purgePendingAmbientServerItems(null);
        state.resetTurnCountersAndLiveText();
        state.responseLedger.clearExpirationFence();
        state.responseLedger.clearLiveInterruptSuppression();
        state.responseLedger.clearLiveAmbientSuppression();
        logger.i(TAG, "Delivering System 2 insight cleanly taskId=" + next.taskId() + " source=" + next.source());
        if (state.channel.supportsLiveContextInjection()) {
            String commentary = "Background update from " + next.source() + ": " + next.summary();
            state.channel.appendCommentary(commentary, null);
        } else {
            String directive = "Your background System 2 reasoning task (" + next.source()
                    + ") just completed. Concisely and naturally share this result with the user "
                    + "in your persona voice without reading raw metadata:\n" + next.summary();
            sendCreateResponseWithCapabilityNegotiation(directive);
        }
        state.turnEngine.beginSystem2InsightDelivery(next.taskId());
        state.turnEngine.armGenerationWatchdog(this::onGenerationWatchdogTimeout);
        if (dualBrainCoordinator != null) {
            dualBrainCoordinator.markInsightDelivered(next.taskId());
        }
        publishSnapshot();
    }

    private void dispatchSendContentNow(@NonNull String sourceId, @NonNull String text, boolean interruptCurrent) {
        if (state.channel == null) {
            return;
        }
        if (interruptCurrent) {
            interruptPlaybackAndModel();
        }
        purgePendingAmbientServerItems(null);
        state.resetTurnCountersAndLiveText();
        state.responseLedger.clearExpirationFence();
        state.responseLedger.clearLiveInterruptSuppression();
        state.responseLedger.clearLiveAmbientSuppression();
        appendUserMessage(text);
        logger.i(TAG, "SendContent source=" + sourceId);
        state.channel.sendText("user", text);
        if (state.supportsManualTurnControl()) {
            state.channel.createResponse(null);
        }
        state.turnEngine.beginExplicitText(sourceId);
        state.turnEngine.armCommitWatchdog(this::onCommitWatchdogTimeout);
    }

    private void appendUserMessage(@NonNull String text) {
        if (state.activePlugin == null) {
            return;
        }
        long now = clock.nowMs();
        state.lastTurnUserText = text;
        state.appendSessionMessage(new AgentMessage(
                "rtm_" + UUID.randomUUID().toString().substring(0, 8),
                AgentMessage.Role.USER,
                List.of(new ContentPart.Text(text)),
                AgentMessage.Status.COMPLETE,
                state.activePlugin.spec().descriptor().id(),
                null, AgentUsage.EMPTY, null, null, now, now));
    }

    private void commitOrQueueTurn(@Nullable String instructionsOverride) {
        if (state.isTransportOpened() && state.channel != null) {
            long minBytes = state.minCommitBytes();
            long buffered = state.audioBytesSinceLastCommit;
            TurnCommitOwnership ownership = state.turnCommitOwnership();
            logger.i(TAG, "commitOrQueueTurn ownership=" + ownership
                    + " bufferedBytes=" + buffered
                    + " minBytes=" + minBytes
                    + " turnBytes=" + state.turnAudioBytesSent
                    + " totalFrames=" + state.totalAudioFramesSent
                    + " turn=" + state.turnEngine.turnState()
                    + " commitState=" + state.turnEngine.uplinkCommitState()
                    + " serverSpeaking=" + state.turnEngine.isServerUserSpeaking());

            if (state.turnEngine.isResponseActive() || state.turnEngine.hasTurnReceivedResponse()) {
                state.turnEngine.clearUplinkCommitState();
                state.turnEngine.cancelExplicitHold("already_responding");
                return;
            }

            switch (ownership) {
                case CLIENT_MANUAL -> {
                    if (buffered >= minBytes) {
                        attachLatestVisualFrameIfFresh();
                        state.channel.commitAudio();
                        state.audioBytesSinceLastCommit = 0L;
                        state.turnEngine.markClientCommitSent();
                        sendCreateResponseWithCapabilityNegotiation(instructionsOverride);
                        state.turnEngine.endExplicitHoldToThinking("manual_commit_sent",
                                "bufferedBytes=" + buffered);
                        state.turnEngine.armCommitWatchdog(this::onCommitWatchdogTimeout);
                    } else if (state.turnEngine.isServerCommitted()) {
                        state.turnEngine.clearUplinkCommitState();
                        sendCreateResponseWithCapabilityNegotiation(instructionsOverride);
                        state.turnEngine.endExplicitHoldToThinking("server_committed_create_response", "");
                        state.turnEngine.armCommitWatchdog(this::onCommitWatchdogTimeout);
                    } else {
                        handleEmptyOrTooShortCommit(buffered, minBytes);
                    }
                }
                case SERVER_VAD_NO_AUTO_REPLY -> {
                    if (state.turnEngine.isServerCommitted()) {
                        // 服务端已提交输入音频缓冲但配置了 create_response=false -> 跳过 commitAudio，仅触发 createResponse
                        attachLatestVisualFrameIfFresh();
                        state.turnEngine.clearUplinkCommitState();
                        sendCreateResponseWithCapabilityNegotiation(instructionsOverride);
                        state.turnEngine.endExplicitHoldToThinking("server_vad_no_auto_reply_create_response", "");
                        state.turnEngine.armCommitWatchdog(this::onCommitWatchdogTimeout);
                    } else if (buffered >= minBytes) {
                        attachLatestVisualFrameIfFresh();
                        state.channel.commitAudio();
                        state.audioBytesSinceLastCommit = 0L;
                        state.turnEngine.markClientCommitSent();
                        sendCreateResponseWithCapabilityNegotiation(instructionsOverride);
                        state.turnEngine.endExplicitHoldToThinking("server_vad_no_auto_reply_commit_sent",
                                "bufferedBytes=" + buffered);
                        state.turnEngine.armCommitWatchdog(this::onCommitWatchdogTimeout);
                    } else {
                        handleEmptyOrTooShortCommit(buffered, minBytes);
                    }
                }
                case SERVER_VAD_AUTO_REPLY -> {
                    if (state.turnEngine.isServerCommitted()) {
                        // 服务端 VAD 已提交音频并将自动生成回复：严禁再发空 commitAudio 触发 0.00ms BAD_REQUEST
                        state.turnEngine.clearUplinkCommitState();
                        state.turnEngine.endExplicitHoldToThinking("server_vad_auto_reply_awaiting_response", "");
                        state.turnEngine.armCommitWatchdog(this::onCommitWatchdogTimeout);
                    } else if (buffered >= minBytes) {
                        attachLatestVisualFrameIfFresh();
                        state.channel.commitAudio();
                        state.audioBytesSinceLastCommit = 0L;
                        state.turnEngine.markClientCommitSent();
                        sendCreateResponseWithCapabilityNegotiation(instructionsOverride);
                        state.turnEngine.endExplicitHoldToThinking("server_vad_auto_reply_commit_sent",
                                "bufferedBytes=" + buffered);
                        state.turnEngine.armCommitWatchdog(this::onCommitWatchdogTimeout);
                    } else {
                        handleEmptyOrTooShortCommit(buffered, minBytes);
                    }
                }
                case NATIVE_FULL_DUPLEX -> {
                    long effectiveBytes = Math.max(state.turnAudioBytesSent, buffered);
                    if (effectiveBytes >= minBytes) {
                        state.responseLedger.clearLiveInterruptSuppression();
                        state.responseLedger.clearLiveAmbientSuppression();
                        attachLatestVisualFrameIfFresh();
                        sendTrailingSilenceForLiveEndpoint(state.channel, state.inputSampleRateHz);
                        state.audioBytesSinceLastCommit = 0L;
                        state.turnEngine.clearUplinkCommitState();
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
            }
        } else if (state.logicalSession.isRunning() && !state.transportFsm.isTransportOpened()) {
            state.pendingCommitInstructions = instructionsOverride;
            state.turnEngine.queuePreConnectCommit("pending_until_open");
        }
    }

    @Nullable
    private PerceivedMediaFrame captureFreshVisualFrame(long maxAgeMs) {
        PerceivedMediaFrame visual = mediaPerception.latest(MediaModality.IMAGE);
        if (visual == null) {
            PerceivedMediaFrame videoFrame = mediaPerception.latest(MediaModality.VIDEO);
            if (videoFrame != null && videoFrame.mimeType().startsWith("image/")) {
                visual = videoFrame;
            }
        }
        if (visual == null || visual.payload().length == 0) {
            return null;
        }
        long ts = visual.capturedAtMs();
        long ageMs = ts > 0L ? Math.max(0L, clock.nowMs() - ts) : -1L;
        if (ts > 0L && ageMs > maxAgeMs) {
            return null;
        }
        return visual;
    }

    private void attachLatestVisualFrameIfFresh() {
        if (state.channel == null
                || state.logicalSession.isPaused()
                || state.isAmbientCompanionMode()
                || state.channel.protocolProfile().toolImageDeliveryPolicy()
                != RealtimeProtocolProfile.ToolImageDeliveryPolicy.INLINE_ATTACH
                || state.activeEndpoint == null
                || !state.activeEndpoint.descriptor().supports(ModelCapability.VISION_IMAGE)) {
            return;
        }
        PerceivedMediaFrame visual = captureFreshVisualFrame(MAX_TURN_VISUAL_AGE_MS);
        if (visual == null) {
            return;
        }
        long ts = visual.capturedAtMs();
        long ageMs = ts > 0L ? Math.max(0L, clock.nowMs() - ts) : -1L;
        logger.i(TAG, "Attach turn visual bytes=" + visual.payload().length
                + " ageMs=" + ageMs + " mime=" + visual.mimeType());
        long now = clock.nowMs();
        state.turnEngine.updateMediaTransfer(new MediaTransferState(
                MediaTransferState.Phase.UPLOADING, visual.modality(), visual.sourceId(), visual.payload().length, now));
        publishSnapshot();
        state.channel.sendImage(visual.payload(), visual.mimeType());
        long attachedAt = clock.nowMs();
        state.turnEngine.updateMediaTransfer(new MediaTransferState(
                MediaTransferState.Phase.ATTACHED, visual.modality(), visual.sourceId(), visual.payload().length, attachedAt));
    }

    private void handleEmptyOrTooShortCommit(long actualBytes, long minBytes) {
        logger.w(TAG, "Skip empty/short turn commit (bytes=" + actualBytes + " < minBytes=" + minBytes + ")");
        state.turnEngine.cancelExplicitHold("commit_skipped_too_short");
        if (state.transportFsm.isDrainClosePending() || drainController.isAwaitingDrainClose()) {
            closeInternal(true);
            return;
        }
        state.turnEngine.onTurnSettled("commit_skipped_too_short", "bytes=" + actualBytes);
        onTurnSettledIdleInternal();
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
        state.turnEngine.clearUplinkCommitState();
        if (state.isTransportOpened() && state.channel != null && state.supportsManualTurnControl()) {
            state.channel.cancelResponse();
            state.responseLedger.armExpirationFence(clock.nowMs(), state.turnEngine.turnSeq());
        } else {
            state.responseLedger.clearActive();
        }
        if (state.transportFsm.isDrainClosePending() || drainController.isAwaitingDrainClose()) {
            closeInternal(true);
            return;
        }
        state.turnEngine.onTurnSettled("commit_watchdog_timeout", "");
        if (!onTurnSettledIdleInternal()) {
            publishSnapshot();
        }
    }

    private void onGenerationWatchdogTimeout() {
        if (state.toolBridge.hasInFlightTools() || state.hasActiveDelegations()) {
            logger.i(TAG, "Ignored generation watchdog while tools/delegations in flight tools="
                    + state.toolBridge.inFlightCount() + " delegations=" + state.activeDelegations.size());
            return;
        }
        if (state.isTransportOpened() && state.channel != null && state.supportsManualTurnControl()) {
            if (state.responseLedger.responseId() == null) {
                state.responseLedger.armExpirationFence(clock.nowMs(), state.turnEngine.turnSeq());
            } else {
                state.responseLedger.clearActive();
            }
            state.channel.cancelResponse();
        } else {
            state.responseLedger.clearActive();
        }
        mediaPerception.onAssistantSpeakingChanged(false);
        if (state.transportFsm.isDrainClosePending() || drainController.isAwaitingDrainClose()) {
            closeInternal(true);
            return;
        }
        state.turnEngine.onTurnSettled("generation_watchdog_timeout", "");
        if (!onTurnSettledIdleInternal()) {
            publishSnapshot();
        }
    }

    private void sendCreateResponseWithCapabilityNegotiation(@Nullable String instructionsOverride) {
        if (state.channel == null || !state.supportsManualTurnControl()) {
            return;
        }
        if (instructionsOverride == null || instructionsOverride.isBlank()) {
            state.channel.createResponse(null);
            return;
        }
        boolean supportsOverride =
                state.channel.protocolProfile().contextInjectionPolicy()
                        == RealtimeProtocolProfile.ContextInjectionPolicy.PER_TURN_OVERRIDE
                && state.activeEndpoint != null
                && state.activeEndpoint.descriptor().supports(ModelCapability.PER_TURN_INSTRUCTION_OVERRIDE);
        if (supportsOverride) {
            state.channel.createResponse(instructionsOverride);
        } else {
            state.channel.sendText("system", instructionsOverride);
            state.channel.createResponse(null);
        }
    }

    private void interruptPlaybackAndModel() {
        state.bumpTurnEpoch();
        drainController.cancelPlaybackPoll();
        state.turnEngine.cancelAllWatchdogs();
        int playedMs = 0;
        if (state.audioSink != null && state.audioSinkStarted) {
            playedMs = state.audioSink.playedDurationMs();
            state.audioSink.clearBuffer();
        }
        mediaPerception.onAssistantSpeakingChanged(false);
        if (state.sessionId != null) {
            toolPort.cancelPendingForSession(state.sessionId);
        }
        String activeItemId = state.responseLedger.itemId();
        int activeContentIdx = state.responseLedger.contentIndex();
        if (state.isTransportOpened() && state.channel != null) {
            if (state.toolBridge.hasInFlightTools()) {
                String cancelledJson = "{\"ok\":false,\"error\":{\"code\":\"CANCELLED_BY_USER\","
                        + "\"category\":\"PRECONDITION\",\"retryable\":false,"
                        + "\"message\":\"User interrupted tool execution\"}}";
                for (String pendingCallId : state.toolBridge.inFlightCallIds()) {
                    state.channel.sendToolOutput(pendingCallId, cancelledJson);
                }
            }
            if (state.turnEngine.isResponseActive()) {
                state.channel.cancelResponse();
                if (activeItemId != null) {
                    state.channel.truncateItem(activeItemId, activeContentIdx, playedMs);
                }
            }
        }
        state.responseLedger.clearActive();
        if (!state.supportsManualTurnControl()) {
            state.responseLedger.armLiveInterruptSuppression(
                    clock.nowMs(), ActiveResponseLedger.LIVE_INTERRUPT_SUPPRESS_WINDOW_MS);
        }
        state.toolBridge.clear();
        state.cancelActiveToolTraces(clock.nowMs());
    }

    private void recordFinalizedTurn(@NonNull AgentMessage.Role role, @NonNull String text) {
        if (state.activePlugin == null || state.sessionId == null) {
            return;
        }
        long now = clock.nowMs();
        String agentId = state.activePlugin.spec().descriptor().id();
        String modelLabel = state.activeEndpoint != null ? state.activeEndpoint.descriptor().displayName() : null;
        AgentMessage msg;
        if (role == AgentMessage.Role.USER) {
            msg = state.upsertTurnUserTranscript(text, agentId, modelLabel, now);
        } else {
            List<ContentPart> parts = new ArrayList<>(2);
            parts.add(new ContentPart.AudioTranscript(text, true));
            TurnEngine.TurnOrigin turnOrigin = state.turnEngine.origin();
            AgentMessage.MessageOrigin messageOrigin;
            if (turnOrigin == TurnEngine.TurnOrigin.PROACTIVE_COMPANION) {
                messageOrigin = AgentMessage.MessageOrigin.PROACTIVE_COMPANION;
                if (state.activeProactiveImageBytes != null && state.activeProactiveImageBytes.length > 0) {
                    String mime = state.activeProactiveImageMimeType != null
                            && !state.activeProactiveImageMimeType.isBlank()
                            ? state.activeProactiveImageMimeType
                            : "image/jpeg";
                    parts.add(new ContentPart.Image(state.activeProactiveImageBytes, mime, now));
                    state.activeProactiveImageBytes = null;
                    state.activeProactiveImageMimeType = null;
                }
            } else if (turnOrigin == TurnEngine.TurnOrigin.SYSTEM2_INSIGHT) {
                messageOrigin = AgentMessage.MessageOrigin.SYSTEM2_INSIGHT;
            } else {
                messageOrigin = AgentMessage.defaultOriginForRole(role);
            }
            msg = new AgentMessage(
                    "rtm_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10),
                    role,
                    parts,
                    AgentMessage.Status.COMPLETE,
                    agentId,
                    modelLabel,
                    AgentUsage.EMPTY,
                    null,
                    AgentMessage.FinishReason.STOP,
                    now,
                    now,
                    messageOrigin);
            state.appendSessionMessage(msg);
        }
        if (state.activePlugin.spec().memoryPolicy().recordEpisodes() && memoryService.isEnabled()) {
            memoryService.recordEpisode(new MemoryEpisode(
                    "ep_" + msg.id(), state.sessionId, agentId,
                    Modality.AUDIO, role.name().toLowerCase(), text, 0.6, false, now));
        }
    }

    private void failSession(@NonNull AgentError error) {
        logger.w(TAG, "Realtime session failed kind=" + error.kind() + " detail=" + error.detail());
        publishFault(AgentFaultPort.Severity.ERROR, error);
        reconnectPolicy.cancelAll();
        cancelGoAwayTimer();
        state.transportFsm.clearGoAwayDrain();
        drainController.reset();
        state.turnEngine.cancelAllWatchdogs();
        closeChannelOnly();
        audioPipeline.detach();
        detachOwnedMediaSources();
        if (toolEventSub != null) {
            toolEventSub.cancel();
            toolEventSub = null;
        }
        if (state.audioSink != null && state.audioSinkStarted) {
            state.audioSink.stop();
        }
        state.audioSinkStarted = false;
        if (proactivityEngine != null) {
            proactivityEngine.setPaused(false);
        }
        String failedSessionId = state.sessionId;
        state.lastError = error;
        state.transportFsm.onDisconnected("session_failed", "kind=" + error.kind());
        state.turnEngine.onTurnSettled("session_failed", "kind=" + error.kind());
        state.logicalSession.onStandby("session_failed", "kind=" + error.kind());
        if (failedSessionId != null) {
            cleanupSessionResources(failedSessionId);
            keepAlivePort.release(failedSessionId);
            callback.onSessionFailed(failedSessionId, error);
        }
        publishSnapshot();
    }

    private void closeChannelOnly() {
        reconnectPolicy.nextGeneration();
        state.pendingFollowupResponseOnOpen = false;
        state.audioBytesSinceLastCommit = 0L;
        state.turnEngine.clearUplinkCommitState();
        state.responseLedger.resetAll();
        state.toolBridge.clear();
        state.cancelAllDelegations();
        ModelGatewayPort.RealtimeChannel ch = state.channel;
        state.channel = null;
        if (ch != null) {
            ch.close();
        }
    }

    private void closeInternal(boolean emitSnapshot) {
        reconnectPolicy.cancelAll();
        cancelGoAwayTimer();
        drainController.reset();
        state.turnEngine.cancelAllWatchdogs();
        closeChannelOnly();
        audioPipeline.detach();
        detachOwnedMediaSources();
        if (toolEventSub != null) {
            toolEventSub.cancel();
            toolEventSub = null;
        }
        if (state.audioSink != null && state.audioSinkStarted) {
            state.audioSink.stop();
        }
        state.audioSinkStarted = false;
        if (proactivityEngine != null) {
            proactivityEngine.setPaused(false);
        }
        String closingId = state.sessionId;
        String closingAgentId = state.activePlugin != null ? state.activePlugin.spec().descriptor().id() : null;
        int startIdx = Math.min(state.seedContextCount, state.sessionMessages.size());
        List<AgentMessage> finalized = startIdx < state.sessionMessages.size()
                ? List.copyOf(state.sessionMessages.subList(startIdx, state.sessionMessages.size()))
                : List.of();
        if (closingId != null) {
            cleanupSessionResources(closingId);
            state.transportFsm.onDisconnected("close_internal", "sessionId=" + closingId);
            state.logicalSession.onStandby("close_internal", "sessionId=" + closingId);
            keepAlivePort.release(closingId);
        }
        if (closingAgentId != null && !finalized.isEmpty()) {
            callback.onFinalizedTurns(closingAgentId, finalized);
        }
        state.resetAll();
        refreshRuntimeStateView();
        if (emitSnapshot) {
            callback.onRealtimeSnapshot(null);
        }
    }

    private void detachOwnedMediaSources() {
        mediaPerception.onAssistantSpeakingChanged(false);
        mediaPerception.onUserCaptureActiveChanged(false);
        if (!state.ownedMediaSourceIds.isEmpty()) {
            List<String> owned = List.copyOf(state.ownedMediaSourceIds);
            state.ownedMediaSourceIds.clear();
            mediaPerception.detachSources(owned);
        }
    }

    private void cleanupSessionResources(@NonNull String sessionId) {
        toolPort.cancelPendingForSession(sessionId);
        toolPort.clearSessionPolicies(sessionId);
        contextPort.clearSession(sessionId);
        if (skillPort != null) {
            skillPort.clearSession(sessionId);
        }
    }

    private void publishFault(@NonNull AgentFaultPort.Severity severity, @NonNull AgentError error) {
        String traceId = state.traceId != null ? state.traceId : tracer.newTraceId();
        String agentId = state.activePlugin != null ? state.activePlugin.spec().descriptor().id() : null;
        String msg = error.detail() != null ? error.detail() : error.kind().name();
        if (eventBus != null) {
            AgentFaultEvent faultEvent = new AgentFaultEvent(
                    severity,
                    AgentFaultPort.Domain.REALTIME,
                    error.code(),
                    TAG,
                    msg,
                    error.retryable(),
                    null);
            eventBus.publish(new EventEnvelope<>(
                    UUID.randomUUID().toString(),
                    traceId,
                    TopicId.STREAM,
                    state.sessionId,
                    agentId,
                    clock.nowMs(),
                    faultEvent));
            return;
        }
        if (faultPort != null) {
            faultPort.report(
                    severity,
                    AgentFaultPort.Domain.REALTIME,
                    error.code(),
                    TAG,
                    msg,
                    error.retryable(),
                    traceId,
                    state.sessionId,
                    null);
        }
    }

    private void refreshRuntimeStateView() {
        syncAudioPipelineGate();
        this.runtimeStateView = state.toRuntimeStateView();
    }

    private void publishSnapshot() {
        refreshRuntimeStateView();
        callback.onRealtimeSnapshot(state.toSnapshot(mediaPerception.snapshot(), toolPort, clock.nowMs()));
    }
}
