package com.yovo.biz_agent.internal.kernel.mcp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.McpApi;
import com.yovo.biz_agent.api.SkillApi;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentEventBus;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.McpTransportPort;
import com.yovo.biz_agent.internal.port.ResourceRegistry;
import com.yovo.biz_agent.internal.port.ToolRegistry;
import com.yovo.biz_agent.model.mcp.McpPromptDefinition;
import com.yovo.biz_agent.model.mcp.McpPromptMessage;
import com.yovo.biz_agent.model.mcp.McpResourceDefinition;
import com.yovo.biz_agent.model.mcp.McpResourceTemplate;
import com.yovo.biz_agent.model.mcp.McpServerConfig;
import com.yovo.biz_agent.model.mcp.McpServerSnapshot;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.spi.McpAuthProvider;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledExecutorService;
import java.util.function.Consumer;

/**
 * 多 MCP Server 托管池与故障隔离控制器（实现 {@link McpApi}）。
 * <p>严格遵守架构红线：每个 Server 独立持有状态机与资源/提示词桥接器，所有工具经 {@link McpToolBridge}
 * 注入统一 Tool Engine，绝不在本类暴露直接调用工具的旁路。</p>
 */
public final class McpClientManager implements McpApi {

    private static final String TAG = "McpClientManager";

    private record ManagedServer(
            @NonNull String instanceId,
            @NonNull McpServerSessionFsm fsm,
            @NonNull AgentSubscription snapshotSub,
            @NonNull AgentSubscription resourceRegistrySub,
            @NonNull AgentSubscription skillSourceSub) {
    }

    private final McpTransportPort.Factory transportFactory;
    private final McpAuthProvider authProvider;
    private final McpToolBridge toolBridge;
    @Nullable
    private final ResourceRegistry resourceRegistry;
    @Nullable
    private final SkillApi skillApi;
    private final McpElicitationBridge elicitationBridge;
    private final McpSamplingBridge samplingBridge;
    private final ScheduledExecutorService scheduler;
    private final AgentClock clock;
    private final AgentLogger logger;
    @Nullable
    private final AgentEventBus eventBus;
    private final McpServerSessionFsm.SessionOptions sessionOptions;

    private final ConcurrentHashMap<String, ManagedServer> servers = new ConcurrentHashMap<>();
    private final CopyOnWriteArrayList<Consumer<McpServerSnapshot>> globalSnapshotListeners =
            new CopyOnWriteArrayList<>();

    public McpClientManager(
            @NonNull McpTransportPort.Factory transportFactory,
            @NonNull McpAuthProvider authProvider,
            @NonNull ToolRegistry toolRegistry,
            @Nullable ResourceRegistry resourceRegistry,
            @NonNull McpElicitationBridge elicitationBridge,
            @NonNull McpSamplingBridge samplingBridge,
            @NonNull ScheduledExecutorService scheduler,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @Nullable AgentEventBus eventBus) {
        this(
                transportFactory,
                authProvider,
                new McpToolBridge(toolRegistry, logger),
                resourceRegistry,
                elicitationBridge,
                samplingBridge,
                scheduler,
                clock,
                logger,
                eventBus,
                McpServerSessionFsm.SessionOptions.DEFAULT);
    }

    public McpClientManager(
            @NonNull McpTransportPort.Factory transportFactory,
            @NonNull McpAuthProvider authProvider,
            @NonNull McpToolBridge toolBridge,
            @Nullable ResourceRegistry resourceRegistry,
            @NonNull McpElicitationBridge elicitationBridge,
            @NonNull McpSamplingBridge samplingBridge,
            @NonNull ScheduledExecutorService scheduler,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @Nullable AgentEventBus eventBus,
            @NonNull McpServerSessionFsm.SessionOptions sessionOptions) {
        this(transportFactory, authProvider, toolBridge, resourceRegistry, null,
                elicitationBridge, samplingBridge, scheduler, clock, logger, eventBus, sessionOptions);
    }

    public McpClientManager(
            @NonNull McpTransportPort.Factory transportFactory,
            @NonNull McpAuthProvider authProvider,
            @NonNull McpToolBridge toolBridge,
            @Nullable ResourceRegistry resourceRegistry,
            @Nullable SkillApi skillApi,
            @NonNull McpElicitationBridge elicitationBridge,
            @NonNull McpSamplingBridge samplingBridge,
            @NonNull ScheduledExecutorService scheduler,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @Nullable AgentEventBus eventBus,
            @NonNull McpServerSessionFsm.SessionOptions sessionOptions) {
        this.transportFactory = Objects.requireNonNull(transportFactory, "transportFactory");
        this.authProvider = Objects.requireNonNull(authProvider, "authProvider");
        this.toolBridge = Objects.requireNonNull(toolBridge, "toolBridge");
        this.resourceRegistry = resourceRegistry;
        this.skillApi = skillApi;
        this.elicitationBridge = Objects.requireNonNull(elicitationBridge, "elicitationBridge");
        this.samplingBridge = Objects.requireNonNull(samplingBridge, "samplingBridge");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.eventBus = eventBus;
        this.sessionOptions = Objects.requireNonNull(sessionOptions, "sessionOptions");
    }

    @Override
    public void addServer(@NonNull McpServerConfig config) {
        Objects.requireNonNull(config, "config");
        String serverId = config.serverId();
        if (servers.containsKey(serverId)) {
            removeServer(serverId);
        }

        String instanceId = UUID.randomUUID().toString();
        McpResourceBridge resourceBridge = new McpResourceBridge(serverId, clock, logger);
        McpPromptBridge promptBridge = new McpPromptBridge(serverId);
        McpServerSessionFsm fsm = new McpServerSessionFsm(
                config,
                instanceId,
                transportFactory,
                authProvider,
                toolBridge,
                resourceBridge,
                promptBridge,
                elicitationBridge,
                samplingBridge,
                scheduler,
                clock,
                logger,
                eventBus,
                sessionOptions);

        AgentSubscription snapshotSub = fsm.subscribeSnapshots(this::broadcastSnapshot);
        AgentSubscription resourceSub = resourceRegistry != null
                ? resourceRegistry.register(resourceBridge)
                : AgentSubscription.NO_OP;
        AgentSubscription skillSub = skillApi != null
                ? skillApi.registerSource(promptBridge)
                : AgentSubscription.NO_OP;

        ManagedServer created = new ManagedServer(instanceId, fsm, snapshotSub, resourceSub, skillSub);
        servers.put(serverId, created);
        broadcastSnapshot(fsm.snapshot());
        logger.i(TAG, "Registered MCP server id=" + serverId + " instance=" + instanceId
                + " transport=" + config.transportType());
    }

    @Override
    public void removeServer(@NonNull String serverId) {
        Objects.requireNonNull(serverId, "serverId");
        ManagedServer managed = servers.remove(serverId);
        if (managed == null) {
            return;
        }
        managed.skillSourceSub().cancel();
        managed.resourceRegistrySub().cancel();
        managed.fsm().disconnect().whenComplete((ignored, ex) -> {
            managed.snapshotSub().cancel();
            if (ex != null) {
                logger.w(TAG, "Error disconnecting removed server=" + serverId + ": " + ex.getMessage());
            }
        });
    }

    @NonNull
    @Override
    public CompletableFuture<McpServerSnapshot> connect(@NonNull String serverId) {
        ManagedServer managed = servers.get(Objects.requireNonNull(serverId, "serverId"));
        if (managed == null) {
            return McpFutures.failed(new IllegalArgumentException("Unknown MCP server: " + serverId));
        }
        return managed.fsm().connect();
    }

    @NonNull
    @Override
    public CompletableFuture<Void> disconnect(@NonNull String serverId) {
        ManagedServer managed = servers.get(Objects.requireNonNull(serverId, "serverId"));
        if (managed == null) {
            return CompletableFuture.completedFuture(null);
        }
        return managed.fsm().disconnect();
    }

    @NonNull
    @Override
    public CompletableFuture<McpServerSnapshot> completeUserAuth(
            @NonNull String serverId,
            @NonNull String callbackUri) {
        ManagedServer managed = servers.get(Objects.requireNonNull(serverId, "serverId"));
        if (managed == null) {
            return McpFutures.failed(new IllegalArgumentException("Unknown MCP server: " + serverId));
        }
        return managed.fsm().completeUserAuth(callbackUri);
    }

    @NonNull
    @Override
    public CompletableFuture<McpServerSnapshot> refreshCapabilities(@NonNull String serverId) {
        ManagedServer managed = servers.get(Objects.requireNonNull(serverId, "serverId"));
        if (managed == null) {
            return McpFutures.failed(new IllegalArgumentException("Unknown MCP server: " + serverId));
        }
        return managed.fsm().refreshCapabilities();
    }

    @NonNull
    @Override
    public List<McpServerSnapshot> listServerSnapshots() {
        List<McpServerSnapshot> out = new ArrayList<>(servers.size());
        for (ManagedServer managed : servers.values()) {
            out.add(managed.fsm().snapshot());
        }
        return List.copyOf(out);
    }

    @NonNull
    @Override
    public AgentSubscription subscribeSnapshots(@NonNull Consumer<McpServerSnapshot> listener) {
        Objects.requireNonNull(listener, "listener");
        globalSnapshotListeners.addIfAbsent(listener);
        return () -> globalSnapshotListeners.remove(listener);
    }

    @NonNull
    @Override
    public CompletableFuture<List<ContentPart>> readResource(@NonNull String serverId, @NonNull String uri) {
        ManagedServer managed = servers.get(Objects.requireNonNull(serverId, "serverId"));
        if (managed == null) {
            return McpFutures.failed(new IllegalArgumentException("Unknown MCP server: " + serverId));
        }
        return managed.fsm().resourceBridge().readAsync(uri);
    }

    @NonNull
    @Override
    public CompletableFuture<List<McpPromptMessage>> getPrompt(
            @NonNull String serverId,
            @NonNull String promptName,
            @NonNull Map<String, String> arguments) {
        ManagedServer managed = servers.get(Objects.requireNonNull(serverId, "serverId"));
        if (managed == null) {
            return McpFutures.failed(new IllegalArgumentException("Unknown MCP server: " + serverId));
        }
        return managed.fsm().promptBridge().getPrompt(promptName, arguments);
    }

    @NonNull
    @Override
    public List<McpResourceDefinition> listResources(@NonNull String serverId) {
        ManagedServer managed = servers.get(Objects.requireNonNull(serverId, "serverId"));
        if (managed == null) {
            return List.of();
        }
        return managed.fsm().resourceBridge().listResourceDefinitions();
    }

    @NonNull
    @Override
    public List<McpResourceTemplate> listResourceTemplates(@NonNull String serverId) {
        ManagedServer managed = servers.get(Objects.requireNonNull(serverId, "serverId"));
        if (managed == null) {
            return List.of();
        }
        return managed.fsm().resourceBridge().listResourceTemplates();
    }

    @NonNull
    @Override
    public List<McpPromptDefinition> listPrompts(@NonNull String serverId) {
        ManagedServer managed = servers.get(Objects.requireNonNull(serverId, "serverId"));
        if (managed == null) {
            return List.of();
        }
        return managed.fsm().promptBridge().listPrompts();
    }

    @Override
    public void setElicitationHandler(@Nullable ElicitationHandler handler) {
        if (handler == null) {
            elicitationBridge.setUiHandler(null);
        } else {
            elicitationBridge.setUiHandler(handler::handle);
        }
    }

    @Override
    public void setSamplingGate(@Nullable SamplingGate gate, @Nullable SamplingModelInvoker modelInvoker) {
        if (gate == null) {
            samplingBridge.setGate(null);
        } else {
            samplingBridge.setGate((cfg, req) -> gate.authorize(cfg, req).thenApply(decision -> {
                if (decision instanceof SamplingDecision.Approved approved) {
                    return new McpSamplingBridge.GateDecision.Approved(approved.maxAllowedTokens());
                }
                if (decision instanceof SamplingDecision.Rejected rejected) {
                    return new McpSamplingBridge.GateDecision.Rejected(rejected.reason());
                }
                return new McpSamplingBridge.GateDecision.Rejected("Unknown sampling decision");
            }));
        }
        samplingBridge.setModelInvoker(modelInvoker == null ? null : modelInvoker::complete);
    }

    /** 内部观测入口：获取指定 Server 的状态机实例（供平台内部运维与单测使用）。 */
    @Nullable
    public McpServerSessionFsm sessionOf(@NonNull String serverId) {
        ManagedServer managed = servers.get(Objects.requireNonNull(serverId, "serverId"));
        return managed != null ? managed.fsm() : null;
    }

    /** 优雅关闭所有托管中的 MCP Server。 */
    @NonNull
    public CompletableFuture<Void> shutdownAll() {
        List<String> ids = new ArrayList<>(servers.keySet());
        List<CompletableFuture<Void>> futures = new ArrayList<>(ids.size());
        for (String id : ids) {
            ManagedServer managed = servers.remove(id);
            if (managed != null) {
                managed.skillSourceSub().cancel();
                managed.resourceRegistrySub().cancel();
                futures.add(managed.fsm().disconnect().whenComplete((ignored, ex) -> managed.snapshotSub().cancel()));
            }
        }
        return CompletableFuture.allOf(futures.toArray(new CompletableFuture[0]));
    }

    private void broadcastSnapshot(@NonNull McpServerSnapshot snapshot) {
        for (Consumer<McpServerSnapshot> listener : globalSnapshotListeners) {
            try {
                listener.accept(snapshot);
            } catch (RuntimeException ex) {
                logger.w(TAG, "Global snapshot listener failed: " + ex.getMessage());
            }
        }
    }
}
