package com.yovo.biz_agent.internal.kernel.security;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.spi.ToolExecutor;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * 生产级异步工具调度器：
 * <ul>
 *   <li>工具权限范围校验（仅允许调用当前 Agent 可见工具集）；</li>
 *   <li>三级风险分级：{@code TIER_2_CONSEQUENTIAL_HITL} 自动挂起并产出 {@link PendingApproval}，人工审批后继续执行；</li>
 *   <li>MCP 幂等注解驱动的瞬态错误自动重试（{@code annotations.idempotent()}，最多 1 次轻量退避重试）；</li>
 *   <li>敏感凭据脱敏与超长结果结构化截断（<= 12,000 字符），防止单次工具响应挤爆模型上下文。</li>
 * </ul>
 */
public final class ToolDispatcher {

    private static final String TAG = "ToolDispatcher";
    static final int MAX_RESULT_JSON_CHARS = 12_000;
    private static final long IDEMPOTENT_RETRY_DELAY_MS = 200L;

    public interface ApprovalListener {
        void onApprovalRequested(@NonNull PendingApproval approval);

        void onApprovalResolved(@NonNull String approvalId);
    }

    private record SuspendedExecution(
            PendingApproval approval,
            ToolExecutor executor,
            ToolInvocationContext context,
            Consumer<ToolOutcome> callback) {
    }

    private final Executor ioExecutor;
    private final ScheduledExecutorService timerExecutor;
    private final AgentClock clock;
    private final AgentLogger logger;
    @Nullable
    private volatile ApprovalListener approvalListener;
    private final Map<String, SuspendedExecution> pendingApprovals = new ConcurrentHashMap<>();

    public ToolDispatcher(
            @NonNull Executor ioExecutor,
            @NonNull ScheduledExecutorService timerExecutor,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger) {
        this.ioExecutor = Objects.requireNonNull(ioExecutor, "ioExecutor");
        this.timerExecutor = Objects.requireNonNull(timerExecutor, "timerExecutor");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    public void setApprovalListener(@Nullable ApprovalListener listener) {
        this.approvalListener = listener;
    }

    @NonNull
    public List<PendingApproval> listPendingApprovals() {
        return pendingApprovals.values().stream()
                .map(SuspendedExecution::approval)
                .toList();
    }

    public void dispatch(
            @NonNull List<ToolExecutor> allowedExecutors,
            @NonNull ToolInvocationContext context,
            @NonNull String toolName,
            @NonNull String argumentsJson,
            @NonNull Consumer<ToolOutcome> callback) {
        ToolExecutor target = null;
        for (ToolExecutor exec : allowedExecutors) {
            if (exec.spec().name().equals(toolName)) {
                target = exec;
                break;
            }
        }
        if (target == null) {
            callback.accept(new ToolOutcome.Failure("TOOL_NOT_ALLOWED", "Tool not available: " + toolName));
            return;
        }
        if (target.spec().requiresHumanApproval()) {
            String approvalId = UUID.randomUUID().toString();
            PendingApproval approval = new PendingApproval(
                    approvalId,
                    context.sessionId(),
                    context.agentId(),
                    context.callId(),
                    toolName,
                    argumentsJson,
                    target.spec().riskTier(),
                    clock.nowMs());
            pendingApprovals.put(approvalId, new SuspendedExecution(approval, target, context, callback));
            logger.i(TAG, "HITL approval requested id=" + approvalId + " tool=" + toolName);
            ApprovalListener listener = approvalListener;
            if (listener != null) {
                listener.onApprovalRequested(approval);
            }
            return;
        }
        executeWithRetry(target, context, argumentsJson, 0, callback);
    }

    public boolean resolveApproval(
            @NonNull String approvalId,
            boolean approved,
            @Nullable String modifiedArgsJson) {
        SuspendedExecution suspended = pendingApprovals.remove(approvalId);
        if (suspended == null) {
            return false;
        }
        ApprovalListener listener = approvalListener;
        if (listener != null) {
            listener.onApprovalResolved(approvalId);
        }
        if (!approved) {
            suspended.callback().accept(new ToolOutcome.Failure("HITL_REJECTED", "User rejected tool execution"));
            return true;
        }
        String finalArgs = modifiedArgsJson != null ? modifiedArgsJson : suspended.approval().argumentsJson();
        executeWithRetry(suspended.executor(), suspended.context(), finalArgs, 0, suspended.callback());
        return true;
    }

    private void executeWithRetry(
            @NonNull ToolExecutor executor,
            @NonNull ToolInvocationContext context,
            @NonNull String argumentsJson,
            int attempt,
            @NonNull Consumer<ToolOutcome> finalCallback) {
        AtomicBoolean completed = new AtomicBoolean(false);
        long timeoutMs = executor.spec().timeoutMs();
        Consumer<ToolOutcome> handleAttemptOutcome = outcome -> {
            if (attempt == 0
                    && executor.spec().annotations().idempotent()
                    && outcome instanceof ToolOutcome.Failure failure
                    && isTransientFailure(failure.errorCode())) {
                logger.i(TAG, "Retrying idempotent tool=" + executor.spec().name()
                        + " after transient error=" + failure.errorCode());
                timerExecutor.schedule(
                        () -> executeWithRetry(executor, context, argumentsJson, 1, finalCallback),
                        IDEMPOTENT_RETRY_DELAY_MS,
                        TimeUnit.MILLISECONDS);
                return;
            }
            finalCallback.accept(sanitizeOutcome(outcome));
        };

        ScheduledFuture<?> timeoutTask = timerExecutor.schedule(() -> {
            if (completed.compareAndSet(false, true)) {
                logger.w(TAG, "Tool timed out: " + executor.spec().name());
                handleAttemptOutcome.accept(new ToolOutcome.Failure("TOOL_TIMEOUT", "Tool execution timed out"));
            }
        }, timeoutMs, TimeUnit.MILLISECONDS);

        ioExecutor.execute(() -> {
            try {
                executor.execute(context, argumentsJson, outcome -> {
                    if (completed.compareAndSet(false, true)) {
                        timeoutTask.cancel(false);
                        handleAttemptOutcome.accept(outcome);
                    }
                });
            } catch (RuntimeException ex) {
                if (completed.compareAndSet(false, true)) {
                    timeoutTask.cancel(false);
                    logger.e(TAG, "Tool execution crashed: " + executor.spec().name(), ex);
                    handleAttemptOutcome.accept(new ToolOutcome.Failure(
                            "TOOL_EXCEPTION", ex.getMessage() != null ? ex.getMessage() : "Tool error"));
                }
            }
        });
    }

    private static boolean isTransientFailure(@NonNull String errorCode) {
        String upper = errorCode.toUpperCase(Locale.ROOT);
        return upper.contains("TIMEOUT")
                || upper.contains("BUSY")
                || upper.contains("TRANSIENT")
                || upper.contains("NETWORK")
                || upper.contains("RETRY");
    }

    @NonNull
    private static ToolOutcome sanitizeOutcome(@NonNull ToolOutcome outcome) {
        if (outcome instanceof ToolOutcome.Respond respond) {
            String redacted = SecretRedactor.redact(respond.resultJson());
            String bounded = truncateIfOversized(redacted);
            if (!bounded.equals(respond.resultJson())) {
                return new ToolOutcome.Respond(bounded, respond.attachments());
            }
        } else if (outcome instanceof ToolOutcome.Failure failure) {
            String redactedMsg = SecretRedactor.redact(failure.message());
            if (!redactedMsg.equals(failure.message())) {
                return new ToolOutcome.Failure(failure.errorCode(), redactedMsg);
            }
        }
        return outcome;
    }

    @NonNull
    private static String truncateIfOversized(@NonNull String rawJson) {
        if (rawJson.length() <= MAX_RESULT_JSON_CHARS) {
            return rawJson;
        }
        int previewLen = Math.max(512, MAX_RESULT_JSON_CHARS - 256);
        String preview = rawJson.substring(0, previewLen);
        try {
            return new JSONObject()
                    .put("truncated", true)
                    .put("originalChars", rawJson.length())
                    .put("preview", preview)
                    .toString();
        } catch (JSONException ignored) {
            return preview;
        }
    }
}
