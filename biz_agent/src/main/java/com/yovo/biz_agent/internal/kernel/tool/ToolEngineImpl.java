package com.yovo.biz_agent.internal.kernel.tool;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.internal.kernel.security.GuardrailChain;
import com.yovo.biz_agent.internal.kernel.security.SecretRedactor;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentEventBus;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.ArtifactSpillPort;
import com.yovo.biz_agent.internal.port.ToolPort;
import com.yovo.biz_agent.internal.port.ToolRegistry;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.telemetry.EventEnvelope;
import com.yovo.biz_agent.model.telemetry.TopicId;
import com.yovo.biz_agent.model.tool.ApprovalDecisionKind;
import com.yovo.biz_agent.model.tool.ApprovalResolution;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.tool.ToolBatchDispatchResult;
import com.yovo.biz_agent.model.tool.ToolCallOutput;
import com.yovo.biz_agent.model.tool.ToolCallRequest;
import com.yovo.biz_agent.model.tool.ToolCircuitState;
import com.yovo.biz_agent.model.tool.ToolHealthSnapshot;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolInvocationState;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolPolicy;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.Guardrail;
import com.yovo.biz_agent.spi.ToolExecutor;

import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * 生产级 Tool Engine 05 核心实现（实现 {@link ToolPort}）：
 * <ol>
 *   <li>统一多源工具接入入口（Built-in / Plugin / Host Endpoint / MCP Adapter 共用 {@link #registerSourceTools}，
 *       经 {@link ToolNamespaceResolver} 施加防冲突规范化命名并强制绑定真实 {@link ToolOrigin}，零旁路）；</li>
 *   <li>五段治理流水线：
 *       <ul>
 *         <li>Stage 1：Policy & Visibility Gate（策略白名单 + 能力匹配 + 零信任有效风险底线）；</li>
 *         <li>Stage 2：{@link JsonSchemaValidator} 前置校验（失败即返回字段级 LLM 自纠正结构化 JSON）；</li>
 *         <li>Stage 3：{@link ToolCircuitBreaker} + {@link ToolRateLimiter} 健康与配额快速失败防护；</li>
 *         <li>Stage 4：{@link HitlPolicyEngine}（MCP 零信任风险提权 + 会话策略缓存 + 超时自动安全拒签 + 参数修订二次校验）；</li>
 *         <li>Stage 5：执行、幂等指数退避重试、{@link SecretRedactor} 脱敏、{@link GuardrailChain} 输出护栏与
 *             {@link ArtifactSpillPort}（>8KB 自动卸载并可通过内置 {@code read_artifact} 分页读回）。</li>
 *       </ul>
 *   </li>
 *   <li>严格因果保序批次调度：{@link ToolBatchScheduler} 按连续只读并行段 + 写操作串行屏障执行。</li>
 * </ol>
 */
public final class ToolEngineImpl implements ToolPort, AutoCloseable {

    public static final int DEFAULT_SPILL_THRESHOLD_BYTES = 8 * 1024;
    public static final int DEFAULT_MAX_IDEMPOTENT_RETRIES = 2;
    public static final long DEFAULT_BASE_RETRY_DELAY_MS = 200L;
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
            boolean autoRegisterReadArtifactTool) {

        public Config {
            spillThresholdBytes = Math.max(256, spillThresholdBytes);
            maxIdempotentRetries = Math.max(0, maxIdempotentRetries);
            baseRetryDelayMs = Math.max(1L, baseRetryDelayMs);
        }

        @NonNull
        public static Config defaults() {
            return new Config(
                    DEFAULT_SPILL_THRESHOLD_BYTES,
                    DEFAULT_MAX_IDEMPOTENT_RETRIES,
                    DEFAULT_BASE_RETRY_DELAY_MS,
                    true);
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
    private final GuardrailChain guardrailChain;
    @Nullable
    private final ArtifactSpillPort artifactSpillPort;
    @Nullable
    private final AgentEventBus eventBus;
    private final AgentClock clock;
    private final AgentLogger logger;
    private final Executor ioExecutor;
    private final ScheduledExecutorService timerExecutor;
    private final Config config;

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
        this.toolRegistry = Objects.requireNonNull(toolRegistry, "toolRegistry");
        this.namespaceResolver = Objects.requireNonNull(namespaceResolver, "namespaceResolver");
        this.circuitBreaker = Objects.requireNonNull(circuitBreaker, "circuitBreaker");
        this.rateLimiter = Objects.requireNonNull(rateLimiter, "rateLimiter");
        this.hitlPolicyEngine = Objects.requireNonNull(hitlPolicyEngine, "hitlPolicyEngine");
        this.batchScheduler = Objects.requireNonNull(batchScheduler, "batchScheduler");
        this.guardrailChain = Objects.requireNonNull(guardrailChain, "guardrailChain");
        this.artifactSpillPort = artifactSpillPort;
        this.eventBus = eventBus;
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.ioExecutor = Objects.requireNonNull(ioExecutor, "ioExecutor");
        this.timerExecutor = Objects.requireNonNull(timerExecutor, "timerExecutor");
        this.config = Objects.requireNonNull(config, "config");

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
     * 关闭工具引擎并释放 {@link HitlPolicyEngine} 中所有挂起审批定时任务。
     */
    public void shutdown() {
        List<HitlPolicyEngine.CancelledTicket<SuspendedTicketContext>> cancelled =
                hitlPolicyEngine.shutdown();
        notifyRevokedTickets(cancelled, "Tool engine shut down");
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
            ApprovalListener listener = approvalListener;
            if (listener != null) {
                listener.onApprovalResolved(approval.approvalId(), ApprovalDecisionKind.REVOKED);
            }
            SuspendedTicketContext suspended = ticket.attachment();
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

        if (context.isCancelled()) {
            deliverDone(context, cancelledOutput(request, startMs), null, "Cancelled before dispatch",
                    stepCallback, singleCallback);
            return;
        }

        // Stage 1: Visibility, Read-Only Sandbox & Policy Gate (含零信任有效风险校验)
        ToolExecutor target = resolveAllowedExecutor(request.toolName(), context);
        if (target == null) {
            boolean blockedByReadOnly = context.readOnlyMode() && findExecutorIgnoringPolicy(request.toolName(), context) != null;
            String code = blockedByReadOnly ? "READ_ONLY_SANDBOX_DENIED" : "TOOL_POLICY_DENIED";
            String msg = blockedByReadOnly
                    ? "Tool denied by read-only sandbox: " + request.toolName()
                    : "Tool not allowed or not registered: " + request.toolName();
            String json = encodeFailureJson(code, msg);
            ToolCallOutput denied = new ToolCallOutput(
                    request.callId(),
                    request.toolName(),
                    ToolInvocationState.POLICY_DENIED,
                    new ToolOutcome.Failure(code, msg),
                    json,
                    null,
                    elapsed(startMs),
                    0);
            deliverDone(context, denied, null, msg, stepCallback, singleCallback);
            return;
        }

        ToolSpec spec = target.spec();

        // Stage 2: JSON Schema Validation (前置校验，零进入执行器)
        JsonSchemaValidator.ValidationResult validation =
                JsonSchemaValidator.validate(spec.parametersJsonSchema(), request.rawArgumentsJson());
        if (!validation.valid()) {
            String errJson = validation.toSelfCorrectionJson(spec.name());
            ToolCallOutput schemaErr = new ToolCallOutput(
                    request.callId(),
                    spec.name(),
                    ToolInvocationState.SCHEMA_ERROR,
                    new ToolOutcome.Failure("SCHEMA_VALIDATION_ERROR", errJson),
                    errJson,
                    null,
                    elapsed(startMs),
                    0);
            deliverDone(context, schemaErr, null, "Schema validation failed", stepCallback, singleCallback);
            return;
        }

        // Stage 3: Health & Quota Guard (熔断器 + 令牌桶限流)
        if (circuitBreaker.isBlocked(spec.name())) {
            deliverDone(context, circuitOpenOutput(request, spec.name(), startMs), null,
                    "Circuit breaker open", stepCallback, singleCallback);
            return;
        }
        if (!rateLimiter.tryAcquire(spec.name())) {
            long retryAfter = rateLimiter.retryAfterMs(spec.name());
            String msg = "Tool rate limit exceeded; retry after " + retryAfter + "ms";
            String json = encodeRateLimitJson(spec.name(), retryAfter, msg);
            ToolCallOutput rateLimited = new ToolCallOutput(
                    request.callId(),
                    spec.name(),
                    ToolInvocationState.FAST_FAILED,
                    new ToolOutcome.Failure("TOOL_RATE_LIMITED", msg),
                    json,
                    null,
                    elapsed(startMs),
                    0);
            deliverDone(context, rateLimited, null, msg, stepCallback, singleCallback);
            return;
        }

        // Stage 4: HITL Policy & Approval Gate (零信任风险提权 + 会话策略缓存 + 超时自动拒签)
        HitlPolicyEngine.Evaluation eval = hitlPolicyEngine.evaluate(context.sessionId(), spec);
        if (eval instanceof HitlPolicyEngine.Evaluation.DeniedByPolicy denied) {
            String json = encodeFailureJson("HITL_POLICY_DENIED", denied.reason());
            ToolCallOutput rejected = new ToolCallOutput(
                    request.callId(),
                    spec.name(),
                    ToolInvocationState.HUMAN_REJECTED,
                    new ToolOutcome.Failure("HITL_POLICY_DENIED", denied.reason()),
                    json,
                    null,
                    elapsed(startMs),
                    0);
            deliverDone(context, rejected, null, denied.reason(), stepCallback, singleCallback);
            return;
        }

        if (eval instanceof HitlPolicyEngine.Evaluation.RequiresApproval) {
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

        // Stage 5: Execute + Idempotent Exponential Backoff Retry + Redact + Output Guardrail + Spill
        executeStage5(target, request, context, request.rawArgumentsJson(), startMs, stepCallback, singleCallback);
    }

    private void handleResolvedTicket(
            @NonNull HitlPolicyEngine.ResolvedTicket<SuspendedTicketContext> resolved,
            @Nullable Consumer<ToolCallOutput> extraCallback) {
        PendingApproval approval = resolved.approval();
        ApprovalResolution resolution = resolved.resolution();
        SuspendedTicketContext suspended = resolved.attachment();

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
            String json = encodeFailureJson(errorCode, reason);
            ToolCallOutput rejected = new ToolCallOutput(
                    suspended.request().callId(),
                    suspended.executor().spec().name(),
                    ToolInvocationState.HUMAN_REJECTED,
                    new ToolOutcome.Failure(errorCode, reason),
                    json,
                    null,
                    elapsed(suspended.startMs()),
                    0);
            publishEvent(suspended.context(), rejected, approval.approvalId(), reason);
            combinedCallback.accept(rejected);
            return;
        }

        // 若人类在审批时修订了参数，必须强制重跑 JSON Schema 校验与护栏校验，绝不允许绕过校验直接执行
        String finalArgs = resolution.editedArgumentsJson() != null
                ? resolution.editedArgumentsJson()
                : approval.argumentsJson();
        if (resolution.editedArgumentsJson() != null) {
            JsonSchemaValidator.ValidationResult recheck = JsonSchemaValidator.validate(
                    suspended.executor().spec().parametersJsonSchema(),
                    finalArgs);
            if (!recheck.valid()) {
                String errJson = recheck.toSelfCorrectionJson(suspended.executor().spec().name());
                ToolCallOutput schemaErr = new ToolCallOutput(
                        suspended.request().callId(),
                        suspended.executor().spec().name(),
                        ToolInvocationState.SCHEMA_ERROR,
                        new ToolOutcome.Failure("SCHEMA_VALIDATION_ERROR", errJson),
                        errJson,
                        null,
                        elapsed(suspended.startMs()),
                        0);
                publishEvent(suspended.context(), schemaErr, approval.approvalId(),
                        "Edited approval arguments failed JSON Schema validation");
                combinedCallback.accept(schemaErr);
                return;
            }
            if (!suspended.context().outputGuardrailIds().isEmpty()) {
                Guardrail.Result argGuard = guardrailChain.evaluateChain(
                        suspended.context().outputGuardrailIds(),
                        new Guardrail.Context(
                                Guardrail.Phase.INPUT,
                                suspended.context().agentId(),
                                suspended.context().sessionId(),
                                finalArgs,
                                true,
                                true));
                if (argGuard instanceof Guardrail.Result.Block block) {
                    String blockedMsg = SecretRedactor.redact(block.reason());
                    String blockedJson = encodeGuardrailBlockJson(block.code(), blockedMsg);
                    ToolCallOutput blockedOut = new ToolCallOutput(
                            suspended.request().callId(),
                            suspended.executor().spec().name(),
                            ToolInvocationState.POLICY_DENIED,
                            new ToolOutcome.Failure("TOOL_GUARDRAIL_BLOCKED", blockedMsg),
                            blockedJson,
                            null,
                            elapsed(suspended.startMs()),
                            0);
                    publishEvent(suspended.context(), blockedOut, approval.approvalId(),
                            "Edited approval arguments blocked by guardrail: " + block.code());
                    combinedCallback.accept(blockedOut);
                    return;
                }
                if (argGuard instanceof Guardrail.Result.Allow allow && allow.sanitizedText() != null) {
                    finalArgs = allow.sanitizedText();
                    JsonSchemaValidator.ValidationResult postGuardCheck = JsonSchemaValidator.validate(
                            suspended.executor().spec().parametersJsonSchema(),
                            finalArgs);
                    if (!postGuardCheck.valid()) {
                        String errJson = postGuardCheck.toSelfCorrectionJson(suspended.executor().spec().name());
                        ToolCallOutput schemaErr = new ToolCallOutput(
                                suspended.request().callId(),
                                suspended.executor().spec().name(),
                                ToolInvocationState.SCHEMA_ERROR,
                                new ToolOutcome.Failure("SCHEMA_VALIDATION_ERROR", errJson),
                                errJson,
                                null,
                                elapsed(suspended.startMs()),
                                0);
                        publishEvent(suspended.context(), schemaErr, approval.approvalId(),
                                "Sanitized approval arguments failed JSON Schema validation");
                        combinedCallback.accept(schemaErr);
                        return;
                    }
                }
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

        publishRawEvent(context, new ToolExecutionEvent(
                request.callId(), spec.name(), ToolInvocationState.EXECUTING,
                null, null, "Attempt " + (attempt + 1), elapsed(startMs), attempt));

        AtomicBoolean attemptSettled = new AtomicBoolean(false);
        Consumer<ToolOutcome> onAttemptOutcome = outcome -> {
            if (context.isCancelled()) {
                circuitBreaker.releaseProbeIfCancelled(spec.name());
                deliverDone(context, cancelledOutput(request, startMs), null,
                        "Cancelled during execution", stepCallback, singleCallback);
                return;
            }
            if (outcome instanceof ToolOutcome.Failure failure) {
                boolean canRetry = spec.annotations().idempotent()
                        && attempt < config.maxIdempotentRetries()
                        && isTransientFailure(failure.errorCode())
                        && circuitBreaker.getState(spec.name()) != ToolCircuitState.OPEN;
                if (canRetry) {
                    long delayMs = config.baseRetryDelayMs() * (1L << Math.min(attempt, 10));
                    logger.i(TAG, "Scheduling idempotent retry #" + (attempt + 1)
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
                        ToolOutcome.Failure rejFailure = new ToolOutcome.Failure("SCHEDULER_REJECTED", msg);
                        ToolCallOutput failedOut = new ToolCallOutput(
                                request.callId(),
                                spec.name(),
                                ToolInvocationState.EXEC_FAILED,
                                rejFailure,
                                encodeFailureJson(rejFailure.errorCode(), rejFailure.message()),
                                null,
                                elapsed(startMs),
                                attempt);
                        deliverDone(context, failedOut, null, rejFailure.errorCode(), stepCallback, singleCallback);
                        return;
                    }
                }
                circuitBreaker.recordFailure(spec.name());
                String redactedMsg = SecretRedactor.redact(failure.message());
                ToolOutcome.Failure cleanFailure = new ToolOutcome.Failure(failure.errorCode(), redactedMsg);
                String json = encodeFailureJson(cleanFailure.errorCode(), cleanFailure.message());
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

            // 执行成功 -> 熔断器记成功 -> 进入后处理（脱敏 + 输出护栏 + >8KB 自动 Spill）
            circuitBreaker.recordSuccess(spec.name());
            ToolCallOutput processed = postProcessSuccess(request, spec, context, outcome, startMs, attempt);
            deliverDone(context, processed, null, processed.state().name(), stepCallback, singleCallback);
        };

        ScheduledFuture<?> timeoutTask;
        try {
            timeoutTask = timerExecutor.schedule(() -> {
                if (attemptSettled.compareAndSet(false, true)) {
                    logger.w(TAG, "Tool execution timed out: " + spec.name());
                    onAttemptOutcome.accept(new ToolOutcome.Failure("TOOL_TIMEOUT", "Tool execution timed out"));
                }
            }, spec.timeoutMs(), TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException rejectedEx) {
            circuitBreaker.releaseProbeIfCancelled(spec.name());
            String msg = "Timer scheduler rejected timeout task for tool: " + spec.name();
            ToolOutcome.Failure rejFailure = new ToolOutcome.Failure("SCHEDULER_REJECTED", msg);
            ToolCallOutput failedOut = new ToolCallOutput(
                    request.callId(),
                    spec.name(),
                    ToolInvocationState.EXEC_FAILED,
                    rejFailure,
                    encodeFailureJson(rejFailure.errorCode(), rejFailure.message()),
                    null,
                    elapsed(startMs),
                    attempt);
            deliverDone(context, failedOut, null, rejFailure.errorCode(), stepCallback, singleCallback);
            return;
        }

        ToolInvocationContext invocationContext = new ToolInvocationContext(
                context.traceId(),
                context.sessionId(),
                context.agentId(),
                request.callId(),
                context.activeModelRef());

        try {
            ioExecutor.execute(() -> {
                if (context.isCancelled()) {
                    if (attemptSettled.compareAndSet(false, true)) {
                        timeoutTask.cancel(false);
                        circuitBreaker.releaseProbeIfCancelled(spec.name());
                        deliverDone(context, cancelledOutput(request, startMs), null,
                                "Cancelled before worker execution", stepCallback, singleCallback);
                    }
                    return;
                }
                try {
                    executor.execute(invocationContext, finalArgsJson, outcome -> {
                        if (attemptSettled.compareAndSet(false, true)) {
                            timeoutTask.cancel(false);
                            ToolOutcome safeOutcome = outcome != null
                                    ? outcome
                                    : new ToolOutcome.Failure("TOOL_NULL_OUTCOME", "Tool returned null outcome");
                            onAttemptOutcome.accept(safeOutcome);
                        }
                    });
                } catch (RuntimeException ex) {
                    if (attemptSettled.compareAndSet(false, true)) {
                        timeoutTask.cancel(false);
                        logger.e(TAG, "Tool execution crashed: " + spec.name(), ex);
                        String msg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
                        onAttemptOutcome.accept(new ToolOutcome.Failure("TOOL_EXCEPTION", msg));
                    }
                }
            });
        } catch (RejectedExecutionException rejectedEx) {
            if (attemptSettled.compareAndSet(false, true)) {
                timeoutTask.cancel(false);
                circuitBreaker.releaseProbeIfCancelled(spec.name());
                String msg = "IO executor rejected tool execution: " + spec.name();
                ToolOutcome.Failure rejFailure = new ToolOutcome.Failure("EXECUTOR_REJECTED", msg);
                ToolCallOutput failedOut = new ToolCallOutput(
                        request.callId(),
                        spec.name(),
                        ToolInvocationState.EXEC_FAILED,
                        rejFailure,
                        encodeFailureJson(rejFailure.errorCode(), rejFailure.message()),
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
        String rawJson = extractOutcomeJson(rawOutcome);
        String processedJson = SecretRedactor.redact(rawJson);

        if (!context.outputGuardrailIds().isEmpty()) {
            Guardrail.Result guardResult = guardrailChain.evaluateChain(
                    context.outputGuardrailIds(),
                    new Guardrail.Context(
                            Guardrail.Phase.OUTPUT,
                            context.agentId(),
                            context.sessionId(),
                            processedJson,
                            true,
                            true));
            if (guardResult instanceof Guardrail.Result.Block block) {
                String blockedMsg = SecretRedactor.redact(block.reason());
                String blockedJson = encodeGuardrailBlockJson(block.code(), blockedMsg);
                return new ToolCallOutput(
                        request.callId(),
                        spec.name(),
                        ToolInvocationState.EXEC_FAILED,
                        new ToolOutcome.Failure("OUTPUT_GUARDRAIL_BLOCKED", blockedMsg),
                        blockedJson,
                        null,
                        elapsed(startMs),
                        retryCount);
            }
            if (guardResult instanceof Guardrail.Result.Allow allow && allow.sanitizedText() != null) {
                processedJson = allow.sanitizedText();
            }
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
            ToolOutcome updatedOutcome = rebuildOutcome(rawOutcome, spilledEnvelope);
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

        ToolOutcome finalOutcome = processedJson.equals(rawJson)
                ? rawOutcome
                : rebuildOutcome(rawOutcome, processedJson);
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
        return toolRegistry.find(toolName);
    }

    @Nullable
    private ToolExecutor resolveAllowedExecutor(
            @NonNull String toolName,
            @NonNull ExecutionContext context) {
        // 私有工具优先于同名公共工具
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
        ToolRiskTier effectiveRisk = hitlPolicyEngine.effectiveRiskTier(spec);
        if (isPrivateTool) {
            if (spec.origin() == ToolOrigin.EXTERNAL_MCP) {
                return effectiveRisk.ordinal() <= policy.maxRiskTier().ordinal();
            }
            return true;
        }
        if (!policy.allows(spec)) {
            return false;
        }
        return effectiveRisk.ordinal() <= policy.maxRiskTier().ordinal();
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
        String json = encodeCircuitOpenJson(toolName, state, retryAfter, msg);
        return new ToolCallOutput(
                request.callId(),
                toolName,
                ToolInvocationState.FAST_FAILED,
                new ToolOutcome.Failure("TOOL_CIRCUIT_OPEN", msg),
                json,
                null,
                elapsed(startMs),
                0);
    }

    @NonNull
    private ToolCallOutput cancelledOutput(@NonNull ToolCallRequest request, long startMs) {
        String msg = "Tool invocation cancelled";
        return new ToolCallOutput(
                request.callId(),
                request.toolName(),
                ToolInvocationState.CANCELLED,
                new ToolOutcome.Failure("TOOL_CANCELLED", msg),
                encodeFailureJson("TOOL_CANCELLED", msg),
                null,
                elapsed(startMs),
                0);
    }

    private long elapsed(long startMs) {
        return Math.max(0L, clock.nowMs() - startMs);
    }

    private static boolean isTransientFailure(@NonNull String errorCode) {
        String upper = errorCode.toUpperCase(Locale.ROOT);
        return upper.contains("TIMEOUT")
                || upper.contains("BUSY")
                || upper.contains("TRANSIENT")
                || upper.contains("NETWORK")
                || upper.contains("RETRY")
                || upper.contains("UNAVAILABLE")
                || upper.contains("RATE_LIMIT");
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
            return encodeFailureJson(f.errorCode(), f.message());
        }
        return "{}";
    }

    @NonNull
    private static ToolOutcome rebuildOutcome(@NonNull ToolOutcome rawOutcome, @NonNull String updatedJson) {
        if (rawOutcome instanceof ToolOutcome.Respond r) {
            return new ToolOutcome.Respond(updatedJson, r.attachments());
        }
        if (rawOutcome instanceof ToolOutcome.Silence) {
            return new ToolOutcome.Silence(updatedJson);
        }
        if (rawOutcome instanceof ToolOutcome.Handoff h) {
            String target = h.targetCapabilityOrAgentId();
            String summary = SecretRedactor.redact(h.summary());
            try {
                JSONObject parsed = new JSONObject(updatedJson);
                if (parsed.optBoolean("spilled", false)) {
                    summary = updatedJson;
                } else {
                    if (parsed.has("handoff")) {
                        target = parsed.optString("handoff", target);
                    }
                    if (parsed.has("summary")) {
                        summary = parsed.optString("summary", summary);
                    }
                }
            } catch (JSONException ignored) {
                summary = updatedJson;
            }
            Map<String, String> cleanDelta = new LinkedHashMap<>(h.stateDelta().size());
            for (Map.Entry<String, String> entry : h.stateDelta().entrySet()) {
                cleanDelta.put(entry.getKey(), SecretRedactor.redact(entry.getValue()));
            }
            return new ToolOutcome.Handoff(target, summary, cleanDelta);
        }
        if (rawOutcome instanceof ToolOutcome.EscalateToReasoner esc) {
            String goal = SecretRedactor.redact(esc.goal());
            String extra = esc.extraContext() != null ? SecretRedactor.redact(esc.extraContext()) : null;
            int urgency = esc.urgency();
            try {
                JSONObject parsed = new JSONObject(updatedJson);
                if (parsed.optBoolean("spilled", false)) {
                    extra = updatedJson;
                } else {
                    if (parsed.has("escalated_goal")) {
                        goal = parsed.optString("escalated_goal", goal);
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
            return new ToolOutcome.Failure(f.errorCode(), SecretRedactor.redact(f.message()));
        }
        return rawOutcome;
    }

    @NonNull
    private static String encodeFailureJson(@NonNull String errorCode, @NonNull String message) {
        try {
            return new JSONObject()
                    .put("ok", false)
                    .put("error", errorCode)
                    .put("message", message)
                    .toString();
        } catch (JSONException ignored) {
            return "{\"ok\":false,\"error\":\"TOOL_ERROR\"}";
        }
    }

    @NonNull
    private static String encodeGuardrailBlockJson(@NonNull String code, @NonNull String message) {
        try {
            return new JSONObject()
                    .put("ok", false)
                    .put("error", "OUTPUT_GUARDRAIL_BLOCKED")
                    .put("code", code)
                    .put("message", message)
                    .toString();
        } catch (JSONException ignored) {
            return "{\"ok\":false,\"error\":\"OUTPUT_GUARDRAIL_BLOCKED\"}";
        }
    }

    @NonNull
    private static String encodeCircuitOpenJson(
            @NonNull String toolName,
            @NonNull ToolCircuitState state,
            long retryAfterMs,
            @NonNull String message) {
        try {
            return new JSONObject()
                    .put("ok", false)
                    .put("error", "TOOL_CIRCUIT_OPEN")
                    .put("tool", toolName)
                    .put("circuit_state", state.name())
                    .put("retry_after_ms", retryAfterMs)
                    .put("message", message)
                    .toString();
        } catch (JSONException ignored) {
            return "{\"ok\":false,\"error\":\"TOOL_CIRCUIT_OPEN\"}";
        }
    }

    @NonNull
    private static String encodeRateLimitJson(
            @NonNull String toolName,
            long retryAfterMs,
            @NonNull String message) {
        try {
            return new JSONObject()
                    .put("ok", false)
                    .put("error", "TOOL_RATE_LIMITED")
                    .put("tool", toolName)
                    .put("retry_after_ms", retryAfterMs)
                    .put("message", message)
                    .toString();
        } catch (JSONException ignored) {
            return "{\"ok\":false,\"error\":\"TOOL_RATE_LIMITED\"}";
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
}
