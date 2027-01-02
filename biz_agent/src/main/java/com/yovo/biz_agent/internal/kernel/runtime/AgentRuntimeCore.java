package com.yovo.biz_agent.internal.kernel.runtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AcpApi;
import com.yovo.biz_agent.api.AgentCatalogApi;
import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.ConversationApi;
import com.yovo.biz_agent.api.ExtensionApi;
import com.yovo.biz_agent.api.GovernanceApi;
import com.yovo.biz_agent.api.MemoryApi;
import com.yovo.biz_agent.api.ModelPoolPort;
import com.yovo.biz_agent.api.ModelRoutingApi;
import com.yovo.biz_agent.api.RealtimeChannelApi;
import com.yovo.biz_agent.api.RealtimeSessionRequest;
import com.yovo.biz_agent.api.RunApi;
import com.yovo.biz_agent.api.RuntimeObserver;
import com.yovo.biz_agent.api.SessionSignal;
import com.yovo.biz_agent.api.SkillApi;
import com.yovo.biz_agent.api.WakeupApi;
import com.yovo.biz_agent.api.WorkflowApi;
import com.yovo.biz_agent.internal.kernel.acp.InProcessAcpGateway;
import com.yovo.biz_agent.internal.kernel.background.BackgroundLoopRunner;
import com.yovo.biz_agent.internal.kernel.cognition.DualBrainCoordinator;
import com.yovo.biz_agent.internal.kernel.cognition.WorkingBeliefState;
import com.yovo.biz_agent.internal.kernel.context.CalibratedTokenMeter;
import com.yovo.biz_agent.internal.kernel.context.CompactionCheckpointStore;
import com.yovo.biz_agent.internal.kernel.context.ContextAssembler;
import com.yovo.biz_agent.internal.kernel.context.ConversationCompactor;
import com.yovo.biz_agent.internal.kernel.context.ToolResultCleaner;
import com.yovo.biz_agent.internal.kernel.core.FileRunCheckpointStore;
import com.yovo.biz_agent.internal.kernel.core.GuardrailEvaluator;
import com.yovo.biz_agent.internal.kernel.core.ReasonerEscalator;
import com.yovo.biz_agent.internal.kernel.core.ReasoningLoop;
import com.yovo.biz_agent.internal.kernel.core.RunCheckpointStore;
import com.yovo.biz_agent.internal.kernel.core.RunCoordinator;
import com.yovo.biz_agent.internal.kernel.core.SubAgentRunner;
import com.yovo.biz_agent.internal.kernel.memory.DefaultMemoryService;
import com.yovo.biz_agent.internal.kernel.memory.MemoryTools;
import com.yovo.biz_agent.internal.kernel.memory.SleepTimeConsolidator;
import com.yovo.biz_agent.internal.kernel.model.ModelRouter;
import com.yovo.biz_agent.internal.kernel.perception.AsyncVlmVisualStrategy;
import com.yovo.biz_agent.internal.kernel.perception.ContinuousVisualObserver;
import com.yovo.biz_agent.internal.kernel.perception.FrameChangeGate;
import com.yovo.biz_agent.internal.kernel.perception.MediaPerceptionHub;
import com.yovo.biz_agent.internal.kernel.perception.RollingSceneBuffer;
import com.yovo.biz_agent.internal.kernel.policy.DefaultPolicyEngine;
import com.yovo.biz_agent.internal.kernel.realtime.RealtimeRunner;
import com.yovo.biz_agent.internal.kernel.realtime.RealtimeRuntimeStateView;
import com.yovo.biz_agent.internal.kernel.security.GuardrailChain;
import com.yovo.biz_agent.internal.kernel.security.SecretRedactor;
import com.yovo.biz_agent.internal.kernel.skill.DynamicSkillSource;
import com.yovo.biz_agent.internal.kernel.skill.SkillActivationTools;
import com.yovo.biz_agent.internal.kernel.skill.SkillEngineImpl;
import com.yovo.biz_agent.internal.kernel.telemetry.AgentTracer;
import com.yovo.biz_agent.internal.kernel.tool.FileArtifactSpillStore;
import com.yovo.biz_agent.internal.kernel.tool.HitlPolicyEngine;
import com.yovo.biz_agent.internal.kernel.tool.InMemoryArtifactSpillStore;
import com.yovo.biz_agent.internal.kernel.tool.ToolBatchScheduler;
import com.yovo.biz_agent.internal.kernel.tool.ToolCircuitBreaker;
import com.yovo.biz_agent.internal.kernel.tool.ToolEngineImpl;
import com.yovo.biz_agent.internal.kernel.tool.ToolNamespaceResolver;
import com.yovo.biz_agent.internal.kernel.tool.ToolRateLimiter;
import com.yovo.biz_agent.internal.kernel.wakeup.MultimodalProactivityArbiter;
import com.yovo.biz_agent.internal.kernel.wakeup.ProactiveInterventionComposer;
import com.yovo.biz_agent.internal.kernel.wakeup.ProactivityEngine;
import com.yovo.biz_agent.internal.kernel.wakeup.WakeupEngine;
import com.yovo.biz_agent.internal.kernel.workflow.DurableWorkflowCheckpointStore;
import com.yovo.biz_agent.internal.kernel.workflow.SuperstepWorkflowEngine;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentEventBus;
import com.yovo.biz_agent.internal.port.AgentFaultPort;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.AgentRegistry;
import com.yovo.biz_agent.internal.port.ArtifactSpillPort;
import com.yovo.biz_agent.internal.port.KeepAlivePort;
import com.yovo.biz_agent.internal.port.MemoryService;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.internal.port.PolicyPort;
import com.yovo.biz_agent.internal.port.ResourceRegistry;
import com.yovo.biz_agent.internal.port.SessionStore;
import com.yovo.biz_agent.internal.port.TokenCounterPort;
import com.yovo.biz_agent.internal.port.ToolPort;
import com.yovo.biz_agent.internal.port.ToolRegistry;
import com.yovo.biz_agent.model.agent.AgentArchetype;
import com.yovo.biz_agent.model.agent.AgentDescriptor;
import com.yovo.biz_agent.model.agent.HostPersonaOverride;
import com.yovo.biz_agent.model.agent.Modality;
import com.yovo.biz_agent.model.background.BackgroundTask;
import com.yovo.biz_agent.model.background.RoutineSpec;
import com.yovo.biz_agent.model.context.PromptBlock;
import com.yovo.biz_agent.model.context.PromptZone;
import com.yovo.biz_agent.model.media.MediaFrame;
import com.yovo.biz_agent.model.media.MediaModality;
import com.yovo.biz_agent.model.media.MediaPerceptionSnapshot;
import com.yovo.biz_agent.model.media.PerceivedMediaFrame;
import com.yovo.biz_agent.model.memory.CoreMemoryBlock;
import com.yovo.biz_agent.model.memory.MemoryBackendMode;
import com.yovo.biz_agent.model.memory.MemoryEpisode;
import com.yovo.biz_agent.model.memory.MemoryHit;
import com.yovo.biz_agent.model.memory.MemoryQuery;
import com.yovo.biz_agent.model.model.ModelCandidate;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelCapabilitySlot;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ModelRequirement;
import com.yovo.biz_agent.model.model.ModelResolution;
import com.yovo.biz_agent.model.model.ModelRole;
import com.yovo.biz_agent.model.model.ModelTier;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.perception.SceneObservation;
import com.yovo.biz_agent.model.policy.PolicyAuditRecord;
import com.yovo.biz_agent.model.policy.PolicyVerdict;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentRuntimeSnapshot;
import com.yovo.biz_agent.model.session.AgentSessionSnapshot;
import com.yovo.biz_agent.model.session.AgentTurnPolicy;
import com.yovo.biz_agent.model.session.AgentTurnState;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.AudioGateState;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.session.ExecutionChannel;
import com.yovo.biz_agent.model.session.HandoffOptions;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;
import com.yovo.biz_agent.model.session.SessionPhase;
import com.yovo.biz_agent.model.session.TransportState;
import com.yovo.biz_agent.model.skill.SkillSourcePriority;
import com.yovo.biz_agent.model.telemetry.AgentSpan;
import com.yovo.biz_agent.model.telemetry.EventEnvelope;
import com.yovo.biz_agent.model.telemetry.TopicId;
import com.yovo.biz_agent.model.tool.ApprovalDecisionKind;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.tool.SkillDescriptor;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.model.wakeup.CompanionPreferences;
import com.yovo.biz_agent.model.wakeup.EndpointCapabilities;
import com.yovo.biz_agent.model.wakeup.EndpointTrigger;
import com.yovo.biz_agent.model.wakeup.ProactiveDeliveryChannel;
import com.yovo.biz_agent.model.wakeup.ProactiveDeliveryEvent;
import com.yovo.biz_agent.model.wakeup.ProactivityPolicy;
import com.yovo.biz_agent.model.wakeup.WakeupPolicy;
import com.yovo.biz_agent.model.wakeup.WakeupStandbyStatus;
import com.yovo.biz_agent.model.workflow.WorkflowCommand;
import com.yovo.biz_agent.model.workflow.WorkflowStateSnapshot;
import com.yovo.biz_agent.spi.AgentCapabilities;
import com.yovo.biz_agent.spi.AgentPlugin;
import com.yovo.biz_agent.spi.AmbientPolicySpi;
import com.yovo.biz_agent.spi.Guardrail;
import com.yovo.biz_agent.spi.ResourceProvider;
import com.yovo.biz_agent.spi.ToolExecutor;
import com.yovo.biz_agent.spi.VisualUnderstandingStrategy;
import com.yovo.biz_agent.spi.WakeupDetector;
import com.yovo.biz_agent.spi.WorkflowDefinition;

import java.io.File;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * 统一多 Agent 运行时核心引擎（藏于 {@code internal/kernel/runtime}），
 * 所有文本对话 100% 路由经由 {@link RunCoordinator} + {@link SessionLaneQueue} + {@link ReasoningLoop}；
 * 所有工具经由 {@link ToolEngineImpl}；所有技能经由 {@link SkillEngineImpl}；
 * 所有工作流经由 {@link SuperstepWorkflowEngine}；通过 11 个窄职责 ISP 句柄对外投影。
 */
public final class AgentRuntimeCore {

    private static final String TAG = "AgentRuntimeCore";
    private static final String DEFAULT_EXTENSION_OWNER = "host.extension";
    private static final String BUILTIN_MEMORY_OWNER = "builtin.memory";
    private static final String MEMORY_CONSOLIDATION_ROUTINE_ID = "routine.memory_consolidation";
    private static final long FAST_UTILITY_TIMEOUT_MS = 20_000L;

    private static final ModelRequirement FAST_UTILITY_REQUIREMENT = new ModelRequirement(
            ModelCapabilitySlot.DEFAULT_FAST_UTILITY,
            Set.of(ModelCapability.TEXT_STREAM),
            Set.of(ModelCapability.JSON_SCHEMA),
            ModelTier.FAST,
            0);

    private final AgentRegistry agentRegistry;
    private final ToolRegistry toolRegistry;
    private final ResourceRegistry resourceRegistry;
    private final ModelPoolPort modelPool;
    private final ModelRouter modelRouter;
    private final MemoryService memoryService;
    private final GuardrailChain guardrailChain;
    private final DefaultPolicyEngine policyEngine;
    private final ToolEngineImpl toolEngine;
    private final SkillEngineImpl skillEngine;
    private final SuperstepWorkflowEngine superstepWorkflowEngine;
    private final RunCoordinator runCoordinator;
    private final RuntimeApprovalRouter approvalRouter;
    private final RuntimeConversationService conversationService;
    private final WorkflowRuntimeBridge workflowBridge;
    private final InProcessAcpGateway acpGateway;
    @Nullable
    private final SleepTimeConsolidator sleepTimeConsolidator;
    private final AgentEventBus eventBus;
    private final AgentTracer tracer;
    private final AgentClock clock;
    private final AgentLogger logger;
    private final Executor actorExecutor;
    private final Executor proactiveComposerExecutor;
    private final Executor callbackExecutor;
    private final ChannelArbiter channelArbiter = new ChannelArbiter();

    private final RealtimeRunner realtimeRunner;
    private final ProactivityEngine proactivityEngine;
    private final MultimodalProactivityArbiter multimodalProactivityArbiter;
    private final ProactiveInterventionComposer proactiveInterventionComposer;
    private final WakeupEngine wakeupEngine;
    private final BackgroundLoopRunner backgroundLoop;
    private final WorkingBeliefState workingBeliefState;
    private final DualBrainCoordinator dualBrainCoordinator;
    private final MediaPerceptionHub mediaPerceptionHub;
    private final AgentSubscription perceptionHubResourceSub;
    private final RollingSceneBuffer rollingSceneBuffer;
    private final ContinuousVisualObserver continuousVisualObserver;

    private final Map<String, DynamicSkillSource> dynamicSkillSources = new ConcurrentHashMap<>();
    private final Map<String, Set<String>> dynamicSkillNamesByOwner = new ConcurrentHashMap<>();
    private final CopyOnWriteArrayList<RuntimeObserver> observers = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<WakeupApi.WakeupListener> wakeupListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<Consumer<ProactiveDeliveryEvent>> proactiveDeliveryListeners =
            new CopyOnWriteArrayList<>();

    private volatile boolean globalEnabled = true;
    private volatile boolean networkAvailable = true;
    private volatile AgentRuntimeSnapshot currentSnapshot;

    // 仅 actorExecutor 单线程访问
    @Nullable
    private AgentSessionSnapshot realtimeSnapshot;
    @Nullable
    private String suspendedRealtimeAgentId;
    private long revision;

    // 12 个窄职责 ISP 对外投影句柄
    private final AgentCatalogApi agentCatalogApi;
    private final RealtimeChannelApi realtimeApi;
    private final WorkflowApi workflowApi;
    private final ModelRoutingApi modelRoutingApi;
    private final ExtensionApi extensionApi;
    private final GovernanceApi governanceApi;
    private final MemoryApi memoryApi;
    private final WakeupApi wakeupApi;
    private final SkillApi skillApi;
    private final RunApi runApi;

    public AgentRuntimeCore(
            @NonNull AgentRegistry agentRegistry,
            @NonNull ToolRegistry toolRegistry,
            @NonNull ResourceRegistry resourceRegistry,
            @NonNull ModelPoolPort modelPool,
            @NonNull ModelRouter modelRouter,
            @NonNull ModelGatewayPort modelGateway,
            @NonNull SessionStore sessionStore,
            @NonNull MemoryService memoryService,
            @NonNull GuardrailChain guardrailChain,
            @NonNull KeepAlivePort keepAlivePort,
            @NonNull AgentEventBus eventBus,
            @NonNull AgentTracer tracer,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @NonNull PlatformExecutors executors,
            @NonNull Executor callbackExecutor,
            @NonNull HostPersonaOverride hostPersona,
            @NonNull AmbientPolicySpi ambientPolicy,
            @Nullable File storageRootDir,
            @Nullable TokenCounterPort tokenCounterPort) {
        this(agentRegistry, toolRegistry, resourceRegistry, modelPool, modelRouter, modelGateway,
                sessionStore, memoryService, guardrailChain, keepAlivePort, eventBus, tracer, clock,
                logger, executors, callbackExecutor, hostPersona, ambientPolicy, storageRootDir,
                tokenCounterPort, AgentFaultPort.NO_OP);
    }

    public AgentRuntimeCore(
            @NonNull AgentRegistry agentRegistry,
            @NonNull ToolRegistry toolRegistry,
            @NonNull ResourceRegistry resourceRegistry,
            @NonNull ModelPoolPort modelPool,
            @NonNull ModelRouter modelRouter,
            @NonNull ModelGatewayPort modelGateway,
            @NonNull SessionStore sessionStore,
            @NonNull MemoryService memoryService,
            @NonNull GuardrailChain guardrailChain,
            @NonNull KeepAlivePort keepAlivePort,
            @NonNull AgentEventBus eventBus,
            @NonNull AgentTracer tracer,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @NonNull PlatformExecutors executors,
            @NonNull Executor callbackExecutor,
            @NonNull HostPersonaOverride hostPersona,
            @NonNull AmbientPolicySpi ambientPolicy,
            @Nullable File storageRootDir,
            @Nullable TokenCounterPort tokenCounterPort,
            @Nullable AgentFaultPort faultPort) {
        AgentFaultPort effectiveFaultPort = faultPort != null ? faultPort : AgentFaultPort.NO_OP;
        this.agentRegistry = Objects.requireNonNull(agentRegistry, "agentRegistry");
        this.toolRegistry = Objects.requireNonNull(toolRegistry, "toolRegistry");
        this.resourceRegistry = Objects.requireNonNull(resourceRegistry, "resourceRegistry");
        this.modelPool = Objects.requireNonNull(modelPool, "modelPool");
        this.modelRouter = Objects.requireNonNull(modelRouter, "modelRouter");
        Objects.requireNonNull(modelGateway, "modelGateway");
        Objects.requireNonNull(sessionStore, "sessionStore");
        this.memoryService = Objects.requireNonNull(memoryService, "memoryService");
        this.guardrailChain = Objects.requireNonNull(guardrailChain, "guardrailChain");
        this.eventBus = Objects.requireNonNull(eventBus, "eventBus");
        this.tracer = Objects.requireNonNull(tracer, "tracer");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = Objects.requireNonNull(logger, "logger");
        Objects.requireNonNull(executors, "executors");
        this.actorExecutor = executors.actorExecutor();
        this.proactiveComposerExecutor = executors.orchestrationExecutor();
        this.callbackExecutor = Objects.requireNonNull(callbackExecutor, "callbackExecutor");
        Objects.requireNonNull(hostPersona, "hostPersona");
        Objects.requireNonNull(ambientPolicy, "ambientPolicy");

        // 统一一等策略治理引擎（零旁路绑定实时 globalEnabled / networkAvailable 与 HITL 风险底线）
        HitlPolicyEngine hitlPolicyEngine = new HitlPolicyEngine(clock, executors.timerExecutor());
        this.policyEngine = new DefaultPolicyEngine(
                guardrailChain,
                hitlPolicyEngine,
                () -> globalEnabled,
                () -> networkAvailable,
                eventBus,
                clock,
                logger);

        // Engine 05: 统一 Tool Engine 治理中枢
        ArtifactSpillPort spillPort = storageRootDir != null
                ? new FileArtifactSpillStore(new File(storageRootDir, "artifacts"), logger)
                : new InMemoryArtifactSpillStore();
        this.toolEngine = new ToolEngineImpl(
                toolRegistry,
                new ToolNamespaceResolver(),
                new ToolCircuitBreaker(clock),
                new ToolRateLimiter(clock),
                hitlPolicyEngine,
                new ToolBatchScheduler(executors.toolExecutor()),
                this.policyEngine,
                spillPort,
                eventBus,
                clock,
                logger,
                executors.toolExecutor(),
                executors.timerExecutor(),
                ToolEngineImpl.Config.defaults());
        this.toolEngine.setApprovalListener(new ToolEngineImpl.ApprovalListener() {
            @Override
            public void onApprovalRequested(@NonNull PendingApproval approval) {
                actorExecutor.execute(() -> {
                    publishEvent(TopicId.TOOL, approval.sessionId(), approval.agentId(), approval);
                    publishRuntimeSnapshot();
                });
            }

            @Override
            public void onApprovalResolved(@NonNull String ticketId, @Nullable ApprovalDecisionKind decision) {
                actorExecutor.execute(() -> {
                    if (AgentRuntimeCore.this.realtimeRunner != null) {
                        AgentRuntimeCore.this.realtimeRunner.onApprovalResolved(ticketId);
                    }
                    publishRuntimeSnapshot();
                });
            }
        });

        // Engine 04: Skill Engine（三阶渐进式披露 + 动态工具依赖联动 + 结构化目录变更事件）
        this.skillEngine = new SkillEngineImpl(clock, logger, eventBus, 0);
        this.toolEngine.registerSourceTools(
                SkillActivationTools.OWNER_ID,
                ToolOrigin.BUILTIN_CORE,
                SkillActivationTools.createAll(this.skillEngine));
        Runnable syncSkillTools = () -> {
            Set<String> availableNames = new LinkedHashSet<>();
            for (ToolSpec spec : toolRegistry.listAllSpecs()) {
                availableNames.add(spec.name());
            }
            skillEngine.onAvailableToolsChanged(availableNames);
        };
        this.toolEngine.onToolCatalogChanged(syncSkillTools);
        syncSkillTools.run();

        // Engine 03: 异步防抖 L0 WorkingBeliefState + Sleep-Time 巩固器
        this.workingBeliefState = storageRootDir != null
                ? new WorkingBeliefState(
                        clock,
                        new File(storageRootDir, "working_belief.json"),
                        logger,
                        executors.backgroundExecutor(),
                        executors.timerExecutor())
                : new WorkingBeliefState(clock);
        if (memoryService instanceof DefaultMemoryService defaultMem) {
            SleepTimeConsolidator.ConsolidationLlmInvoker consolidationLlm =
                    buildConsolidationLlmInvoker(modelRouter, modelGateway, clock);
            this.sleepTimeConsolidator = new SleepTimeConsolidator(
                    defaultMem.underlyingStore(),
                    defaultMem.conflictResolver(),
                    defaultMem.embeddingWorker(),
                    consolidationLlm,
                    clock,
                    logger,
                    executors.timerExecutor(),
                    executors.backgroundExecutor(),
                    180_000L,
                    10,
                    50);
            defaultMem.attachConsolidator(this.sleepTimeConsolidator);
        } else {
            this.sleepTimeConsolidator = null;
        }

        this.proactivityEngine = new ProactivityEngine(clock);
        this.rollingSceneBuffer = new RollingSceneBuffer(clock);
        this.multimodalProactivityArbiter = new MultimodalProactivityArbiter(this.proactivityEngine, clock);
        this.multimodalProactivityArbiter.setPreferences(CompanionPreferences.DEFAULT);
        this.proactiveInterventionComposer = new ProactiveInterventionComposer(
                modelRouter, modelGateway, memoryService, hostPersona, clock, logger);
        AsyncVlmVisualStrategy defaultVisualStrategy = new AsyncVlmVisualStrategy(
                modelRouter, modelGateway, clock, logger);
        this.continuousVisualObserver = new ContinuousVisualObserver(
                new FrameChangeGate(),
                this.rollingSceneBuffer,
                defaultVisualStrategy,
                clock,
                logger,
                executors.backgroundExecutor(),
                () -> globalEnabled && networkAvailable,
                this::isRealtimeVisionUplinkActive,
                this::onVisualSceneObserved,
                this::recordHighValueSceneEpisode);

        this.mediaPerceptionHub = new MediaPerceptionHub(clock);
        this.perceptionHubResourceSub = this.resourceRegistry.register(this.mediaPerceptionHub);
        this.mediaPerceptionHub.setObserverHook(frame -> {
            String note = frame.modality().name().toLowerCase(Locale.ROOT) + " perceived from " + frame.sourceId();
            if (frame.textSummary() != null && !frame.textSummary().isBlank()) {
                note = note + ": " + frame.textSummary();
            }
            workingBeliefState.recordPerceptionNote(note);
            continuousVisualObserver.onFrame(frame);
        });

        // Engine 02: Context Engine（统一 SkillPort，接入真实 COMPACTOR LLM 摘要器、RollingSceneBuffer 与 ArtifactSpillPort）
        CompactionCheckpointStore compactionStore = storageRootDir != null
                ? CompactionCheckpointStore.fileBacked(storageRootDir, logger)
                : CompactionCheckpointStore.inMemory();
        CalibratedTokenMeter tokenMeter = new CalibratedTokenMeter(tokenCounterPort);
        ConversationCompactor.LlmSummaryInvoker compactorInvoker = ConversationCompactor.gatewayInvoker(
                modelGateway,
                () -> resolveFastUtilityEndpoint(modelRouter),
                FAST_UTILITY_TIMEOUT_MS);
        ContextAssembler contextAssembler = ContextAssembler.builder(memoryService, resourceRegistry)
                .hostPersona(hostPersona)
                .skillPort(this.skillEngine)
                .beliefSupplier(workingBeliefState::snapshot)
                .rollingSceneXmlSupplier(() -> rollingSceneBuffer.snapshot().toPromptXml())
                .tokenMeter(tokenMeter)
                .cleanerConfig(ToolResultCleaner.Config.DEFAULT)
                .checkpointStore(compactionStore)
                .llmSummaryInvoker(compactorInvoker)
                .spillPort(spillPort)
                .clock(clock)
                .build();

        this.backgroundLoop = new BackgroundLoopRunner(
                clock,
                logger,
                executors.backgroundExecutor(),
                executors.timerExecutor(),
                new BackgroundLoopRunner.Listener() {
                    @Override
                    public void onTaskCompleted(@NonNull BackgroundTask task, int urgency) {
                        String payload;
                        try {
                            org.json.JSONObject json = new org.json.JSONObject()
                                    .put("taskId", task.taskId())
                                    .put("status", task.status().name())
                                    .put("summary", task.resultSummary() != null ? task.resultSummary() : "");
                            payload = json.toString();
                        } catch (org.json.JSONException ignored) {
                            payload = "{\"taskId\":\"\",\"status\":\"FAILED\",\"summary\":\"\"}";
                        }
                        wakeupEngine.dispatch(new EndpointTrigger.ProactiveEvent(
                                "background_task:" + task.agentId(), payload, urgency));
                        actorExecutor.execute(AgentRuntimeCore.this::publishRuntimeSnapshot);
                    }

                    @Override
                    public void onRoutineTriggered(@NonNull RoutineSpec routine) {
                        AgentPlugin plugin = agentRegistry.find(routine.agentId());
                        if (plugin != null && plugin.workflowDefinition() != null) {
                            superstepWorkflowEngine.start(
                                    plugin.workflowDefinition().graphId(),
                                    Map.of("routineId", routine.routineId()));
                            return;
                        }
                        wakeupEngine.dispatch(new EndpointTrigger.ProactiveEvent(
                                "routine:" + routine.routineId(), routine.payloadJson(), routine.urgency()));
                    }
                });
        this.dualBrainCoordinator = new DualBrainCoordinator(
                workingBeliefState,
                backgroundLoop,
                modelRouter,
                modelGateway,
                memoryService,
                this.toolEngine,
                clock,
                this.policyEngine,
                logger);

        // Engine 01: 唯一执行核心（ReasoningLoop + SubAgentRunner + RunCoordinator + SessionLaneQueue）
        GuardrailEvaluator coreGuardrail = guardrailChain::evaluateChain;
        ReasonerEscalator coreEscalator = escReq -> {
            DualBrainCoordinator.EscalationHandle handle = dualBrainCoordinator.escalateGoalWithHandle(
                    escReq.sessionId(), escReq.agentId(), escReq.goal(),
                    escReq.extraContext(), null, escReq.urgency(),
                    DualBrainCoordinator.DeliveryMode.CALLER_AWAITED);
            return handle.future().handle((answer, err) -> {
                if (err != null) {
                    return ReasonerEscalator.EscalationResult.failure(
                            AgentError.of(AgentError.Kind.UPSTREAM_UNAVAILABLE, err.getMessage()));
                }
                dualBrainCoordinator.markInsightDelivered(handle.taskId());
                return ReasonerEscalator.EscalationResult.success(
                        answer != null ? answer : "(no output)", AgentUsage.EMPTY);
            });
        };
        RunCheckpointStore runCheckpointStore = storageRootDir != null
                ? new FileRunCheckpointStore(new File(storageRootDir, "run_checkpoints"), logger)
                : RunCheckpointStore.inMemory();
        SubAgentRunner subAgentRunner = new SubAgentRunner(
                contextAssembler,
                this.toolEngine,
                modelGateway,
                modelRouter,
                agentRegistry,
                clock,
                logger,
                coreGuardrail,
                coreEscalator,
                hostPersona,
                executors.orchestrationExecutor(),
                SubAgentRunner.DEFAULT_MAX_SUB_AGENT_DEPTH,
                () -> new ReasoningLoop.RuntimeFlags(globalEnabled, networkAvailable),
                this.policyEngine,
                eventBus);
        ReasoningLoop reasoningLoop = new ReasoningLoop(
                contextAssembler,
                this.toolEngine,
                modelGateway,
                modelRouter,
                agentRegistry,
                sessionStore,
                subAgentRunner,
                clock,
                logger,
                coreGuardrail,
                coreEscalator,
                hostPersona,
                () -> new ReasoningLoop.RuntimeFlags(globalEnabled, networkAvailable),
                SecretRedactor::redact,
                this.policyEngine,
                runCheckpointStore,
                modelPool::userCustomInstructions);
        this.runCoordinator = new RunCoordinator(
                reasoningLoop, this.toolEngine, clock, logger, executors.orchestrationExecutor());

        // 文本对话会话状态机与 ConversationApi 协作者
        this.conversationService = new RuntimeConversationService(
                agentRegistry,
                modelPool,
                sessionStore,
                memoryService,
                sleepTimeConsolidator,
                runCoordinator,
                this.toolEngine,
                contextAssembler,
                this.skillEngine,
                clock,
                logger,
                actorExecutor,
                new RuntimeConversationService.Host() {
                    @Override
                    public void onStateChanged() {
                        publishRuntimeSnapshot();
                    }

                    @Override
                    public void onPublishEvent(
                            @NonNull TopicId topic,
                            @Nullable String sessionId,
                            @Nullable String sourceAgentId,
                            @NonNull Object payload) {
                        publishEvent(topic, sessionId, sourceAgentId, payload);
                    }
                });
        this.runCoordinator.subscribeAll(this.conversationService::onCoreRunEvent);

        // Engine 07: Superstep Workflow Engine + 可取消桥接器 + 统一审批路由器
        this.workflowBridge = new WorkflowRuntimeBridge(
                modelRouter, modelGateway, this.toolEngine, subAgentRunner, clock, this.policyEngine);
        DurableWorkflowCheckpointStore wfStore = storageRootDir != null
                ? DurableWorkflowCheckpointStore.atomicFile(new File(storageRootDir, "workflow_checkpoints").toPath())
                : DurableWorkflowCheckpointStore.inMemory();
        this.memoryApi = buildMemoryApi();
        this.superstepWorkflowEngine = SuperstepWorkflowEngine.builder()
                .checkpointStore(wfStore)
                .clock(clock)
                .logger(logger)
                .eventBus(eventBus)
                .faultPort(effectiveFaultPort)
                .memoryApi(this.memoryApi)
                .modelInvoker(workflowBridge.modelInvoker())
                .toolInvoker(workflowBridge.toolInvoker())
                .subAgentInvoker(workflowBridge.subAgentInvoker())
                .approvalPublisher(this::onWorkflowApprovalRequested)
                .build();
        this.approvalRouter = new RuntimeApprovalRouter(runCoordinator, superstepWorkflowEngine, this.toolEngine);

        // 自动注册所有插件声明的强类型 Superstep WorkflowDefinition
        for (AgentDescriptor desc : agentRegistry.listAll()) {
            AgentPlugin plugin = agentRegistry.find(desc.id());
            if (plugin != null) {
                WorkflowDefinition wf = plugin.workflowDefinition();
                if (wf != null) {
                    superstepWorkflowEngine.registerGraph(wf);
                }
            }
        }
        // 启动水合：恢复重启前持久化挂起的工作流人工审批票据
        for (PendingApproval pendingWf : superstepWorkflowEngine.listSuspendedInterrupts()) {
            this.approvalRouter.recordWorkflowApproval(pendingWf);
        }

        // 全双工客户端委派桥接器（RealtimeDelegationPort -> RunCoordinator / ReasoningLoop / Policy / Tool / Memory / Vision）
        HarnessDelegationBridge delegationBridge = new HarnessDelegationBridge(
                this.runCoordinator,
                modelRouter,
                sessionStore,
                this.toolEngine,
                contextAssembler,
                this.skillEngine,
                this.workingBeliefState,
                clock,
                logger);

        // Realtime 通道内核（通过 ToolPort + ContextPort + SkillPort + PolicyPort + RealtimeDelegationPort + AmbientPolicySpi 彻底解耦）
        this.realtimeRunner = new RealtimeRunner(
                modelRouter,
                modelGateway,
                this.toolEngine,
                resourceRegistry,
                mediaPerceptionHub,
                contextAssembler,
                this.skillEngine,
                guardrailChain,
                this.policyEngine,
                delegationBridge,
                memoryService,
                keepAlivePort,
                hostPersona,
                ambientPolicy,
                proactivityEngine,
                backgroundLoop,
                dualBrainCoordinator,
                eventBus,
                effectiveFaultPort,
                tracer,
                clock,
                logger,
                actorExecutor,
                executors.timerExecutor(),
                new RealtimeRunner.Callback() {
                    @Override
                    public void onRealtimeSnapshot(@Nullable AgentSessionSnapshot snapshot) {
                        realtimeSnapshot = snapshot;
                        publishRuntimeSnapshot();
                    }

                    @Override
                    public void onFinalizedTurns(@NonNull String agentId, @NonNull List<AgentMessage> messages) {
                        conversationService.appendExternalTurns(agentId, messages);
                    }

                    @Override
                    public void onHandoffRequested(@NonNull String sessionId, @NonNull String targetCapabilityOrAgentId) {
                        AgentPlugin target = agentRegistry.find(targetCapabilityOrAgentId);
                        if (target == null) {
                            target = agentRegistry.findByCapability(targetCapabilityOrAgentId);
                        }
                        if (target != null) {
                            // RealtimeToolExecutionHandler 已运行在 actorExecutor 线程上：内联执行热切换，杜绝排在 createResponse 之后
                            applyHandoffOnActor(sessionId, target, HandoffOptions.PRESERVE_STREAMS);
                        }
                    }

                    @Override
                    public void onSessionFailed(@NonNull String sessionId, @NonNull AgentError error) {
                        if (AgentRuntimeCore.this.wakeupEngine != null) {
                            AgentRuntimeCore.this.wakeupEngine.clearOpeningSessionGuard();
                        }
                    }
                },
                modelPool::userCustomInstructions);

        // WakeupEngine 无锁读取 RealtimeRuntimeStateView
        this.wakeupEngine = new WakeupEngine(proactivityEngine, clock, logger, new WakeupEngine.Actions() {
            @Override
            public boolean isGlobalEnabled() {
                return globalEnabled;
            }

            @Override
            public boolean isRealtimeActive() {
                return realtimeRunner.runtimeStateView().running();
            }

            @Override
            public boolean isUserInActiveTurn() {
                RealtimeRuntimeStateView view = realtimeRunner.runtimeStateView();
                return view.paused() || view.turnInFlight() || conversationService.isTextTurnActive();
            }

            @Override
            public void onExplicitSessionRequested(@NonNull String endpointId, boolean singleTurn, boolean interactiveUi) {
                publishEvent(TopicId.SESSION, realtimeRunner.runtimeStateView().activeSessionId(), endpointId,
                        "TRIGGER_EXPLICIT_START:" + singleTurn);
            }

            @Override
            public void onExplicitSessionStopped(@NonNull String endpointId, @NonNull EndpointTrigger.StopReason reason) {
                publishEvent(TopicId.SESSION, realtimeRunner.runtimeStateView().activeSessionId(), endpointId,
                        "TRIGGER_EXPLICIT_STOP:" + reason.name());
            }

            @Override
            public void onHybridWakeupAccepted(
                    @NonNull String endpointId,
                    @Nullable String keyword,
                    float confidence,
                    @NonNull byte[] preRollPcm16,
                    int sampleRateHz) {
                publishEvent(TopicId.SESSION, realtimeRunner.runtimeStateView().activeSessionId(), endpointId,
                        "HYBRID_WAKEUP_ACCEPTED:" + (keyword != null ? keyword : "semantic"));
                for (WakeupApi.WakeupListener l : wakeupListeners) {
                    callbackExecutor.execute(() -> l.onHybridWakeupAccepted(
                            endpointId, keyword, confidence, preRollPcm16, sampleRateHz));
                }
            }

            @Override
            public void onPhysicalActivityStart(
                    @NonNull String endpointId,
                    boolean standaloneAudio,
                    boolean allowEphemeral,
                    @Nullable String turnToken) {
                publishEvent(TopicId.SESSION, realtimeRunner.runtimeStateView().activeSessionId(), endpointId,
                        "PHYSICAL_ACTIVITY_START:standalone=" + standaloneAudio
                                + (turnToken != null ? ":token=" + turnToken : ""));
                for (WakeupApi.WakeupListener l : wakeupListeners) {
                    callbackExecutor.execute(() -> l.onPhysicalActivityStart(
                            endpointId, standaloneAudio, allowEphemeral, turnToken));
                }
            }

            @Override
            public void onPhysicalActivityEnd(
                    @NonNull String endpointId,
                    boolean standaloneAudio,
                    @Nullable String turnToken) {
                publishEvent(TopicId.SESSION, realtimeRunner.runtimeStateView().activeSessionId(), endpointId,
                        "PHYSICAL_ACTIVITY_END:standalone=" + standaloneAudio
                                + (turnToken != null ? ":token=" + turnToken : ""));
                for (WakeupApi.WakeupListener l : wakeupListeners) {
                    callbackExecutor.execute(() -> l.onPhysicalActivityEnd(
                            endpointId, standaloneAudio, turnToken));
                }
            }

            @Override
            public void onAmbientStreamChanged(
                    @NonNull String endpointId,
                    @NonNull Set<MediaModality> activeModalities) {
                publishEvent(TopicId.SYSTEM, realtimeRunner.runtimeStateView().activeSessionId(), endpointId,
                        "AMBIENT_STREAM:" + activeModalities);
            }

            @Override
            public void onProactiveEventAllowed(@NonNull String source, @NonNull String payloadJson, int urgency) {
                actorExecutor.execute(() -> {
                    RealtimeRuntimeStateView view = realtimeRunner.runtimeStateView();
                    if (source.startsWith("background_task:")) {
                        String taskId = "";
                        String summary = payloadJson;
                        try {
                            org.json.JSONObject json = new org.json.JSONObject(payloadJson);
                            taskId = json.optString("taskId", "");
                            summary = json.optString("summary", payloadJson);
                        } catch (org.json.JSONException ignored) {
                        }
                        if (summary != null && !summary.isBlank()) {
                            if (view.running()) {
                                realtimeRunner.handleSignal(new SessionSignal.DeliverSystem2Insight(
                                        taskId.isEmpty() ? "bg_" + clock.nowMs() : taskId,
                                        source,
                                        summary,
                                        urgency));
                            } else if (conversationService.appendSystem2Insight(
                                    taskId.isEmpty() ? "bg_" + clock.nowMs() : taskId,
                                    source,
                                    summary)) {
                                if (!taskId.isEmpty()) {
                                    dualBrainCoordinator.markInsightDelivered(taskId);
                                }
                            } else if (memoryService.isEnabled()) {
                                memoryService.recordEpisode(new MemoryEpisode(
                                        "ep_pro_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10),
                                        "proactive_deferred",
                                        source,
                                        Modality.TEXT,
                                        "system",
                                        "[Deferred] " + summary,
                                        0.5,
                                        false,
                                        clock.nowMs()));
                            }
                        }
                    } else if (view.activelyRunning()) {
                        realtimeRunner.handleSignal(new SessionSignal.DeliverSystem2Insight(
                                "pro_" + clock.nowMs(), source, payloadJson, urgency));
                    } else if (memoryService.isEnabled()) {
                        memoryService.recordEpisode(new MemoryEpisode(
                                "ep_pro_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10),
                                "proactive_deferred",
                                source,
                                Modality.TEXT,
                                "system",
                                "[Deferred] " + payloadJson,
                                0.5,
                                false,
                                clock.nowMs()));
                    }
                    publishEvent(TopicId.SYSTEM, view.activeSessionId(), source,
                            "PROACTIVE_ALLOWED:" + urgency);
                });
            }

            @Override
            public void onProactiveEventSuppressed(@NonNull String source, @NonNull String payloadJson, @NonNull String reason) {
                actorExecutor.execute(() -> {
                    RealtimeRuntimeStateView view = realtimeRunner.runtimeStateView();
                    // 严格尊重 ProactivityEngine 的免打扰/静音/暂停/冷却/预算拦截；
                    // 仅当用户正在进行当前回合（user_in_active_dialog）时，才延迟入队等待本轮空闲播报。
                    if ("user_in_active_dialog".equals(reason)
                            && source.startsWith("background_task:")
                            && view.activelyRunning()) {
                        String taskId = "";
                        String summary = payloadJson;
                        try {
                            org.json.JSONObject json = new org.json.JSONObject(payloadJson);
                            taskId = json.optString("taskId", "");
                            summary = json.optString("summary", payloadJson);
                        } catch (org.json.JSONException ignored) {
                        }
                        if (summary != null && !summary.isBlank()) {
                            realtimeRunner.handleSignal(new SessionSignal.DeliverSystem2Insight(
                                    taskId.isEmpty() ? "bg_" + clock.nowMs() : taskId,
                                    source,
                                    summary,
                                    5));
                            return;
                        }
                    }
                    if (memoryService.isEnabled()) {
                        memoryService.recordEpisode(new MemoryEpisode(
                                "ep_pro_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10),
                                "proactive_ambient",
                                source,
                                Modality.TEXT,
                                "system",
                                "[Suppressed:" + reason + "] " + payloadJson,
                                0.35,
                                false,
                                clock.nowMs()));
                    }
                });
            }

            @Override
            public void onEndpointDisconnected(@NonNull String endpointId) {
                publishEvent(TopicId.SYSTEM, realtimeRunner.runtimeStateView().activeSessionId(), endpointId,
                        "ENDPOINT_DISCONNECTED");
            }
        });

        this.currentSnapshot = new AgentRuntimeSnapshot(
                globalEnabled, networkAvailable, memoryService.mode(), wakeupEngine.standbyStatus(),
                null, null, List.of(), List.of(), workingBeliefState.snapshot(), 0L);

        this.agentCatalogApi = buildAgentCatalogApi();
        this.realtimeApi = buildRealtimeApi();
        this.workflowApi = buildWorkflowApi();
        this.modelRoutingApi = buildModelRoutingApi();
        this.extensionApi = buildExtensionApi();
        this.governanceApi = buildGovernanceApi();
        this.wakeupApi = buildWakeupApi();
        this.skillApi = this.skillEngine;
        this.runApi = this.runCoordinator;

        this.acpGateway = new InProcessAcpGateway(
                this.conversationService,
                this.runCoordinator,
                this.workflowApi,
                sessionStore,
                this.logger,
                this.conversationService.resolveDefaultTextAgentId());

        this.workingBeliefState.setChangeListener(() -> actorExecutor.execute(this::publishRuntimeSnapshot));
        this.backgroundLoop.setSkipWhenBusyPredicate(
                () -> realtimeRunner.runtimeStateView().turnInFlight() || conversationService.isTextTurnActive());
        if (memoryService.isEnabled()) {
            registerMemoryConsolidationRoutineIfPresent();
        }

        this.toolEngine.onToolCatalogChanged(() -> actorExecutor.execute(() -> {
            if (realtimeRunner.runtimeStateView().running()) {
                realtimeRunner.onToolsChanged();
            }
        }));

        actorExecutor.execute(() -> {
            this.conversationService.refreshHistorySync();
            publishRuntimeSnapshot();
        });
    }

    @NonNull
    public AgentCatalogApi agents() {
        return agentCatalogApi;
    }

    @NonNull
    public RealtimeChannelApi realtime() {
        return realtimeApi;
    }

    @NonNull
    public ConversationApi conversations() {
        return conversationService;
    }

    @NonNull
    public WorkflowApi workflows() {
        return workflowApi;
    }

    @NonNull
    public ModelRoutingApi models() {
        return modelRoutingApi;
    }

    @NonNull
    public ExtensionApi extensions() {
        return extensionApi;
    }

    @NonNull
    public GovernanceApi governance() {
        return governanceApi;
    }

    @NonNull
    public MemoryApi memory() {
        return memoryApi;
    }

    @NonNull
    public WakeupApi wakeup() {
        return wakeupApi;
    }

    @NonNull
    public SkillApi skills() {
        return skillApi;
    }

    @NonNull
    public RunApi runs() {
        return runApi;
    }

    @NonNull
    public AcpApi acp() {
        return acpGateway;
    }

    @NonNull
    public ToolPort toolPort() {
        return toolEngine;
    }

    @Nullable
    public SleepTimeConsolidator sleepTimeConsolidator() {
        return sleepTimeConsolidator;
    }

    public void shutdown() {
        acpGateway.close();
        backgroundLoop.shutdown();
        superstepWorkflowEngine.shutdown();
        runCoordinator.shutdown("Platform shutdown");
        if (sleepTimeConsolidator != null) {
            sleepTimeConsolidator.close();
        }
        workingBeliefState.flush();
        toolEngine.close();
        perceptionHubResourceSub.cancel();
        mediaPerceptionHub.detachAll();
        continuousVisualObserver.reset();
        wakeupListeners.clear();
        proactiveDeliveryListeners.clear();
        actorExecutor.execute(() -> {
            realtimeRunner.close();
            observers.clear();
        });
    }

    private void notifyStandbyStatusIfChanged(
            @NonNull WakeupStandbyStatus prev,
            @NonNull WakeupStandbyStatus next,
            boolean republishSnapshot) {
        if (prev == next) {
            return;
        }
        for (WakeupApi.WakeupListener l : wakeupListeners) {
            callbackExecutor.execute(() -> l.onStandbyStatusChanged(next));
        }
        if (republishSnapshot) {
            actorExecutor.execute(this::publishRuntimeSnapshot);
        }
    }

    // ---- 窄职责 ISP 句柄构造 ----

    private AgentCatalogApi buildAgentCatalogApi() {
        return new AgentCatalogApi() {
            @NonNull
            @Override
            public List<AgentDescriptor> listAgents() {
                return agentRegistry.listAll();
            }

            @Nullable
            @Override
            public AgentDescriptor findAgent(@NonNull String agentId) {
                AgentPlugin plugin = agentRegistry.find(Objects.requireNonNull(agentId, "agentId"));
                return plugin != null ? plugin.spec().descriptor() : null;
            }

            @Nullable
            @Override
            public String findAgentIdByCapability(@NonNull String capability) {
                AgentPlugin plugin = agentRegistry.findByCapability(Objects.requireNonNull(capability, "capability"));
                return plugin != null ? plugin.spec().descriptor().id() : null;
            }

            @Nullable
            @Override
            public String resolveDefaultPersonalAgentId() {
                String personal = findAgentIdByCapability(AgentCapabilities.PERSONAL_AGENT);
                if (personal != null) {
                    return personal;
                }
                String textChat = findAgentIdByCapability(AgentCapabilities.TEXT_CHAT);
                if (textChat != null) {
                    return textChat;
                }
                List<AgentDescriptor> all = agentRegistry.listAll();
                return all.isEmpty() ? null : all.get(0).id();
            }
        };
    }

    private RealtimeChannelApi buildRealtimeApi() {
        return new RealtimeChannelApi() {
            @NonNull
            @Override
            public String open(@NonNull RealtimeSessionRequest request) {
                return openRealtimeInternal(request);
            }

            @Override
            public void sendSignal(@NonNull String sessionId, @NonNull SessionSignal signal) {
                actorExecutor.execute(() -> {
                    if (sessionId.equals(realtimeRunner.runtimeStateView().activeSessionId())) {
                        realtimeRunner.handleSignal(signal);
                    }
                });
            }

            @Override
            public void handoff(@NonNull String sessionId, @NonNull String targetAgentId, @NonNull HandoffOptions options) {
                handoffInternal(sessionId, targetAgentId, options);
            }

            @Override
            public void close(@NonNull String sessionId) {
                actorExecutor.execute(() -> {
                    if (sessionId.equals(realtimeRunner.runtimeStateView().activeSessionId())) {
                        realtimeRunner.close();
                        publishEvent(TopicId.SESSION, sessionId, null, "REALTIME_CLOSED");
                        resumeSuspendedRealtimeIfAny();
                    }
                });
            }
        };
    }

    private WorkflowApi buildWorkflowApi() {
        return new WorkflowApi() {
            @Override
            public void resolveToolApproval(@NonNull String approvalId, boolean approved, @Nullable String modifiedArgsJson) {
                actorExecutor.execute(() -> {
                    approvalRouter.resolve(approvalId, approved, modifiedArgsJson);
                    publishRuntimeSnapshot();
                });
            }

            @Override
            public void registerGraph(@NonNull WorkflowDefinition graph) {
                superstepWorkflowEngine.registerGraph(graph);
            }

            @NonNull
            @Override
            public String startGraph(@NonNull String graphId, @NonNull Map<String, Object> inputs) {
                return superstepWorkflowEngine.start(graphId, inputs);
            }

            @Override
            public void resumeGraph(@NonNull String runId, @NonNull WorkflowCommand.Resume command) {
                approvalRouter.removeWorkflowApproval(command.interruptId());
                superstepWorkflowEngine.resume(runId, command);
                actorExecutor.execute(AgentRuntimeCore.this::publishRuntimeSnapshot);
            }

            @Override
            public void pause(@NonNull String runId, @NonNull String reason) {
                superstepWorkflowEngine.pause(runId, reason);
                actorExecutor.execute(AgentRuntimeCore.this::publishRuntimeSnapshot);
            }

            @Override
            public void resumePaused(@NonNull String runId) {
                superstepWorkflowEngine.resumePaused(runId);
                actorExecutor.execute(AgentRuntimeCore.this::publishRuntimeSnapshot);
            }

            @NonNull
            @Override
            public List<String> recoverRunningInstances() {
                List<String> recovered = superstepWorkflowEngine.recoverRunningInstances();
                actorExecutor.execute(AgentRuntimeCore.this::publishRuntimeSnapshot);
                return recovered;
            }

            @Override
            public void cancelGraph(@NonNull String runId, @NonNull String reason) {
                approvalRouter.clearWorkflowApprovalsForRun(runId);
                superstepWorkflowEngine.cancel(runId, reason);
                actorExecutor.execute(AgentRuntimeCore.this::publishRuntimeSnapshot);
            }

            @Nullable
            @Override
            public WorkflowStateSnapshot getGraphSnapshot(@NonNull String runId) {
                return superstepWorkflowEngine.getRunSnapshot(runId);
            }

            @NonNull
            @Override
            public List<WorkflowStateSnapshot> listRuns() {
                return superstepWorkflowEngine.listRuns();
            }

            @NonNull
            @Override
            public String forkFromSuperstep(
                    @NonNull String sourceRunId,
                    int superstep,
                    @Nullable Map<String, Object> stateOverrides) {
                return superstepWorkflowEngine.forkFromSuperstep(sourceRunId, superstep, stateOverrides);
            }

            @NonNull
            @Override
            public String submitBackgroundTask(
                    @Nullable String sessionId,
                    @NonNull String agentId,
                    @NonNull String description,
                    int urgency,
                    @NonNull Callable<String> work) {
                return backgroundLoop.submitTask(sessionId, agentId, description, urgency, work);
            }

            @NonNull
            @Override
            public List<BackgroundTask> listBackgroundTasks() {
                return backgroundLoop.listTasks();
            }

            @Override
            public void registerRoutine(@NonNull RoutineSpec routine) {
                backgroundLoop.registerRoutine(routine);
            }

            @Override
            public void unregisterRoutine(@NonNull String routineId) {
                backgroundLoop.unregisterRoutine(routineId);
            }

            @Override
            public void triggerHeartbeatNow() {
                backgroundLoop.triggerHeartbeatNow();
            }
        };
    }

    private ModelRoutingApi buildModelRoutingApi() {
        return new ModelRoutingApi() {
            @NonNull
            @Override
            public List<ModelCandidate> compatibleModelsFor(@NonNull String agentId) {
                AgentPlugin plugin = agentRegistry.find(agentId);
                if (plugin == null) {
                    return List.of();
                }
                return modelRouter.compatibleModelsFor(agentId, plugin.spec().primaryModelRequirement());
            }

            @Override
            public void bindAgentModel(@NonNull String agentId, @Nullable ModelRef ref) {
                modelPool.setPerAgentBinding(agentId, ref);
                actorExecutor.execute(AgentRuntimeCore.this::publishRuntimeSnapshot);
            }
        };
    }

    private ExtensionApi buildExtensionApi() {
        return new ExtensionApi() {
            @NonNull
            @Override
            public AgentSubscription registerTool(@NonNull ToolExecutor tool) {
                return toolEngine.registerSourceTools(DEFAULT_EXTENSION_OWNER, ToolOrigin.HOST_ENDPOINT, List.of(tool));
            }

            @NonNull
            @Override
            public AgentSubscription registerTool(@NonNull String ownerId, @NonNull ToolExecutor tool) {
                return toolEngine.registerSourceTools(ownerId, ToolOrigin.HOST_ENDPOINT, List.of(tool));
            }

            @NonNull
            @Override
            public AgentSubscription registerTools(@NonNull String ownerId, @NonNull List<ToolExecutor> tools) {
                return toolEngine.registerSourceTools(ownerId, ToolOrigin.HOST_ENDPOINT, tools);
            }

            @Override
            public void unregisterToolsByOwner(@NonNull String ownerId) {
                toolEngine.detachSourceTools(ownerId);
            }

            @NonNull
            @Override
            public String canonicalToolName(@NonNull String ownerId, @NonNull String originalToolName) {
                String exposed = toolEngine.namespaceResolver().findExposedName(ownerId, originalToolName);
                if (exposed != null && !exposed.isBlank()) {
                    return exposed;
                }
                return ToolNamespaceResolver.canonicalName(ToolOrigin.HOST_ENDPOINT, ownerId, originalToolName);
            }

            @NonNull
            @Override
            public AgentSubscription registerResource(@NonNull ResourceProvider resource) {
                return resourceRegistry.register(resource);
            }

            @NonNull
            @Override
            public AgentSubscription registerSkill(@NonNull SkillDescriptor skill, @NonNull String bodyMarkdown) {
                return registerSkill(DEFAULT_EXTENSION_OWNER, skill, bodyMarkdown);
            }

            @NonNull
            @Override
            public AgentSubscription registerSkill(
                    @NonNull String ownerId,
                    @NonNull SkillDescriptor skill,
                    @NonNull String bodyMarkdown) {
                DynamicSkillSource source = getOrCreateDynamicSkillSource(ownerId);
                String name = source.putSkill(skill, bodyMarkdown);
                dynamicSkillNamesByOwner
                        .computeIfAbsent(ownerId, k -> ConcurrentHashMap.newKeySet())
                        .add(name);
                return () -> {
                    source.removeSkill(name);
                    Set<String> tracked = dynamicSkillNamesByOwner.get(ownerId);
                    if (tracked != null) {
                        tracked.remove(name);
                    }
                };
            }

            @Override
            public void unregisterSkillsByOwner(@NonNull String ownerId) {
                DynamicSkillSource source = dynamicSkillSources.remove(ownerId);
                dynamicSkillNamesByOwner.remove(ownerId);
                if (source != null) {
                    skillEngine.unregisterSource(source.sourceId());
                    source.clear();
                }
            }

            @NonNull
            @Override
            public AgentSubscription registerGuardrail(@NonNull Guardrail guardrail) {
                return guardrailChain.register(guardrail);
            }
        };
    }

    private GovernanceApi buildGovernanceApi() {
        return new GovernanceApi() {
            @Override
            public void setGlobalEnabled(boolean enabled) {
                globalEnabled = enabled;
                wakeupEngine.onGlobalEnabledChanged(enabled);
                actorExecutor.execute(() -> {
                    if (!enabled && realtimeRunner.runtimeStateView().running()) {
                        realtimeRunner.close();
                    }
                    publishEvent(TopicId.SYSTEM, null, null, "GLOBAL_ENABLED=" + enabled);
                    publishRuntimeSnapshot();
                });
            }

            @Override
            public boolean isGlobalEnabled() {
                return globalEnabled;
            }

            @Override
            public void setNetworkAvailable(boolean available) {
                networkAvailable = available;
                actorExecutor.execute(() -> {
                    if (realtimeRunner.runtimeStateView().running()) {
                        realtimeRunner.onNetworkChanged(available);
                    }
                    publishEvent(TopicId.SYSTEM, null, null, "NETWORK_ONLINE=" + available);
                    publishRuntimeSnapshot();
                });
            }

            @Override
            public void setAudioFocus(boolean focused) {
                actorExecutor.execute(() -> {
                    if (realtimeRunner.runtimeStateView().running()) {
                        realtimeRunner.handleSignal(new SessionSignal.AudioFocusChanged(focused));
                    }
                });
            }

            @Override
            public void setPowerSaveMode(boolean lowPower) {
                actorExecutor.execute(() -> {
                    if (realtimeRunner.runtimeStateView().running()) {
                        realtimeRunner.handleSignal(new SessionSignal.PowerModeChanged(lowPower));
                    }
                });
            }

            @NonNull
            @Override
            public AgentRuntimeSnapshot snapshot() {
                return currentSnapshot;
            }

            @NonNull
            @Override
            public AgentSubscription observe(@NonNull RuntimeObserver observer) {
                Objects.requireNonNull(observer, "observer");
                observers.addIfAbsent(observer);
                AgentRuntimeSnapshot initial = currentSnapshot;
                callbackExecutor.execute(() -> observer.onSnapshot(initial));
                return () -> observers.remove(observer);
            }

            @NonNull
            @Override
            public List<AgentSpan> recentTraces() {
                return tracer.recentSpans();
            }

            @NonNull
            @Override
            public List<PolicyAuditRecord> recentPolicyAudits() {
                return policyEngine.recentAudits();
            }
        };
    }

    private MemoryApi buildMemoryApi() {
        return new MemoryApi() {
            @NonNull
            @Override
            public MemoryBackendMode mode() {
                return memoryService.mode();
            }

            @Override
            public boolean isEnabled() {
                return memoryService.isEnabled();
            }

            @Override
            public void setEnabled(boolean enabled) {
                memoryService.setEnabled(enabled);
                if (enabled) {
                    toolEngine.registerSourceTools(
                            BUILTIN_MEMORY_OWNER,
                            ToolOrigin.BUILTIN_CORE,
                            MemoryTools.createAll(memoryService, clock));
                    registerMemoryConsolidationRoutineIfPresent();
                } else {
                    toolEngine.detachSourceTools(BUILTIN_MEMORY_OWNER);
                    backgroundLoop.unregisterRoutine(MEMORY_CONSOLIDATION_ROUTINE_ID);
                }
                actorExecutor.execute(AgentRuntimeCore.this::publishRuntimeSnapshot);
            }

            @NonNull
            @Override
            public List<MemoryHit> search(@NonNull MemoryQuery query) {
                return memoryService.retrieve(query);
            }

            @NonNull
            @Override
            public List<MemoryHit> searchAsOf(@NonNull MemoryQuery query, long asOfTimestampMs) {
                return memoryService.retrieveAsOf(query, asOfTimestampMs);
            }

            @Override
            public int forgetByTopic(@NonNull String topic) {
                return memoryService.forgetFactsByTopic(topic);
            }

            @Override
            public void triggerSleepConsolidation() {
                if (sleepTimeConsolidator != null) {
                    sleepTimeConsolidator.triggerAsyncNow();
                }
            }

            @NonNull
            @Override
            public List<CoreMemoryBlock> listCoreBlocks() {
                return memoryService.listCoreBlocks();
            }

            @Override
            public void updateCoreBlock(@NonNull String key, @NonNull String content) {
                memoryService.updateCoreBlock(key, content, 1_600);
            }

            @Override
            public void appendCoreBlock(@NonNull String key, @NonNull String addition) {
                memoryService.appendCoreBlock(key, addition, 1_600);
            }

            @NonNull
            @Override
            public String loadRules() {
                return memoryService.loadRules();
            }

            @Override
            public void saveRules(@NonNull String rulesMarkdown) {
                memoryService.saveRules(rulesMarkdown);
            }

            @Override
            public void compact() {
                memoryService.compact();
            }

            @NonNull
            @Override
            public String exportMarkdownReport() {
                return memoryService.exportMarkdownReport();
            }
        };
    }

    private WakeupApi buildWakeupApi() {
        return new WakeupApi() {
            @Override
            public void registerEndpoint(
                    @NonNull String endpointId,
                    @NonNull EndpointCapabilities capabilities,
                    @NonNull WakeupPolicy defaultPolicy) {
                wakeupEngine.registerEndpoint(endpointId, capabilities, defaultPolicy);
            }

            @Override
            public void unregisterEndpoint(@NonNull String endpointId) {
                wakeupEngine.unregisterEndpoint(endpointId);
            }

            @Override
            public void setWakeupPolicy(@NonNull String endpointId, @NonNull WakeupPolicy policy) {
                wakeupEngine.setPolicy(endpointId, policy);
            }

            @NonNull
            @Override
            public WakeupPolicy wakeupPolicy(@NonNull String endpointId) {
                return wakeupEngine.policyFor(endpointId);
            }

            @Override
            public void registerWakeupDetector(@NonNull WakeupDetector detector) {
                wakeupEngine.setDetector(detector);
            }

            @Override
            public void setProactivityPolicy(@NonNull ProactivityPolicy policy) {
                proactivityEngine.setPolicy(policy);
            }

            @NonNull
            @Override
            public ProactivityPolicy proactivityPolicy() {
                return proactivityEngine.policy();
            }

            @Override
            public void setCompanionPreferences(@NonNull CompanionPreferences preferences) {
                Objects.requireNonNull(preferences, "preferences");
                multimodalProactivityArbiter.setPreferences(preferences);
                continuousVisualObserver.setPreferences(preferences);
                publishEvent(TopicId.SYSTEM, null, "companion_preferences",
                        "SENSITIVITY=" + preferences.sensitivity().name());
            }

            @NonNull
            @Override
            public CompanionPreferences companionPreferences() {
                return multimodalProactivityArbiter.preferences();
            }

            @NonNull
            @Override
            public AgentSubscription observeProactiveDeliveries(
                    @NonNull Consumer<ProactiveDeliveryEvent> listener) {
                Objects.requireNonNull(listener, "listener");
                proactiveDeliveryListeners.addIfAbsent(listener);
                return () -> proactiveDeliveryListeners.remove(listener);
            }

            @Override
            public void setVisualUnderstandingStrategy(@NonNull VisualUnderstandingStrategy strategy) {
                continuousVisualObserver.setStrategy(Objects.requireNonNull(strategy, "strategy"));
            }

            @NonNull
            @Override
            public WakeupStandbyStatus standbyStatus() {
                return wakeupEngine.standbyStatus();
            }

            @Override
            public void dispatchTrigger(@NonNull EndpointTrigger trigger) {
                WakeupStandbyStatus prev = wakeupEngine.standbyStatus();
                wakeupEngine.dispatch(trigger);
                notifyStandbyStatusIfChanged(prev, wakeupEngine.standbyStatus(), true);
            }

            @Override
            public void feedStandbyAudio(@NonNull String endpointId, @NonNull byte[] pcm16Mono, int sampleRateHz) {
                WakeupStandbyStatus prev = wakeupEngine.standbyStatus();
                wakeupEngine.feedStandbyAudio(endpointId, pcm16Mono, sampleRateHz);
                notifyStandbyStatusIfChanged(prev, wakeupEngine.standbyStatus(), true);
            }

            @Override
            public void ingestAmbientVisualFrame(@NonNull MediaFrame frame) {
                mediaPerceptionHub.ingestStandaloneFrame(frame);
            }

            @NonNull
            @Override
            public AgentSubscription observeWakeup(@NonNull WakeupListener listener) {
                Objects.requireNonNull(listener, "listener");
                wakeupListeners.addIfAbsent(listener);
                WakeupStandbyStatus current = wakeupEngine.standbyStatus();
                callbackExecutor.execute(() -> listener.onStandbyStatusChanged(current));
                return () -> wakeupListeners.remove(listener);
            }
        };
    }

    // ---- 内部核心逻辑 ----

    @NonNull
    private String openRealtimeInternal(@NonNull RealtimeSessionRequest request) {
        String preAllocatedId = request.reuseSessionId() != null && !request.reuseSessionId().isBlank()
                ? request.reuseSessionId()
                : "rt_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        RealtimeSessionRequest normalized = new RealtimeSessionRequest(
                request.agentId(),
                preAllocatedId,
                request.audioInputStream(),
                request.mediaSources(),
                request.audioOutputSink(),
                request.outputProfile(),
                request.initialTurnPolicy(),
                request.modelOverride(),
                request.mode(),
                request.initialPreRollPcm16(),
                request.initialPreRollSampleRateHz());

        actorExecutor.execute(() -> {
            if (sleepTimeConsolidator != null) {
                sleepTimeConsolidator.onUserActivityResumed();
            }
            AgentPlugin plugin = agentRegistry.find(normalized.agentId());
            if (plugin == null) {
                logger.w(TAG, "Unknown realtime agentId=" + normalized.agentId());
                emitRealtimeOpenFailure(preAllocatedId, normalized.agentId(), normalized.initialTurnPolicy(),
                        AgentError.of(AgentError.Kind.INTERNAL, "Unknown agent: " + normalized.agentId()));
                return;
            }
            PolicyVerdict inputVerdict = policyEngine.evaluateInput(
                    new PolicyPort.PolicyContext(tracer.newTraceId(), null, preAllocatedId, normalized.agentId()),
                    "",
                    plugin.spec().guardrailIds());
            if (inputVerdict instanceof PolicyVerdict.Deny deny) {
                logger.w(TAG, "Realtime open blocked: " + deny.ruleId());
                AgentError err = new AgentError(
                        "NETWORK_OFFLINE".equals(deny.ruleId())
                                ? AgentError.Kind.NETWORK_OFFLINE : AgentError.Kind.GUARDRAIL_BLOCKED,
                        deny.ruleId(), deny.reason(), false);
                emitRealtimeOpenFailure(preAllocatedId, normalized.agentId(), normalized.initialTurnPolicy(), err);
                return;
            }
            ChannelArbiter.ActiveOccupancy current = null;
            RealtimeRuntimeStateView view = realtimeRunner.runtimeStateView();
            if (view.running() && realtimeRunner.activePlugin() != null && view.activeSessionId() != null) {
                current = new ChannelArbiter.ActiveOccupancy(
                        view.activeSessionId(),
                        realtimeRunner.activePlugin().spec().descriptor(),
                        normalized.reuseSessionId() != null
                                && normalized.reuseSessionId().equals(view.activeSessionId()));
            }
            ChannelArbiter.Decision decision = channelArbiter.arbitrate(plugin.spec().descriptor(), current);
            if (decision instanceof ChannelArbiter.Decision.HotSwapSameSession) {
                realtimeRunner.hotSwapPlugin(plugin, new HandoffOptions(
                        true, normalized.modelOverride(), normalized.initialTurnPolicy(), null));
                publishEvent(TopicId.AGENT, view.activeSessionId(), normalized.agentId(), "HOT_SWAP");
                return;
            }
            if (decision instanceof ChannelArbiter.Decision.PreemptAndSuspend preempt) {
                AgentPlugin occupying = realtimeRunner.activePlugin();
                suspendedRealtimeAgentId = occupying != null ? occupying.spec().descriptor().id() : null;
                logger.i(TAG, "Preempting realtime session=" + preempt.suspendedSessionId()
                        + " suspendedAgent=" + suspendedRealtimeAgentId);
                realtimeRunner.close();
                publishEvent(TopicId.SESSION, preempt.suspendedSessionId(), suspendedRealtimeAgentId, "PREEMPTED_AND_SUSPENDED");
            } else if (decision instanceof ChannelArbiter.Decision.RejectBusy busy) {
                logger.w(TAG, "Channel busy occupied by " + busy.occupyingAgentId());
                emitRealtimeOpenFailure(preAllocatedId, normalized.agentId(), normalized.initialTurnPolicy(),
                        AgentError.of(AgentError.Kind.TURN_REJECTED, "Channel occupied by " + busy.occupyingAgentId()));
                return;
            }
            List<AgentMessage> seed = conversationService.recentSeedMessages(8);
            String openedId = realtimeRunner.open(plugin, normalized, seed);
            publishEvent(TopicId.SESSION, openedId, normalized.agentId(), "REALTIME_OPENED");
        });
        return preAllocatedId;
    }

    private void resumeSuspendedRealtimeIfAny() {
        String agentId = suspendedRealtimeAgentId;
        if (agentId == null) {
            return;
        }
        suspendedRealtimeAgentId = null;
        publishEvent(TopicId.AGENT, null, agentId, "PREEMPTED_AGENT_RESUME_ELIGIBLE");
    }

    private void emitRealtimeOpenFailure(
            @NonNull String sessionId,
            @NonNull String agentId,
            @NonNull AgentTurnPolicy turnPolicy,
            @NonNull AgentError error) {
        wakeupEngine.clearOpeningSessionGuard();
        if (realtimeRunner.runtimeStateView().running()) {
            return;
        }
        long now = clock.nowMs();
        realtimeSnapshot = new AgentSessionSnapshot(
                sessionId,
                agentId,
                AgentArchetype.REALTIME_STREAM,
                ExecutionChannel.AUDIO_REALTIME,
                RealtimeSessionMode.INTERACTIVE_CALL,
                SessionPhase.STANDBY,
                TransportState.DISCONNECTED,
                AgentTurnState.IDLE,
                AudioGateState.MUTED,
                null,
                null,
                turnPolicy,
                false,
                MediaPerceptionSnapshot.EMPTY,
                false,
                0f,
                null,
                null,
                List.of(),
                null,
                error,
                now,
                now,
                com.yovo.biz_agent.model.session.SessionActivitySnapshot.IDLE,
                null);
        publishRuntimeSnapshot();
    }

    private void handoffInternal(
            @NonNull String sessionId,
            @NonNull String targetAgentId,
            @NonNull HandoffOptions options) {
        actorExecutor.execute(() -> {
            AgentPlugin target = agentRegistry.find(targetAgentId);
            if (target == null) {
                logger.w(TAG, "Handoff target agent not found: " + targetAgentId);
                return;
            }
            applyHandoffOnActor(sessionId, target, options);
        });
    }

    private void applyHandoffOnActor(
            @NonNull String sessionId,
            @NonNull AgentPlugin target,
            @NonNull HandoffOptions options) {
        RealtimeRuntimeStateView view = realtimeRunner.runtimeStateView();
        if (view.running() && sessionId.equals(view.activeSessionId())) {
            realtimeRunner.hotSwapPlugin(target, options);
            publishEvent(TopicId.AGENT, sessionId, target.spec().descriptor().id(), "HANDOFF_COMPLETED");
        }
    }

    @NonNull
    private DynamicSkillSource getOrCreateDynamicSkillSource(@NonNull String ownerId) {
        return dynamicSkillSources.computeIfAbsent(ownerId, id -> {
            DynamicSkillSource created = new DynamicSkillSource(
                    "host-dynamic:" + id,
                    SkillSourcePriority.HOST_DYNAMIC_NODE);
            skillEngine.registerSource(created);
            return created;
        });
    }

    private void publishRuntimeSnapshot() {
        revision++;
        AgentRuntimeSnapshot next = new AgentRuntimeSnapshot(
                globalEnabled,
                networkAvailable,
                memoryService.mode(),
                wakeupEngine.standbyStatus(),
                realtimeSnapshot,
                conversationService.textSnapshot(),
                conversationService.sessionHistory(),
                approvalRouter.listAllPending(),
                workingBeliefState.snapshot(),
                revision);
        currentSnapshot = next;
        for (RuntimeObserver observer : observers) {
            callbackExecutor.execute(() -> observer.onSnapshot(next));
        }
    }

    private void publishEvent(
            @NonNull TopicId topic,
            @Nullable String sessionId,
            @Nullable String sourceAgentId,
            @NonNull Object payload) {
        eventBus.publish(new EventEnvelope<>(
                UUID.randomUUID().toString(),
                tracer.newTraceId(),
                topic,
                sessionId,
                sourceAgentId,
                clock.nowMs(),
                payload));
    }

    @Nullable
    private static ResolvedModelEndpoint resolveFastUtilityEndpoint(@NonNull ModelRouter router) {
        ModelResolution res = router.resolveForRole(ModelRole.UTILITY_FAST, FAST_UTILITY_REQUIREMENT);
        return res instanceof ModelResolution.Resolved r ? r.endpoint() : null;
    }

    @NonNull
    private static SleepTimeConsolidator.ConsolidationLlmInvoker buildConsolidationLlmInvoker(
            @NonNull ModelRouter router,
            @NonNull ModelGatewayPort gateway,
            @NonNull AgentClock clock) {
        return new SleepTimeConsolidator.ConsolidationLlmInvoker() {
            @Override
            public boolean isAvailable() {
                return resolveFastUtilityEndpoint(router) != null;
            }

            @NonNull
            @Override
            public String extractJson(
                    @NonNull List<MemoryEpisode> episodes,
                    @NonNull String existingCoreContext) throws Exception {
                ResolvedModelEndpoint endpoint = resolveFastUtilityEndpoint(router);
                if (endpoint == null) {
                    throw new IllegalStateException("Fast utility model unavailable");
                }
                StringBuilder prompt = new StringBuilder(
                        "Extract concise bi-temporal facts and procedural rules from these episodes as JSON.\n");
                if (!existingCoreContext.isBlank()) {
                    prompt.append("Existing core context:\n").append(existingCoreContext).append('\n');
                }
                prompt.append("Episodes:\n");
                prompt.append(formatEpisodesForConsolidation(episodes));
                long now = clock.nowMs();
                AgentMessage msg = new AgentMessage(
                        "sleep_ext_" + UUID.randomUUID().toString().substring(0, 8),
                        AgentMessage.Role.USER,
                        List.of(new ContentPart.Text(prompt.toString())),
                        AgentMessage.Status.COMPLETE,
                        null,
                        null,
                        AgentUsage.EMPTY,
                        null,
                        null,
                        now,
                        now);
                ModelGatewayPort.ChatRequest req = new ModelGatewayPort.ChatRequest(
                        List.of(new PromptBlock("sleep.system", PromptZone.ZONE_A_STATIC, true,
                                SleepTimeConsolidator.EXTRACTION_JSON_SCHEMA_PROMPT)),
                        List.of(msg),
                        List.of(),
                        0.0,
                        1_024,
                        ModelGatewayPort.ReasoningConfig.DISABLED,
                        null,
                        null);
                CountDownLatch latch = new CountDownLatch(1);
                StringBuilder buf = new StringBuilder();
                AtomicReference<AgentError> errRef = new AtomicReference<>();
                AgentSubscription sub = gateway.streamChat(endpoint, req, new ModelGatewayPort.ChatListener() {
                    @Override
                    public void onTextDelta(@NonNull String delta) {
                        buf.append(delta);
                    }

                    @Override
                    public void onReasoningDelta(@NonNull String delta) {
                    }

                    @Override
                    public void onToolCall(@NonNull String callId, @NonNull String name, @NonNull String argumentsJson) {
                    }

                    @Override
                    public void onComplete(@NonNull AgentMessage.FinishReason finishReason, @NonNull AgentUsage usage) {
                        latch.countDown();
                    }

                    @Override
                    public void onError(@NonNull AgentError error) {
                        errRef.set(error);
                        latch.countDown();
                    }
                });
                if (!latch.await(FAST_UTILITY_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                    sub.cancel();
                    throw new IllegalStateException("Sleep-time extraction timed out");
                }
                if (errRef.get() != null) {
                    throw new IllegalStateException(errRef.get().code());
                }
                return buf.toString();
            }
        };
    }

    @NonNull
    static String formatEpisodesForConsolidation(@NonNull List<MemoryEpisode> episodes) {
        StringBuilder sb = new StringBuilder(episodes.size() * 96);
        for (MemoryEpisode ep : episodes) {
            sb.append("- [id=").append(ep.id())
                    .append(" modality=").append(ep.modality().name())
                    .append(" ts=").append(ep.createdAtMs())
                    .append(" role=").append(ep.role())
                    .append("] ").append(ep.content()).append('\n');
        }
        return sb.toString();
    }

    private void registerMemoryConsolidationRoutineIfPresent() {
        AgentPlugin curator = agentRegistry.findByCapability(AgentCapabilities.MEMORY_CONSOLIDATION);
        if (curator != null && curator.workflowDefinition() != null) {
            backgroundLoop.registerRoutine(new RoutineSpec(
                    MEMORY_CONSOLIDATION_ROUTINE_ID,
                    curator.spec().descriptor().id(),
                    "Periodic Memory Consolidation",
                    30 * 60_000L,
                    "{\"kind\":\"memory_consolidation\"}",
                    2,
                    true));
        }
    }

    private boolean isRealtimeVisionUplinkActive() {
        return realtimeRunner != null && realtimeRunner.runtimeStateView().visionUplinkActive();
    }

    private void onVisualSceneObserved(
            @NonNull SceneObservation observation,
            @NonNull PerceivedMediaFrame sourceFrame) {
        if (observation.privacySensitive()) {
            return;
        }
        RealtimeRuntimeStateView view = realtimeRunner != null
                ? realtimeRunner.runtimeStateView()
                : RealtimeRuntimeStateView.IDLE;
        boolean userInActiveDialog = view.paused()
                || view.turnInFlight()
                || (conversationService != null && conversationService.isTextTurnActive());
        MultimodalProactivityArbiter.Decision decision = multimodalProactivityArbiter.evaluate(
                observation,
                sourceFrame.payload(),
                sourceFrame.mimeType(),
                userInActiveDialog,
                false,
                globalEnabled);
        if (decision instanceof MultimodalProactivityArbiter.Decision.Emit emit) {
            final ProactiveDeliveryEvent baseEvent = emit.event();
            final String activeSessionId = view.activeSessionId();
            proactiveComposerExecutor.execute(() -> {
                try {
                    ProactiveDeliveryEvent composedEvent = proactiveInterventionComposer.enrich(baseEvent);
                    publishEvent(TopicId.SYSTEM, activeSessionId, "visual_proactivity", composedEvent);
                    for (Consumer<ProactiveDeliveryEvent> listener : proactiveDeliveryListeners) {
                        callbackExecutor.execute(() -> listener.accept(composedEvent));
                    }
                    deliverProactiveEventToKernelChannels(composedEvent);
                } catch (RuntimeException ex) {
                    logger.w(TAG, "Async proactive intervention composition failed: " + ex.getMessage());
                }
            });
        }
    }

    private void deliverProactiveEventToKernelChannels(@NonNull ProactiveDeliveryEvent event) {
        Set<ProactiveDeliveryChannel> channels = event.targetChannels();
        boolean deliverVoice = channels.contains(ProactiveDeliveryChannel.VOICE_WHISPER);
        boolean deliverCard = channels.contains(ProactiveDeliveryChannel.CHAT_TIMELINE_CARD);
        if (!deliverVoice && !deliverCard) {
            return;
        }
        actorExecutor.execute(() -> {
            boolean dispatchedToRealtime = false;
            if (deliverVoice && realtimeRunner != null) {
                RealtimeRuntimeStateView rtView = realtimeRunner.runtimeStateView();
                if (rtView.running() && !rtView.paused() && !rtView.turnInFlight()) {
                    realtimeRunner.handleSignal(new SessionSignal.DeliverProactiveCompanion(
                            event.eventId(),
                            event.domain(),
                            event.composedMessage(),
                            event.urgency(),
                            event.triggerImageBytes(),
                            event.triggerImageMimeType()));
                    dispatchedToRealtime = true;
                }
            }
            // Single Source of Truth: when the active realtime session already took ownership
            // of delivering and recording this proactive event (with its exact triggerImageBytes),
            // do NOT also write a duplicate card to the persisted text session store.
            if (deliverCard && conversationService != null && !dispatchedToRealtime) {
                conversationService.recordProactiveCard(event);
            }
        });
    }

    private void recordHighValueSceneEpisode(@NonNull SceneObservation observation) {
        if (!memoryService.isEnabled() || observation.privacySensitive()) {
            return;
        }
        StringBuilder content = new StringBuilder("[Visual Scene] ")
                .append(observation.environment())
                .append(" | ")
                .append(observation.userActivity())
                .append(": ")
                .append(observation.sceneSummary());
        if (!observation.visibleText().isEmpty()) {
            content.append(" | visible_text: ").append(String.join("; ", observation.visibleText()));
        }
        double importance = "major".equalsIgnoreCase(observation.sceneChange()) ? 0.65 : 0.45;
        long ts = observation.observedAtMs() > 0L ? observation.observedAtMs() : clock.nowMs();
        memoryService.recordEpisode(new MemoryEpisode(
                "ep_vis_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10),
                "continuous_visual_scene",
                "visual_observer",
                Modality.IMAGE,
                "observer",
                content.toString(),
                importance,
                false,
                ts));
    }

    private void onWorkflowApprovalRequested(@NonNull PendingApproval approval) {
        approvalRouter.recordWorkflowApproval(approval);
        actorExecutor.execute(() -> {
            publishEvent(TopicId.TOOL, approval.sessionId(), approval.agentId(), approval);
            publishRuntimeSnapshot();
        });
    }
}
