package com.yovo.biz_agent.internal.kernel.mcp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentEventBus;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.McpTransportPort;
import com.yovo.biz_agent.model.mcp.McpElicitationRequest;
import com.yovo.biz_agent.model.mcp.McpElicitationResponse;
import com.yovo.biz_agent.model.mcp.McpPromptDefinition;
import com.yovo.biz_agent.model.mcp.McpPromptMessage;
import com.yovo.biz_agent.model.mcp.McpResourceDefinition;
import com.yovo.biz_agent.model.mcp.McpResourceTemplate;
import com.yovo.biz_agent.model.mcp.McpSamplingRequest;
import com.yovo.biz_agent.model.mcp.McpServerCapabilities;
import com.yovo.biz_agent.model.mcp.McpServerConfig;
import com.yovo.biz_agent.model.mcp.McpServerSnapshot;
import com.yovo.biz_agent.model.mcp.McpServerState;
import com.yovo.biz_agent.model.mcp.McpToolDefinition;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.telemetry.EventEnvelope;
import com.yovo.biz_agent.model.telemetry.TopicId;
import com.yovo.biz_agent.spi.McpAuthProvider;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.DoubleSupplier;
import java.util.function.Function;

/**
 * 单个 MCP Server 的 13 态完整生命周期有限状态机（Pure Java 21）：
 * <p>覆盖鉴权 → 传输连接 → {@code initialize} 版本与能力协商 → 并行分页拉取
 * tools / resources / templates / prompts → 心跳 {@code ping} 探活（{@code READY <-> DEGRADED}）
 * → HTTP 401 静默续签 → HTTP 404 清空 {@code Mcp-Session-Id} 重建 → 指数退避+抖动重连（1s..60s）
 * → HTTP DELETE 优雅关闭与原子摘除。</p>
 */
public final class McpServerSessionFsm {

    private static final String TAG = "McpServerSessionFsm";
    private static final int MAX_SSE_SOFT_RECONNECT_ATTEMPTS = 3;

    /** 会话超时、心跳、退避与抖动参数配置（默认值对齐生产基线，亦支持单测注入快速参数）。 */
    public record SessionOptions(
            @NonNull String clientName,
            @NonNull String clientVersion,
            long initializeTimeoutMs,
            long pingIntervalMs,
            long pingTimeoutMs,
            int pingDegradeThreshold,
            int pingDisconnectThreshold,
            long backoffBaseMs,
            long backoffMaxMs,
            double jitterFraction,
            int maxPagesPerSync,
            boolean openEventStreamOnReady,
            @NonNull DoubleSupplier randomUnitSupplier) {

        public static final SessionOptions DEFAULT = new SessionOptions(
                "YoAgent",
                "1.0.0",
                10_000L,
                30_000L,
                5_000L,
                1,
                3,
                1_000L,
                60_000L,
                0.20,
                50,
                true,
                () -> ThreadLocalRandom.current().nextDouble());

        public SessionOptions {
            Objects.requireNonNull(clientName, "clientName");
            Objects.requireNonNull(clientVersion, "clientVersion");
            Objects.requireNonNull(randomUnitSupplier, "randomUnitSupplier");
            initializeTimeoutMs = Math.max(200L, initializeTimeoutMs);
            pingTimeoutMs = Math.max(100L, pingTimeoutMs);
            pingDegradeThreshold = Math.max(1, pingDegradeThreshold);
            pingDisconnectThreshold = Math.max(pingDegradeThreshold + 1, pingDisconnectThreshold);
            backoffBaseMs = Math.max(10L, backoffBaseMs);
            backoffMaxMs = Math.max(backoffBaseMs, backoffMaxMs);
            jitterFraction = Math.max(0.0, Math.min(0.5, jitterFraction));
            maxPagesPerSync = Math.max(1, maxPagesPerSync);
        }
    }

    private final McpServerConfig config;
    private final String instanceId;
    private final McpTransportPort.Factory transportFactory;
    private final McpAuthProvider authProvider;
    private final McpProtocolCodec codec;
    private final McpToolBridge toolBridge;
    private final McpResourceBridge resourceBridge;
    private final McpPromptBridge promptBridge;
    private final McpElicitationBridge elicitationBridge;
    private final McpSamplingBridge samplingBridge;
    private final ScheduledExecutorService scheduler;
    private final AgentClock clock;
    private final AgentLogger logger;
    @Nullable
    private final AgentEventBus eventBus;
    private final SessionOptions options;

    private final Object stateLock = new Object();
    private final AtomicLong generationSeq = new AtomicLong(0L);
    private final AtomicInteger reconnectAttempts = new AtomicInteger(0);
    private final AtomicInteger sseSoftReconnectAttempts = new AtomicInteger(0);
    private final AtomicInteger consecutivePingFailures = new AtomicInteger(0);
    private final CopyOnWriteArrayList<Consumer<McpServerSnapshot>> snapshotListeners = new CopyOnWriteArrayList<>();

    private volatile McpServerState state = McpServerState.REGISTERED;
    @Nullable
    private volatile String negotiatedProtocolVersion;
    @Nullable
    private volatile String mcpSessionId;
    @Nullable
    private volatile String lastEventId;
    private volatile long sseRetryDelayMs;
    @Nullable
    private volatile String lastError;
    private volatile McpServerCapabilities capabilities = McpServerCapabilities.EMPTY;
    private volatile int toolCount;
    private volatile int resourceCount;
    private volatile int resourceTemplateCount;
    private volatile int promptCount;
    private volatile long updatedAtMs;

    @Nullable
    private volatile String activeAuthHeader;
    private volatile long activeTokenExpiresAtMs;
    private volatile boolean authRefreshAttemptedInCycle;
    private volatile boolean pendingCapabilityResync;
    private volatile boolean pendingSseSoftReconnect;

    @Nullable
    private volatile McpTransportPort activeTransport;
    @Nullable
    private volatile JsonRpc20Dispatcher activeDispatcher;
    @Nullable
    private volatile ScheduledFuture<?> keepaliveFuture;
    @Nullable
    private volatile ScheduledFuture<?> backoffFuture;
    @Nullable
    private volatile ScheduledFuture<?> sseReconnectFuture;
    @Nullable
    private CompletableFuture<McpServerSnapshot> pendingConnectFuture;

    public McpServerSessionFsm(
            @NonNull McpServerConfig config,
            @NonNull McpTransportPort.Factory transportFactory,
            @NonNull McpAuthProvider authProvider,
            @NonNull McpToolBridge toolBridge,
            @NonNull McpResourceBridge resourceBridge,
            @NonNull McpPromptBridge promptBridge,
            @NonNull McpElicitationBridge elicitationBridge,
            @NonNull McpSamplingBridge samplingBridge,
            @NonNull ScheduledExecutorService scheduler,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @Nullable AgentEventBus eventBus,
            @NonNull SessionOptions options) {
        this(
                config,
                UUID.randomUUID().toString(),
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
                options);
    }

    public McpServerSessionFsm(
            @NonNull McpServerConfig config,
            @NonNull String instanceId,
            @NonNull McpTransportPort.Factory transportFactory,
            @NonNull McpAuthProvider authProvider,
            @NonNull McpToolBridge toolBridge,
            @NonNull McpResourceBridge resourceBridge,
            @NonNull McpPromptBridge promptBridge,
            @NonNull McpElicitationBridge elicitationBridge,
            @NonNull McpSamplingBridge samplingBridge,
            @NonNull ScheduledExecutorService scheduler,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @Nullable AgentEventBus eventBus,
            @NonNull SessionOptions options) {
        this.config = Objects.requireNonNull(config, "config");
        this.instanceId = Objects.requireNonNull(instanceId, "instanceId");
        this.transportFactory = Objects.requireNonNull(transportFactory, "transportFactory");
        this.authProvider = Objects.requireNonNull(authProvider, "authProvider");
        this.codec = new McpProtocolCodec();
        this.toolBridge = Objects.requireNonNull(toolBridge, "toolBridge");
        this.resourceBridge = Objects.requireNonNull(resourceBridge, "resourceBridge");
        this.promptBridge = Objects.requireNonNull(promptBridge, "promptBridge");
        this.elicitationBridge = Objects.requireNonNull(elicitationBridge, "elicitationBridge");
        this.samplingBridge = Objects.requireNonNull(samplingBridge, "samplingBridge");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.eventBus = eventBus;
        this.options = Objects.requireNonNull(options, "options");
        this.updatedAtMs = clock.nowMs();
    }

    @NonNull
    public McpServerConfig config() {
        return config;
    }

    /** 当前会话实例全局唯一标识，防止替换 serverId 时旧实例清理误伤新实例。 */
    @NonNull
    public String instanceId() {
        return instanceId;
    }

    /** 更新服务端下发的 SSE {@code retry:} 退避毫秒数（0 表示使用本地退避）。 */
    public void onSseRetryDelayMs(long retryMs) {
        this.sseRetryDelayMs = Math.max(0L, retryMs);
    }

    @NonNull
    public McpResourceBridge resourceBridge() {
        return resourceBridge;
    }

    @NonNull
    public McpPromptBridge promptBridge() {
        return promptBridge;
    }

    @NonNull
    public McpServerCapabilities capabilities() {
        return capabilities;
    }

    @NonNull
    public McpServerSnapshot snapshot() {
        return new McpServerSnapshot(
                config.serverId(),
                state,
                negotiatedProtocolVersion,
                mcpSessionId,
                toolCount,
                resourceCount,
                resourceTemplateCount,
                promptCount,
                lastError,
                updatedAtMs);
    }

    @NonNull
    public AgentSubscription subscribeSnapshots(@NonNull Consumer<McpServerSnapshot> listener) {
        Objects.requireNonNull(listener, "listener");
        snapshotListeners.addIfAbsent(listener);
        return () -> snapshotListeners.remove(listener);
    }

    // -----------------------------------------------------------------------
    // Lifecycle Public Control Operations
    // -----------------------------------------------------------------------

    @NonNull
    public CompletableFuture<McpServerSnapshot> connect() {
        CompletableFuture<McpServerSnapshot> future;
        long generation;
        boolean requiresAuth;

        synchronized (stateLock) {
            if (state == McpServerState.READY) {
                return CompletableFuture.completedFuture(snapshot());
            }
            if (pendingConnectFuture != null && !pendingConnectFuture.isDone()
                    && (state == McpServerState.AUTHENTICATING
                    || state == McpServerState.CONNECTING
                    || state == McpServerState.INITIALIZING
                    || state == McpServerState.SYNCING_CAPABILITIES)) {
                return pendingConnectFuture;
            }
            cancelTimersLocked();
            generation = generationSeq.incrementAndGet();
            reconnectAttempts.set(0);
            consecutivePingFailures.set(0);
            authRefreshAttemptedInCycle = false;
            pendingCapabilityResync = false;
            future = new CompletableFuture<>();
            pendingConnectFuture = future;
            requiresAuth = config.oauthConfig() != null;
            transitionLocked(
                    requiresAuth ? McpServerState.AUTHENTICATING : McpServerState.CONNECTING,
                    null);
        }

        if (requiresAuth) {
            acquireAuthAndConnect(generation, false, null);
        } else {
            connectTransport(generation);
        }
        return future;
    }

    @NonNull
    public CompletableFuture<McpServerSnapshot> completeUserAuth(@NonNull String callbackUri) {
        Objects.requireNonNull(callbackUri, "callbackUri");
        CompletableFuture<McpServerSnapshot> future;
        long generation;

        synchronized (stateLock) {
            if (state != McpServerState.AWAITING_USER_AUTH && state != McpServerState.AUTH_FAILED) {
                return McpFutures.failed(new IllegalStateException(
                        "Cannot complete user auth in state=" + state));
            }
            cancelTimersLocked();
            generation = generationSeq.incrementAndGet();
            authRefreshAttemptedInCycle = false;
            future = new CompletableFuture<>();
            pendingConnectFuture = future;
            transitionLocked(McpServerState.AUTHENTICATING, null);
        }

        authProvider.completeInteractiveAuth(config, callbackUri)
                .whenComplete((authResult, error) -> handleAuthResult(generation, authResult, error));
        return future;
    }

    @NonNull
    public CompletableFuture<McpServerSnapshot> refreshCapabilities() {
        long generation;
        synchronized (stateLock) {
            if (state != McpServerState.READY
                    && state != McpServerState.DEGRADED
                    && state != McpServerState.SSE_SOFT_RECONNECTING) {
                return McpFutures.failed(new IllegalStateException(
                        "Cannot refresh capabilities in state=" + state));
            }
            generation = generationSeq.get();
            transitionLocked(McpServerState.SYNCING_CAPABILITIES, null);
        }
        return syncAllCapabilities(generation);
    }

    @NonNull
    public CompletableFuture<Void> disconnect() {
        McpTransportPort transportToClose;
        JsonRpc20Dispatcher dispatcherToCancel;
        CompletableFuture<McpServerSnapshot> connectToFail;
        Map<String, String> headers;

        synchronized (stateLock) {
            generationSeq.incrementAndGet();
            cancelTimersLocked();
            connectToFail = pendingConnectFuture;
            pendingConnectFuture = null;
            transportToClose = activeTransport;
            activeTransport = null;
            dispatcherToCancel = activeDispatcher;
            activeDispatcher = null;
            headers = buildDynamicHeaders();

            if (state == McpServerState.DISCONNECTED) {
                return CompletableFuture.completedFuture(null);
            }
            transitionLocked(McpServerState.SHUTTING_DOWN, null);
        }

        if (connectToFail != null && !connectToFail.isDone()) {
            connectToFail.completeExceptionally(new CancellationException("MCP server disconnected"));
        }

        // 原子注销全部桥接工具、资源与提示词
        clearBridgedCapabilities();

        if (dispatcherToCancel != null) {
            dispatcherToCancel.cancelAllPending(new CancellationException("MCP server disconnected"));
        }

        if (transportToClose == null) {
            synchronized (stateLock) {
                mcpSessionId = null;
                lastEventId = null;
                negotiatedProtocolVersion = null;
                capabilities = McpServerCapabilities.EMPTY;
                transitionLocked(McpServerState.DISCONNECTED, null);
            }
            return CompletableFuture.completedFuture(null);
        }

        CompletableFuture<Void> done = new CompletableFuture<>();
        transportToClose.terminateSession(headers).whenComplete((ignored, ex) -> {
            if (ex != null) {
                logger.d(TAG, "Ignored terminateSession error during disconnect server="
                        + config.serverId() + ": " + ex.getMessage());
            }
            try {
                transportToClose.close();
            } catch (RuntimeException closeEx) {
                logger.w(TAG, "Error closing MCP transport server=" + config.serverId()
                        + ": " + closeEx.getMessage());
            }
            synchronized (stateLock) {
                mcpSessionId = null;
                lastEventId = null;
                negotiatedProtocolVersion = null;
                capabilities = McpServerCapabilities.EMPTY;
                transitionLocked(McpServerState.DISCONNECTED, null);
            }
            done.complete(null);
        });
        return done;
    }

    /** 主动执行一次心跳 {@code ping} 探活（定时心跳与确定性单测共用入口）。 */
    @NonNull
    public CompletableFuture<Boolean> sendPingProbe() {
        long generation;
        JsonRpc20Dispatcher dispatcher;
        synchronized (stateLock) {
            if (state != McpServerState.READY
                    && state != McpServerState.DEGRADED
                    && state != McpServerState.SSE_SOFT_RECONNECTING) {
                return CompletableFuture.completedFuture(false);
            }
            generation = generationSeq.get();
            dispatcher = activeDispatcher;
        }
        if (dispatcher == null) {
            return CompletableFuture.completedFuture(false);
        }

        return dispatcher.sendRequest(codec::encodePing, options.pingTimeoutMs())
                .handle((ignored, error) -> {
                    if (!isCurrentGeneration(generation)) {
                        return false;
                    }
                    if (error == null) {
                        consecutivePingFailures.set(0);
                        boolean shouldSyncCoalesced = false;
                        synchronized (stateLock) {
                            if (state == McpServerState.DEGRADED) {
                                logger.i(TAG, "MCP server recovered from DEGRADED -> READY: " + config.serverId());
                                if (pendingCapabilityResync) {
                                    pendingCapabilityResync = false;
                                    transitionLocked(McpServerState.SYNCING_CAPABILITIES, null);
                                    shouldSyncCoalesced = true;
                                } else {
                                    transitionLocked(McpServerState.READY, null);
                                }
                            }
                        }
                        if (shouldSyncCoalesced) {
                            syncAllCapabilities(generation);
                        }
                        return true;
                    }

                    Throwable cause = unwrap(error);
                    if (handleHttpSessionSignals(generation, cause)) {
                        return false;
                    }

                    int failures = consecutivePingFailures.incrementAndGet();
                    String msg = cause.getMessage() != null ? cause.getMessage() : cause.getClass().getSimpleName();
                    if (failures >= options.pingDisconnectThreshold()) {
                        logger.w(TAG, "Ping failed " + failures + " consecutive times; reconnecting server="
                                + config.serverId());
                        enterReconnectBackoff(generation, "Ping probe failed " + failures + " times: " + msg);
                    } else if (failures >= options.pingDegradeThreshold()) {
                        synchronized (stateLock) {
                            if (state == McpServerState.READY) {
                                logger.w(TAG, "Ping failed; degrading server=" + config.serverId() + " reason=" + msg);
                                transitionLocked(McpServerState.DEGRADED, "Ping failed: " + msg);
                            }
                        }
                    }
                    return false;
                });
    }

    /** 计算指数退避 + 抖动延迟（范围默认 1s .. 60s），供状态机与单测校验。 */
    public long computeBackoffDelayMs(int attempt) {
        int clampedAttempt = Math.max(1, attempt);
        long exp = options.backoffBaseMs();
        for (int i = 1; i < clampedAttempt; i++) {
            if (exp >= options.backoffMaxMs() / 2L) {
                exp = options.backoffMaxMs();
                break;
            }
            exp *= 2L;
        }
        long capped = Math.min(exp, options.backoffMaxMs());
        double jitterFrac = options.jitterFraction();
        if (jitterFrac <= 0.0) {
            return capped;
        }
        double unit = Math.max(0.0, Math.min(1.0, options.randomUnitSupplier().getAsDouble()));
        double factor = 1.0 + ((unit * 2.0) - 1.0) * jitterFrac;
        long withJitter = Math.round(capped * factor);
        return Math.max(1L, Math.min(options.backoffMaxMs(), withJitter));
    }

    // -----------------------------------------------------------------------
    // Internal FSM Transitions
    // -----------------------------------------------------------------------

    private void acquireAuthAndConnect(
            long generation,
            boolean forceRefresh,
            @Nullable String wwwAuthenticateHeader) {
        authProvider.resolveAuth(config, forceRefresh, wwwAuthenticateHeader)
                .whenComplete((result, error) -> handleAuthResult(generation, result, error));
    }

    private void handleAuthResult(
            long generation,
            @Nullable McpAuthProvider.AuthResult result,
            @Nullable Throwable error) {
        if (!isCurrentGeneration(generation)) {
            return;
        }
        if (error != null) {
            Throwable cause = unwrap(error);
            String msg = cause.getMessage() != null ? cause.getMessage() : "Auth provider error";
            failAuth(generation, "AUTH_ERROR", msg);
            return;
        }
        if (result == null) {
            failAuth(generation, "AUTH_NULL", "Auth provider returned null result");
            return;
        }
        if (result instanceof McpAuthProvider.AuthResult.Authenticated auth) {
            activeAuthHeader = auth.token().authorizationHeaderValue();
            activeTokenExpiresAtMs = auth.token().expiresAtMs();
            synchronized (stateLock) {
                if (!isCurrentGeneration(generation)) {
                    return;
                }
                transitionLocked(McpServerState.CONNECTING, null);
            }
            connectTransport(generation);
        } else if (result instanceof McpAuthProvider.AuthResult.UserInteractionRequired interactive) {
            McpServerSnapshot snap;
            CompletableFuture<McpServerSnapshot> toComplete;
            synchronized (stateLock) {
                if (!isCurrentGeneration(generation)) {
                    return;
                }
                transitionLocked(
                        McpServerState.AWAITING_USER_AUTH,
                        "Authorization required: " + interactive.reason() + " (" + interactive.authorizationUrl() + ")");
                snap = snapshot();
                toComplete = pendingConnectFuture;
                pendingConnectFuture = null;
            }
            if (toComplete != null && !toComplete.isDone()) {
                toComplete.complete(snap);
            }
        } else if (result instanceof McpAuthProvider.AuthResult.Failed failed) {
            failAuth(generation, failed.errorCode(), failed.message());
        }
    }

    private void failAuth(long generation, @NonNull String code, @NonNull String message) {
        CompletableFuture<McpServerSnapshot> toFail;
        synchronized (stateLock) {
            if (!isCurrentGeneration(generation)) {
                return;
            }
            cancelTimersLocked();
            closeActiveTransportLocked();
            clearBridgedCapabilitiesLocked();
            transitionLocked(McpServerState.AUTH_FAILED, code + ": " + message);
            toFail = pendingConnectFuture;
            pendingConnectFuture = null;
        }
        if (toFail != null && !toFail.isDone()) {
            toFail.completeExceptionally(new IllegalStateException(
                    "MCP authentication failed for server=" + config.serverId() + " (" + code + ": " + message + ")"));
        }
    }

    private void connectTransport(long generation) {
        McpTransportPort transport;
        JsonRpc20Dispatcher dispatcher;
        try {
            transport = transportFactory.create(config);
        } catch (RuntimeException ex) {
            failPermanent(generation, "Failed to create transport: " + ex.getMessage());
            return;
        }

        dispatcher = new JsonRpc20Dispatcher(
                transport,
                codec,
                scheduler,
                logger,
                this::buildDynamicHeaders);
        dispatcher.setNotificationListener((method, params) -> onServerNotification(generation, method, params));
        dispatcher.setReverseRequestHandler((reqId, method, params) -> onReverseRequest(generation, reqId, method, params));

        synchronized (stateLock) {
            if (!isCurrentGeneration(generation)) {
                transport.close();
                return;
            }
            closeActiveTransportLocked();
            activeTransport = transport;
            activeDispatcher = dispatcher;
        }

        McpTransportPort.InboundMessageListener inboundListener = new McpTransportPort.InboundMessageListener() {
            @Override
            public void onJsonRpcMessage(@NonNull String jsonPayload) {
                if (isCurrentGeneration(generation)) {
                    dispatcher.onInboundMessage(jsonPayload);
                }
            }

            @Override
            public void onEventId(@NonNull String eventId) {
                if (isCurrentGeneration(generation)) {
                    // WHATWG SSE: 空 id: 显式清空 lastEventId
                    lastEventId = eventId.isEmpty() ? null : eventId;
                }
            }

            @Override
            public void onRetryDelayMs(long retryMs) {
                if (isCurrentGeneration(generation)) {
                    onSseRetryDelayMs(retryMs);
                }
            }

            @Override
            public void onSessionIdAssigned(@NonNull String sessionId) {
                if (isCurrentGeneration(generation)) {
                    mcpSessionId = sessionId;
                }
            }

            @Override
            public void onTransportClosed(boolean normal, @Nullable String reason, int httpStatus) {
                if (!isCurrentGeneration(generation) || normal) {
                    return;
                }
                if (httpStatus == 401) {
                    handleUnauthorized(generation, reason != null ? reason : "SSE unauthorized", null);
                } else if (httpStatus == 404) {
                    handleSessionExpired(generation, reason != null ? reason : "SSE session expired");
                } else if (httpStatus == 0 && isCleanSseEof(reason)) {
                    enterSseSoftReconnect(generation, reason != null ? reason : "Server closed idle SSE stream");
                } else {
                    enterReconnectBackoff(generation, reason != null ? reason : "Transport closed unexpectedly");
                }
            }

            @Override
            public void onTransportError(@NonNull Throwable error) {
                if (!isCurrentGeneration(generation)) {
                    return;
                }
                if (!handleHttpSessionSignals(generation, error)) {
                    String msg = error.getMessage() != null ? error.getMessage() : "Transport error";
                    enterReconnectBackoff(generation, msg);
                }
            }
        };

        transport.connect(config, buildInitialHeaders(), inboundListener).whenComplete((ignored, error) -> {
            if (!isCurrentGeneration(generation)) {
                return;
            }
            if (error != null) {
                Throwable cause = unwrap(error);
                if (handleHttpSessionSignals(generation, cause)) {
                    return;
                }
                if (cause instanceof McpTransportPort.McpTransportException transportEx && !transportEx.retryable()) {
                    failPermanent(generation, "Transport rejected connection: " + transportEx.getMessage());
                    return;
                }
                enterReconnectBackoff(generation, "Connect failed: " + cause.getMessage());
                return;
            }

            synchronized (stateLock) {
                if (!isCurrentGeneration(generation)) {
                    return;
                }
                transitionLocked(McpServerState.INITIALIZING, null);
            }
            performInitialize(generation, transport, dispatcher);
        });
    }

    private void performInitialize(
            long generation,
            @NonNull McpTransportPort transport,
            @NonNull JsonRpc20Dispatcher dispatcher) {
        boolean advertiseElicitation = config.allowElicitation() && elicitationBridge.isConfigured();
        boolean advertiseSampling = config.allowSampling() && samplingBridge.isConfigured();
        dispatcher.sendRequest(
                id -> codec.encodeInitialize(
                        id,
                        options.clientName(),
                        options.clientVersion(),
                        McpProtocolVersion.PREFERRED,
                        advertiseElicitation,
                        advertiseSampling),
                options.initializeTimeoutMs()
        ).whenComplete((result, error) -> {
            if (!isCurrentGeneration(generation)) {
                return;
            }
            if (error != null) {
                Throwable cause = unwrap(error);
                if (handleHttpSessionSignals(generation, cause)) {
                    return;
                }
                if (isPermanentHandshakeError(cause)) {
                    failPermanent(generation, "Handshake rejected: " + cause.getMessage());
                    return;
                }
                enterReconnectBackoff(generation, "Initialize failed: " + cause.getMessage());
                return;
            }

            McpProtocolCodec.InitializeResult initResult;
            try {
                initResult = codec.decodeInitializeResult(result);
            } catch (RuntimeException ex) {
                failPermanent(generation, "Malformed initialize result: " + ex.getMessage());
                return;
            }

            if (!McpProtocolVersion.isSupported(initResult.protocolVersion())) {
                failPermanent(generation, "Unsupported MCP protocol version: " + initResult.protocolVersion());
                return;
            }

            synchronized (stateLock) {
                if (!isCurrentGeneration(generation)) {
                    return;
                }
                negotiatedProtocolVersion = initResult.protocolVersion();
                capabilities = initResult.capabilities();
                if (transport.sessionId() != null) {
                    mcpSessionId = transport.sessionId();
                }
                transitionLocked(McpServerState.SYNCING_CAPABILITIES, null);
            }

            dispatcher.sendNotification(codec.encodeInitializedNotification()).whenComplete((ignored, notifErr) -> {
                if (!isCurrentGeneration(generation)) {
                    return;
                }
                if (notifErr != null) {
                    Throwable cause = unwrap(notifErr);
                    if (!handleHttpSessionSignals(generation, cause)) {
                        enterReconnectBackoff(generation, "Failed to send notifications/initialized: "
                                + cause.getMessage());
                    }
                    return;
                }

                if (options.openEventStreamOnReady()) {
                    transport.openServerEventStream(lastEventId, buildDynamicHeaders()).exceptionally(sseErr -> {
                        if (isCurrentGeneration(generation)) {
                            Throwable cause = unwrap(sseErr);
                            if (handleHttpSessionSignals(generation, cause)) {
                                return null;
                            }
                            logger.d(TAG, "Optional GET SSE stream did not open for server="
                                    + config.serverId() + ": " + cause.getMessage());
                        }
                        return null;
                    });
                }

                syncAllCapabilities(generation);
            });
        });
    }

    @NonNull
    private CompletableFuture<McpServerSnapshot> syncAllCapabilities(long generation) {
        JsonRpc20Dispatcher dispatcher = activeDispatcher;
        McpServerCapabilities caps = capabilities;
        if (dispatcher == null || !isCurrentGeneration(generation)) {
            return McpFutures.failed(new IllegalStateException("Session is no longer active"));
        }

        CompletableFuture<List<McpToolDefinition>> toolsFuture = caps.toolsSupported()
                ? fetchAllPages(
                dispatcher,
                codec::encodeToolsList,
                codec::decodeToolsListResult,
                false)
                : CompletableFuture.completedFuture(List.of());

        CompletableFuture<List<McpResourceDefinition>> resourcesFuture = caps.resourcesSupported()
                ? fetchAllPages(
                dispatcher,
                codec::encodeResourcesList,
                codec::decodeResourcesListResult,
                false)
                : CompletableFuture.completedFuture(List.of());

        CompletableFuture<List<McpResourceTemplate>> templatesFuture = caps.resourcesSupported()
                ? fetchAllPages(
                dispatcher,
                codec::encodeResourceTemplatesList,
                codec::decodeResourceTemplatesListResult,
                true)
                : CompletableFuture.completedFuture(List.of());

        CompletableFuture<List<McpPromptDefinition>> promptsFuture = caps.promptsSupported()
                ? fetchAllPages(
                dispatcher,
                codec::encodePromptsList,
                codec::decodePromptsListResult,
                false)
                : CompletableFuture.completedFuture(List.of());

        return CompletableFuture.allOf(toolsFuture, resourcesFuture, templatesFuture, promptsFuture)
                .handle((ignored, error) -> {
                    if (!isCurrentGeneration(generation)) {
                        throw new CancellationException("Stale capability sync cancelled");
                    }
                    if (error != null) {
                        Throwable cause = unwrap(error);
                        if (!handleHttpSessionSignals(generation, cause)) {
                            enterReconnectBackoff(generation, "Capability sync failed: " + cause.getMessage());
                        }
                        throw new CompletionException(cause);
                    }

                    List<McpToolDefinition> tools = toolsFuture.join();
                    List<McpResourceDefinition> resources = resourcesFuture.join();
                    List<McpResourceTemplate> templates = templatesFuture.join();
                    List<McpPromptDefinition> prompts = promptsFuture.join();

                    toolBridge.syncTools(config, instanceId, tools, this::invokeRemoteTool);
                    resourceBridge.syncCatalog(resources, templates, caps.resourcesSubscribe(), buildResourceClient());
                    promptBridge.syncPrompts(prompts, buildPromptClient());

                    McpServerSnapshot readySnapshot;
                    CompletableFuture<McpServerSnapshot> toComplete;
                    boolean shouldResyncAgain;
                    boolean shouldDrainSseReconnect;
                    synchronized (stateLock) {
                        if (!isCurrentGeneration(generation)) {
                            throw new CancellationException("Session changed during sync");
                        }
                        toolCount = tools.size();
                        resourceCount = resources.size();
                        resourceTemplateCount = templates.size();
                        promptCount = prompts.size();
                        reconnectAttempts.set(0);
                        sseSoftReconnectAttempts.set(0);
                        consecutivePingFailures.set(0);
                        authRefreshAttemptedInCycle = false;
                        shouldResyncAgain = pendingCapabilityResync;
                        pendingCapabilityResync = false;
                        shouldDrainSseReconnect = !shouldResyncAgain && pendingSseSoftReconnect;
                        pendingSseSoftReconnect = false;
                        transitionLocked(McpServerState.READY, null);
                        startKeepaliveTimerLocked(generation);
                        readySnapshot = snapshot();
                        toComplete = pendingConnectFuture;
                        pendingConnectFuture = null;
                        if (shouldResyncAgain) {
                            transitionLocked(McpServerState.SYNCING_CAPABILITIES, null);
                        }
                    }

                    if (toComplete != null && !toComplete.isDone()) {
                        toComplete.complete(readySnapshot);
                    }
                    if (shouldResyncAgain) {
                        logger.i(TAG, "Draining coalesced capability resync for server=" + config.serverId());
                        syncAllCapabilities(generation);
                    } else if (shouldDrainSseReconnect) {
                        enterSseSoftReconnect(generation, "Draining SSE reconnect observed during initial sync");
                    }
                    return readySnapshot;
                });
    }

    private <T> CompletableFuture<List<T>> fetchAllPages(
            @NonNull JsonRpc20Dispatcher dispatcher,
            @NonNull java.util.function.BiFunction<String, String, String> encoder,
            @NonNull Function<JSONObject, McpProtocolCodec.PagedResult<T>> decoder,
            boolean ignoreMethodNotFound) {
        List<T> accumulated = new ArrayList<>();
        return fetchPageRecursive(dispatcher, encoder, decoder, ignoreMethodNotFound, null, 0, accumulated);
    }

    private <T> CompletableFuture<List<T>> fetchPageRecursive(
            @NonNull JsonRpc20Dispatcher dispatcher,
            @NonNull java.util.function.BiFunction<String, String, String> encoder,
            @NonNull Function<JSONObject, McpProtocolCodec.PagedResult<T>> decoder,
            boolean ignoreMethodNotFound,
            @Nullable String cursor,
            int pageIndex,
            @NonNull List<T> accumulated) {
        if (pageIndex >= options.maxPagesPerSync()) {
            logger.w(TAG, "Reached maxPagesPerSync=" + options.maxPagesPerSync()
                    + " on server=" + config.serverId());
            return CompletableFuture.completedFuture(List.copyOf(accumulated));
        }

        return dispatcher.sendRequest(id -> encoder.apply(id, cursor), config.requestTimeoutMs())
                .handle((result, error) -> {
                    if (error != null) {
                        Throwable cause = unwrap(error);
                        if (ignoreMethodNotFound
                                && cause instanceof JsonRpc20Exception rpcEx
                                && rpcEx.code() == JsonRpc20Exception.METHOD_NOT_FOUND) {
                            return CompletableFuture.<List<T>>completedFuture(List.copyOf(accumulated));
                        }
                        return McpFutures.<List<T>>failed(cause);
                    }
                    McpProtocolCodec.PagedResult<T> page = decoder.apply(result);
                    accumulated.addAll(page.items());
                    String next = page.nextCursor();
                    if (next != null && !next.isBlank() && !next.equals(cursor)) {
                        return fetchPageRecursive(
                                dispatcher,
                                encoder,
                                decoder,
                                ignoreMethodNotFound,
                                next,
                                pageIndex + 1,
                                accumulated);
                    }
                    return CompletableFuture.completedFuture(List.copyOf(accumulated));
                })
                .thenCompose(Function.identity());
    }

    // -----------------------------------------------------------------------
    // Tool / Resource / Prompt Invokers (called via Bridges)
    // -----------------------------------------------------------------------

    @NonNull
    private CompletableFuture<McpProtocolCodec.ToolCallResult> invokeRemoteTool(
            @NonNull String remoteToolName,
            @NonNull String argumentsJson) {
        long generation;
        JsonRpc20Dispatcher dispatcher;
        synchronized (stateLock) {
            if (!isOperationalLocked()) {
                return McpFutures.failed(new IllegalStateException(
                        "MCP server '" + config.serverId() + "' is not operational (state=" + state + ")"));
            }
            generation = generationSeq.get();
            dispatcher = activeDispatcher;
        }
        if (dispatcher == null) {
            return McpFutures.failed(new IllegalStateException("MCP dispatcher unavailable"));
        }

        CompletableFuture<JSONObject> rpcFuture = dispatcher.sendRequest(
                id -> codec.encodeToolsCall(id, remoteToolName, argumentsJson),
                config.requestTimeoutMs());
        CompletableFuture<McpProtocolCodec.ToolCallResult> mapped = rpcFuture.handle((result, error) -> {
            if (error != null) {
                Throwable cause = unwrap(error);
                if (isCurrentGeneration(generation)) {
                    if (!handleHttpSessionSignals(generation, cause)
                            && cause instanceof McpTransportPort.McpTransportException transportEx
                            && transportEx.isServerError()) {
                        synchronized (stateLock) {
                            if (state == McpServerState.READY) {
                                transitionLocked(
                                        McpServerState.DEGRADED,
                                        "HTTP " + transportEx.httpStatus() + " on tools/call");
                            }
                        }
                    }
                }
                throw new CompletionException(cause);
            }
            return codec.decodeToolsCallResult(result);
        });
        mapped.whenComplete((ignored, err) -> {
            if (err instanceof CancellationException) {
                rpcFuture.cancel(true);
            }
        });
        return mapped;
    }

    @NonNull
    private McpResourceBridge.RemoteResourceClient buildResourceClient() {
        return new McpResourceBridge.RemoteResourceClient() {
            @NonNull
            @Override
            public CompletableFuture<List<ContentPart>> readResource(@NonNull String uri) {
                long generation;
                JsonRpc20Dispatcher dispatcher;
                synchronized (stateLock) {
                    if (!isOperationalLocked()) {
                        return McpFutures.failed(new IllegalStateException(
                                "MCP server '" + config.serverId() + "' is not operational (state=" + state + ")"));
                    }
                    generation = generationSeq.get();
                    dispatcher = activeDispatcher;
                }
                if (dispatcher == null) {
                    return McpFutures.failed(new IllegalStateException("MCP dispatcher unavailable"));
                }
                return dispatcher.sendRequest(id -> codec.encodeResourcesRead(id, uri), config.requestTimeoutMs())
                        .handle((result, error) -> {
                            if (error != null) {
                                Throwable cause = unwrap(error);
                                if (isCurrentGeneration(generation)) {
                                    handleHttpSessionSignals(generation, cause);
                                }
                                throw new CompletionException(cause);
                            }
                            return codec.decodeResourcesReadResult(result);
                        });
            }

            @NonNull
            @Override
            public CompletableFuture<Void> subscribeResource(@NonNull String uri) {
                JsonRpc20Dispatcher dispatcher = activeDispatcher;
                if (dispatcher == null) {
                    return McpFutures.failed(new IllegalStateException("MCP dispatcher unavailable"));
                }
                return dispatcher.sendRequest(id -> codec.encodeResourcesSubscribe(id, uri), config.requestTimeoutMs())
                        .thenApply(ignored -> null);
            }

            @NonNull
            @Override
            public CompletableFuture<Void> unsubscribeResource(@NonNull String uri) {
                JsonRpc20Dispatcher dispatcher = activeDispatcher;
                if (dispatcher == null) {
                    return CompletableFuture.completedFuture(null);
                }
                return dispatcher.sendRequest(id -> codec.encodeResourcesUnsubscribe(id, uri), config.requestTimeoutMs())
                        .thenApply(ignored -> null);
            }
        };
    }

    @NonNull
    private McpPromptBridge.RemotePromptClient buildPromptClient() {
        return (promptName, arguments) -> {
            long generation;
            JsonRpc20Dispatcher dispatcher;
            synchronized (stateLock) {
                if (!isOperationalLocked()) {
                    return McpFutures.failed(new IllegalStateException(
                            "MCP server '" + config.serverId() + "' is not operational (state=" + state + ")"));
                }
                generation = generationSeq.get();
                dispatcher = activeDispatcher;
            }
            if (dispatcher == null) {
                return McpFutures.failed(new IllegalStateException("MCP dispatcher unavailable"));
            }
            return dispatcher.sendRequest(
                    id -> codec.encodePromptsGet(id, promptName, arguments),
                    config.requestTimeoutMs()
            ).handle((result, error) -> {
                if (error != null) {
                    Throwable cause = unwrap(error);
                    if (isCurrentGeneration(generation)) {
                        handleHttpSessionSignals(generation, cause);
                    }
                    throw new CompletionException(cause);
                }
                return codec.decodePromptsGetResult(result);
            });
        };
    }

    // -----------------------------------------------------------------------
    // Server Notifications & Reverse Requests
    // -----------------------------------------------------------------------

    private void onServerNotification(long generation, @NonNull String method, @Nullable JSONObject params) {
        if (!isCurrentGeneration(generation)) {
            return;
        }
        switch (method) {
            case McpProtocolCodec.NOTIF_TOOLS_LIST_CHANGED,
                    McpProtocolCodec.NOTIF_RESOURCES_LIST_CHANGED,
                    McpProtocolCodec.NOTIF_PROMPTS_LIST_CHANGED -> {
                boolean shouldSync = false;
                synchronized (stateLock) {
                    if (state == McpServerState.READY) {
                        pendingCapabilityResync = false;
                        transitionLocked(McpServerState.SYNCING_CAPABILITIES, null);
                        shouldSync = true;
                    } else if (state == McpServerState.SYNCING_CAPABILITIES
                            || state == McpServerState.DEGRADED
                            || state == McpServerState.SSE_SOFT_RECONNECTING) {
                        pendingCapabilityResync = true;
                    }
                }
                if (shouldSync) {
                    logger.i(TAG, "Received " + method + "; hot-refreshing capabilities for server="
                            + config.serverId());
                    syncAllCapabilities(generation);
                } else {
                    logger.d(TAG, "Coalesced " + method + " while state=" + state
                            + " for server=" + config.serverId());
                }
            }
            case McpProtocolCodec.NOTIF_RESOURCES_UPDATED -> {
                if (params != null) {
                    String uri = McpProtocolCodec.optNullableString(params, "uri");
                    if (uri != null && !uri.isBlank()) {
                        resourceBridge.onResourceUpdated(uri);
                    }
                }
            }
            default -> logger.d(TAG, "Unhandled MCP notification method=" + method + " server=" + config.serverId());
        }
    }

    @NonNull
    private CompletableFuture<JSONObject> onReverseRequest(
            long generation,
            @NonNull String requestId,
            @NonNull String method,
            @Nullable JSONObject params) {
        if (!isCurrentGeneration(generation)) {
            return McpFutures.failed(new JsonRpc20Exception(
                    JsonRpc20Exception.INVALID_REQUEST,
                    "Stale MCP session generation for server=" + config.serverId()));
        }
        JSONObject safeParams = params != null ? params : new JSONObject();
        String negotiatedVersion = negotiatedProtocolVersion;
        if (McpProtocolCodec.METHOD_ELICITATION_CREATE.equals(method)) {
            McpElicitationRequest req = codec.decodeElicitationRequest(requestId, config.serverId(), safeParams);
            if (req.mode() == McpElicitationRequest.Mode.URL
                    && !McpProtocolVersion.supportsUrlElicitation(negotiatedVersion)) {
                return McpFutures.failed(new JsonRpc20Exception(
                        JsonRpc20Exception.INVALID_PARAMS,
                        "URL elicitation requires MCP protocol 2025-11-25 (negotiated=" + negotiatedVersion + ")"));
            }
            return elicitationBridge.handleElicitation(config, req)
                    .thenApply(codec::encodeElicitationResponse);
        }
        if (McpProtocolCodec.METHOD_SAMPLING_CREATE_MESSAGE.equals(method)) {
            McpSamplingRequest req = codec.decodeSamplingRequest(config.serverId(), safeParams);
            if (!req.tools().isEmpty()
                    && !McpProtocolVersion.supportsSamplingTools(negotiatedVersion)) {
                return McpFutures.failed(new JsonRpc20Exception(
                        JsonRpc20Exception.INVALID_PARAMS,
                        "Sampling tools require MCP protocol 2025-11-25 (negotiated=" + negotiatedVersion + ")"));
            }
            return samplingBridge.handleSampling(config, req)
                    .thenApply(codec::encodeSamplingResponse);
        }
        return McpFutures.failed(new JsonRpc20Exception(
                JsonRpc20Exception.METHOD_NOT_FOUND,
                "Unsupported client reverse method: " + method));
    }

    // -----------------------------------------------------------------------
    // 401 Refresh, 404 Session Reset, Exponential Backoff & Error Handling
    // -----------------------------------------------------------------------

    private boolean handleHttpSessionSignals(long generation, @NonNull Throwable cause) {
        if (!(cause instanceof McpTransportPort.McpTransportException transportEx)) {
            return false;
        }
        if (transportEx.isUnauthorized()) {
            handleUnauthorized(
                    generation,
                    transportEx.getMessage() != null ? transportEx.getMessage() : "HTTP 401",
                    transportEx.wwwAuthenticate());
            return true;
        }
        if (transportEx.isSessionExpired()) {
            handleSessionExpired(generation, transportEx.getMessage() != null ? transportEx.getMessage() : "HTTP 404");
            return true;
        }
        return false;
    }

    private void handleUnauthorized(
            long generation,
            @NonNull String reason,
            @Nullable String wwwAuthenticateHeader) {
        boolean canRefresh;
        synchronized (stateLock) {
            if (!isCurrentGeneration(generation)) {
                return;
            }
            // 防止并发请求/GET SSE 重复触发 401 时把正在静默刷新的状态打入终态 AUTH_FAILED
            if (state == McpServerState.AUTHENTICATING
                    || state == McpServerState.AWAITING_USER_AUTH
                    || state == McpServerState.AUTH_FAILED
                    || state == McpServerState.SHUTTING_DOWN
                    || state == McpServerState.DISCONNECTED) {
                logger.d(TAG, "Ignoring duplicate HTTP 401 in state=" + state
                        + " server=" + config.serverId());
                return;
            }
            canRefresh = authProvider != McpAuthProvider.NO_OP && !authRefreshAttemptedInCycle;
            if (canRefresh) {
                authRefreshAttemptedInCycle = true;
                cancelTimersLocked();
                closeActiveTransportLocked();
                transitionLocked(McpServerState.AUTHENTICATING, "HTTP 401 refresh: " + reason);
            }
        }

        if (!canRefresh) {
            failAuth(generation, "HTTP_401", reason);
            return;
        }

        logger.i(TAG, "HTTP 401 received; triggering silent token refresh for server=" + config.serverId());
        authProvider.invalidateToken(config.serverId());
        acquireAuthAndConnect(generation, true, wwwAuthenticateHeader);
    }

    private void handleSessionExpired(long generation, @NonNull String reason) {
        logger.w(TAG, "HTTP 404 Session Expired; clearing Mcp-Session-Id and rebuilding session for server="
                + config.serverId());
        synchronized (stateLock) {
            if (!isCurrentGeneration(generation)) {
                return;
            }
            if (activeTransport != null) {
                activeTransport.clearSessionId();
            }
            mcpSessionId = null;
            lastEventId = null;
        }
        enterReconnectBackoff(generation, "HTTP 404 Session Expired: " + reason);
    }

    private void enterSseSoftReconnect(long generation, @NonNull String reason) {
        int attempt;
        long delayMs;
        synchronized (stateLock) {
            if (!isCurrentGeneration(generation)) {
                return;
            }
            if (state == McpServerState.SYNCING_CAPABILITIES) {
                pendingSseSoftReconnect = true;
                return;
            }
            if (state != McpServerState.READY && state != McpServerState.SSE_SOFT_RECONNECTING) {
                return;
            }
            attempt = sseSoftReconnectAttempts.incrementAndGet();
            if (attempt > MAX_SSE_SOFT_RECONNECT_ATTEMPTS) {
                logger.w(TAG, "SSE soft-reconnect exhausted (" + MAX_SSE_SOFT_RECONNECT_ATTEMPTS
                        + " attempts); escalating to full reconnect server=" + config.serverId());
                // Fall through outside lock to avoid double-locking clarity (stateLock is reentrant anyway)
            } else {
                if (sseReconnectFuture != null) {
                    sseReconnectFuture.cancel(false);
                    sseReconnectFuture = null;
                }
                delayMs = sseRetryDelayMs > 0L ? sseRetryDelayMs : computeBackoffDelayMs(attempt);
                transitionLocked(McpServerState.SSE_SOFT_RECONNECTING, reason);
                sseReconnectFuture = scheduler.schedule(
                        () -> performSseSoftReconnect(generation), delayMs, TimeUnit.MILLISECONDS);
                logger.d(TAG, "Scheduled SSE soft reconnect attempt=" + attempt
                        + " delayMs=" + delayMs + " server=" + config.serverId());
                return;
            }
        }
        enterReconnectBackoff(generation, "SSE soft reconnect exhausted: " + reason);
    }

    private void performSseSoftReconnect(long generation) {
        McpTransportPort transport;
        String eventId;
        Map<String, String> headers;
        synchronized (stateLock) {
            if (!isCurrentGeneration(generation) || state != McpServerState.SSE_SOFT_RECONNECTING) {
                return;
            }
            sseReconnectFuture = null;
            transport = activeTransport;
            if (transport == null) {
                enterReconnectBackoff(generation, "No active transport during SSE soft reconnect");
                return;
            }
            eventId = lastEventId;
            headers = buildDynamicHeaders();
        }
        transport.openServerEventStream(eventId, headers).whenComplete((ignored, err) -> {
            if (!isCurrentGeneration(generation)) {
                return;
            }
            if (err != null) {
                Throwable cause = unwrap(err);
                if (handleHttpSessionSignals(generation, cause)) {
                    return;
                }
                enterSseSoftReconnect(generation, "SSE reopen failed: " + cause.getMessage());
                return;
            }
            boolean shouldSyncCoalesced = false;
            synchronized (stateLock) {
                if (isCurrentGeneration(generation) && state == McpServerState.SSE_SOFT_RECONNECTING) {
                    sseSoftReconnectAttempts.set(0);
                    if (pendingCapabilityResync) {
                        pendingCapabilityResync = false;
                        transitionLocked(McpServerState.SYNCING_CAPABILITIES, null);
                        shouldSyncCoalesced = true;
                    } else {
                        transitionLocked(McpServerState.READY, null);
                    }
                }
            }
            if (shouldSyncCoalesced) {
                syncAllCapabilities(generation);
            }
        });
    }

    private void enterReconnectBackoff(long generation, @NonNull String reason) {
        long delayMs;
        synchronized (stateLock) {
            if (!isCurrentGeneration(generation)
                    || state == McpServerState.SHUTTING_DOWN
                    || state == McpServerState.DISCONNECTED
                    || state == McpServerState.FAILED_PERMANENT) {
                return;
            }
            cancelTimersLocked();
            closeActiveTransportLocked();
            clearBridgedCapabilitiesLocked();
            sseSoftReconnectAttempts.set(0);
            transitionLocked(McpServerState.RECONNECT_BACKOFF, reason);
            int attempt = reconnectAttempts.incrementAndGet();
            delayMs = computeBackoffDelayMs(attempt);
            backoffFuture = scheduler.schedule(() -> onBackoffTimerFired(generation), delayMs, TimeUnit.MILLISECONDS);
        }
        logger.i(TAG, "Scheduled MCP reconnect for server=" + config.serverId() + " in " + delayMs + "ms");
    }

    private void onBackoffTimerFired(long generation) {
        boolean needAuth;
        synchronized (stateLock) {
            if (!isCurrentGeneration(generation) || state != McpServerState.RECONNECT_BACKOFF) {
                return;
            }
            backoffFuture = null;
            needAuth = config.oauthConfig() != null
                    && (activeAuthHeader == null
                    || (activeTokenExpiresAtMs > 0L && clock.nowMs() >= activeTokenExpiresAtMs));
            transitionLocked(needAuth ? McpServerState.AUTHENTICATING : McpServerState.CONNECTING, null);
        }
        if (needAuth) {
            acquireAuthAndConnect(generation, false, null);
        } else {
            connectTransport(generation);
        }
    }

    private void failPermanent(long generation, @NonNull String reason) {
        CompletableFuture<McpServerSnapshot> toFail;
        synchronized (stateLock) {
            if (!isCurrentGeneration(generation)) {
                return;
            }
            cancelTimersLocked();
            closeActiveTransportLocked();
            clearBridgedCapabilitiesLocked();
            transitionLocked(McpServerState.FAILED_PERMANENT, reason);
            toFail = pendingConnectFuture;
            pendingConnectFuture = null;
        }
        logger.e(TAG, "MCP server entered FAILED_PERMANENT server=" + config.serverId() + " reason=" + reason, null);
        if (toFail != null && !toFail.isDone()) {
            toFail.completeExceptionally(new IllegalStateException(reason));
        }
    }

    private void startKeepaliveTimerLocked(long generation) {
        if (keepaliveFuture != null) {
            keepaliveFuture.cancel(false);
            keepaliveFuture = null;
        }
        if (options.pingIntervalMs() <= 0L) {
            return;
        }
        keepaliveFuture = scheduler.scheduleWithFixedDelay(() -> {
            if (isCurrentGeneration(generation)) {
                sendPingProbe();
            }
        }, options.pingIntervalMs(), options.pingIntervalMs(), TimeUnit.MILLISECONDS);
    }

    private void cancelTimersLocked() {
        if (keepaliveFuture != null) {
            keepaliveFuture.cancel(false);
            keepaliveFuture = null;
        }
        if (backoffFuture != null) {
            backoffFuture.cancel(false);
            backoffFuture = null;
        }
        if (sseReconnectFuture != null) {
            sseReconnectFuture.cancel(false);
            sseReconnectFuture = null;
        }
    }

    private void closeActiveTransportLocked() {
        JsonRpc20Dispatcher disp = activeDispatcher;
        activeDispatcher = null;
        if (disp != null) {
            disp.cancelAllPending(new CancellationException("Transport reset"));
        }
        McpTransportPort tr = activeTransport;
        activeTransport = null;
        if (tr != null) {
            try {
                tr.close();
            } catch (RuntimeException ignored) {
            }
        }
    }

    private void clearBridgedCapabilities() {
        synchronized (stateLock) {
            clearBridgedCapabilitiesLocked();
        }
    }

    private void clearBridgedCapabilitiesLocked() {
        toolBridge.clearTools(config.serverId(), instanceId);
        resourceBridge.clear();
        promptBridge.clear();
        toolCount = 0;
        resourceCount = 0;
        resourceTemplateCount = 0;
        promptCount = 0;
    }

    private boolean isOperationalLocked() {
        return state == McpServerState.READY
                || state == McpServerState.DEGRADED
                || state == McpServerState.SSE_SOFT_RECONNECTING;
    }

    private static boolean isCleanSseEof(@Nullable String reason) {
        if (reason == null) {
            return false;
        }
        String lower = reason.toLowerCase(java.util.Locale.ROOT);
        return lower.contains("closed sse stream") || lower.contains("eof");
    }

    private void transitionLocked(@NonNull McpServerState nextState, @Nullable String error) {
        this.state = nextState;
        this.lastError = error;
        this.updatedAtMs = clock.nowMs();
        McpServerSnapshot snap = snapshot();
        publishSnapshot(snap);
    }

    private void publishSnapshot(@NonNull McpServerSnapshot snap) {
        for (Consumer<McpServerSnapshot> listener : snapshotListeners) {
            try {
                listener.accept(snap);
            } catch (RuntimeException ex) {
                logger.w(TAG, "Snapshot listener error: " + ex.getMessage());
            }
        }
        if (eventBus != null) {
            eventBus.publish(new EventEnvelope<>(
                    UUID.randomUUID().toString(),
                    "mcp-" + config.serverId(),
                    TopicId.SYSTEM,
                    null,
                    "mcp:" + config.serverId(),
                    snap.updatedAtMs(),
                    snap));
        }
    }

    @NonNull
    private Map<String, String> buildInitialHeaders() {
        Map<String, String> headers = new LinkedHashMap<>(config.staticHeaders());
        String auth = activeAuthHeader;
        if (auth != null && !auth.isBlank()) {
            headers.put("Authorization", auth);
        }
        return headers;
    }

    @NonNull
    private Map<String, String> buildDynamicHeaders() {
        Map<String, String> headers = new LinkedHashMap<>();
        String auth = activeAuthHeader;
        if (auth != null && !auth.isBlank()) {
            headers.put("Authorization", auth);
        }
        String version = negotiatedProtocolVersion;
        if (version != null && !version.isBlank()) {
            headers.put(McpProtocolVersion.headerName(), version);
        }
        return headers;
    }

    private boolean isCurrentGeneration(long generation) {
        return generationSeq.get() == generation;
    }

    private static boolean isPermanentHandshakeError(@NonNull Throwable cause) {
        if (cause instanceof McpTransportPort.McpTransportException transportEx) {
            return transportEx.isBadRequest() || !transportEx.retryable();
        }
        if (cause instanceof JsonRpc20Exception rpcEx) {
            return rpcEx.code() == JsonRpc20Exception.INVALID_REQUEST
                    || rpcEx.code() == JsonRpc20Exception.INVALID_PARAMS
                    || rpcEx.code() == JsonRpc20Exception.METHOD_NOT_FOUND;
        }
        return false;
    }

    @NonNull
    private static Throwable unwrap(@NonNull Throwable t) {
        Throwable curr = t;
        while (curr.getCause() != null
                && (curr instanceof CompletionException || curr instanceof ExecutionException)) {
            curr = curr.getCause();
        }
        return curr;
    }
}
