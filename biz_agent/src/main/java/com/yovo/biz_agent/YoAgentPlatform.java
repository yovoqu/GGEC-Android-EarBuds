package com.yovo.biz_agent;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.ConversationApi;
import com.yovo.biz_agent.api.ExtensionApi;
import com.yovo.biz_agent.api.GovernanceApi;
import com.yovo.biz_agent.api.MemoryApi;
import com.yovo.biz_agent.api.ModelPoolPort;
import com.yovo.biz_agent.api.ModelRoutingApi;
import com.yovo.biz_agent.api.ProviderCatalogApi;
import com.yovo.biz_agent.api.RealtimeChannelApi;
import com.yovo.biz_agent.api.WakeupApi;
import com.yovo.biz_agent.api.WorkflowApi;
import com.yovo.biz_agent.internal.android.audio.AndroidAudioFocusGuard;
import com.yovo.biz_agent.internal.android.log.AgentLogAdapter;
import com.yovo.biz_agent.internal.android.model.LibAiClientPool;
import com.yovo.biz_agent.internal.android.model.LibAiModelGateway;
import com.yovo.biz_agent.internal.android.model.LibAiProviderCatalogAdapter;
import com.yovo.biz_agent.internal.android.service.AndroidKeepAliveHost;
import com.yovo.biz_agent.internal.android.storage.sqlite.SqliteHybridMemoryEngine;
import com.yovo.biz_agent.internal.kernel.context.DefaultSkillRegistry;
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
import com.yovo.biz_agent.internal.kernel.security.GuardrailChain;
import com.yovo.biz_agent.internal.kernel.storage.FileCheckpointStore;
import com.yovo.biz_agent.internal.kernel.storage.FileSessionStore;
import com.yovo.biz_agent.internal.kernel.telemetry.AgentTracer;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentEventBus;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.AgentRegistry;
import com.yovo.biz_agent.internal.port.CheckpointStore;
import com.yovo.biz_agent.internal.port.KeepAlivePort;
import com.yovo.biz_agent.internal.port.MemoryStore;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.internal.port.ResourceRegistry;
import com.yovo.biz_agent.internal.port.SessionStore;
import com.yovo.biz_agent.internal.port.SkillRegistry;
import com.yovo.biz_agent.internal.port.ToolRegistry;
import com.yovo.biz_agent.model.agent.HostPersonaOverride;
import com.yovo.biz_agent.model.background.RoutineSpec;
import com.yovo.biz_agent.model.memory.MemoryBackendMode;
import com.yovo.biz_agent.model.session.SessionPhase;
import com.yovo.biz_agent.spi.AgentPlugin;
import com.yovo.biz_agent.spi.Guardrail;
import com.yovo.lib_ai.wiring.YoAiRuntime;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

/**
 * `:biz_agent` 通用多 Agent 平台 SDK 唯一对外门面（最小化公开 API 面 + ISP 职责隔离句柄）。
 * <p>外部调用方仅通过 7 个高内聚能力面访问平台，零内部引擎/存储/总线类型泄漏。</p>
 */
public final class YoAgentPlatform implements AutoCloseable {

    private final AgentRuntimeCore core;
    private final ProviderCatalogApi catalogApi;
    private final LibAiClientPool clientPool;
    private final AndroidAudioFocusGuard audioFocusGuard;
    private final com.yovo.biz_agent.api.AgentSubscription audioFocusSub;
    private final List<ExecutorService> ownedExecutors;
    @Nullable
    private final AutoCloseable closeableMemoryBackend;

    private YoAgentPlatform(
            @NonNull AgentRuntimeCore core,
            @NonNull ProviderCatalogApi catalogApi,
            @NonNull LibAiClientPool clientPool,
            @NonNull AndroidAudioFocusGuard audioFocusGuard,
            @NonNull com.yovo.biz_agent.api.AgentSubscription audioFocusSub,
            @NonNull List<ExecutorService> ownedExecutors,
            @Nullable AutoCloseable closeableMemoryBackend) {
        this.core = core;
        this.catalogApi = catalogApi;
        this.clientPool = clientPool;
        this.audioFocusGuard = audioFocusGuard;
        this.audioFocusSub = audioFocusSub;
        this.ownedExecutors = ownedExecutors;
        this.closeableMemoryBackend = closeableMemoryBackend;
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
    public WorkflowApi workflows() {
        return core.workflows();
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

    @Override
    public void close() {
        audioFocusSub.cancel();
        audioFocusGuard.abandonFocus();
        core.shutdown();
        clientPool.close();
        if (closeableMemoryBackend != null) {
            try {
                closeableMemoryBackend.close();
            } catch (Exception ignored) {
            }
        }
        for (ExecutorService exec : ownedExecutors) {
            exec.shutdownNow();
        }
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
        public Builder callbackExecutor(@NonNull Executor executor) {
            this.callbackExecutor = Objects.requireNonNull(executor, "executor");
            return this;
        }

        @NonNull
        public YoAgentPlatform build() {
            YoAiRuntime.install(appContext);
            AgentClock clock = System::currentTimeMillis;
            AgentLogger logger = new AgentLogAdapter();

            ExecutorService actorExec = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "yo-agent-actor");
                t.setDaemon(true);
                return t;
            });
            ExecutorService ioExec = Executors.newFixedThreadPool(2, r -> {
                Thread t = new Thread(r, "yo-agent-io");
                t.setDaemon(true);
                return t;
            });
            ScheduledExecutorService timerExec = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "yo-agent-timer");
                t.setDaemon(true);
                return t;
            });
            List<ExecutorService> owned = List.of(actorExec, ioExec, timerExec);

            Executor cbExec = callbackExecutor != null
                    ? callbackExecutor
                    : createMainThreadExecutor();

            AgentRegistry agentRegistry = new DefaultAgentRegistry();
            for (AgentPlugin plugin : plugins) {
                agentRegistry.register(plugin);
            }
            ToolRegistry toolRegistry = new DefaultToolRegistry();
            ResourceRegistry resourceRegistry = new DefaultResourceRegistry();
            SkillRegistry skillRegistry = new DefaultSkillRegistry();
            AgentEventBus eventBus = new DefaultAgentEventBus(logger);
            AgentTracer tracer = new AgentTracer(clock, logger);
            GuardrailChain guardrailChain = new GuardrailChain();
            for (Guardrail g : extraGuardrails) {
                guardrailChain.register(g);
            }

            // 严格按配置仅实例化唯一选定记忆引擎：DOCUMENT_VAULT 绝不实例化或创建任何 SQLite 文件！
            MemoryStore memoryStore;
            AutoCloseable closeableMemory = null;
            if (memoryMode == MemoryBackendMode.SQLITE_HYBRID) {
                SqliteHybridMemoryEngine sqlite = new SqliteHybridMemoryEngine(appContext);
                memoryStore = sqlite;
                closeableMemory = sqlite;
            } else if (memoryMode == MemoryBackendMode.DOCUMENT_VAULT) {
                memoryStore = new DocumentVaultMemoryEngine(storageRootDir, clock, logger);
            } else {
                memoryStore = new NoOpMemoryStore();
            }

            DefaultMemoryService memoryService = new DefaultMemoryService(
                    memoryStore, clock, memoryInitiallyEnabled);
            String soulName = hostPersona.hasDisplayName()
                    ? hostPersona.displayName().trim() : "Personal Assistant";
            memoryService.bootstrapCoreDefaults(
                    "Identity: " + soulName + "\nStyle: Warm, concise, privacy-first personal assistant.");
            // 记忆工具仅在 memoryEnabled=true 时动态挂载，避免关闭记忆时向模型下发 4 个死工具
            if (memoryInitiallyEnabled) {
                toolRegistry.replaceOwnerTools("builtin.memory", MemoryTools.createAll(memoryService));
            }

            SessionStore sessionStore = new FileSessionStore(storageRootDir, clock, logger);
            CheckpointStore checkpointStore = new FileCheckpointStore(storageRootDir, logger);
            ModelRouter modelRouter = new ModelRouter(modelPool, new EndpointCircuitBreaker(clock));
            LibAiClientPool clientPool = new LibAiClientPool(ioExec);
            ProviderCatalogApi catalogApi = new LibAiProviderCatalogAdapter(clientPool);
            ModelGatewayPort gateway = new LibAiModelGateway(clientPool, ioExec);
            KeepAlivePort keepAlive = new AndroidKeepAliveHost(appContext);

            AgentRuntimeCore core = new AgentRuntimeCore(
                    agentRegistry, toolRegistry, resourceRegistry, skillRegistry,
                    modelPool, modelRouter, gateway, sessionStore, checkpointStore,
                    memoryService, guardrailChain, keepAlive, eventBus, tracer,
                    clock, logger, actorExec, ioExec, timerExec, cbExec, hostPersona);

            // 若启用了记忆且存在具备后台记忆巩固能力的 Workflow Agent，自动挂载 30 分钟 Heartbeat 例程
            if (memoryInitiallyEnabled) {
                AgentPlugin curator = agentRegistry.findByCapability("memory_consolidation");
                if (curator != null && curator.workflowGraph() != null) {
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

            AndroidAudioFocusGuard focusGuard = new AndroidAudioFocusGuard(
                    appContext, focused -> core.governance().setAudioFocus(focused));
            final boolean[] hasFocus = {false};
            com.yovo.biz_agent.api.AgentSubscription focusSub = core.governance().observe(snap -> {
                boolean active = snap.activeRealtimeSession() != null
                        && snap.activeRealtimeSession().sessionPhase() == SessionPhase.RUNNING;
                if (active && !hasFocus[0]) {
                    hasFocus[0] = focusGuard.requestFocus();
                } else if (!active && hasFocus[0]) {
                    focusGuard.abandonFocus();
                    hasFocus[0] = false;
                }
            });

            return new YoAgentPlatform(core, catalogApi, clientPool, focusGuard, focusSub, owned, closeableMemory);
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
