package com.yovo.biz_agent.internal.kernel.runtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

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
import com.yovo.biz_agent.internal.kernel.background.BackgroundLoopRunner;
import com.yovo.biz_agent.internal.kernel.cognition.DualBrainCoordinator;
import com.yovo.biz_agent.internal.kernel.cognition.WorkingBeliefState;
import com.yovo.biz_agent.internal.kernel.context.CalibratedTokenMeter;
import com.yovo.biz_agent.internal.kernel.context.CompactionCheckpointStore;
import com.yovo.biz_agent.internal.kernel.context.ContextAssembler;
import com.yovo.biz_agent.internal.kernel.context.ToolResultCleaner;
import com.yovo.biz_agent.internal.kernel.core.GuardrailEvaluator;
import com.yovo.biz_agent.internal.kernel.core.ReasonerEscalator;
import com.yovo.biz_agent.internal.kernel.core.ReasoningLoop;
import com.yovo.biz_agent.internal.kernel.core.RunCoordinator;
import com.yovo.biz_agent.internal.kernel.core.SubAgentRunner;
import com.yovo.biz_agent.internal.kernel.memory.DefaultMemoryService;
import com.yovo.biz_agent.internal.kernel.memory.MemoryTools;
import com.yovo.biz_agent.internal.kernel.memory.SleepTimeConsolidator;
import com.yovo.biz_agent.internal.kernel.model.ModelRouter;
import com.yovo.biz_agent.internal.kernel.perception.MediaPerceptionHub;
import com.yovo.biz_agent.internal.kernel.realtime.RealtimeRunner;
import com.yovo.biz_agent.internal.kernel.security.GuardrailChain;
import com.yovo.biz_agent.internal.kernel.security.ToolDispatcher;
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
import com.yovo.biz_agent.internal.kernel.turn.TurnRunner;
import com.yovo.biz_agent.internal.kernel.wakeup.ProactivityEngine;
import com.yovo.biz_agent.internal.kernel.wakeup.WakeupEngine;
import com.yovo.biz_agent.internal.kernel.workflow.DurableWorkflowCheckpointStore;
import com.yovo.biz_agent.internal.kernel.workflow.SuperstepWorkflowEngine;
import com.yovo.biz_agent.internal.kernel.workflow.WorkflowRunner;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentEventBus;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.AgentRegistry;
import com.yovo.biz_agent.internal.port.ArtifactSpillPort;
import com.yovo.biz_agent.internal.port.CheckpointStore;
import com.yovo.biz_agent.internal.port.KeepAlivePort;
import com.yovo.biz_agent.internal.port.MemoryService;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.internal.port.ResourceRegistry;
import com.yovo.biz_agent.internal.port.SessionStore;
import com.yovo.biz_agent.internal.port.SkillRegistry;
import com.yovo.biz_agent.internal.port.TokenCounterPort;
import com.yovo.biz_agent.internal.port.ToolPort;
import com.yovo.biz_agent.internal.port.ToolRegistry;
import com.yovo.biz_agent.model.agent.AgentArchetype;
import com.yovo.biz_agent.model.agent.HostPersonaOverride;
import com.yovo.biz_agent.model.agent.Modality;
import com.yovo.biz_agent.model.background.BackgroundTask;
import com.yovo.biz_agent.model.background.RoutineSpec;
import com.yovo.biz_agent.model.media.MediaModality;
import com.yovo.biz_agent.model.media.MediaPerceptionSnapshot;
import com.yovo.biz_agent.model.memory.CoreMemoryBlock;
import com.yovo.biz_agent.model.memory.MemoryBackendMode;
import com.yovo.biz_agent.model.memory.MemoryEpisode;
import com.yovo.biz_agent.model.memory.MemoryHit;
import com.yovo.biz_agent.model.memory.MemoryQuery;
import com.yovo.biz_agent.model.model.ModelCandidate;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ModelRequirement;
import com.yovo.biz_agent.model.model.ModelResolution;
import com.yovo.biz_agent.model.model.ModelRole;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.session.AgentDuplex;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentRuntimeSnapshot;
import com.yovo.biz_agent.model.session.AgentSessionSnapshot;
import com.yovo.biz_agent.model.session.AgentSessionSummary;
import com.yovo.biz_agent.model.session.AgentTurnState;
import com.yovo.biz_agent.model.session.AudioGateState;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.session.ExecutionChannel;
import com.yovo.biz_agent.model.session.HandoffOptions;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;
import com.yovo.biz_agent.model.session.SessionPhase;
import com.yovo.biz_agent.model.session.TransportState;
import com.yovo.biz_agent.model.telemetry.AgentSpan;
import com.yovo.biz_agent.model.telemetry.EventEnvelope;
import com.yovo.biz_agent.model.telemetry.TopicId;
import com.yovo.biz_agent.model.tool.ApprovalDecisionKind;
import com.yovo.biz_agent.model.tool.ApprovalResolution;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.tool.SkillDescriptor;
import com.yovo.biz_agent.model.tool.ToolCallOutput;
import com.yovo.biz_agent.model.tool.ToolCallRequest;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolPolicy;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.model.wakeup.EndpointCapabilities;
import com.yovo.biz_agent.model.wakeup.EndpointTrigger;
import com.yovo.biz_agent.model.wakeup.ProactivityPolicy;
import com.yovo.biz_agent.model.wakeup.WakeupPolicy;
import com.yovo.biz_agent.model.wakeup.WakeupStandbyStatus;
import com.yovo.biz_agent.model.workflow.WorkflowCommand;
import com.yovo.biz_agent.model.workflow.WorkflowStateSnapshot;
import com.yovo.biz_agent.spi.AgentPlugin;
import com.yovo.biz_agent.spi.Guardrail;
import com.yovo.biz_agent.spi.ResourceProvider;
import com.yovo.biz_agent.spi.SubAgentSpec;
import com.yovo.biz_agent.spi.ToolExecutor;
import com.yovo.biz_agent.spi.WakeupDetector;
import com.yovo.biz_agent.spi.WorkflowDefinition;
import com.yovo.biz_agent.spi.WorkflowExecutionContext;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 单线程 Serial Actor 核心引擎（藏于 {@code internal/kernel/runtime}），
 * 对外仅通过 7 个窄职责 ISP 句柄投影，彻底杜绝 God Interface 暴露。
 */
public final class AgentRuntimeCore {

    private static final String TAG = "AgentRuntimeCore";

    private final AgentRegistry agentRegistry;
    private final ToolRegistry toolRegistry;
    private final ResourceRegistry resourceRegistry;
    private final SkillRegistry skillRegistry;
    private final ModelPoolPort modelPool;
    private final ModelRouter modelRouter;
    private final SessionStore sessionStore;
    private final CheckpointStore checkpointStore;
    private final MemoryService memoryService;
    private final GuardrailChain guardrailChain;
    private final ToolDispatcher toolDispatcher;
    private final ToolEngineImpl toolEngine;
    private final SkillEngineImpl skillEngine;
    private final SuperstepWorkflowEngine superstepWorkflowEngine;
    private final RunCoordinator runCoordinator;
    @Nullable
    private final SleepTimeConsolidator sleepTimeConsolidator;
    private final Map<String, PendingApproval> workflowPendingApprovals = new ConcurrentHashMap<>();
    private final AgentEventBus eventBus;
    private final AgentTracer tracer;
    private final AgentClock clock;
    private final AgentLogger logger;
    private final Executor actorExecutor;
    private final Executor callbackExecutor;
    private final ChannelArbiter channelArbiter = new ChannelArbiter();

    private final RealtimeRunner realtimeRunner;
    private final TurnRunner turnRunner;
    private final WorkflowRunner workflowRunner;
    private final ProactivityEngine proactivityEngine;
    private final WakeupEngine wakeupEngine;
    private final BackgroundLoopRunner backgroundLoop;
    private final WorkingBeliefState workingBeliefState;
    private final DualBrainCoordinator dualBrainCoordinator;
    private final MediaPerceptionHub mediaPerceptionHub;

    private final CopyOnWriteArrayList<RuntimeObserver> observers = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<WakeupApi.WakeupListener> wakeupListeners = new CopyOnWriteArrayList<>();

    private volatile boolean globalEnabled = true;
    private volatile boolean networkAvailable = true;
    private volatile AgentRuntimeSnapshot currentSnapshot;

    // 仅 actorExecutor 单线程访问
    @Nullable
    private AgentSessionSnapshot realtimeSnapshot;
    @Nullable
    private AgentSessionSnapshot textSnapshot;
    private List<AgentSessionSummary> sessionHistory = List.of();
    private long revision;

    // 10 个窄职责 ISP 对外投影句柄
    private final RealtimeChannelApi realtimeApi;
    private final ConversationApi conversationApi;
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
            @NonNull SkillRegistry skillRegistry,
            @NonNull ModelPoolPort modelPool,
            @NonNull ModelRouter modelRouter,
            @NonNull ModelGatewayPort modelGateway,
            @NonNull SessionStore sessionStore,
            @NonNull CheckpointStore checkpointStore,
            @NonNull MemoryService memoryService,
            @NonNull GuardrailChain guardrailChain,
            @NonNull KeepAlivePort keepAlivePort,
            @NonNull AgentEventBus eventBus,
            @NonNull AgentTracer tracer,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @NonNull Executor actorExecutor,
            @NonNull Executor ioExecutor,
            @NonNull ScheduledExecutorService timerExecutor,
            @NonNull Executor callbackExecutor) {
        this(agentRegistry, toolRegistry, resourceRegistry, skillRegistry,
                modelPool, modelRouter, modelGateway, sessionStore, checkpointStore,
                memoryService, guardrailChain, keepAlivePort, eventBus, tracer,
                clock, logger, actorExecutor, ioExecutor, timerExecutor, callbackExecutor,
                HostPersonaOverride.NONE);
    }

    public AgentRuntimeCore(
            @NonNull AgentRegistry agentRegistry,
            @NonNull ToolRegistry toolRegistry,
            @NonNull ResourceRegistry resourceRegistry,
            @NonNull SkillRegistry skillRegistry,
            @NonNull ModelPoolPort modelPool,
            @NonNull ModelRouter modelRouter,
            @NonNull ModelGatewayPort modelGateway,
            @NonNull SessionStore sessionStore,
            @NonNull CheckpointStore checkpointStore,
            @NonNull MemoryService memoryService,
            @NonNull GuardrailChain guardrailChain,
            @NonNull KeepAlivePort keepAlivePort,
            @NonNull AgentEventBus eventBus,
            @NonNull AgentTracer tracer,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @NonNull Executor actorExecutor,
            @NonNull Executor ioExecutor,
            @NonNull ScheduledExecutorService timerExecutor,
            @NonNull Executor callbackExecutor,
            @NonNull HostPersonaOverride hostPersona) {
        this(agentRegistry, toolRegistry, resourceRegistry, skillRegistry,
                modelPool, modelRouter, modelGateway, sessionStore, checkpointStore,
                memoryService, guardrailChain, keepAlivePort, eventBus, tracer,
                clock, logger, actorExecutor, ioExecutor, timerExecutor, callbackExecutor,
                hostPersona, null, null);
    }

    public AgentRuntimeCore(
            @NonNull AgentRegistry agentRegistry,
            @NonNull ToolRegistry toolRegistry,
            @NonNull ResourceRegistry resourceRegistry,
            @NonNull SkillRegistry skillRegistry,
            @NonNull ModelPoolPort modelPool,
            @NonNull ModelRouter modelRouter,
            @NonNull ModelGatewayPort modelGateway,
            @NonNull SessionStore sessionStore,
            @NonNull CheckpointStore checkpointStore,
            @NonNull MemoryService memoryService,
            @NonNull GuardrailChain guardrailChain,
            @NonNull KeepAlivePort keepAlivePort,
            @NonNull AgentEventBus eventBus,
            @NonNull AgentTracer tracer,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @NonNull Executor actorExecutor,
            @NonNull Executor ioExecutor,
            @NonNull ScheduledExecutorService timerExecutor,
            @NonNull Executor callbackExecutor,
            @NonNull HostPersonaOverride hostPersona,
            @Nullable File storageRootDir,
            @Nullable TokenCounterPort tokenCounterPort) {
        this.agentRegistry = Objects.requireNonNull(agentRegistry, "agentRegistry");
        this.toolRegistry = Objects.requireNonNull(toolRegistry, "toolRegistry");
        this.resourceRegistry = Objects.requireNonNull(resourceRegistry, "resourceRegistry");
        this.skillRegistry = Objects.requireNonNull(skillRegistry, "skillRegistry");
        this.modelPool = Objects.requireNonNull(modelPool, "modelPool");
        this.modelRouter = Objects.requireNonNull(modelRouter, "modelRouter");
        this.sessionStore = Objects.requireNonNull(sessionStore, "sessionStore");
        this.checkpointStore = Objects.requireNonNull(checkpointStore, "checkpointStore");
        this.memoryService = Objects.requireNonNull(memoryService, "memoryService");
        this.guardrailChain = Objects.requireNonNull(guardrailChain, "guardrailChain");
        this.eventBus = Objects.requireNonNull(eventBus, "eventBus");
        this.tracer = Objects.requireNonNull(tracer, "tracer");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.actorExecutor = Objects.requireNonNull(actorExecutor, "actorExecutor");
        this.callbackExecutor = Objects.requireNonNull(callbackExecutor, "callbackExecutor");

        // Engine 05: 统一 Tool Engine 治理中枢（Schema 校验 / 因果读写屏障 / 熔断限流 / HITL / 产物溢出）
        ArtifactSpillPort spillPort = storageRootDir != null
                ? new FileArtifactSpillStore(new File(storageRootDir, "artifacts"), logger)
                : new InMemoryArtifactSpillStore();
        this.toolEngine = new ToolEngineImpl(
                toolRegistry,
                new ToolNamespaceResolver(),
                new ToolCircuitBreaker(clock),
                new ToolRateLimiter(clock),
                new HitlPolicyEngine(clock, timerExecutor),
                new ToolBatchScheduler(ioExecutor),
                guardrailChain,
                spillPort,
                eventBus,
                clock,
                logger,
                ioExecutor,
                timerExecutor,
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
                actorExecutor.execute(AgentRuntimeCore.this::publishRuntimeSnapshot);
            }
        });

        this.toolDispatcher = new ToolDispatcher(ioExecutor, timerExecutor, clock, logger);
        this.toolDispatcher.setApprovalListener(new ToolDispatcher.ApprovalListener() {
            @Override
            public void onApprovalRequested(@NonNull PendingApproval approval) {
                actorExecutor.execute(() -> {
                    publishEvent(TopicId.TOOL, approval.sessionId(), approval.agentId(), approval);
                    publishRuntimeSnapshot();
                });
            }

            @Override
            public void onApprovalResolved(@NonNull String approvalId) {
                actorExecutor.execute(AgentRuntimeCore.this::publishRuntimeSnapshot);
            }
        });

        // Engine 04: Skill Engine（agentskills.io 三阶渐进式披露 + 动态工具依赖联动）
        this.skillEngine = new SkillEngineImpl(clock, logger);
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

        // Engine 03: 持久化 L0 WorkingBeliefState + Sleep-Time 潜意识异步巩固器
        this.workingBeliefState = storageRootDir != null
                ? new WorkingBeliefState(clock, new File(storageRootDir, "working_belief.json"), logger)
                : new WorkingBeliefState(clock);
        if (memoryService instanceof DefaultMemoryService defaultMem) {
            this.sleepTimeConsolidator = new SleepTimeConsolidator(
                    defaultMem.underlyingStore(),
                    defaultMem.conflictResolver(),
                    defaultMem.embeddingWorker(),
                    null,
                    clock,
                    logger,
                    timerExecutor,
                    180_000L,
                    10,
                    50);
        } else {
            this.sleepTimeConsolidator = null;
        }

        this.mediaPerceptionHub = new MediaPerceptionHub(clock);
        this.mediaPerceptionHub.setObserverHook(frame -> {
            String note = frame.modality().name().toLowerCase() + " perceived from " + frame.sourceId();
            if (frame.textSummary() != null && !frame.textSummary().isBlank()) {
                note = note + ": " + frame.textSummary();
            }
            workingBeliefState.recordPerceptionNote(note);
        });

        // Engine 02: Context Engine（三区结构化 PromptBlock / 校准计量 / 工具清理 / 持久化增量压缩）
        CompactionCheckpointStore compactionStore = storageRootDir != null
                ? CompactionCheckpointStore.fileBacked(storageRootDir, logger)
                : CompactionCheckpointStore.inMemory();
        CalibratedTokenMeter tokenMeter = new CalibratedTokenMeter(tokenCounterPort);
        ContextAssembler contextAssembler = ContextAssembler.builder(memoryService, resourceRegistry)
                .hostPersona(Objects.requireNonNull(hostPersona, "hostPersona"))
                .legacySkillRegistry(skillRegistry)
                .skillPort(this.skillEngine)
                .beliefSupplier(workingBeliefState::snapshot)
                .tokenMeter(tokenMeter)
                .cleanerConfig(ToolResultCleaner.Config.DEFAULT)
                .checkpointStore(compactionStore)
                .clock(clock)
                .build();

        this.workflowRunner = new WorkflowRunner(checkpointStore, memoryService, tracer, clock, logger, ioExecutor);
        this.proactivityEngine = new ProactivityEngine(clock);
        this.backgroundLoop = new BackgroundLoopRunner(clock, logger, ioExecutor, timerExecutor,
                new BackgroundLoopRunner.Listener() {
                    @Override
                    public void onTaskCompleted(@NonNull BackgroundTask task, int urgency) {
                        workingBeliefState.upsertTask(task.taskId(), task.description(), task.status().name());
                        if (task.status() == BackgroundTask.Status.COMPLETED
                                && task.resultSummary() != null && !task.resultSummary().isBlank()) {
                            workingBeliefState.addInsight(task.taskId(), "background:" + task.agentId(),
                                    task.resultSummary(), urgency);
                        }
                        String payload = "{\"taskId\":\"" + task.taskId()
                                + "\",\"status\":\"" + task.status().name()
                                + "\",\"summary\":\"" + (task.resultSummary() != null ? task.resultSummary() : "") + "\"}";
                        wakeupEngine.dispatch(new EndpointTrigger.ProactiveEvent(
                                "background_task:" + task.agentId(), payload, urgency));
                        actorExecutor.execute(AgentRuntimeCore.this::publishRuntimeSnapshot);
                    }

                    @Override
                    public void onRoutineTriggered(@NonNull RoutineSpec routine) {
                        AgentPlugin plugin = agentRegistry.find(routine.agentId());
                        if (plugin != null && plugin.workflowGraph() != null) {
                            workflowRunner.launch(plugin, Map.of("routineId", routine.routineId()));
                            return;
                        }
                        wakeupEngine.dispatch(new EndpointTrigger.ProactiveEvent(
                                "routine:" + routine.routineId(), routine.payloadJson(), routine.urgency()));
                    }
                });
        this.dualBrainCoordinator = new DualBrainCoordinator(
                workingBeliefState, backgroundLoop, modelRouter, modelGateway, memoryService, logger);

        // Engine 01: Agent Core（10 态统一 ReasoningLoop + SubAgentRunner + RunCoordinator）
        GuardrailEvaluator coreGuardrail = guardrailChain::evaluateChain;
        ReasonerEscalator coreEscalator = escReq -> {
            String taskId = dualBrainCoordinator.escalateGoal(
                    escReq.sessionId(), escReq.agentId(), escReq.goal(),
                    escReq.extraContext(), null, escReq.urgency());
            if (taskId.isBlank()) {
                return CompletableFuture.completedFuture(
                        ReasonerEscalator.EscalationResult.failure(
                                AgentError.of(AgentError.Kind.UPSTREAM_UNAVAILABLE, "REASONER_UNAVAILABLE")));
            }
            return CompletableFuture.completedFuture(
                    ReasonerEscalator.EscalationResult.success(
                            "Escalated asynchronously to System 2 reasoner (taskId=" + taskId + ")",
                            com.yovo.biz_agent.model.session.AgentUsage.EMPTY));
        };
        SubAgentRunner subAgentRunner = new SubAgentRunner(
                contextAssembler, this.toolEngine, modelGateway, modelRouter, agentRegistry,
                clock, logger, coreGuardrail, coreEscalator, hostPersona, ioExecutor);
        ReasoningLoop reasoningLoop = new ReasoningLoop(
                contextAssembler, this.toolEngine, modelGateway, modelRouter, agentRegistry,
                sessionStore, subAgentRunner, clock, logger, coreGuardrail, coreEscalator, hostPersona);
        this.runCoordinator = new RunCoordinator(reasoningLoop, this.toolEngine, clock, logger, ioExecutor);

        this.turnRunner = new TurnRunner(
                modelRouter, modelPool, modelGateway, this.toolEngine, contextAssembler,
                this.skillEngine, agentRegistry, hostPersona, guardrailChain, sessionStore, memoryService,
                tracer, clock, logger, actorExecutor,
                (snap, historyChanged) -> {
                    this.textSnapshot = snap;
                    if (historyChanged) {
                        this.sessionHistory = sessionStore.listSummaries();
                    }
                    publishRuntimeSnapshot();
                },
                (sessId, agId, goal, extraCtx, urgency) ->
                        dualBrainCoordinator.escalateGoal(sessId, agId, goal, extraCtx, null, urgency),
                () -> {
                    if (sleepTimeConsolidator != null) {
                        sleepTimeConsolidator.onUserActivityResumed();
                    }
                });

        // Engine 07: Superstep Workflow Engine（强类型 Checkpointer + 并行扇出扇入 + Saga + 一等 interrupt()）
        DurableWorkflowCheckpointStore wfStore = storageRootDir != null
                ? DurableWorkflowCheckpointStore.atomicFile(new File(storageRootDir, "workflow_checkpoints").toPath())
                : DurableWorkflowCheckpointStore.inMemory();
        this.memoryApi = buildMemoryApi();
        this.superstepWorkflowEngine = SuperstepWorkflowEngine.builder()
                .checkpointStore(wfStore)
                .clock(clock)
                .logger(logger)
                .eventBus(eventBus)
                .memoryApi(this.memoryApi)
                .modelInvoker(req -> invokeWorkflowModel(modelRouter, modelGateway, req))
                .toolInvoker((toolName, argsJson) -> invokeWorkflowTool(this.toolEngine, toolName, argsJson))
                .subAgentInvoker(req -> invokeWorkflowSubAgent(subAgentRunner, req))
                .approvalPublisher(approval -> {
                    workflowPendingApprovals.put(approval.approvalId(), approval);
                    actorExecutor.execute(() -> {
                        publishEvent(TopicId.TOOL, approval.sessionId(), approval.agentId(), approval);
                        publishRuntimeSnapshot();
                    });
                })
                .build();

        this.realtimeRunner = new RealtimeRunner(
                modelRouter, modelPool, modelGateway, toolRegistry, toolDispatcher,
                resourceRegistry, mediaPerceptionHub, contextAssembler, guardrailChain, memoryService, keepAlivePort,
                hostPersona, proactivityEngine, backgroundLoop, dualBrainCoordinator, tracer, clock, logger, actorExecutor, timerExecutor,
                new RealtimeRunner.Callback() {
                    @Override
                    public void onRealtimeSnapshot(@Nullable AgentSessionSnapshot snapshot) {
                        realtimeSnapshot = snapshot;
                        publishRuntimeSnapshot();
                    }

                    @Override
                    public void onFinalizedTurns(@NonNull String agentId, @NonNull List<AgentMessage> messages) {
                        turnRunner.appendExternalTurns(agentId, messages, null);
                    }

                    @Override
                    public void onHandoffRequested(@NonNull String sessionId, @NonNull String targetCapabilityOrAgentId) {
                        AgentPlugin target = agentRegistry.find(targetCapabilityOrAgentId);
                        if (target == null) {
                            target = agentRegistry.findByCapability(targetCapabilityOrAgentId);
                        }
                        if (target != null) {
                            handoffInternal(sessionId, target.spec().descriptor().id(), HandoffOptions.PRESERVE_STREAMS);
                        }
                    }
                });

        this.wakeupEngine = new WakeupEngine(proactivityEngine, clock, logger, new WakeupEngine.Actions() {
            @Override
            public boolean isGlobalEnabled() {
                return globalEnabled;
            }

            @Override
            public boolean isRealtimeActive() {
                return realtimeRunner.isRunning();
            }

            @Override
            public boolean isUserInActiveTurn() {
                // 暂停态下视为抑制主动打扰，防止后台任务唤醒已暂停会话
                return realtimeRunner.isPaused() || realtimeRunner.isTurnInFlight();
            }

            @Override
            public void onExplicitSessionRequested(@NonNull String endpointId, boolean singleTurn, boolean interactiveUi) {
                publishEvent(TopicId.SESSION, realtimeRunner.activeSessionId(), endpointId,
                        "TRIGGER_EXPLICIT_START:" + singleTurn);
            }

            @Override
            public void onExplicitSessionStopped(@NonNull String endpointId, @NonNull EndpointTrigger.StopReason reason) {
                publishEvent(TopicId.SESSION, realtimeRunner.activeSessionId(), endpointId,
                        "TRIGGER_EXPLICIT_STOP:" + reason.name());
            }

            @Override
            public void onHybridWakeupAccepted(
                    @NonNull String endpointId,
                    @Nullable String keyword,
                    float confidence,
                    @NonNull byte[] preRollPcm16,
                    int sampleRateHz) {
                publishEvent(TopicId.SESSION, realtimeRunner.activeSessionId(), endpointId,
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
                publishEvent(TopicId.SESSION, realtimeRunner.activeSessionId(), endpointId,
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
                publishEvent(TopicId.SESSION, realtimeRunner.activeSessionId(), endpointId,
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
                publishEvent(TopicId.SYSTEM, realtimeRunner.activeSessionId(), endpointId,
                        "AMBIENT_STREAM:" + activeModalities);
            }

            @Override
            public void onProactiveEventAllowed(@NonNull String source, @NonNull String payloadJson, int urgency) {
                actorExecutor.execute(() -> {
                    if (realtimeRunner.isActivelyRunning()) {
                        realtimeRunner.handleSignal(new SessionSignal.SendContent(
                                "proactive:" + source,
                                "[Proactive Event from " + source + "] " + payloadJson));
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
                    publishEvent(TopicId.SYSTEM, realtimeRunner.activeSessionId(), source,
                            "PROACTIVE_ALLOWED:" + urgency);
                });
            }

            @Override
            public void onProactiveEventSuppressed(@NonNull String source, @NonNull String payloadJson, @NonNull String reason) {
                if (memoryService.isEnabled()) {
                    long now = clock.nowMs();
                    memoryService.recordEpisode(new MemoryEpisode(
                            "ep_pro_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10),
                            "proactive_ambient",
                            source,
                            Modality.TEXT,
                            "system",
                            "[Suppressed:" + reason + "] " + payloadJson,
                            0.35,
                            false,
                            now));
                }
            }

            @Override
            public void onEndpointDisconnected(@NonNull String endpointId) {
                publishEvent(TopicId.SYSTEM, realtimeRunner.activeSessionId(), endpointId, "ENDPOINT_DISCONNECTED");
            }
        });

        this.currentSnapshot = new AgentRuntimeSnapshot(
                globalEnabled, networkAvailable, memoryService.mode(), wakeupEngine.standbyStatus(),
                null, null, List.of(), List.of(), workingBeliefState.snapshot(), 0L);

        this.realtimeApi = buildRealtimeApi();
        this.conversationApi = buildConversationApi();
        this.workflowApi = buildWorkflowApi();
        this.modelRoutingApi = buildModelRoutingApi();
        this.extensionApi = buildExtensionApi();
        this.governanceApi = buildGovernanceApi();
        this.wakeupApi = buildWakeupApi();
        this.skillApi = this.skillEngine;
        this.runApi = this.runCoordinator;

        this.toolRegistry.addChangeListener(() -> actorExecutor.execute(() -> {
            if (realtimeRunner.isRunning()) {
                realtimeRunner.onToolsChanged();
            }
        }));

        actorExecutor.execute(() -> {
            this.sessionHistory = sessionStore.listSummaries();
            publishRuntimeSnapshot();
        });
    }

    @NonNull
    public RealtimeChannelApi realtime() {
        return realtimeApi;
    }

    @NonNull
    public ConversationApi conversations() {
        return conversationApi;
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
    public ToolPort toolPort() {
        return toolEngine;
    }

    @Nullable
    public SleepTimeConsolidator sleepTimeConsolidator() {
        return sleepTimeConsolidator;
    }

    public void shutdown() {
        backgroundLoop.shutdown();
        superstepWorkflowEngine.shutdown();
        runCoordinator.shutdown("Platform shutdown");
        if (sleepTimeConsolidator != null) {
            sleepTimeConsolidator.close();
        }
        wakeupListeners.clear();
        actorExecutor.execute(() -> {
            realtimeRunner.close();
            turnRunner.stopGeneration();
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

    // ---- 7 个窄职责 ISP 句柄构造 ----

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
                    if (sessionId.equals(realtimeRunner.activeSessionId())) {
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
                    if (sessionId.equals(realtimeRunner.activeSessionId())) {
                        realtimeRunner.close();
                        publishEvent(TopicId.SESSION, sessionId, null, "REALTIME_CLOSED");
                    }
                });
            }
        };
    }

    private ConversationApi buildConversationApi() {
        return new ConversationApi() {
            @NonNull
            @Override
            public String create(@NonNull String agentId) {
                String id = "sess_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
                actorExecutor.execute(() -> {
                    AgentPlugin plugin = agentRegistry.find(agentId);
                    if (plugin != null) {
                        turnRunner.openOrLoad(id, plugin);
                    }
                });
                return id;
            }

            @Override
            public void openOrLoad(@NonNull String sessionId, @NonNull String defaultAgentId) {
                actorExecutor.execute(() -> {
                    AgentPlugin plugin = agentRegistry.find(defaultAgentId);
                    if (plugin != null) {
                        turnRunner.openOrLoad(sessionId, plugin);
                    }
                });
            }

            @Override
            public void sendUserMessage(@NonNull String sessionId, @NonNull List<ContentPart> parts, @Nullable ModelRef modelOverride) {
                actorExecutor.execute(() -> {
                    AgentSessionSnapshot snap = turnRunner.currentSnapshot();
                    String agentId = snap != null ? snap.activeAgentId() : null;
                    AgentPlugin plugin = agentId != null ? agentRegistry.find(agentId) : null;
                    if (plugin == null) {
                        plugin = agentRegistry.findByCapability("text_chat");
                    }
                    if (plugin == null) {
                        logger.w(TAG, "No text chat agent registered");
                        return;
                    }
                    if (snap == null || !snap.sessionId().equals(sessionId)) {
                        turnRunner.openOrLoad(sessionId, plugin);
                    }
                    turnRunner.submitUserMessage(plugin, parts, modelOverride, globalEnabled, networkAvailable);
                });
            }

            @Override
            public void stopGeneration(@NonNull String sessionId) {
                actorExecutor.execute(turnRunner::stopGeneration);
            }

            @Override
            public void regenerateLastTurn(@NonNull String sessionId, @Nullable ModelRef modelOverride) {
                actorExecutor.execute(() -> {
                    AgentPlugin plugin = resolveActiveTextPlugin();
                    if (plugin != null) {
                        turnRunner.regenerateLastTurn(plugin, modelOverride);
                    }
                });
            }

            @Override
            public void continueGeneration(@NonNull String sessionId, @Nullable ModelRef modelOverride) {
                actorExecutor.execute(() -> {
                    AgentPlugin plugin = resolveActiveTextPlugin();
                    if (plugin != null) {
                        turnRunner.continueGeneration(plugin, modelOverride);
                    }
                });
            }

            @Override
            public void editAndBranch(@NonNull String sessionId, @NonNull String userMessageId,
                                      @NonNull List<ContentPart> newParts, @Nullable ModelRef modelOverride) {
                actorExecutor.execute(() -> {
                    AgentPlugin plugin = resolveActiveTextPlugin();
                    if (plugin != null) {
                        turnRunner.editAndBranch(plugin, userMessageId, newParts, modelOverride);
                    }
                });
            }

            @Override
            public void deleteMessage(@NonNull String sessionId, @NonNull String messageId) {
                actorExecutor.execute(() -> {
                    turnRunner.deleteMessage(sessionId, messageId);
                    sessionHistory = sessionStore.listSummaries();
                    publishRuntimeSnapshot();
                });
            }

            @Override
            public void rename(@NonNull String sessionId, @NonNull String newTitle) {
                actorExecutor.execute(() -> {
                    turnRunner.renameSession(sessionId, newTitle);
                    sessionHistory = sessionStore.listSummaries();
                    publishRuntimeSnapshot();
                });
            }

            @Override
            public void delete(@NonNull String sessionId) {
                actorExecutor.execute(() -> {
                    AgentPlugin fallback = resolveActiveTextPlugin();
                    if (fallback != null) {
                        turnRunner.deleteSession(sessionId, fallback);
                    } else {
                        sessionStore.delete(sessionId);
                    }
                    sessionHistory = sessionStore.listSummaries();
                    publishRuntimeSnapshot();
                });
            }

            @Override
            public void clearAll(@NonNull String defaultAgentId) {
                actorExecutor.execute(() -> {
                    for (AgentSessionSummary s : sessionStore.listSummaries()) {
                        sessionStore.delete(s.sessionId());
                    }
                    AgentPlugin plugin = agentRegistry.find(defaultAgentId);
                    if (plugin == null) {
                        plugin = resolveActiveTextPlugin();
                    }
                    if (plugin != null) {
                        turnRunner.createSession(plugin);
                    }
                    sessionHistory = sessionStore.listSummaries();
                    publishRuntimeSnapshot();
                });
            }

            @Override
            public void refreshHistory() {
                actorExecutor.execute(() -> {
                    sessionHistory = sessionStore.listSummaries();
                    publishRuntimeSnapshot();
                });
            }
        };
    }

    private WorkflowApi buildWorkflowApi() {
        return new WorkflowApi() {
            @NonNull
            @Override
            public String launch(@NonNull String agentId, @NonNull Map<String, Object> inputs) {
                AgentPlugin plugin = agentRegistry.find(agentId);
                if (plugin == null) {
                    throw new IllegalArgumentException("Unknown workflow agent: " + agentId);
                }
                return workflowRunner.launch(plugin, inputs);
            }

            @Override
            public void resume(@NonNull String runId, @NonNull Map<String, Object> approvalDelta) {
                CheckpointStore.Checkpoint cp = checkpointStore.load(runId);
                if (cp == null) {
                    logger.w(TAG, "No checkpoint for workflow resume runId=" + runId);
                    return;
                }
                AgentPlugin plugin = agentRegistry.find(cp.agentId());
                if (plugin == null) {
                    logger.w(TAG, "Workflow agent not found for resume: " + cp.agentId());
                    return;
                }
                workflowRunner.resume(runId, plugin, approvalDelta);
            }

            @Override
            public void resolveToolApproval(@NonNull String approvalId, boolean approved, @Nullable String modifiedArgsJson) {
                actorExecutor.execute(() -> {
                    PendingApproval wfPending = workflowPendingApprovals.remove(approvalId);
                    if (wfPending != null) {
                        if (approved) {
                            Object payload = modifiedArgsJson != null ? modifiedArgsJson : Boolean.TRUE;
                            superstepWorkflowEngine.resume(
                                    wfPending.sessionId(),
                                    new WorkflowCommand.Resume(approvalId, payload));
                        } else {
                            superstepWorkflowEngine.cancel(wfPending.sessionId(), "Approval rejected by user");
                        }
                        publishRuntimeSnapshot();
                        return;
                    }
                    ApprovalResolution resolution = approved
                            ? new ApprovalResolution(approvalId, ApprovalDecisionKind.ALLOW_ONCE, modifiedArgsJson, null)
                            : ApprovalResolution.denyOnce(approvalId, "Rejected by user");
                    if (turnRunner.resolveApproval(resolution)) {
                        return;
                    }
                    boolean resolvedByRun = false;
                    for (com.yovo.biz_agent.model.run.RunHandle activeRun : runCoordinator.listActiveRuns()) {
                        if (runCoordinator.resolveApproval(activeRun.runId(), resolution)) {
                            resolvedByRun = true;
                            break;
                        }
                    }
                    if (!resolvedByRun) {
                        if (!toolEngine.resolveApproval(resolution, null)) {
                            toolDispatcher.resolveApproval(approvalId, approved, modifiedArgsJson);
                        }
                    }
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
                workflowPendingApprovals.remove(command.interruptId());
                superstepWorkflowEngine.resume(runId, command);
                actorExecutor.execute(AgentRuntimeCore.this::publishRuntimeSnapshot);
            }

            @Override
            public void cancelGraph(@NonNull String runId, @NonNull String reason) {
                superstepWorkflowEngine.cancel(runId, reason);
            }

            @Nullable
            @Override
            public WorkflowStateSnapshot getGraphSnapshot(@NonNull String runId) {
                return superstepWorkflowEngine.getRunSnapshot(runId);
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
                return toolRegistry.register(tool);
            }

            @NonNull
            @Override
            public AgentSubscription registerTool(@NonNull String ownerId, @NonNull ToolExecutor tool) {
                return toolRegistry.register(ownerId, tool);
            }

            @NonNull
            @Override
            public AgentSubscription registerTools(@NonNull String ownerId, @NonNull List<ToolExecutor> tools) {
                return toolRegistry.replaceOwnerTools(ownerId, tools);
            }

            @Override
            public void unregisterToolsByOwner(@NonNull String ownerId) {
                toolRegistry.unregisterOwner(ownerId);
            }

            @NonNull
            @Override
            public AgentSubscription registerResource(@NonNull ResourceProvider resource) {
                return resourceRegistry.register(resource);
            }

            @NonNull
            @Override
            public AgentSubscription registerSkill(@NonNull SkillDescriptor skill, @NonNull String bodyMarkdown) {
                return skillRegistry.register(skill, bodyMarkdown);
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
                actorExecutor.execute(() -> {
                    if (!enabled && realtimeRunner.isRunning()) {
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
                    if (realtimeRunner.isRunning()) {
                        realtimeRunner.onNetworkChanged(available);
                    }
                    publishEvent(TopicId.SYSTEM, null, null, "NETWORK_ONLINE=" + available);
                    publishRuntimeSnapshot();
                });
            }

            @Override
            public void setAudioFocus(boolean focused) {
                actorExecutor.execute(() -> {
                    if (realtimeRunner.isRunning()) {
                        realtimeRunner.handleSignal(new SessionSignal.AudioFocusChanged(focused));
                    }
                });
            }

            @Override
            public void setPowerSaveMode(boolean lowPower) {
                actorExecutor.execute(() -> {
                    if (realtimeRunner.isRunning()) {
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
                    toolRegistry.replaceOwnerTools("builtin.memory", MemoryTools.createAll(memoryService));
                    AgentPlugin curator = agentRegistry.findByCapability("memory_consolidation");
                    if (curator != null && curator.workflowGraph() != null) {
                        backgroundLoop.registerRoutine(new RoutineSpec(
                                "routine.memory_consolidation",
                                curator.spec().descriptor().id(),
                                "Periodic Memory Consolidation",
                                30 * 60_000L,
                                "{\"kind\":\"memory_consolidation\"}",
                                2,
                                true));
                    }
                } else {
                    toolRegistry.unregisterOwner("builtin.memory");
                    backgroundLoop.unregisterRoutine("routine.memory_consolidation");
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
                request.initialDuplex(),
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
                emitRealtimeOpenFailure(preAllocatedId, normalized.agentId(), normalized.initialDuplex(),
                        AgentError.of(AgentError.Kind.INTERNAL, "Unknown agent: " + normalized.agentId()));
                return;
            }
            Guardrail.Result inputCheck = guardrailChain.evaluateChain(
                    plugin.spec().guardrailIds(),
                    new Guardrail.Context(
                            Guardrail.Phase.INPUT, normalized.agentId(), preAllocatedId,
                            "", globalEnabled, networkAvailable));
            if (inputCheck instanceof Guardrail.Result.Block block) {
                logger.w(TAG, "Realtime open blocked: " + block.code());
                AgentError err = new AgentError(
                        "NETWORK_OFFLINE".equals(block.code())
                                ? AgentError.Kind.NETWORK_OFFLINE : AgentError.Kind.GUARDRAIL_BLOCKED,
                        block.code(), block.reason(), false);
                emitRealtimeOpenFailure(preAllocatedId, normalized.agentId(), normalized.initialDuplex(), err);
                return;
            }
            ChannelArbiter.ActiveOccupancy current = null;
            if (realtimeRunner.isRunning()
                    && realtimeRunner.activePlugin() != null
                    && realtimeRunner.activeSessionId() != null) {
                current = new ChannelArbiter.ActiveOccupancy(
                        realtimeRunner.activeSessionId(),
                        realtimeRunner.activePlugin().spec().descriptor(),
                        normalized.reuseSessionId() != null
                                && normalized.reuseSessionId().equals(realtimeRunner.activeSessionId()));
            }
            ChannelArbiter.Decision decision = channelArbiter.arbitrate(plugin.spec().descriptor(), current);
            if (decision instanceof ChannelArbiter.Decision.HotSwapSameSession) {
                realtimeRunner.hotSwapPlugin(plugin, new HandoffOptions(
                        true, normalized.modelOverride(), normalized.initialDuplex(), null));
                publishEvent(TopicId.AGENT, realtimeRunner.activeSessionId(), normalized.agentId(), "HOT_SWAP");
                return;
            }
            if (decision instanceof ChannelArbiter.Decision.RejectBusy busy) {
                logger.w(TAG, "Channel busy occupied by " + busy.occupyingAgentId());
                emitRealtimeOpenFailure(preAllocatedId, normalized.agentId(), normalized.initialDuplex(),
                        AgentError.of(AgentError.Kind.TURN_REJECTED, "Channel occupied by " + busy.occupyingAgentId()));
                return;
            }
            List<AgentMessage> seed = textSnapshot != null ? recentTail(textSnapshot.messages(), 8) : List.of();
            String openedId = realtimeRunner.open(plugin, normalized, seed);
            publishEvent(TopicId.SESSION, openedId, normalized.agentId(), "REALTIME_OPENED");
        });
        return preAllocatedId;
    }

    private void emitRealtimeOpenFailure(
            @NonNull String sessionId,
            @NonNull String agentId,
            @NonNull AgentDuplex duplex,
            @NonNull AgentError error) {
        if (realtimeRunner.isRunning()) {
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
                duplex,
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
                null,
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
            if (realtimeRunner.isRunning() && sessionId.equals(realtimeRunner.activeSessionId())) {
                realtimeRunner.hotSwapPlugin(target, options);
                publishEvent(TopicId.AGENT, sessionId, targetAgentId, "HANDOFF_COMPLETED");
            }
        });
    }

    @Nullable
    private AgentPlugin resolveActiveTextPlugin() {
        AgentSessionSnapshot snap = turnRunner.currentSnapshot();
        if (snap != null) {
            AgentPlugin found = agentRegistry.find(snap.activeAgentId());
            if (found != null) {
                return found;
            }
        }
        return agentRegistry.findByCapability("text_chat");
    }

    private void publishRuntimeSnapshot() {
        revision++;
        List<PendingApproval> mergedApprovals = new ArrayList<>();
        mergedApprovals.addAll(toolEngine.listPendingApprovals());
        mergedApprovals.addAll(toolDispatcher.listPendingApprovals());
        mergedApprovals.addAll(workflowPendingApprovals.values());
        AgentRuntimeSnapshot next = new AgentRuntimeSnapshot(
                globalEnabled,
                networkAvailable,
                memoryService.mode(),
                wakeupEngine.standbyStatus(),
                realtimeSnapshot,
                textSnapshot,
                sessionHistory,
                List.copyOf(mergedApprovals),
                workingBeliefState.snapshot(),
                revision);
        currentSnapshot = next;
        for (RuntimeObserver observer : observers) {
            callbackExecutor.execute(() -> observer.onSnapshot(next));
        }
    }

    @NonNull
    private static WorkflowExecutionContext.ModelInvocationResult invokeWorkflowModel(
            @NonNull ModelRouter router,
            @NonNull ModelGatewayPort gateway,
            @NonNull WorkflowExecutionContext.ModelInvocationRequest req) {
        ModelRequirement requirement = new ModelRequirement(
                com.yovo.biz_agent.model.model.ModelCapabilitySlot.DEFAULT_CHAT,
                Set.of(ModelCapability.TEXT_STREAM),
                Set.of(),
                null,
                0);
        ModelResolution resolution = router.resolveForRole(req.role(), requirement);
        if (!(resolution instanceof ModelResolution.Resolved resolved)) {
            throw new IllegalStateException("No compatible model available for workflow LLM node");
        }
        ResolvedModelEndpoint endpoint = resolved.endpoint();
        long now = System.currentTimeMillis();
        AgentMessage userMsg = new AgentMessage(
                "wf_u_" + UUID.randomUUID().toString().substring(0, 8),
                AgentMessage.Role.USER,
                List.of(new ContentPart.Text(req.userPrompt())),
                AgentMessage.Status.COMPLETE,
                null,
                null,
                com.yovo.biz_agent.model.session.AgentUsage.EMPTY,
                null,
                null,
                now,
                now);
        ModelGatewayPort.StructuredOutputSchema schema = req.outputSchemaJson() != null
                ? new ModelGatewayPort.StructuredOutputSchema("workflow_output", req.outputSchemaJson(), true)
                : null;
        ModelGatewayPort.ChatRequest chatRequest = new ModelGatewayPort.ChatRequest(
                req.systemPrompt().isBlank()
                        ? List.of()
                        : List.of(new com.yovo.biz_agent.model.context.PromptBlock(
                                "workflow.system",
                                com.yovo.biz_agent.model.context.PromptZone.ZONE_A_STATIC,
                                true,
                                req.systemPrompt())),
                List.of(userMsg),
                List.of(),
                req.temperature(),
                req.maxOutputTokens(),
                ModelGatewayPort.ReasoningConfig.DISABLED,
                schema,
                null);
        CompletableFuture<WorkflowExecutionContext.ModelInvocationResult> future = new CompletableFuture<>();
        StringBuilder text = new StringBuilder();
        StringBuilder reasoning = new StringBuilder();
        gateway.streamChat(endpoint, chatRequest, new ModelGatewayPort.ChatListener() {
            @Override
            public void onTextDelta(@NonNull String delta) {
                text.append(delta);
            }

            @Override
            public void onReasoningDelta(@NonNull String delta) {
                reasoning.append(delta);
            }

            @Override
            public void onToolCall(@NonNull String callId, @NonNull String name, @NonNull String argumentsJson) {
            }

            @Override
            public void onComplete(
                    @NonNull AgentMessage.FinishReason finishReason,
                    @NonNull com.yovo.biz_agent.model.session.AgentUsage usage) {
                future.complete(new WorkflowExecutionContext.ModelInvocationResult(
                        text.toString(),
                        reasoning.length() > 0 ? reasoning.toString() : null,
                        finishReason.name()));
            }

            @Override
            public void onError(@NonNull AgentError error) {
                future.completeExceptionally(new IllegalStateException(
                        error.kind() + ": " + (error.detail() != null ? error.detail() : error.code())));
            }
        });
        try {
            return future.get(60_000L, TimeUnit.MILLISECONDS);
        } catch (Exception ex) {
            throw new IllegalStateException("Workflow model invocation failed: " + ex.getMessage(), ex);
        }
    }

    @NonNull
    private static ToolOutcome invokeWorkflowTool(
            @NonNull ToolPort toolPort,
            @NonNull String toolName,
            @NonNull String argsJson) {
        CompletableFuture<ToolCallOutput> future = new CompletableFuture<>();
        ToolPort.ExecutionContext ctx = new ToolPort.ExecutionContext(
                "wf_trace_" + UUID.randomUUID().toString().substring(0, 8),
                "wf_run",
                "workflow_session",
                "workflow_engine",
                null,
                ToolPolicy.PERSONAL_AGENT_FULL,
                List.of(),
                Set.of(ModelCapability.TOOL_CALLING),
                List.of(),
                () -> false);
        toolPort.executeSingle(
                new ToolCallRequest("wf_call_" + UUID.randomUUID().toString().substring(0, 8), toolName, argsJson),
                ctx,
                future::complete);
        try {
            ToolCallOutput out = future.get(30_000L, TimeUnit.MILLISECONDS);
            return out.outcome();
        } catch (Exception ex) {
            return new ToolOutcome.Failure("WORKFLOW_TOOL_ERROR", ex.getMessage() != null ? ex.getMessage() : "Tool failed");
        }
    }

    @NonNull
    private static WorkflowExecutionContext.SubAgentInvocationResult invokeWorkflowSubAgent(
            @NonNull SubAgentRunner runner,
            @NonNull WorkflowExecutionContext.SubAgentInvocationRequest req) {
        SubAgentSpec spec = new SubAgentSpec(
                "wf_sub_" + req.targetAgentIdOrCapability(),
                req.targetAgentIdOrCapability(),
                "Workflow sub-agent delegation",
                null,
                true);
        try {
            com.yovo.biz_agent.internal.port.SubAgentPort.SubAgentResult res = runner.delegate(
                    "wf_parent", null, spec, req.prompt(),
                    req.inputs().isEmpty() ? null : req.inputs().toString())
                    .get(60_000L, TimeUnit.MILLISECONDS);
            return new WorkflowExecutionContext.SubAgentInvocationResult(
                    res.isSuccess(),
                    res.summaryText(),
                    Map.of("childRunId", res.childRunId()),
                    res.error() != null ? res.error().detail() : null);
        } catch (Exception ex) {
            return new WorkflowExecutionContext.SubAgentInvocationResult(
                    false, "", Map.of(), ex.getMessage());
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

    private static List<AgentMessage> recentTail(List<AgentMessage> msgs, int max) {
        if (msgs.size() <= max) {
            return List.copyOf(msgs);
        }
        return List.copyOf(msgs.subList(msgs.size() - max, msgs.size()));
    }
}
