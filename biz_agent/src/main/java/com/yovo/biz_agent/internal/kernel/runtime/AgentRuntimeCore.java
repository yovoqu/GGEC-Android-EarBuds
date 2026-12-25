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
import com.yovo.biz_agent.api.RuntimeObserver;
import com.yovo.biz_agent.api.SessionSignal;
import com.yovo.biz_agent.api.WorkflowApi;
import com.yovo.biz_agent.internal.kernel.context.ContextAssembler;
import com.yovo.biz_agent.internal.kernel.model.ModelRouter;
import com.yovo.biz_agent.internal.kernel.realtime.RealtimeRunner;
import com.yovo.biz_agent.internal.kernel.security.GuardrailChain;
import com.yovo.biz_agent.internal.kernel.security.ToolDispatcher;
import com.yovo.biz_agent.internal.kernel.telemetry.AgentTracer;
import com.yovo.biz_agent.internal.kernel.turn.TurnRunner;
import com.yovo.biz_agent.internal.kernel.workflow.WorkflowRunner;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentEventBus;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.AgentRegistry;
import com.yovo.biz_agent.internal.port.CheckpointStore;
import com.yovo.biz_agent.internal.port.KeepAlivePort;
import com.yovo.biz_agent.internal.port.MemoryService;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.internal.port.ResourceRegistry;
import com.yovo.biz_agent.internal.port.SessionStore;
import com.yovo.biz_agent.internal.port.SkillRegistry;
import com.yovo.biz_agent.internal.port.ToolRegistry;
import com.yovo.biz_agent.model.memory.MemoryBackendMode;
import com.yovo.biz_agent.model.memory.MemoryHit;
import com.yovo.biz_agent.model.memory.MemoryQuery;
import com.yovo.biz_agent.model.model.ModelCandidate;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentRuntimeSnapshot;
import com.yovo.biz_agent.model.session.AgentSessionSnapshot;
import com.yovo.biz_agent.model.session.AgentSessionSummary;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.session.HandoffOptions;
import com.yovo.biz_agent.model.telemetry.AgentSpan;
import com.yovo.biz_agent.model.telemetry.EventEnvelope;
import com.yovo.biz_agent.model.telemetry.TopicId;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.tool.SkillDescriptor;
import com.yovo.biz_agent.spi.AgentPlugin;
import com.yovo.biz_agent.spi.Guardrail;
import com.yovo.biz_agent.spi.ResourceProvider;
import com.yovo.biz_agent.spi.ToolExecutor;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;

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

    private final CopyOnWriteArrayList<RuntimeObserver> observers = new CopyOnWriteArrayList<>();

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

    // 7 个窄职责 ISP 对外投影句柄
    private final RealtimeChannelApi realtimeApi;
    private final ConversationApi conversationApi;
    private final WorkflowApi workflowApi;
    private final ModelRoutingApi modelRoutingApi;
    private final ExtensionApi extensionApi;
    private final GovernanceApi governanceApi;
    private final MemoryApi memoryApi;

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

        ContextAssembler contextAssembler = new ContextAssembler(memoryService, resourceRegistry, skillRegistry);
        this.turnRunner = new TurnRunner(
                modelRouter, modelPool, modelGateway, toolRegistry, toolDispatcher,
                contextAssembler, guardrailChain, sessionStore, memoryService,
                tracer, clock, logger, actorExecutor,
                (snap, historyChanged) -> {
                    this.textSnapshot = snap;
                    if (historyChanged) {
                        this.sessionHistory = sessionStore.listSummaries();
                    }
                    publishRuntimeSnapshot();
                });

        this.realtimeRunner = new RealtimeRunner(
                modelRouter, modelPool, modelGateway, toolRegistry, toolDispatcher,
                resourceRegistry, contextAssembler, memoryService, keepAlivePort,
                tracer, clock, logger, actorExecutor, timerExecutor,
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

        this.workflowRunner = new WorkflowRunner(checkpointStore, memoryService, tracer, clock, logger, ioExecutor);

        this.currentSnapshot = new AgentRuntimeSnapshot(
                globalEnabled, networkAvailable, memoryService.mode(),
                null, null, List.of(), List.of(), 0L);

        this.realtimeApi = buildRealtimeApi();
        this.conversationApi = buildConversationApi();
        this.workflowApi = buildWorkflowApi();
        this.modelRoutingApi = buildModelRoutingApi();
        this.extensionApi = buildExtensionApi();
        this.governanceApi = buildGovernanceApi();
        this.memoryApi = buildMemoryApi();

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

    public void shutdown() {
        actorExecutor.execute(() -> {
            realtimeRunner.close();
            turnRunner.stopGeneration();
            observers.clear();
        });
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
                actorExecutor.execute(() -> toolDispatcher.resolveApproval(approvalId, approved, modifiedArgsJson));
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
                actorExecutor.execute(AgentRuntimeCore.this::publishRuntimeSnapshot);
            }

            @NonNull
            @Override
            public List<MemoryHit> search(@NonNull MemoryQuery query) {
                return memoryService.retrieve(query);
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
                request.visualInputStream(),
                request.audioOutputSink(),
                request.outputProfile(),
                request.initialDuplex(),
                request.modelOverride(),
                request.autoCloseAfterSingleTurn(),
                request.ambientBackgroundStream());

        actorExecutor.execute(() -> {
            AgentPlugin plugin = agentRegistry.find(normalized.agentId());
            if (plugin == null) {
                logger.w(TAG, "Unknown realtime agentId=" + normalized.agentId());
                return;
            }
            Guardrail.Result inputCheck = guardrailChain.evaluateChain(
                    plugin.spec().guardrailIds(),
                    new Guardrail.Context(
                            Guardrail.Phase.INPUT, normalized.agentId(), preAllocatedId,
                            "", globalEnabled, networkAvailable));
            if (inputCheck instanceof Guardrail.Result.Block block) {
                logger.w(TAG, "Realtime open blocked: " + block.code());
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
                return;
            }
            List<AgentMessage> seed = textSnapshot != null ? recentTail(textSnapshot.messages(), 8) : List.of();
            String openedId = realtimeRunner.open(plugin, normalized, seed);
            publishEvent(TopicId.SESSION, openedId, normalized.agentId(), "REALTIME_OPENED");
        });
        return preAllocatedId;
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
        AgentRuntimeSnapshot next = new AgentRuntimeSnapshot(
                globalEnabled,
                networkAvailable,
                memoryService.mode(),
                realtimeSnapshot,
                textSnapshot,
                sessionHistory,
                toolDispatcher.listPendingApprovals(),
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

    private static List<AgentMessage> recentTail(List<AgentMessage> msgs, int max) {
        if (msgs.size() <= max) {
            return List.copyOf(msgs);
        }
        return List.copyOf(msgs.subList(msgs.size() - max, msgs.size()));
    }
}
