package com.yovo.biz_agent;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AcpApi;
import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.ConversationApi;
import com.yovo.biz_agent.api.ExtensionApi;
import com.yovo.biz_agent.api.GovernanceApi;
import com.yovo.biz_agent.api.McpApi;
import com.yovo.biz_agent.api.MemoryApi;
import com.yovo.biz_agent.api.ModelPoolPort;
import com.yovo.biz_agent.api.ModelRoutingApi;
import com.yovo.biz_agent.api.ProviderCatalogApi;
import com.yovo.biz_agent.api.RealtimeChannelApi;
import com.yovo.biz_agent.api.RunApi;
import com.yovo.biz_agent.api.SkillApi;
import com.yovo.biz_agent.api.WakeupApi;
import com.yovo.biz_agent.api.WorkflowApi;
import com.yovo.biz_agent.internal.android.audio.AndroidAudioFocusGuard;
import com.yovo.biz_agent.internal.android.log.AgentFaultAdapter;
import com.yovo.biz_agent.internal.android.log.AgentLogAdapter;
import com.yovo.biz_agent.internal.android.mcp.StreamableHttpMcpTransport;
import com.yovo.biz_agent.internal.android.model.GatewayTokenCounterAdapter;
import com.yovo.biz_agent.internal.android.model.LibAiClientPool;
import com.yovo.biz_agent.internal.android.model.LibAiModelGateway;
import com.yovo.biz_agent.internal.android.model.LibAiProviderCatalogAdapter;
import com.yovo.biz_agent.internal.android.model.ModelPoolEmbeddingAdapter;
import com.yovo.biz_agent.internal.android.service.AndroidKeepAliveHost;
import com.yovo.biz_agent.internal.android.skill.AndroidAssetSkillSource;
import com.yovo.biz_agent.internal.android.storage.sqlite.SqliteHybridMemoryEngine;
import com.yovo.biz_agent.internal.kernel.mcp.McpClientManager;
import com.yovo.biz_agent.internal.kernel.mcp.McpElicitationBridge;
import com.yovo.biz_agent.internal.kernel.mcp.McpSamplingBridge;
import com.yovo.biz_agent.internal.kernel.mcp.McpServerSessionFsm;
import com.yovo.biz_agent.internal.kernel.mcp.McpToolBridge;
import com.yovo.biz_agent.internal.kernel.mcp.McpToolSink;
import com.yovo.biz_agent.internal.kernel.memory.DefaultMemoryService;
import com.yovo.biz_agent.internal.kernel.memory.DocumentVaultMemoryEngine;
import com.yovo.biz_agent.internal.kernel.memory.MemoryTools;
import com.yovo.biz_agent.internal.kernel.memory.NoOpMemoryStore;
import com.yovo.biz_agent.internal.kernel.model.EndpointCircuitBreaker;
import com.yovo.biz_agent.internal.kernel.model.ModelRouter;
import com.yovo.biz_agent.internal.kernel.runtime.AgentRuntimeCore;
import com.yovo.biz_agent.internal.kernel.runtime.DefaultAgentEventBus;
import com.yovo.biz_agent.internal.kernel.runtime.DefaultAgentRegistry;
import com.yovo.biz_agent.internal.kernel.runtime.DefaultResourceRegistry;
import com.yovo.biz_agent.internal.kernel.runtime.DefaultToolRegistry;
import com.yovo.biz_agent.internal.kernel.runtime.PlatformExecutors;
import com.yovo.biz_agent.internal.kernel.security.GuardrailChain;
import com.yovo.biz_agent.internal.kernel.skill.LocalDirectorySkillSource;
import com.yovo.biz_agent.internal.kernel.storage.FileSessionStore;
import com.yovo.biz_agent.internal.kernel.telemetry.AgentTracer;
import com.yovo.biz_agent.internal.kernel.telemetry.TelemetryAndFaultBridge;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentEventBus;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.AgentRegistry;
import com.yovo.biz_agent.internal.port.AudioFocusPort;
import com.yovo.biz_agent.internal.port.EmbeddingPort;
import com.yovo.biz_agent.internal.port.KeepAlivePort;
import com.yovo.biz_agent.internal.port.McpTransportPort;
import com.yovo.biz_agent.internal.port.MemoryStore;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.internal.port.ResourceRegistry;
import com.yovo.biz_agent.internal.port.SessionStore;
import com.yovo.biz_agent.internal.port.TokenCounterPort;
import com.yovo.biz_agent.internal.port.ToolPort;
import com.yovo.biz_agent.internal.port.ToolRegistry;
import com.yovo.biz_agent.model.agent.HostPersonaOverride;
import com.yovo.biz_agent.model.background.RoutineSpec;
import com.yovo.biz_agent.model.context.PromptBlock;
import com.yovo.biz_agent.model.context.PromptZone;
import com.yovo.biz_agent.model.mcp.McpSamplingRequest;
import com.yovo.biz_agent.model.mcp.McpSamplingResponse;
import com.yovo.biz_agent.model.mcp.McpToolDefinition;
import com.yovo.biz_agent.model.memory.MemoryBackendMode;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelCapabilitySlot;
import com.yovo.biz_agent.model.model.ModelRequirement;
import com.yovo.biz_agent.model.model.ModelResolution;
import com.yovo.biz_agent.model.model.ModelRole;
import com.yovo.biz_agent.model.model.ModelTier;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.session.SessionPhase;
import com.yovo.biz_agent.model.skill.SkillSourcePriority;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolExecutionClass;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.AgentPlugin;
import com.yovo.biz_agent.spi.AmbientPolicySpi;
import com.yovo.biz_agent.spi.AudioFocusProvider;
import com.yovo.biz_agent.spi.Guardrail;
import com.yovo.biz_agent.spi.McpAuthProvider;
import com.yovo.biz_agent.spi.ToolExecutor;
import com.yovo.lib_ai.wiring.YoAiRuntime;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/**
 * `:biz_agent` 通用多 Agent 平台 SDK 唯一对外门面（八大引擎统一装配 + ISP 职责隔离句柄 + ACP 协议接缝）。
 * <p>外部调用方仅通过高内聚能力面访问平台，零内部引擎/存储/总线类型泄漏。</p>
 */
public final class YoAgentPlatform implements AutoCloseable {

    private final AgentRuntimeCore core;
    private final ProviderCatalogApi catalogApi;
    private final McpClientManager mcpClientManager;
    private final LibAiClientPool clientPool;
    private final AudioFocusPort audioFocusPort;
    private final AgentSubscription audioFocusSub;
    private final TelemetryAndFaultBridge telemetryBridge;
    private final PlatformExecutors executors;
    @Nullable
    private final AutoCloseable closeableMemoryBackend;
    private final DefaultMemoryService memoryService;

    private YoAgentPlatform(
            @NonNull AgentRuntimeCore core,
            @NonNull ProviderCatalogApi catalogApi,
            @NonNull McpClientManager mcpClientManager,
            @NonNull LibAiClientPool clientPool,
            @NonNull AudioFocusPort audioFocusPort,
            @NonNull AgentSubscription audioFocusSub,
            @NonNull TelemetryAndFaultBridge telemetryBridge,
            @NonNull PlatformExecutors executors,
            @Nullable AutoCloseable closeableMemoryBackend,
            @NonNull DefaultMemoryService memoryService) {
        this.core = core;
        this.catalogApi = catalogApi;
        this.mcpClientManager = mcpClientManager;
        this.clientPool = clientPool;
        this.audioFocusPort = audioFocusPort;
        this.audioFocusSub = audioFocusSub;
        this.telemetryBridge = telemetryBridge;
        this.executors = executors;
        this.closeableMemoryBackend = closeableMemoryBackend;
        this.memoryService = memoryService;
    }

    @NonNull
    public static Builder builder(@NonNull Context context, @NonNull ModelPoolPort modelPool) {
        return new Builder(context.getApplicationContext(), modelPool);
    }

    @NonNull
    public RealtimeChannelApi realtime() {
        return core.realtime();
    }

    @NonNull
    public ConversationApi conversations() {
        return core.conversations();
    }

    @NonNull
    public RunApi runs() {
        return core.runs();
    }

    @NonNull
    public WorkflowApi workflows() {
        return core.workflows();
    }

    @NonNull
    public SkillApi skills() {
        return core.skills();
    }

    @NonNull
    public McpApi mcp() {
        return mcpClientManager;
    }

    @NonNull
    public ModelRoutingApi models() {
        return core.models();
    }

    @NonNull
    public ProviderCatalogApi catalog() {
        return catalogApi;
    }

    @NonNull
    public ExtensionApi extensions() {
        return core.extensions();
    }

    @NonNull
    public GovernanceApi governance() {
        return core.governance();
    }

    @NonNull
    public MemoryApi memory() {
        return core.memory();
    }

    @NonNull
    public WakeupApi wakeup() {
        return core.wakeup();
    }

    @NonNull
    public AcpApi acp() {
        return core.acp();
    }

    @Override
    public void close() {
        audioFocusSub.cancel();
        audioFocusPort.abandonFocus();
        mcpClientManager.shutdownAll();
        core.shutdown();
        telemetryBridge.close();
        memoryService.close();
        clientPool.close();
        if (closeableMemoryBackend != null) {
            try {
                closeableMemoryBackend.close();
            } catch (Exception ignored) {
            }
        }
        executors.shutdownAll();
    }

    public static final class Builder {
        private final Context appContext;
        private final ModelPoolPort modelPool;
        private File storageRootDir;
        private MemoryBackendMode memoryMode = MemoryBackendMode.DOCUMENT_VAULT;
        private boolean memoryInitiallyEnabled = false;
        private final List<AgentPlugin> plugins = new ArrayList<>();
        private final List<Guardrail> extraGuardrails = new ArrayList<>();
        private HostPersonaOverride hostPersona = HostPersonaOverride.NONE;
        private AmbientPolicySpi ambientPolicy = AmbientPolicySpi.DEFAULT;
        private McpAuthProvider mcpAuthProvider = McpAuthProvider.NO_OP;
        @Nullable
        private McpElicitationBridge.ElicitationUiHandler mcpElicitationHandler;
        @Nullable
        private McpSamplingBridge.SamplingGate mcpSamplingGate;
        @Nullable
        private AudioFocusProvider audioFocusProvider;
        @Nullable
        private Executor callbackExecutor;

        private Builder(@NonNull Context appContext, @NonNull ModelPoolPort modelPool) {
            this.appContext = Objects.requireNonNull(appContext, "appContext");
            this.modelPool = Objects.requireNonNull(modelPool, "modelPool");
            this.storageRootDir = new File(appContext.getFilesDir(), "yo_agent");
        }

        @NonNull
        public Builder storageRootDir(@NonNull File dir) {
            this.storageRootDir = Objects.requireNonNull(dir, "dir");
            return this;
        }

        @NonNull
        public Builder memoryMode(@NonNull MemoryBackendMode mode) {
            this.memoryMode = Objects.requireNonNull(mode, "mode");
            return this;
        }

        @NonNull
        public Builder memoryEnabled(boolean enabled) {
            this.memoryInitiallyEnabled = enabled;
            return this;
        }

        @NonNull
        public Builder registerPlugin(@NonNull AgentPlugin plugin) {
            this.plugins.add(Objects.requireNonNull(plugin, "plugin"));
            return this;
        }

        @NonNull
        public Builder addGuardrail(@NonNull Guardrail guardrail) {
            this.extraGuardrails.add(Objects.requireNonNull(guardrail, "guardrail"));
            return this;
        }

        @NonNull
        public Builder hostPersona(@NonNull HostPersonaOverride persona) {
            this.hostPersona = Objects.requireNonNull(persona, "persona");
            return this;
        }

        @NonNull
        public Builder ambientPolicy(@NonNull AmbientPolicySpi policy) {
            this.ambientPolicy = Objects.requireNonNull(policy, "policy");
            return this;
        }

        @NonNull
        public Builder mcpAuthProvider(@NonNull McpAuthProvider provider) {
            this.mcpAuthProvider = Objects.requireNonNull(provider, "provider");
            return this;
        }

        @NonNull
        public Builder mcpElicitationHandler(@Nullable McpElicitationBridge.ElicitationUiHandler handler) {
            this.mcpElicitationHandler = handler;
            return this;
        }

        @NonNull
        public Builder mcpSamplingGate(@Nullable McpSamplingBridge.SamplingGate gate) {
            this.mcpSamplingGate = gate;
            return this;
        }

        @NonNull
        public Builder audioFocusProvider(@NonNull AudioFocusProvider provider) {
            this.audioFocusProvider = Objects.requireNonNull(provider, "provider");
            return this;
        }

        @NonNull
        public Builder callbackExecutor(@NonNull Executor executor) {
            this.callbackExecutor = Objects.requireNonNull(executor, "executor");
            return this;
        }

        @NonNull
        public YoAgentPlatform build() {
            YoAiRuntime.install(appContext);
            AgentClock clock = System::currentTimeMillis;
            AgentLogger logger = new AgentLogAdapter();
            PlatformExecutors executors = PlatformExecutors.createDefault(AgentFaultAdapter.INSTANCE);

            Executor cbExec = callbackExecutor != null
                    ? callbackExecutor
                    : createMainThreadExecutor();

            AgentRegistry agentRegistry = new DefaultAgentRegistry();
            for (AgentPlugin plugin : plugins) {
                agentRegistry.register(plugin);
            }
            ToolRegistry toolRegistry = new DefaultToolRegistry();
            ResourceRegistry resourceRegistry = new DefaultResourceRegistry();
            AgentEventBus eventBus = new DefaultAgentEventBus(logger);
            AgentTracer tracer = new AgentTracer(clock, logger);
            TelemetryAndFaultBridge telemetryBridge = new TelemetryAndFaultBridge(
                    eventBus, tracer, AgentFaultAdapter.INSTANCE);
            GuardrailChain guardrailChain = new GuardrailChain();
            for (Guardrail g : extraGuardrails) {
                guardrailChain.register(g);
            }

            // Engine 08: Model Provider 适配层（使用隔离网络 I/O 池）
            ModelRouter modelRouter = new ModelRouter(modelPool, new EndpointCircuitBreaker(clock));
            LibAiClientPool clientPool = new LibAiClientPool(executors.netIoExecutor());
            ProviderCatalogApi catalogApi = new LibAiProviderCatalogAdapter(clientPool);
            ModelGatewayPort gateway = new LibAiModelGateway(clientPool, executors.netIoExecutor());
            EmbeddingPort embeddingPort = new ModelPoolEmbeddingAdapter(modelRouter, gateway);
            TokenCounterPort tokenCounterPort = new GatewayTokenCounterAdapter(gateway);

            // Engine 03: 严格按配置仅实例化唯一选定记忆引擎 + 确保关闭释放资源
            MemoryStore memoryStore;
            AutoCloseable closeableMemory = null;
            if (memoryMode == MemoryBackendMode.SQLITE_HYBRID) {
                SqliteHybridMemoryEngine sqlite = new SqliteHybridMemoryEngine(appContext);
                memoryStore = sqlite;
                closeableMemory = sqlite;
            } else if (memoryMode == MemoryBackendMode.DOCUMENT_VAULT) {
                DocumentVaultMemoryEngine vault = new DocumentVaultMemoryEngine(storageRootDir, clock, logger);
                memoryStore = vault;
                closeableMemory = vault;
            } else {
                memoryStore = new NoOpMemoryStore();
            }

            DefaultMemoryService memoryService = new DefaultMemoryService(
                    memoryStore, clock, memoryInitiallyEnabled, embeddingPort, logger);
            String soulName = hostPersona.hasDisplayName()
                    ? hostPersona.displayName().trim() : "Personal Assistant";
            memoryService.bootstrapCoreDefaults(
                    "Identity: " + soulName + "\nStyle: Warm, concise, privacy-first personal assistant.");

            SessionStore sessionStore = new FileSessionStore(storageRootDir, clock, logger);
            KeepAlivePort keepAlive = new AndroidKeepAliveHost(appContext);

            AgentRuntimeCore core = new AgentRuntimeCore(
                    agentRegistry,
                    toolRegistry,
                    resourceRegistry,
                    modelPool,
                    modelRouter,
                    gateway,
                    sessionStore,
                    memoryService,
                    guardrailChain,
                    keepAlive,
                    eventBus,
                    tracer,
                    clock,
                    logger,
                    executors,
                    cbExec,
                    hostPersona,
                    ambientPolicy,
                    storageRootDir,
                    tokenCounterPort,
                    AgentFaultAdapter.INSTANCE);

            ToolPort unifiedToolPort = core.toolPort();
            if (memoryInitiallyEnabled) {
                unifiedToolPort.registerSourceTools(
                        "builtin.memory",
                        ToolOrigin.BUILTIN_CORE,
                        MemoryTools.createAll(memoryService, clock));
            }

            // Engine 04: 注册 Android 内置技能源与用户本地目录技能源
            core.skills().registerSource(new AndroidAssetSkillSource(
                    "builtin-assets", SkillSourcePriority.BUILTIN_ASSETS, appContext.getAssets(), "skills", logger));
            core.skills().registerSource(new LocalDirectorySkillSource(
                    "user-local", SkillSourcePriority.USER_LOCAL, new File(storageRootDir, "skills"), logger));

            // Engine 06: MCP Adapter（GET SSE 独占 mcpSseExecutor，McpPromptBridge 自动注册为 SkillSource）
            McpToolSink unifiedMcpToolSink = new McpToolSink() {
                @Override
                public void replaceTools(@NonNull String ownerId, @NonNull List<ToolExecutor> tools) {
                    unifiedToolPort.registerSourceTools(ownerId, ToolOrigin.EXTERNAL_MCP, tools);
                }

                @Override
                public void clearTools(@NonNull String ownerId) {
                    unifiedToolPort.detachSourceTools(ownerId);
                }
            };
            McpTransportPort.Factory mcpTransportFactory = config ->
                    new StreamableHttpMcpTransport(executors.netIoExecutor(), executors.mcpSseExecutor(), logger);
            McpSamplingBridge.SamplingModelInvoker defaultSamplingInvoker =
                    createDefaultMcpSamplingInvoker(modelRouter, gateway, clock);
            McpClientManager mcpClientManager = new McpClientManager(
                    mcpTransportFactory,
                    mcpAuthProvider,
                    new McpToolBridge(unifiedMcpToolSink, logger),
                    resourceRegistry,
                    core.skills(),
                    new McpElicitationBridge(mcpElicitationHandler, logger),
                    new McpSamplingBridge(mcpSamplingGate, defaultSamplingInvoker, logger),
                    executors.timerExecutor(),
                    clock,
                    logger,
                    eventBus,
                    McpServerSessionFsm.SessionOptions.DEFAULT);

            if (memoryInitiallyEnabled) {
                AgentPlugin curator = agentRegistry.findByCapability("memory_consolidation");
                if (curator != null && curator.workflowDefinition() != null) {
                    core.workflows().registerRoutine(new RoutineSpec(
                            "routine.memory_consolidation",
                            curator.spec().descriptor().id(),
                            "Periodic Memory Consolidation",
                            30 * 60_000L,
                            "{\"kind\":\"memory_consolidation\"}",
                            2,
                            true));
                }
            }

            AudioFocusPort audioFocusPort = audioFocusProvider != null
                    ? bridgeAudioFocusProvider(audioFocusProvider)
                    : new AndroidAudioFocusGuard(appContext);
            audioFocusPort.observeFocusChanges(focused -> core.governance().setAudioFocus(focused));
            final boolean[] hasFocus = {false};
            AgentSubscription focusSub = core.governance().observe(snap -> {
                boolean active = snap.activeRealtimeSession() != null
                        && snap.activeRealtimeSession().sessionPhase() == SessionPhase.RUNNING;
                if (active && !hasFocus[0]) {
                    hasFocus[0] = audioFocusPort.requestFocus();
                } else if (!active && hasFocus[0]) {
                    audioFocusPort.abandonFocus();
                    hasFocus[0] = false;
                }
            });

            return new YoAgentPlatform(
                    core, catalogApi, mcpClientManager, clientPool,
                    audioFocusPort, focusSub, telemetryBridge, executors, closeableMemory, memoryService);
        }

        private static AudioFocusPort bridgeAudioFocusProvider(@NonNull AudioFocusProvider provider) {
            return new AudioFocusPort() {
                @Override
                public boolean requestFocus() {
                    return provider.requestFocus();
                }

                @Override
                public void abandonFocus() {
                    provider.abandonFocus();
                }

                @Override
                public void observeFocusChanges(@NonNull Consumer<Boolean> listener) {
                    provider.observeFocusChanges(listener);
                }
            };
        }

        @NonNull
        private static McpSamplingBridge.SamplingModelInvoker createDefaultMcpSamplingInvoker(
                @NonNull ModelRouter modelRouter,
                @NonNull ModelGatewayPort gateway,
                @NonNull AgentClock clock) {
            ModelRequirement samplingReq = new ModelRequirement(
                    ModelCapabilitySlot.DEFAULT_CHAT,
                    Set.of(ModelCapability.TEXT_STREAM),
                    Set.of(ModelCapability.TOOL_CALLING),
                    ModelTier.BALANCED,
                    0);
            return approvedRequest -> {
                CompletableFuture<McpSamplingResponse> future = new CompletableFuture<>();
                ModelResolution res = modelRouter.resolveForRole(ModelRole.UTILITY_FAST, samplingReq);
                if (!(res instanceof ModelResolution.Resolved)) {
                    res = modelRouter.resolveForRole(ModelRole.PRIMARY, samplingReq);
                }
                if (!(res instanceof ModelResolution.Resolved resolved)) {
                    future.completeExceptionally(
                            new IllegalStateException("No configured model available for MCP sampling"));
                    return future;
                }
                ResolvedModelEndpoint endpoint = resolved.endpoint();
                List<PromptBlock> systemBlocks = approvedRequest.systemPrompt() != null
                        && !approvedRequest.systemPrompt().isBlank()
                        ? List.of(new PromptBlock(
                                "mcp.sampling.system",
                                PromptZone.ZONE_A_STATIC,
                                false,
                                approvedRequest.systemPrompt()))
                        : List.of();
                long now = clock.nowMs();
                List<AgentMessage> messages = new ArrayList<>(approvedRequest.messages().size());
                for (McpSamplingRequest.SamplingMessage sm : approvedRequest.messages()) {
                    String roleLower = sm.role().toLowerCase(Locale.ROOT);
                    AgentMessage.Role role = "assistant".equals(roleLower)
                            ? AgentMessage.Role.ASSISTANT
                            : ("tool".equals(roleLower) ? AgentMessage.Role.TOOL : AgentMessage.Role.USER);
                    messages.add(new AgentMessage(
                            "mcp_samp_" + UUID.randomUUID().toString().substring(0, 8),
                            role,
                            sm.content(),
                            AgentMessage.Status.COMPLETE,
                            null,
                            null,
                            AgentUsage.EMPTY,
                            null,
                            null,
                            now,
                            now));
                }
                List<ToolSpec> toolSpecs = new ArrayList<>(approvedRequest.tools().size());
                for (McpToolDefinition def : approvedRequest.tools()) {
                    toolSpecs.add(new ToolSpec(
                            def.name(),
                            def.description(),
                            def.inputSchemaJson(),
                            ToolCategory.EXTERNAL_SERVICE,
                            ToolExecutionClass.INTERACTIVE_TURN,
                            def.annotations(),
                            ToolOrigin.EXTERNAL_MCP,
                            ToolRiskTier.TIER_2_CONSEQUENTIAL_HITL,
                            15_000L,
                            Set.of()));
                }
                ModelGatewayPort.ChatRequest chatRequest = new ModelGatewayPort.ChatRequest(
                        systemBlocks,
                        messages,
                        toolSpecs,
                        approvedRequest.temperature(),
                        approvedRequest.maxTokens(),
                        ModelGatewayPort.ReasoningConfig.DISABLED,
                        null,
                        null);
                StringBuilder textBuf = new StringBuilder();
                List<ContentPart> toolParts = new ArrayList<>();
                AgentSubscription sub = gateway.streamChat(endpoint, chatRequest, new ModelGatewayPort.ChatListener() {
                    @Override
                    public void onTextDelta(@NonNull String delta) {
                        synchronized (textBuf) {
                            textBuf.append(delta);
                        }
                    }

                    @Override
                    public void onReasoningDelta(@NonNull String delta) {
                    }

                    @Override
                    public void onToolCall(@NonNull String callId, @NonNull String name, @NonNull String argumentsJson) {
                        synchronized (toolParts) {
                            toolParts.add(new ContentPart.ToolInvocation(callId, name, argumentsJson));
                        }
                    }

                    @Override
                    public void onComplete(@NonNull AgentMessage.FinishReason finishReason, @NonNull AgentUsage usage) {
                        modelRouter.recordSuccess(endpoint.descriptor().ref());
                        List<ContentPart> content = new ArrayList<>();
                        String finalText;
                        synchronized (textBuf) {
                            finalText = textBuf.toString();
                        }
                        if (!finalText.isEmpty()) {
                            content.add(new ContentPart.Text(finalText));
                        }
                        synchronized (toolParts) {
                            content.addAll(toolParts);
                        }
                        if (content.isEmpty()) {
                            content.add(new ContentPart.Text(""));
                        }
                        future.complete(new McpSamplingResponse(
                                "assistant",
                                content,
                                endpoint.descriptor().ref().modelId(),
                                finishReason.name().toLowerCase(Locale.ROOT)));
                    }

                    @Override
                    public void onError(@NonNull AgentError error) {
                        if (error.kind() == AgentError.Kind.RATE_LIMITED) {
                            modelRouter.recordRateLimit(endpoint.descriptor().ref(), error.retryAfterMs());
                        } else if (error.retryable()) {
                            modelRouter.recordFailure(endpoint.descriptor().ref());
                        }
                        future.completeExceptionally(new IllegalStateException(
                                error.detail() != null ? error.detail() : error.code()));
                    }
                });
                future.whenComplete((r, err) -> {
                    if (future.isCancelled()) {
                        sub.cancel();
                    }
                });
                return future;
            };
        }

        private static Executor createMainThreadExecutor() {
            Handler main = new Handler(Looper.getMainLooper());
            return command -> {
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    command.run();
                } else {
                    main.post(command);
                }
            };
        }
    }
}
