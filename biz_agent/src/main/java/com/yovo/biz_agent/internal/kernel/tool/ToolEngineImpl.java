package com.yovo.biz_agent.internal.kernel.tool;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.internal.kernel.policy.DefaultPolicyEngine;
import com.yovo.biz_agent.internal.kernel.security.GuardrailChain;
import com.yovo.biz_agent.internal.kernel.security.SecretRedactor;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentEventBus;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.ArtifactSpillPort;
import com.yovo.biz_agent.internal.port.PolicyPort;
import com.yovo.biz_agent.internal.port.ToolErrorJson;
import com.yovo.biz_agent.internal.port.ToolPort;
import com.yovo.biz_agent.internal.port.ToolRegistry;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.policy.PolicyPhase;
import com.yovo.biz_agent.model.policy.PolicyVerdict;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.telemetry.EventEnvelope;
import com.yovo.biz_agent.model.telemetry.TopicId;
import com.yovo.biz_agent.model.tool.ApprovalDecisionKind;
import com.yovo.biz_agent.model.tool.ApprovalResolution;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.tool.ToolBatchDispatchResult;
import com.yovo.biz_agent.model.tool.ToolCallOutput;
import com.yovo.biz_agent.model.tool.ToolCallRequest;
import com.yovo.biz_agent.model.tool.ToolCircuitState;
import com.yovo.biz_agent.model.tool.ToolError;
import com.yovo.biz_agent.model.tool.ToolHealthSnapshot;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolInvocationState;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolPolicy;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSchemaValidationError;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.ToolExecutor;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 生产级 Tool Engine 05 核心实现（实现 {@link ToolPort}）：
 * <ol>
 *   <li>统一多源工具接入入口（Built-in / Plugin / Host Endpoint / MCP Adapter 共用 {@link #registerSourceTools}，
 *       经 {@link ToolNamespaceResolver} 施加防冲突规范化命名并强制绑定真实 {@link ToolOrigin}，零旁路）；</li>
 *   <li>五段治理流水线（全生命周期发射 {@link ToolInvocationState} 遥测事件，零死状态）：
 *       <ul>
 *         <li>Stage 1：Policy & Visibility Gate（策略白名单 + 能力匹配 + 含私有工具在内的零信任风险上限校验）；</li>
 *         <li>Stage 2：{@link JsonSchemaValidator} 前置校验（失败即返回字段级 LLM 自纠正结构化 JSON）；</li>
 *         <li>Stage 3：{@link ToolCircuitBreaker} + {@link ToolRateLimiter} 健康与配额快速失败防护；</li>
 *         <li>Stage 4：{@link PolicyPort} 统一策略与 {@link HitlPolicyEngine} 评估（动态全局开关/离线阻断 + {@code TOOL_INPUT} 护栏 +
 *             MCP 零信任风险提权 + 会话策略缓存 + 超时自动安全拒签 + 参数修订二次校验）；</li>
 *         <li>Stage 5：全局+单工具非阻塞并发舱壁、真超时/父取消线程中断、抖动指数退避重试、
 *             {@link PolicyPort#evaluateToolOutput}（脱敏 + {@code TOOL_OUTPUT} 护栏）通过后方记录熔断器成功，
 *             以及 {@link ArtifactSpillPort}（>8KB 自动卸载并可通过内置 {@code read_artifact} 分页读回）。</li>
 *       </ul>
 *   </li>
 *   <li>严格因果保序批次调度：{@link ToolBatchScheduler} 按连续只读并行段 + 写操作串行屏障执行。</li>
 * </ol>
 */
public final class ToolEngineImpl implements ToolPort, AutoCloseable {

    public static final int DEFAULT_SPILL_THRESHOLD_BYTES = 8 * 1024;
    public static final int DEFAULT_MAX_IDEMPOTENT_RETRIES = 2;
    public static final long DEFAULT_BASE_RETRY_DELAY_MS = 200L;
    public static final int DEFAULT_MAX_GLOBAL_IN_FLIGHT_TOOLS = 16;
    public static final int DEFAULT_MAX_PER_TOOL_IN_FLIGHT = 4;
    public static final int MAX_IMAGE_ATTACHMENT_BYTES = 10 * 1024 * 1024;
    private static final Set<String> ALLOWED_IMAGE_MIMES = Set.of(
            "image/jpeg", "image/jpg", "image/png", "image/webp", "image/gif");
    private static final String BUILTIN_ARTIFACT_OWNER = "builtin.artifact";
    private static final String TAG = "ToolEngine";

    /** HITL 审批状态监听器（供上层 UI / GovernanceApi 订阅）。 */
    public interface ApprovalListener {
        void onApprovalRequested(@NonNull PendingApproval approval);

        void onApprovalResolved(
                @NonNull String ticketId,
                @Nullable ApprovalDecisionKind decision);
    }

    /** 引擎可调参数。 */
    public record Config(
            int spillThresholdBytes,
            int maxIdempotentRetries,
            long baseRetryDelayMs,
            boolean autoRegisterReadArtifactTool,
            int maxGlobalInFlightTools,
            int maxPerToolInFlight) {

        public Config {
            spillThresholdBytes = Math.max(256, spillThresholdBytes);
            maxIdempotentRetries = Math.max(0, maxIdempotentRetries);
            baseRetryDelayMs = Math.max(1L, baseRetryDelayMs);
            maxGlobalInFlightTools = Math.max(1, maxGlobalInFlightTools);
            maxPerToolInFlight = Math.max(1, Math.min(maxPerToolInFlight, maxGlobalInFlightTools));
        }

        public Config(
                int spillThresholdBytes,
                int maxIdempotentRetries,
                long baseRetryDelayMs,
                boolean autoRegisterReadArtifactTool) {
            this(
                    spillThresholdBytes,
                    maxIdempotentRetries,
                    baseRetryDelayMs,
                    autoRegisterReadArtifactTool,
                    DEFAULT_MAX_GLOBAL_IN_FLIGHT_TOOLS,
                    DEFAULT_MAX_PER_TOOL_IN_FLIGHT);
        }

        @NonNull
        public static Config defaults() {
            return new Config(
                    DEFAULT_SPILL_THRESHOLD_BYTES,
                    DEFAULT_MAX_IDEMPOTENT_RETRIES,
                    DEFAULT_BASE_RETRY_DELAY_MS,
                    true,
                    DEFAULT_MAX_GLOBAL_IN_FLIGHT_TOOLS,
                    DEFAULT_MAX_PER_TOOL_IN_FLIGHT);
        }
    }

    private record SuspendedTicketContext(
            @NonNull ToolCallRequest request,
            @NonNull ExecutionContext context,
            @NonNull ToolExecutor executor,
            long startMs,
            @Nullable Consumer<ToolCallOutput> singleCallback) {
    }

    private final ToolRegistry toolRegistry;
    private final ToolNamespaceResolver namespaceResolver;
    private final ToolCircuitBreaker circuitBreaker;
    private final ToolRateLimiter rateLimiter;
    private final HitlPolicyEngine hitlPolicyEngine;
    private final ToolBatchScheduler batchScheduler;
    private final PolicyPort policyPort;
    @Nullable
    private final ArtifactSpillPort artifactSpillPort;
    @Nullable
    private final AgentEventBus eventBus;
    private final AgentClock clock;
    private final AgentLogger logger;
    private final Executor ioExecutor;
    private final ScheduledExecutorService timerExecutor;
    private final Config config;
    private final ToolConcurrencyBulkhead bulkhead;

    private final CopyOnWriteArrayList<Runnable> catalogListeners = new CopyOnWriteArrayList<>();
    private final ThreadLocal<Boolean> registryChangeSeen = ThreadLocal.withInitial(() -> Boolean.FALSE);
    @Nullable
    private volatile ApprovalListener approvalListener;
    @Nullable
    private volatile TicketResolutionListener ticketResolutionListener;

    public ToolEngineImpl(
            @NonNull ToolRegistry toolRegistry,
            @NonNull ToolNamespaceResolver namespaceResolver,
            @NonNull ToolCircuitBreaker circuitBreaker,
            @NonNull ToolRateLimiter rateLimiter,
            @NonNull HitlPolicyEngine hitlPolicyEngine,
            @NonNull ToolBatchScheduler batchScheduler,
            @NonNull GuardrailChain guardrailChain,
            @Nullable ArtifactSpillPort artifactSpillPort,
            @Nullable AgentEventBus eventBus,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @NonNull Executor ioExecutor,
            @NonNull ScheduledExecutorService timerExecutor,
            @NonNull Config config) {
        this(
                toolRegistry,
                namespaceResolver,
                circuitBreaker,
                rateLimiter,
                hitlPolicyEngine,
                batchScheduler,
                new DefaultPolicyEngine(
                        Objects.requireNonNull(guardrailChain, "guardrailChain"),
                        Objects.requireNonNull(hitlPolicyEngine, "hitlPolicyEngine"),
                        () -> Boolean.TRUE,
                        () -> Boolean.TRUE,
                        eventBus,
                        Objects.requireNonNull(clock, "clock"),
                        Objects.requireNonNull(logger, "logger")),
                artifactSpillPort,
                eventBus,
                clock,
                logger,
                ioExecutor,
                timerExecutor,
                config);
    }

    public ToolEngineImpl(
            @NonNull ToolRegistry toolRegistry,
            @NonNull ToolNamespaceResolver namespaceResolver,
            @NonNull ToolCircuitBreaker circuitBreaker,
            @NonNull ToolRateLimiter rateLimiter,
            @NonNull HitlPolicyEngine hitlPolicyEngine,
            @NonNull ToolBatchScheduler batchScheduler,
            @NonNull GuardrailChain guardrailChain,
            @NonNull Supplier<Boolean> globalEnabledSupplier,
            @NonNull Supplier<Boolean> networkAvailableSupplier,
            @Nullable ArtifactSpillPort artifactSpillPort,
            @Nullable AgentEventBus eventBus,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @NonNull Executor ioExecutor,
            @NonNull ScheduledExecutorService timerExecutor,
            @NonNull Config config) {
        this(
                toolRegistry,
                namespaceResolver,
                circuitBreaker,
                rateLimiter,
                hitlPolicyEngine,
                batchScheduler,
                new DefaultPolicyEngine(
                        Objects.requireNonNull(guardrailChain, "guardrailChain"),
                        Objects.requireNonNull(hitlPolicyEngine, "hitlPolicyEngine"),
                        Objects.requireNonNull(globalEnabledSupplier, "globalEnabledSupplier"),
                        Objects.requireNonNull(networkAvailableSupplier, "networkAvailableSupplier"),
                        eventBus,
                        Objects.requireNonNull(clock, "clock"),
                        Objects.requireNonNull(logger, "logger")),
                artifactSpillPort,
                eventBus,
                clock,
                logger,
                ioExecutor,
                timerExecutor,
                config);
    }

    public ToolEngineImpl(
            @NonNull ToolRegistry toolRegistry,
            @NonNull ToolNamespaceResolver namespaceResolver,
            @NonNull ToolCircuitBreaker circuitBreaker,
            @NonNull ToolRateLimiter rateLimiter,
            @NonNull HitlPolicyEngine hitlPolicyEngine,
            @NonNull ToolBatchScheduler batchScheduler,
            @NonNull PolicyPort policyPort,
            @Nullable ArtifactSpillPort artifactSpillPort,
            @Nullable AgentEventBus eventBus,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @NonNull Executor ioExecutor,
            @NonNull ScheduledExecutorService timerExecutor,
            @NonNull Config config) {
        this.toolRegistry = Objects.requireNonNull(toolRegistry, "toolRegistry");
        this.namespaceResolver = Objects.requireNonNull(namespaceResolver, "namespaceResolver");
        this.circuitBreaker = Objects.requireNonNull(circuitBreaker, "circuitBreaker");
        this.rateLimiter = Objects.requireNonNull(rateLimiter, "rateLimiter");
        this.hitlPolicyEngine = Objects.requireNonNull(hitlPolicyEngine, "hitlPolicyEngine");
        this.batchScheduler = Objects.requireNonNull(batchScheduler, "batchScheduler");
        this.policyPort = Objects.requireNonNull(policyPort, "policyPort");
        this.artifactSpillPort = artifactSpillPort;
        this.eventBus = eventBus;
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.ioExecutor = Objects.requireNonNull(ioExecutor, "ioExecutor");
        this.timerExecutor = Objects.requireNonNull(timerExecutor, "timerExecutor");
        this.config = Objects.requireNonNull(config, "config");
        this.bulkhead = new ToolConcurrencyBulkhead(
                config.maxGlobalInFlightTools(),
                config.maxPerToolInFlight(),
                Math.max(64, config.maxGlobalInFlightTools() * 8));

        this.toolRegistry.addChangeListener(() -> {
            registryChangeSeen.set(Boolean.TRUE);
            notifyCatalogChanged();
        });

        if (this.artifactSpillPort != null && this.config.autoRegisterReadArtifactTool()) {
            registerSourceTools(
                    BUILTIN_ARTIFACT_OWNER,
                    ToolOrigin.BUILTIN_CORE,
                    List.of(ReadArtifactToolFactory.create(this.artifactSpillPort)));
        }
    }

    public void setApprovalListener(@Nullable ApprovalListener listener) {
        this.approvalListener = listener;
    }

    @Override
    public void setTicketResolutionListener(@Nullable TicketResolutionListener listener) {
        this.ticketResolutionListener = listener;
    }

    /**
     * 关闭工具引擎并释放 {@link HitlPolicyEngine} 中所有挂起审批定时任务及舱壁等待队列。
     */
    public void shutdown() {
        List<HitlPolicyEngine.CancelledTicket<SuspendedTicketContext>> cancelled =
                hitlPolicyEngine.shutdown();
        notifyRevokedTickets(cancelled, "Tool engine shut down");
        bulkhead.cancelAllWaiting();
        catalogListeners.clear();
    }

    @Override
    public void close() {
        shutdown();
    }

    @NonNull
    public ToolNamespaceResolver namespaceResolver() {
        return namespaceResolver;
    }

    @NonNull
    public ToolCircuitBreaker circuitBreaker() {
        return circuitBreaker;
    }

    @NonNull
    public ToolRateLimiter rateLimiter() {
        return rateLimiter;
    }

    @NonNull
    public HitlPolicyEngine hitlPolicyEngine() {
        return hitlPolicyEngine;
    }

    @NonNull
    public PolicyPort policyPort() {
        return policyPort;
    }

    @NonNull
    @Override
    public AgentSubscription registerSourceTools(
            @NonNull String sourceOwnerId,
            @NonNull ToolOrigin origin,
            @NonNull List<ToolExecutor> tools) {
        Objects.requireNonNull(sourceOwnerId, "sourceOwnerId");
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(tools, "tools");

        List<ToolExecutor> wrapped = namespaceResolver.replaceSource(sourceOwnerId, origin, tools);
        registryChangeSeen.set(Boolean.FALSE);
        try {
            toolRegistry.replaceOwnerTools(sourceOwnerId, wrapped);
            if (!Boolean.TRUE.equals(registryChangeSeen.get())) {
                notifyCatalogChanged();
            }
        } finally {
            registryChangeSeen.set(Boolean.FALSE);
        }
        return () -> detachSourceTools(sourceOwnerId);
    }

    @Override
    public void detachSourceTools(@NonNull String sourceOwnerId) {
        Objects.requireNonNull(sourceOwnerId, "sourceOwnerId");
        int removed = namespaceResolver.detachSource(sourceOwnerId);
        registryChangeSeen.set(Boolean.FALSE);
        try {
            toolRegistry.unregisterOwner(sourceOwnerId);
            if (removed > 0 && !Boolean.TRUE.equals(registryChangeSeen.get())) {
                notifyCatalogChanged();
            }
        } finally {
            registryChangeSeen.set(Boolean.FALSE);
        }
    }

    @NonNull
    @Override
    public AgentSubscription onToolCatalogChanged(@NonNull Runnable listener) {
        Objects.requireNonNull(listener, "listener");
        catalogListeners.addIfAbsent(listener);
        return () -> catalogListeners.remove(listener);
    }

    @Nullable
    @Override
    public ToolSourceMapping resolveToolSource(@NonNull String exposedToolName) {
        ToolNamespaceResolver.ResolvedEntry entry = namespaceResolver.resolve(exposedToolName);
        return entry == null ? null : entry.toSourceMapping();
    }

    @NonNull
    @Override
    public String resolveCanonicalToolName(@NonNull String requestedToolName) {
        Objects.requireNonNull(requestedToolName, "requestedToolName");
        ToolNamespaceResolver.ResolvedEntry entry = namespaceResolver.resolveUnambiguous(requestedToolName);
        return entry != null ? entry.exposedName() : requestedToolName;
    }

    @NonNull
    @Override
    public List<ToolSpec> listVisibleTools(
            @NonNull ToolPolicy policy,
            @NonNull List<ToolExecutor> privateTools,
            @Nullable Set<ModelCapability> modelCapabilities) {
        Objects.requireNonNull(policy, "policy");
        Objects.requireNonNull(privateTools, "privateTools");
        List<ToolExecutor> candidates = modelCapabilities == null
                ? toolRegistry.resolveFor(policy, privateTools)
                : toolRegistry.resolveFor(policy, privateTools, modelCapabilities);
        List<ToolSpec> visible = new ArrayList<>(candidates.size());
        for (ToolExecutor exec : candidates) {
            ToolSpec spec = exec.spec();
            if (isAllowedByZeroTrustPolicy(spec, policy, isPrivateTool(spec.name(), privateTools))) {
                visible.add(spec);
            }
        }
        return List.copyOf(visible);
    }

    @Override
    public void executeBatch(
            @NonNull List<ToolCallRequest> calls,
            @NonNull ExecutionContext context,
            @NonNull Consumer<ToolBatchDispatchResult> callback) {
        Objects.requireNonNull(calls, "calls");
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(callback, "callback");

        batchScheduler.schedule(
                calls,
                req -> isReadOnlyCall(req, context),
                context::isCancelled,
                (req, stepCallback) -> runGovernancePipeline(req, context, true, stepCallback, null),
                req -> cancelledOutput(req, clock.nowMs()),
                callback);
    }

    @Override
    public void executeSingle(
            @NonNull ToolCallRequest request,
            @NonNull ExecutionContext context,
            @NonNull Consumer<ToolCallOutput> callback) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(callback, "callback");

        runGovernancePipeline(request, context, false, null, callback);
    }

    @Override
    public boolean resolveApproval(
            @NonNull ApprovalResolution resolution,
            @Nullable Consumer<ToolCallOutput> onResolved) {
        Objects.requireNonNull(resolution, "resolution");
        HitlPolicyEngine.ResolvedTicket<SuspendedTicketContext> resolved =
                hitlPolicyEngine.resolve(resolution);
        if (resolved == null) {
            return false;
        }
        handleResolvedTicket(resolved, onResolved);
        return true;
    }

    @NonNull
    @Override
    public List<PendingApproval> listPendingApprovals() {
        return hitlPolicyEngine.listPendingApprovals();
    }

    @NonNull
    @Override
    public List<PendingApproval> listPendingApprovals(@NonNull String sessionId) {
        return hitlPolicyEngine.listPendingApprovals(sessionId);
    }

    @Override
    public void clearSessionPolicies(@NonNull String sessionId) {
        hitlPolicyEngine.clearSessionPolicies(sessionId);
    }

    @NonNull
    @Override
    public List<ToolHealthSnapshot> getHealthSnapshots() {
        return circuitBreaker.snapshots();
    }

    @Override
    public int cancelPendingForSession(@NonNull String sessionId) {
        Objects.requireNonNull(sessionId, "sessionId");
        List<HitlPolicyEngine.CancelledTicket<SuspendedTicketContext>> cancelled =
                hitlPolicyEngine.cancelSession(sessionId);
        notifyRevokedTickets(cancelled, "Session pending approval revoked");
        return cancelled.size();
    }

    @Override
    public int cancelPendingForRun(@NonNull String runId) {
        Objects.requireNonNull(runId, "runId");
        List<HitlPolicyEngine.CancelledTicket<SuspendedTicketContext>> cancelled =
                hitlPolicyEngine.cancelRun(runId);
        notifyRevokedTickets(cancelled, "Run pending approval revoked");
        return cancelled.size();
    }

    private void notifyRevokedTickets(
            @NonNull List<HitlPolicyEngine.CancelledTicket<SuspendedTicketContext>> cancelled,
            @NonNull String reason) {
        for (HitlPolicyEngine.CancelledTicket<SuspendedTicketContext> ticket : cancelled) {
            PendingApproval approval = ticket.approval();
            ApprovalResolution revocation = ApprovalResolution.revoked(approval.approvalId(), reason);
            SuspendedTicketContext suspended = ticket.attachment();
            policyPort.recordAudit(
                    toPolicyContext(suspended.context()),
                    PolicyPhase.TOOL_INPUT,
                    approval.toolName(),
                    ApprovalDecisionKind.REVOKED.name(),
                    approval.approvalId(),
                    approval.riskTier(),
                    reason);
            ApprovalListener listener = approvalListener;
            if (listener != null) {
                listener.onApprovalResolved(approval.approvalId(), ApprovalDecisionKind.REVOKED);
            }
            ToolCallOutput out = cancelledOutput(suspended.request(), suspended.startMs());
            publishEvent(suspended.context(), out, approval.approvalId(), reason);
            if (suspended.singleCallback() != null) {
                suspended.singleCallback().accept(out);
            }
            TicketResolutionListener resolutionListener = ticketResolutionListener;
            if (resolutionListener != null) {
                resolutionListener.onTicketTerminated(approval, revocation, out);
            }
        }
    }

    /**
     * 主动清扫并自动拒签按时钟已超时的挂起票据（供周期调度或确定性时钟测试触发）。
     */
    public int sweepExpiredApprovals() {
        return hitlPolicyEngine.sweepExpired();
    }

    private void runGovernancePipeline(
            @NonNull ToolCallRequest request,
            @NonNull ExecutionContext context,
            boolean suspendBatchMode,
            @Nullable Consumer<ToolBatchScheduler.StepResult> stepCallback,
            @Nullable Consumer<ToolCallOutput> singleCallback) {
        long startMs = clock.nowMs();
        publishRawEvent(context, new ToolExecutionEvent(
                request.callId(),
                request.toolName(),
                ToolInvocationState.RECEIVED,
                null,
                null,
                "Tool call received",
                0L,
                0));

        if (context.isCancelled()) {
            deliverDone(context, cancelledOutput(request, startMs), null, "Cancelled before dispatch",
                    stepCallback, singleCallback);
            return;
        }

        PolicyPort.PolicyContext policyCtx = toPolicyContext(context);

        // Stage 1: Visibility, Read-Only Sandbox & Policy Gate (含私有工具零信任有效风险上限校验)
        ToolExecutor target = resolveAllowedExecutor(request.toolName(), context);
        if (target == null) {
            ToolExecutor ignored = findExecutorIgnoringPolicy(request.toolName(), context);
            boolean blockedByReadOnly = context.readOnlyMode() && ignored != null;
            ToolRiskTier deniedRisk = ignored != null ? policyPort.effectiveRiskTier(ignored.spec()) : null;
            String code = blockedByReadOnly ? "READ_ONLY_SANDBOX_DENIED" : "TOOL_POLICY_DENIED";
            String msg = blockedByReadOnly
                    ? "Tool denied by read-only sandbox: " + request.toolName()
                    : "Tool not allowed or not registered: " + request.toolName();
            policyPort.recordAudit(policyCtx, PolicyPhase.TOOL_INPUT, request.toolName(), "DENY", code, deniedRisk, msg);
            ToolError err = ToolError.policyDenied(code, msg,
                    blockedByReadOnly
                            ? "Only read-only tools are permitted in this sandbox."
                            : "Choose an available tool from the active tool list or inform the user.");
            String json = encodeCanonicalFailureJson(err);
            ToolCallOutput denied = new ToolCallOutput(
                    request.callId(),
                    request.toolName(),
                    ToolInvocationState.POLICY_DENIED,
                    new ToolOutcome.Failure(err),
                    json,
                    null,
                    elapsed(startMs),
                    0);
            deliverDone(context, denied, null, msg, stepCallback, singleCallback);
            return;
        }

        ToolSpec spec = target.spec();

        // Stage 2: JSON Schema Validation (前置校验，零进入执行器)
        publishRawEvent(context, new ToolExecutionEvent(
                request.callId(),
                spec.name(),
                ToolInvocationState.VALIDATING,
                null,
                null,
                "Validating arguments against JSON Schema",
                elapsed(startMs),
                0));
        JsonSchemaValidator.ValidationResult validation =
                JsonSchemaValidator.validate(spec.parametersJsonSchema(), request.rawArgumentsJson());
        if (!validation.valid()) {
            ToolCallOutput schemaErr = buildSchemaErrorOutput(request.callId(), spec.name(), validation, startMs);
            deliverDone(context, schemaErr, null, "Schema validation failed", stepCallback, singleCallback);
            return;
        }

        // Stage 3: Health & Quota Guard (熔断器 + 令牌桶限流)
        publishRawEvent(context, new ToolExecutionEvent(
                request.callId(),
                spec.name(),
                ToolInvocationState.CIRCUIT_CHECK,
                null,
                null,
                "Checking circuit breaker and rate limiter",
                elapsed(startMs),
                0));
        if (circuitBreaker.isBlocked(spec.name())) {
            deliverDone(context, circuitOpenOutput(request, spec.name(), startMs), null,
                    "Circuit breaker open", stepCallback, singleCallback);
            return;
        }
        if (!rateLimiter.tryAcquire(spec.name())) {
            long retryAfter = rateLimiter.retryAfterMs(spec.name());
            String msg = "Tool rate limit exceeded; retry after " + retryAfter + "ms";
            ToolError rateErr = ToolError.transientFailure(
                    "TOOL_RATE_LIMITED",
                    msg,
                    "Wait " + retryAfter + "ms before calling this tool again.",
                    encodeRateLimitDetailsJson(spec.name(), retryAfter));
            ToolCallOutput rateLimited = new ToolCallOutput(
                    request.callId(),
                    spec.name(),
                    ToolInvocationState.FAST_FAILED,
                    new ToolOutcome.Failure(rateErr),
                    encodeCanonicalFailureJson(rateErr),
                    null,
                    elapsed(startMs),
                    0);
            deliverDone(context, rateLimited, null, msg, stepCallback, singleCallback);
            return;
        }

        // Stage 4: Unified Policy & HITL Gate (全局开关/离线门禁 + TOOL_INPUT 护栏 + 零信任风险提权 + HITL)
        publishRawEvent(context, new ToolExecutionEvent(
                request.callId(),
                spec.name(),
                ToolInvocationState.HITL_EVAL,
                null,
                null,
                "Evaluating policy, input guardrails and HITL rules",
                elapsed(startMs),
                0));
        PolicyVerdict policyVerdict = policyPort.evaluateToolCall(
                policyCtx,
                spec,
                context.policy(),
                request.rawArgumentsJson(),
                context.outputGuardrailIds());

        if (policyVerdict instanceof PolicyVerdict.Deny deny) {
            if ("HITL_POLICY_DENIED".equals(deny.ruleId())) {
                ToolError err = ToolError.policyDenied("HITL_POLICY_DENIED", deny.reason(),
                        "This tool was previously denied by user policy.");
                ToolCallOutput rejected = new ToolCallOutput(
                        request.callId(),
                        spec.name(),
                        ToolInvocationState.HUMAN_REJECTED,
                        new ToolOutcome.Failure(err),
                        encodeCanonicalFailureJson(err),
                        null,
                        elapsed(startMs),
                        0);
                deliverDone(context, rejected, null, deny.reason(), stepCallback, singleCallback);
                return;
            }
            String errCode = mapToolInputDenyCode(deny.ruleId());
            ToolError err = buildPolicyDenyError(errCode, deny.ruleId(), deny.reason());
            ToolCallOutput denied = new ToolCallOutput(
                    request.callId(),
                    spec.name(),
                    ToolInvocationState.POLICY_DENIED,
                    new ToolOutcome.Failure(err),
                    encodeCanonicalFailureJson(err),
                    null,
                    elapsed(startMs),
                    0);
            deliverDone(context, denied, null, deny.reason(), stepCallback, singleCallback);
            return;
        }

        if (policyVerdict instanceof PolicyVerdict.RequireApproval) {
            SuspendedTicketContext suspendedCtx = new SuspendedTicketContext(
                    request, context, target, startMs, singleCallback);
            PendingApproval approval = hitlPolicyEngine.createTicket(
                    context.sessionId(),
                    context.runId(),
                    context.agentId(),
                    request.callId(),
                    spec,
                    request.rawArgumentsJson(),
                    suspendedCtx,
                    timedOutTicket -> handleResolvedTicket(timedOutTicket, null));
            logger.i(TAG, "HITL approval requested ticket=" + approval.approvalId()
                    + " tool=" + spec.name() + " effectiveRisk=" + approval.riskTier());
            publishRawEvent(
                    context,
                    new ToolExecutionEvent(
                            request.callId(),
                            spec.name(),
                            ToolInvocationState.AWAITING_HUMAN,
                            approval.approvalId(),
                            null,
                            "Awaiting human approval (" + approval.riskTier() + ")",
                            elapsed(startMs),
                            0));
            ApprovalListener listener = approvalListener;
            if (listener != null) {
                listener.onApprovalRequested(approval);
            }
            if (suspendBatchMode && stepCallback != null) {
                stepCallback.accept(new ToolBatchScheduler.StepResult.Suspended(approval));
            }
            return;
        }

        String finalArgs = request.rawArgumentsJson();
        if (policyVerdict instanceof PolicyVerdict.Allow allow && allow.sanitizedPayload() != null) {
            finalArgs = allow.sanitizedPayload();
            if (!finalArgs.equals(request.rawArgumentsJson())) {
                JsonSchemaValidator.ValidationResult sanitizedCheck =
                        JsonSchemaValidator.validate(spec.parametersJsonSchema(), finalArgs);
                if (!sanitizedCheck.valid()) {
                    ToolCallOutput schemaErr = buildSchemaErrorOutput(
                            request.callId(), spec.name(), sanitizedCheck, startMs);
                    deliverDone(context, schemaErr, null,
                            "Sanitized tool arguments failed JSON Schema validation",
                            stepCallback, singleCallback);
                    return;
                }
            }
        }

        // Stage 5: Execute + Bulkhead + Timeout/Cancel Interruption + Jittered Retry + Output Policy + Spill
        executeStage5(target, request, context, finalArgs, startMs, stepCallback, singleCallback);
    }

    private void handleResolvedTicket(
            @NonNull HitlPolicyEngine.ResolvedTicket<SuspendedTicketContext> resolved,
            @Nullable Consumer<ToolCallOutput> extraCallback) {
        PendingApproval approval = resolved.approval();
        ApprovalResolution resolution = resolved.resolution();
        SuspendedTicketContext suspended = resolved.attachment();
        PolicyPort.PolicyContext policyCtx = toPolicyContext(suspended.context());

        policyPort.recordAudit(
                policyCtx,
                PolicyPhase.TOOL_INPUT,
                suspended.executor().spec().name(),
                resolution.decision().name(),
                approval.approvalId(),
                approval.riskTier(),
                resolution.reason() != null ? resolution.reason() : "Approval resolved");

        ApprovalListener listener = approvalListener;
        if (listener != null) {
            listener.onApprovalResolved(approval.approvalId(), resolution.decision());
        }

        Consumer<ToolCallOutput> combinedCallback = output -> {
            if (suspended.singleCallback() != null) {
                suspended.singleCallback().accept(output);
            }
            if (extraCallback != null) {
                extraCallback.accept(output);
            }
            TicketResolutionListener resolutionListener = ticketResolutionListener;
            if (resolutionListener != null) {
                resolutionListener.onTicketTerminated(approval, resolution, output);
            }
        };

        if (suspended.context().isCancelled()) {
            ToolCallOutput cancelled = cancelledOutput(suspended.request(), suspended.startMs());
            publishEvent(suspended.context(), cancelled, approval.approvalId(), "Cancelled while awaiting approval");
            combinedCallback.accept(cancelled);
            return;
        }

        if (!resolution.decision().isApproved()) {
            String errorCode = resolution.decision() == ApprovalDecisionKind.TIMED_OUT
                    ? "HITL_TIMED_OUT"
                    : "HITL_REJECTED";
            String reason = resolution.reason() != null && !resolution.reason().isBlank()
                    ? resolution.reason()
                    : (resolution.decision() == ApprovalDecisionKind.TIMED_OUT
                    ? "Approval timed out; safely rejected"
                    : "Tool execution rejected by human");
            ToolError rejectErr = ToolError.policyDenied(errorCode, reason,
                    "Do not retry without explicit user confirmation.");
            ToolCallOutput rejected = new ToolCallOutput(
                    suspended.request().callId(),
                    suspended.executor().spec().name(),
                    ToolInvocationState.HUMAN_REJECTED,
                    new ToolOutcome.Failure(rejectErr),
                    encodeCanonicalFailureJson(rejectErr),
                    null,
                    elapsed(suspended.startMs()),
                    0);
            publishEvent(suspended.context(), rejected, approval.approvalId(), reason);
            combinedCallback.accept(rejected);
            return;
        }

        // 若人类在审批时修订了参数，必须强制重跑 JSON Schema 校验与统一策略/护栏校验，绝不允许绕过校验直接执行
        String finalArgs = resolution.editedArgumentsJson() != null
                ? resolution.editedArgumentsJson()
                : approval.argumentsJson();
        if (resolution.editedArgumentsJson() != null) {
            JsonSchemaValidator.ValidationResult recheck = JsonSchemaValidator.validate(
                    suspended.executor().spec().parametersJsonSchema(),
                    finalArgs);
            if (!recheck.valid()) {
                ToolCallOutput schemaErr = buildSchemaErrorOutput(
                        suspended.request().callId(),
                        suspended.executor().spec().name(),
                        recheck,
                        suspended.startMs());
                publishEvent(suspended.context(), schemaErr, approval.approvalId(),
                        "Edited approval arguments failed JSON Schema validation");
                combinedCallback.accept(schemaErr);
                return;
            }
            PolicyVerdict argVerdict = policyPort.evaluateToolArguments(
                    policyCtx,
                    suspended.executor().spec(),
                    finalArgs,
                    suspended.context().outputGuardrailIds());
            if (argVerdict instanceof PolicyVerdict.Deny deny) {
                String errCode = mapToolInputDenyCode(deny.ruleId());
                ToolError denyErr = buildPolicyDenyError(errCode, deny.ruleId(), deny.reason());
                ToolCallOutput blockedOut = new ToolCallOutput(
                        suspended.request().callId(),
                        suspended.executor().spec().name(),
                        ToolInvocationState.POLICY_DENIED,
                        new ToolOutcome.Failure(denyErr),
                        encodeCanonicalFailureJson(denyErr),
                        null,
                        elapsed(suspended.startMs()),
                        0);
                publishEvent(suspended.context(), blockedOut, approval.approvalId(),
                        "Edited approval arguments blocked by policy: " + deny.ruleId());
                combinedCallback.accept(blockedOut);
                return;
            }
            if (argVerdict instanceof PolicyVerdict.Allow allow && allow.sanitizedPayload() != null) {
                finalArgs = allow.sanitizedPayload();
                JsonSchemaValidator.ValidationResult postGuardCheck = JsonSchemaValidator.validate(
                        suspended.executor().spec().parametersJsonSchema(),
                        finalArgs);
                if (!postGuardCheck.valid()) {
                    ToolCallOutput schemaErr = buildSchemaErrorOutput(
                            suspended.request().callId(),
                            suspended.executor().spec().name(),
                            postGuardCheck,
                            suspended.startMs());
                    publishEvent(suspended.context(), schemaErr, approval.approvalId(),
                            "Sanitized approval arguments failed JSON Schema validation");
                    combinedCallback.accept(schemaErr);
                    return;
                }
            }
        } else {
            // 即使未编辑参数，审批恢复时也必须再次核验全局开关与离线门禁（杜绝挂起期间关闭全局开关后仍放行）
            PolicyVerdict resumeCheck = policyPort.evaluateToolArguments(
                    policyCtx,
                    suspended.executor().spec(),
                    finalArgs,
                    List.of());
            if (resumeCheck instanceof PolicyVerdict.Deny deny) {
                String errCode = mapToolInputDenyCode(deny.ruleId());
                ToolError denyErr = buildPolicyDenyError(errCode, deny.ruleId(), deny.reason());
                ToolCallOutput blockedOut = new ToolCallOutput(
                        suspended.request().callId(),
                        suspended.executor().spec().name(),
                        ToolInvocationState.POLICY_DENIED,
                        new ToolOutcome.Failure(denyErr),
                        encodeCanonicalFailureJson(denyErr),
                        null,
                        elapsed(suspended.startMs()),
                        0);
                publishEvent(suspended.context(), blockedOut, approval.approvalId(),
                        "Approval resume blocked by policy: " + deny.ruleId());
                combinedCallback.accept(blockedOut);
                return;
            }
        }

        executeStage5(
                suspended.executor(),
                suspended.request(),
                suspended.context(),
                finalArgs,
                suspended.startMs(),
                null,
                combinedCallback);
    }

    private void executeStage5(
            @NonNull ToolExecutor executor,
            @NonNull ToolCallRequest request,
            @NonNull ExecutionContext context,
            @NonNull String finalArgsJson,
            long startMs,
            @Nullable Consumer<ToolBatchScheduler.StepResult> stepCallback,
            @Nullable Consumer<ToolCallOutput> singleCallback) {
        ToolSpec spec = executor.spec();
        if (context.isCancelled()) {
            deliverDone(context, cancelledOutput(request, startMs), null,
                    "Cancelled before execution", stepCallback, singleCallback);
            return;
        }
        if (!circuitBreaker.tryAcquire(spec.name())) {
            deliverDone(context, circuitOpenOutput(request, spec.name(), startMs), null,
                    "Circuit breaker open at execution entry", stepCallback, singleCallback);
            return;
        }

        runAttempt(executor, request, context, finalArgsJson, startMs, 0, stepCallback, singleCallback);
    }

    private void runAttempt(
            @NonNull ToolExecutor executor,
            @NonNull ToolCallRequest request,
            @NonNull ExecutionContext context,
            @NonNull String finalArgsJson,
            long startMs,
            int attempt,
            @Nullable Consumer<ToolBatchScheduler.StepResult> stepCallback,
            @Nullable Consumer<ToolCallOutput> singleCallback) {
        ToolSpec spec = executor.spec();
        if (context.isCancelled()) {
            circuitBreaker.releaseProbeIfCancelled(spec.name());
            deliverDone(context, cancelledOutput(request, startMs), null,
                    "Cancelled during retry", stepCallback, singleCallback);
            return;
        }

        bulkhead.submit(
                spec.name(),
                context::isCancelled,
                releaseBulkheadPermit -> executeAttemptWithPermit(
                        executor, request, context, finalArgsJson, startMs, attempt,
                        releaseBulkheadPermit, stepCallback, singleCallback),
                () -> {
                    circuitBreaker.releaseProbeIfCancelled(spec.name());
                    deliverDone(context, cancelledOutput(request, startMs), null,
                            "Cancelled while waiting in concurrency bulkhead", stepCallback, singleCallback);
                },
                () -> {
                    circuitBreaker.releaseProbeIfCancelled(spec.name());
                    String msg = "Tool concurrency bulkhead overloaded: " + spec.name();
                    ToolError bhErr = ToolError.transientFailure("TOOL_BULKHEAD_REJECTED", msg,
                            "System is temporarily busy; retry shortly.");
                    ToolCallOutput overloaded = new ToolCallOutput(
                            request.callId(),
                            spec.name(),
                            ToolInvocationState.FAST_FAILED,
                            new ToolOutcome.Failure(bhErr),
                            encodeCanonicalFailureJson(bhErr),
                            null,
                            elapsed(startMs),
                            attempt);
                    deliverDone(context, overloaded, null, msg, stepCallback, singleCallback);
                });
    }

    private void executeAttemptWithPermit(
            @NonNull ToolExecutor executor,
            @NonNull ToolCallRequest request,
            @NonNull ExecutionContext context,
            @NonNull String finalArgsJson,
            long startMs,
            int attempt,
            @NonNull Runnable releaseBulkheadPermit,
            @Nullable Consumer<ToolBatchScheduler.StepResult> stepCallback,
            @Nullable Consumer<ToolCallOutput> singleCallback) {
        ToolSpec spec = executor.spec();
        if (context.isCancelled()) {
            releaseBulkheadPermit.run();
            circuitBreaker.releaseProbeIfCancelled(spec.name());
            deliverDone(context, cancelledOutput(request, startMs), null,
                    "Cancelled after bulkhead acquire", stepCallback, singleCallback);
            return;
        }

        publishRawEvent(context, new ToolExecutionEvent(
                request.callId(), spec.name(), ToolInvocationState.EXECUTING,
                null, null, "Attempt " + (attempt + 1), elapsed(startMs), attempt));

        AtomicBoolean attemptSettled = new AtomicBoolean(false);
        ToolInvocationContext.CancellationToken cancelToken = new ToolInvocationContext.CancellationToken();
        AtomicReference<Future<?>> workerFutureRef = new AtomicReference<>();
        AtomicReference<Thread> workerThreadRef = new AtomicReference<>();
        AtomicReference<ScheduledFuture<?>> timeoutTaskRef = new AtomicReference<>();
        AtomicReference<ScheduledFuture<?>> cancelWatchRef = new AtomicReference<>();

        Runnable cancelTimers = () -> {
            ScheduledFuture<?> timeoutFuture = timeoutTaskRef.get();
            if (timeoutFuture != null) {
                timeoutFuture.cancel(false);
            }
            ScheduledFuture<?> watchFuture = cancelWatchRef.get();
            if (watchFuture != null) {
                watchFuture.cancel(false);
            }
        };

        Runnable interruptWorker = () -> {
            cancelToken.cancel();
            Future<?> future = workerFutureRef.get();
            if (future != null) {
                future.cancel(true);
            } else {
                Thread workerThread = workerThreadRef.get();
                if (workerThread != null && workerThread != Thread.currentThread()) {
                    workerThread.interrupt();
                }
            }
        };

        Consumer<ToolOutcome> onAttemptOutcome = outcome -> {
            releaseBulkheadPermit.run();
            if (context.isCancelled()) {
                circuitBreaker.releaseProbeIfCancelled(spec.name());
                deliverDone(context, cancelledOutput(request, startMs), null,
                        "Cancelled during execution", stepCallback, singleCallback);
                return;
            }
            if (outcome instanceof ToolOutcome.Failure failure) {
                boolean canRetry = spec.retryableOnTransient()
                        && attempt < config.maxIdempotentRetries()
                        && failure.retryable()
                        && circuitBreaker.getState(spec.name()) != ToolCircuitState.OPEN;
                if (canRetry) {
                    long baseDelayMs = config.baseRetryDelayMs() * (1L << Math.min(attempt, 10));
                    long delayMs = applyJitter(baseDelayMs);
                    if (context.isCancelled()) {
                        circuitBreaker.releaseProbeIfCancelled(spec.name());
                        deliverDone(context, cancelledOutput(request, startMs), null,
                                "Cancelled before retry scheduling", stepCallback, singleCallback);
                        return;
                    }
                    logger.i(TAG, "Scheduling jittered idempotent retry #" + (attempt + 1)
                            + " for tool=" + spec.name() + " after " + delayMs + "ms"
                            + " error=" + failure.errorCode());
                    publishRawEvent(context, new ToolExecutionEvent(
                            request.callId(), spec.name(), ToolInvocationState.RETRY_BACKOFF,
                            null, null, "Retry backoff " + delayMs + "ms: " + failure.errorCode(),
                            elapsed(startMs), attempt + 1));
                    try {
                        timerExecutor.schedule(
                                () -> runAttempt(executor, request, context, finalArgsJson, startMs,
                                        attempt + 1, stepCallback, singleCallback),
                                delayMs,
                                TimeUnit.MILLISECONDS);
                        return;
                    } catch (RejectedExecutionException rejectedEx) {
                        circuitBreaker.releaseProbeIfCancelled(spec.name());
                        logger.w(TAG, "Retry scheduling rejected for tool=" + spec.name()
                                + ": " + rejectedEx.getMessage());
                        String msg = "Retry scheduler rejected execution: " + spec.name();
                        ToolError rejErr = ToolError.internal("SCHEDULER_REJECTED", msg);
                        ToolOutcome.Failure rejFailure = new ToolOutcome.Failure(rejErr);
                        ToolCallOutput failedOut = new ToolCallOutput(
                                request.callId(),
                                spec.name(),
                                ToolInvocationState.EXEC_FAILED,
                                rejFailure,
                                encodeCanonicalFailureJson(rejErr),
                                null,
                                elapsed(startMs),
                                attempt);
                        deliverDone(context, failedOut, null, rejFailure.errorCode(), stepCallback, singleCallback);
                        return;
                    }
                }
                if (failure.tripsCircuitBreaker()) {
                    circuitBreaker.recordFailure(spec.name());
                } else {
                    circuitBreaker.releaseProbeIfCancelled(spec.name());
                }
                ToolError cleanErr = redactToolError(failure.error());
                ToolOutcome.Failure cleanFailure = new ToolOutcome.Failure(cleanErr);
                String json = encodeCanonicalFailureJson(cleanErr);
                ToolCallOutput failedOut = new ToolCallOutput(
                        request.callId(),
                        spec.name(),
                        ToolInvocationState.EXEC_FAILED,
                        cleanFailure,
                        json,
                        null,
                        elapsed(startMs),
                        attempt);
                deliverDone(context, failedOut, null, cleanFailure.errorCode(), stepCallback, singleCallback);
                return;
            }

            // 先进入后处理（脱敏 + TOOL_OUTPUT 护栏 + 附件校验 + >8KB 自动 Spill），仅后处理全部放行后方记录熔断器成功
            publishRawEvent(context, new ToolExecutionEvent(
                    request.callId(), spec.name(), ToolInvocationState.POST_PROCESSING,
                    null, null, "Post-processing tool output", elapsed(startMs), attempt));
            ToolCallOutput processed = postProcessSuccess(request, spec, context, outcome, startMs, attempt);
            if (processed.state().isSuccess()) {
                circuitBreaker.recordSuccess(spec.name());
            } else if (processed.outcome() instanceof ToolOutcome.Failure fail && !fail.tripsCircuitBreaker()) {
                circuitBreaker.releaseProbeIfCancelled(spec.name());
            } else {
                circuitBreaker.recordFailure(spec.name());
            }
            deliverDone(context, processed, null, processed.state().name(), stepCallback, singleCallback);
        };

        ScheduledFuture<?> timeoutTask;
        try {
            timeoutTask = timerExecutor.schedule(() -> {
                if (attemptSettled.compareAndSet(false, true)) {
                    cancelTimers.run();
                    interruptWorker.run();
                    logger.w(TAG, "Tool execution timed out: " + spec.name());
                    onAttemptOutcome.accept(new ToolOutcome.Failure(ToolError.transientFailure(
                            "TOOL_TIMEOUT",
                            "Tool execution timed out",
                            "The tool call exceeded its timeout budget; inform the user or retry if appropriate.")));
                }
            }, spec.timeoutMs(), TimeUnit.MILLISECONDS);
            timeoutTaskRef.set(timeoutTask);
        } catch (RejectedExecutionException rejectedEx) {
            releaseBulkheadPermit.run();
            circuitBreaker.releaseProbeIfCancelled(spec.name());
            String msg = "Timer scheduler rejected timeout task for tool: " + spec.name();
            ToolError rejErr = ToolError.internal("SCHEDULER_REJECTED", msg);
            ToolOutcome.Failure rejFailure = new ToolOutcome.Failure(rejErr);
            ToolCallOutput failedOut = new ToolCallOutput(
                    request.callId(),
                    spec.name(),
                    ToolInvocationState.EXEC_FAILED,
                    rejFailure,
                    encodeCanonicalFailureJson(rejErr),
                    null,
                    elapsed(startMs),
                    attempt);
            deliverDone(context, failedOut, null, rejFailure.errorCode(), stepCallback, singleCallback);
            return;
        }

        // 周期性监听父 Run 取消信号，使长耗时/卡死工具在超时前即可立即感知取消并中断工作线程
        long watchIntervalMs = Math.max(15L, Math.min(50L, spec.timeoutMs() / 4L));
        try {
            ScheduledFuture<?> watchTask = timerExecutor.scheduleWithFixedDelay(() -> {
                if (attemptSettled.get()) {
                    ScheduledFuture<?> self = cancelWatchRef.get();
                    if (self != null) {
                        self.cancel(false);
                    }
                    return;
                }
                if (context.isCancelled() && attemptSettled.compareAndSet(false, true)) {
                    cancelTimers.run();
                    interruptWorker.run();
                    releaseBulkheadPermit.run();
                    circuitBreaker.releaseProbeIfCancelled(spec.name());
                    deliverDone(context, cancelledOutput(request, startMs), null,
                            "Cancelled while executing", stepCallback, singleCallback);
                }
            }, watchIntervalMs, watchIntervalMs, TimeUnit.MILLISECONDS);
            cancelWatchRef.set(watchTask);
            if (attemptSettled.get()) {
                watchTask.cancel(false);
            }
        } catch (RejectedExecutionException ignored) {
            // 非关键取消巡检在调度器关闭时不阻断主执行
        }

        ToolInvocationContext invocationContext = new ToolInvocationContext(
                context.traceId(),
                context.sessionId(),
                context.agentId(),
                request.callId(),
                context.activeModelRef(),
                0,
                cancelToken);

        Runnable workerTask = () -> {
            if (context.isCancelled() || cancelToken.isCancelled()) {
                if (attemptSettled.compareAndSet(false, true)) {
                    cancelTimers.run();
                    cancelToken.cancel();
                    releaseBulkheadPermit.run();
                    circuitBreaker.releaseProbeIfCancelled(spec.name());
                    deliverDone(context, cancelledOutput(request, startMs), null,
                            "Cancelled before worker execution", stepCallback, singleCallback);
                }
                return;
            }
            workerThreadRef.set(Thread.currentThread());
            try {
                executor.execute(invocationContext, finalArgsJson, outcome -> {
                    if (attemptSettled.compareAndSet(false, true)) {
                        cancelTimers.run();
                        ToolOutcome safeOutcome = outcome != null
                                ? outcome
                                : new ToolOutcome.Failure("TOOL_NULL_OUTCOME", "Tool returned null outcome");
                        onAttemptOutcome.accept(safeOutcome);
                    }
                });
            } catch (RuntimeException ex) {
                if (attemptSettled.compareAndSet(false, true)) {
                    cancelTimers.run();
                    logger.e(TAG, "Tool execution crashed: " + spec.name(), ex);
                    String msg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
                    onAttemptOutcome.accept(new ToolOutcome.Failure(ToolError.internal("TOOL_EXCEPTION", msg)));
                }
            } finally {
                workerThreadRef.set(null);
            }
        };

        try {
            if (ioExecutor instanceof ExecutorService execService) {
                Future<?> future = execService.submit(workerTask);
                workerFutureRef.set(future);
                if (attemptSettled.get() || cancelToken.isCancelled()) {
                    future.cancel(true);
                }
            } else {
                ioExecutor.execute(workerTask);
            }
        } catch (RejectedExecutionException rejectedEx) {
            if (attemptSettled.compareAndSet(false, true)) {
                cancelTimers.run();
                cancelToken.cancel();
                releaseBulkheadPermit.run();
                circuitBreaker.releaseProbeIfCancelled(spec.name());
                String msg = "IO executor rejected tool execution: " + spec.name();
                ToolError rejErr = ToolError.internal("EXECUTOR_REJECTED", msg);
                ToolOutcome.Failure rejFailure = new ToolOutcome.Failure(rejErr);
                ToolCallOutput failedOut = new ToolCallOutput(
                        request.callId(),
                        spec.name(),
                        ToolInvocationState.EXEC_FAILED,
                        rejFailure,
                        encodeCanonicalFailureJson(rejErr),
                        null,
                        elapsed(startMs),
                        attempt);
                deliverDone(context, failedOut, null, rejFailure.errorCode(), stepCallback, singleCallback);
            }
        }
    }

    @NonNull
    private ToolCallOutput postProcessSuccess(
            @NonNull ToolCallRequest request,
            @NonNull ToolSpec spec,
            @NonNull ExecutionContext context,
            @NonNull ToolOutcome rawOutcome,
            long startMs,
            int retryCount) {
        ToolOutcome validatedOutcome = validateAttachments(spec.name(), rawOutcome);
        String rawJson = extractOutcomeJson(validatedOutcome);
        PolicyVerdict outputVerdict = policyPort.evaluateToolOutput(
                toPolicyContext(context),
                spec,
                rawJson,
                context.outputGuardrailIds());

        if (outputVerdict instanceof PolicyVerdict.Deny deny) {
            ToolError outErr;
            if ("GLOBAL_DISABLED".equals(deny.ruleId())) {
                outErr = ToolError.policyDenied("GLOBAL_DISABLED", deny.reason());
            } else if ("NETWORK_OFFLINE".equals(deny.ruleId())) {
                outErr = ToolError.disconnected("NETWORK_OFFLINE", deny.reason());
            } else {
                String details = encodeRuleDetailsJson(deny.ruleId());
                outErr = new ToolError(
                        "OUTPUT_GUARDRAIL_BLOCKED",
                        ToolError.Category.INTERNAL,
                        false,
                        true,
                        deny.reason(),
                        "Tool output was blocked by output guardrails.",
                        details);
            }
            return new ToolCallOutput(
                    request.callId(),
                    spec.name(),
                    ToolInvocationState.EXEC_FAILED,
                    new ToolOutcome.Failure(outErr),
                    encodeCanonicalFailureJson(outErr),
                    null,
                    elapsed(startMs),
                    retryCount);
        }

        String processedJson = outputVerdict instanceof PolicyVerdict.Allow allow && allow.sanitizedPayload() != null
                ? allow.sanitizedPayload()
                : redactText(rawJson);

        if (validatedOutcome instanceof ToolOutcome.Respond r
                && r.modelGuidance() != null
                && !r.modelGuidance().isBlank()) {
            processedJson = injectModelGuidanceIfJsonObject(
                    processedJson, redactText(r.modelGuidance()));
        }

        byte[] utf8 = processedJson.getBytes(StandardCharsets.UTF_8);
        if (utf8.length > config.spillThresholdBytes() && artifactSpillPort != null) {
            ArtifactSpillPort.SpilledArtifact spilled = artifactSpillPort.spill(
                    context.sessionId(),
                    context.runId(),
                    spec.name() + "_" + request.callId(),
                    "application/json",
                    utf8);
            String spilledEnvelope = encodeSpilledEnvelopeJson(spilled);
            ToolOutcome updatedOutcome = rebuildOutcome(validatedOutcome, spilledEnvelope);
            return new ToolCallOutput(
                    request.callId(),
                    spec.name(),
                    ToolInvocationState.SPILLED_SUCCESS,
                    updatedOutcome,
                    spilledEnvelope,
                    spilled.uri(),
                    elapsed(startMs),
                    retryCount);
        }

        ToolOutcome finalOutcome = rebuildOutcome(validatedOutcome, processedJson);
        return new ToolCallOutput(
                request.callId(),
                spec.name(),
                ToolInvocationState.SUCCEEDED,
                finalOutcome,
                processedJson,
                null,
                elapsed(startMs),
                retryCount);
    }

    @NonNull
    private ToolOutcome validateAttachments(@NonNull String toolName, @NonNull ToolOutcome outcome) {
        if (!(outcome instanceof ToolOutcome.Respond respond) || respond.attachments().isEmpty()) {
            return outcome;
        }
        List<ContentPart> valid = null;
        for (int i = 0; i < respond.attachments().size(); i++) {
            ContentPart part = respond.attachments().get(i);
            boolean keep = true;
            if (part instanceof ContentPart.Image img) {
                String mime = img.mimeType().trim().toLowerCase(Locale.ROOT);
                if (img.data().length == 0
                        || img.data().length > MAX_IMAGE_ATTACHMENT_BYTES
                        || !ALLOWED_IMAGE_MIMES.contains(mime)) {
                    keep = false;
                    logger.w(TAG, "Dropped invalid image attachment from tool=" + toolName
                            + " mime=" + img.mimeType() + " bytes=" + img.data().length);
                }
            }
            if (!keep && valid == null) {
                valid = new ArrayList<>(respond.attachments().subList(0, i));
            } else if (keep && valid != null) {
                valid.add(part);
            }
        }
        if (valid == null) {
            return outcome;
        }
        return new ToolOutcome.Respond(
                respond.resultJson(),
                valid,
                respond.modelGuidance(),
                respond.displaySummary());
    }

    @NonNull
    private static String injectModelGuidanceIfJsonObject(
            @NonNull String json,
            @NonNull String guidance) {
        String trimmed = json.trim();
        if (!trimmed.startsWith("{") || guidance.isBlank()) {
            return json;
        }
        try {
            JSONObject obj = new JSONObject(trimmed);
            if (!obj.has("modelGuidance")) {
                obj.put("modelGuidance", guidance);
                return obj.toString();
            }
            return json;
        } catch (JSONException ignored) {
            return json;
        }
    }

    private boolean isReadOnlyCall(@NonNull ToolCallRequest request, @NonNull ExecutionContext context) {
        ToolExecutor target = resolveAllowedExecutor(request.toolName(), context);
        if (target == null) {
            // 未知或被拒工具保守归入串行屏障，避免越界并发
            return false;
        }
        return target.spec().annotations().readOnly();
    }

    @Nullable
    private ToolExecutor findExecutorIgnoringPolicy(
            @NonNull String toolName,
            @NonNull ExecutionContext context) {
        for (ToolExecutor priv : context.privateTools()) {
            if (priv.spec().name().equals(toolName)) {
                return priv;
            }
        }
        ToolExecutor direct = toolRegistry.find(toolName);
        if (direct != null) {
            return direct;
        }
        ToolNamespaceResolver.ResolvedEntry alias = namespaceResolver.resolveUnambiguous(toolName);
        return alias == null ? null : toolRegistry.find(alias.exposedName());
    }

    @Nullable
    private ToolExecutor resolveAllowedExecutor(
            @NonNull String toolName,
            @NonNull ExecutionContext context) {
        // 私有工具优先于同名公共工具，且同样受 readOnlyMode、modelCapabilities 与 maxRiskTier 硬约束
        for (ToolExecutor priv : context.privateTools()) {
            if (priv.spec().name().equals(toolName)) {
                ToolSpec spec = priv.spec();
                if (isDeniedByReadOnlySandbox(spec, context.readOnlyMode())) {
                    return null;
                }
                if (!matchesModelCapabilities(spec, context.modelCapabilities())) {
                    return null;
                }
                return isAllowedByZeroTrustPolicy(spec, context.policy(), true) ? priv : null;
            }
        }
        ToolExecutor publicExec = toolRegistry.find(toolName);
        if (publicExec == null) {
            ToolNamespaceResolver.ResolvedEntry alias = namespaceResolver.resolveUnambiguous(toolName);
            if (alias != null) {
                publicExec = toolRegistry.find(alias.exposedName());
            }
        }
        if (publicExec == null) {
            return null;
        }
        ToolSpec spec = publicExec.spec();
        if (isDeniedByReadOnlySandbox(spec, context.readOnlyMode())) {
            return null;
        }
        if (!matchesModelCapabilities(spec, context.modelCapabilities())) {
            return null;
        }
        return isAllowedByZeroTrustPolicy(spec, context.policy(), false) ? publicExec : null;
    }

    private static boolean isDeniedByReadOnlySandbox(@NonNull ToolSpec spec, boolean readOnlyMode) {
        if (!readOnlyMode) {
            return false;
        }
        return !spec.annotations().readOnly() || spec.annotations().destructive();
    }

    private boolean isAllowedByZeroTrustPolicy(
            @NonNull ToolSpec spec,
            @NonNull ToolPolicy policy,
            boolean isPrivateTool) {
        if (policy.deniedToolNames().contains(spec.name())) {
            return false;
        }
        ToolRiskTier effectiveRisk = policyPort.effectiveRiskTier(spec);
        if (effectiveRisk.ordinal() > policy.maxRiskTier().ordinal()) {
            return false;
        }
        if (isPrivateTool) {
            return true;
        }
        return policy.allows(spec);
    }

    private static boolean isPrivateTool(@NonNull String toolName, @NonNull List<ToolExecutor> privateTools) {
        for (ToolExecutor priv : privateTools) {
            if (priv.spec().name().equals(toolName)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesModelCapabilities(
            @NonNull ToolSpec spec,
            @Nullable Set<ModelCapability> modelCapabilities) {
        if (modelCapabilities == null) {
            return true;
        }
        return modelCapabilities.containsAll(spec.requiredModelCapabilities());
    }

    @NonNull
    private static PolicyPort.PolicyContext toPolicyContext(@NonNull ExecutionContext context) {
        return new PolicyPort.PolicyContext(
                context.traceId(),
                context.runId(),
                context.sessionId(),
                context.agentId());
    }

    @NonNull
    private static String mapToolInputDenyCode(@NonNull String ruleId) {
        if ("GLOBAL_DISABLED".equals(ruleId)
                || "NETWORK_OFFLINE".equals(ruleId)
                || "TOOL_POLICY_DENIED".equals(ruleId)
                || "TOOL_RISK_EXCEEDED".equals(ruleId)) {
            return ruleId;
        }
        return "TOOL_GUARDRAIL_BLOCKED";
    }

    private static long applyJitter(long baseDelayMs) {
        // ±25% 随机抖动（范围 [0.75 * base, 1.25 * base]），最小 1ms，防止并发重试惊群
        double factor = 0.75d + (ThreadLocalRandom.current().nextDouble() * 0.50d);
        return Math.max(1L, Math.round(baseDelayMs * factor));
    }

    private void deliverDone(
            @NonNull ExecutionContext context,
            @NonNull ToolCallOutput output,
            @Nullable String ticketId,
            @Nullable String detail,
            @Nullable Consumer<ToolBatchScheduler.StepResult> stepCallback,
            @Nullable Consumer<ToolCallOutput> singleCallback) {
        publishEvent(context, output, ticketId, detail);
        if (stepCallback != null) {
            stepCallback.accept(new ToolBatchScheduler.StepResult.Done(output));
        }
        if (singleCallback != null) {
            singleCallback.accept(output);
        }
    }

    private void publishEvent(
            @NonNull ExecutionContext context,
            @NonNull ToolCallOutput output,
            @Nullable String ticketId,
            @Nullable String detail) {
        publishRawEvent(context, new ToolExecutionEvent(
                output.callId(),
                output.toolName(),
                output.state(),
                ticketId,
                output.artifactUri(),
                detail,
                output.durationMs(),
                output.retryCount()));
    }

    private void publishRawEvent(
            @NonNull ExecutionContext context,
            @NonNull ToolExecutionEvent payload) {
        if (eventBus == null) {
            return;
        }
        eventBus.publish(new EventEnvelope<>(
                UUID.randomUUID().toString(),
                context.traceId(),
                TopicId.TOOL,
                context.sessionId(),
                context.agentId(),
                clock.nowMs(),
                payload));
    }

    private void notifyCatalogChanged() {
        for (Runnable listener : catalogListeners) {
            try {
                listener.run();
            } catch (RuntimeException ex) {
                logger.w(TAG, "Tool catalog listener failed: " + ex.getMessage());
            }
        }
    }

    @NonNull
    private ToolCallOutput circuitOpenOutput(
            @NonNull ToolCallRequest request,
            @NonNull String toolName,
            long startMs) {
        long retryAfter = circuitBreaker.remainingCooldownMs(toolName);
        ToolCircuitState state = circuitBreaker.getState(toolName);
        String msg = "Tool circuit breaker is " + state + "; retry after " + retryAfter + "ms";
        ToolError err = ToolError.transientFailure(
                "TOOL_CIRCUIT_OPEN",
                msg,
                "Wait " + retryAfter + "ms for cooldown before retrying this tool.",
                encodeCircuitOpenDetailsJson(toolName, state, retryAfter));
        return new ToolCallOutput(
                request.callId(),
                toolName,
                ToolInvocationState.FAST_FAILED,
                new ToolOutcome.Failure(err),
                encodeCanonicalFailureJson(err),
                null,
                elapsed(startMs),
                0);
    }

    @NonNull
    private ToolCallOutput cancelledOutput(@NonNull ToolCallRequest request, long startMs) {
        String msg = "Tool invocation cancelled";
        ToolError err = ToolError.precondition("TOOL_CANCELLED", msg);
        return new ToolCallOutput(
                request.callId(),
                request.toolName(),
                ToolInvocationState.CANCELLED,
                new ToolOutcome.Failure(err),
                encodeCanonicalFailureJson(err),
                null,
                elapsed(startMs),
                0);
    }

    @NonNull
    private ToolCallOutput buildSchemaErrorOutput(
            @NonNull String callId,
            @NonNull String toolName,
            @NonNull JsonSchemaValidator.ValidationResult validation,
            long startMs) {
        String message = "Arguments for tool '" + toolName
                + "' failed JSON Schema validation (" + validation.errors().size() + " issue(s)).";
        String guidance = "Fix the invalid argument fields listed in details.validationErrors and retry.";
        String detailsJson = encodeValidationDetailsJson(toolName, validation.errors());
        ToolError err = ToolError.validation("SCHEMA_VALIDATION_ERROR", message, guidance, detailsJson);
        return new ToolCallOutput(
                callId,
                toolName,
                ToolInvocationState.SCHEMA_ERROR,
                new ToolOutcome.Failure(err),
                encodeCanonicalFailureJson(err),
                null,
                elapsed(startMs),
                0);
    }

    @NonNull
    private ToolError buildPolicyDenyError(
            @NonNull String errCode,
            @NonNull String ruleId,
            @NonNull String reason) {
        if ("NETWORK_OFFLINE".equals(errCode)) {
            return ToolError.disconnected(errCode, reason, "Network is currently offline.");
        }
        String details = "TOOL_GUARDRAIL_BLOCKED".equals(errCode) ? encodeRuleDetailsJson(ruleId) : null;
        return ToolError.policyDenied(errCode, reason, null, details);
    }

    @NonNull
    private ToolError redactToolError(@NonNull ToolError error) {
        String redactedMsg = policyPort.redactText(error.message());
        String redactedGuidance = error.recoveryGuidance() != null
                ? policyPort.redactText(error.recoveryGuidance())
                : null;
        String redactedDetails = error.detailsJson() != null
                ? policyPort.redactText(error.detailsJson())
                : null;
        return new ToolError(
                error.code(),
                error.category(),
                error.retryable(),
                error.tripsCircuitBreaker(),
                redactedMsg,
                redactedGuidance,
                redactedDetails);
    }

    private long elapsed(long startMs) {
        return Math.max(0L, clock.nowMs() - startMs);
    }

    @NonNull
    private static String extractOutcomeJson(@NonNull ToolOutcome outcome) {
        if (outcome instanceof ToolOutcome.Respond r) {
            return r.resultJson();
        }
        if (outcome instanceof ToolOutcome.Silence s) {
            return s.resultJson();
        }
        if (outcome instanceof ToolOutcome.Handoff h) {
            try {
                return new JSONObject()
                        .put("handoff", h.targetCapabilityOrAgentId())
                        .put("summary", h.summary())
                        .toString();
            } catch (JSONException ignored) {
                return "{}";
            }
        }
        if (outcome instanceof ToolOutcome.EscalateToReasoner esc) {
            try {
                return new JSONObject()
                        .put("escalated_goal", esc.goal())
                        .put("urgency", esc.urgency())
                        .toString();
            } catch (JSONException ignored) {
                return "{}";
            }
        }
        if (outcome instanceof ToolOutcome.Failure f) {
            return encodeCanonicalFailureJson(f.error());
        }
        return "{}";
    }

    @NonNull
    private String redactText(@NonNull String raw) {
        return policyPort != null ? policyPort.redactText(raw) : SecretRedactor.redact(raw);
    }

    @NonNull
    private ToolOutcome rebuildOutcome(@NonNull ToolOutcome rawOutcome, @NonNull String updatedJson) {
        if (rawOutcome instanceof ToolOutcome.Respond r) {
            String redactedGuidance = r.modelGuidance() != null ? redactText(r.modelGuidance()) : null;
            String redactedSummary = r.displaySummary() != null ? redactText(r.displaySummary()) : null;
            if (updatedJson.equals(r.resultJson())
                    && Objects.equals(redactedGuidance, r.modelGuidance())
                    && Objects.equals(redactedSummary, r.displaySummary())) {
                return r;
            }
            return new ToolOutcome.Respond(
                    updatedJson,
                    r.attachments(),
                    redactedGuidance,
                    redactedSummary);
        }
        if (rawOutcome instanceof ToolOutcome.Silence s) {
            return updatedJson.equals(s.resultJson()) ? s : new ToolOutcome.Silence(updatedJson);
        }
        if (rawOutcome instanceof ToolOutcome.Handoff h) {
            String target = h.targetCapabilityOrAgentId();
            String summary = redactText(h.summary());
            try {
                JSONObject parsed = new JSONObject(updatedJson);
                if (parsed.optBoolean("spilled", false)) {
                    summary = updatedJson;
                } else {
                    if (parsed.has("handoff")) {
                        target = parsed.optString("handoff", target);
                    }
                    if (parsed.has("summary")) {
                        summary = redactText(parsed.optString("summary", summary));
                    }
                }
            } catch (JSONException ignored) {
                summary = updatedJson;
            }
            Map<String, String> cleanDelta = new LinkedHashMap<>(h.stateDelta().size());
            for (Map.Entry<String, String> entry : h.stateDelta().entrySet()) {
                cleanDelta.put(entry.getKey(), redactText(entry.getValue()));
            }
            return new ToolOutcome.Handoff(target, summary, cleanDelta);
        }
        if (rawOutcome instanceof ToolOutcome.EscalateToReasoner esc) {
            String goal = redactText(esc.goal());
            String extra = esc.extraContext() != null ? redactText(esc.extraContext()) : null;
            int urgency = esc.urgency();
            try {
                JSONObject parsed = new JSONObject(updatedJson);
                if (parsed.optBoolean("spilled", false)) {
                    extra = updatedJson;
                } else {
                    if (parsed.has("escalated_goal")) {
                        goal = redactText(parsed.optString("escalated_goal", goal));
                    }
                    if (parsed.has("urgency")) {
                        urgency = parsed.optInt("urgency", urgency);
                    }
                }
            } catch (JSONException ignored) {
                goal = updatedJson;
            }
            return new ToolOutcome.EscalateToReasoner(goal, extra, urgency);
        }
        if (rawOutcome instanceof ToolOutcome.Failure f) {
            return new ToolOutcome.Failure(redactToolError(f.error()));
        }
        return rawOutcome;
    }

    /** 统一标准 LLM 工具失败信封（零双重 JSON 转义，完整保留结构化错误类别、重试语义与恢复建议）。 */
    @NonNull
    public static String encodeCanonicalFailureJson(@NonNull ToolError error) {
        return ToolErrorJson.encode(error);
    }

    @NonNull
    private static String encodeValidationDetailsJson(
            @NonNull String toolName,
            @NonNull List<ToolSchemaValidationError> errors) {
        try {
            JSONArray errArray = new JSONArray();
            for (ToolSchemaValidationError err : errors) {
                errArray.put(new JSONObject()
                        .put("path", err.path())
                        .put("expected", err.expected())
                        .put("actual", err.actual())
                        .put("message", err.message()));
            }
            return new JSONObject()
                    .put("tool", toolName)
                    .put("validationErrors", errArray)
                    .toString();
        } catch (JSONException ignored) {
            return "{}";
        }
    }

    @NonNull
    private static String encodeRuleDetailsJson(@NonNull String ruleId) {
        try {
            return new JSONObject().put("ruleId", ruleId).toString();
        } catch (JSONException ignored) {
            return "{}";
        }
    }

    @NonNull
    private static String encodeCircuitOpenDetailsJson(
            @NonNull String toolName,
            @NonNull ToolCircuitState state,
            long retryAfterMs) {
        try {
            return new JSONObject()
                    .put("tool", toolName)
                    .put("circuit_state", state.name())
                    .put("retry_after_ms", retryAfterMs)
                    .toString();
        } catch (JSONException ignored) {
            return "{}";
        }
    }

    @NonNull
    private static String encodeRateLimitDetailsJson(
            @NonNull String toolName,
            long retryAfterMs) {
        try {
            return new JSONObject()
                    .put("tool", toolName)
                    .put("retry_after_ms", retryAfterMs)
                    .toString();
        } catch (JSONException ignored) {
            return "{}";
        }
    }

    @NonNull
    private static String encodeSpilledEnvelopeJson(@NonNull ArtifactSpillPort.SpilledArtifact spilled) {
        try {
            return new JSONObject()
                    .put("spilled", true)
                    .put("artifact_uri", spilled.uri())
                    .put("mime_type", spilled.mimeType())
                    .put("byte_size", spilled.byteSize())
                    .put("preview", spilled.preview())
                    .put("hint", "Output exceeded inline budget and was spilled to artifact storage. "
                            + "Use read_artifact(uri, offset, max_chars) to read remaining content.")
                    .toString();
        } catch (JSONException ignored) {
            return "{\"spilled\":true}";
        }
    }

    /**
     * 非阻塞全局 + 单工具并发舱壁：防止多会话与子代理并发过载导致线程池拒绝（EXECUTOR_REJECTED）。
     */
    private static final class ToolConcurrencyBulkhead {

        private record QueuedItem(
                @NonNull String toolName,
                @NonNull BooleanSupplier cancelled,
                @NonNull Consumer<Runnable> onAcquired,
                @NonNull Runnable onCancelledWhileQueued) {
        }

        private record DispatchItem(
                @NonNull Consumer<Runnable> onAcquired,
                @NonNull Runnable permit) {
        }

        private final int maxGlobal;
        private final int maxPerTool;
        private final int maxQueued;
        private final Object lock = new Object();
        private int globalInFlight;
        private final Map<String, Integer> perToolInFlight = new HashMap<>();
        private final Deque<QueuedItem> waiting = new ArrayDeque<>();

        ToolConcurrencyBulkhead(int maxGlobal, int maxPerTool, int maxQueued) {
            this.maxGlobal = Math.max(1, maxGlobal);
            this.maxPerTool = Math.max(1, Math.min(maxPerTool, this.maxGlobal));
            this.maxQueued = Math.max(1, maxQueued);
        }

        void submit(
                @NonNull String toolName,
                @NonNull BooleanSupplier cancelled,
                @NonNull Consumer<Runnable> onAcquired,
                @NonNull Runnable onCancelledWhileQueued,
                @NonNull Runnable onRejected) {
            if (cancelled.getAsBoolean()) {
                onCancelledWhileQueued.run();
                return;
            }
            Runnable immediatePermit = null;
            boolean rejected = false;
            synchronized (lock) {
                int toolCount = perToolInFlight.getOrDefault(toolName, 0);
                if (globalInFlight < maxGlobal && toolCount < maxPerTool) {
                    globalInFlight++;
                    perToolInFlight.put(toolName, toolCount + 1);
                    immediatePermit = createPermit(toolName);
                } else if (waiting.size() < maxQueued) {
                    waiting.addLast(new QueuedItem(toolName, cancelled, onAcquired, onCancelledWhileQueued));
                } else {
                    rejected = true;
                }
            }
            if (immediatePermit != null) {
                onAcquired.accept(immediatePermit);
            } else if (rejected) {
                onRejected.run();
            }
        }

        void cancelAllWaiting() {
            List<QueuedItem> drained;
            synchronized (lock) {
                if (waiting.isEmpty()) {
                    return;
                }
                drained = new ArrayList<>(waiting);
                waiting.clear();
            }
            for (QueuedItem item : drained) {
                item.onCancelledWhileQueued().run();
            }
        }

        @NonNull
        private Runnable createPermit(@NonNull String toolName) {
            AtomicBoolean released = new AtomicBoolean(false);
            return () -> {
                if (!released.compareAndSet(false, true)) {
                    return;
                }
                List<Runnable> cancelledCallbacks = null;
                List<DispatchItem> toDispatch = null;
                synchronized (lock) {
                    globalInFlight = Math.max(0, globalInFlight - 1);
                    int nextToolCount = perToolInFlight.getOrDefault(toolName, 1) - 1;
                    if (nextToolCount <= 0) {
                        perToolInFlight.remove(toolName);
                    } else {
                        perToolInFlight.put(toolName, nextToolCount);
                    }

                    if (!waiting.isEmpty()) {
                        Iterator<QueuedItem> it = waiting.iterator();
                        while (it.hasNext()) {
                            QueuedItem candidate = it.next();
                            if (candidate.cancelled().getAsBoolean()) {
                                it.remove();
                                if (cancelledCallbacks == null) {
                                    cancelledCallbacks = new ArrayList<>();
                                }
                                cancelledCallbacks.add(candidate.onCancelledWhileQueued());
                                continue;
                            }
                            if (globalInFlight >= maxGlobal) {
                                break;
                            }
                            int candToolCount = perToolInFlight.getOrDefault(candidate.toolName(), 0);
                            if (candToolCount < maxPerTool) {
                                it.remove();
                                globalInFlight++;
                                perToolInFlight.put(candidate.toolName(), candToolCount + 1);
                                if (toDispatch == null) {
                                    toDispatch = new ArrayList<>();
                                }
                                toDispatch.add(new DispatchItem(
                                        candidate.onAcquired(),
                                        createPermit(candidate.toolName())));
                            }
                        }
                    }
                }
                if (cancelledCallbacks != null) {
                    for (Runnable cb : cancelledCallbacks) {
                        cb.run();
                    }
                }
                if (toDispatch != null) {
                    for (DispatchItem item : toDispatch) {
                        item.onAcquired().accept(item.permit());
                    }
                }
            };
        }
    }
}
