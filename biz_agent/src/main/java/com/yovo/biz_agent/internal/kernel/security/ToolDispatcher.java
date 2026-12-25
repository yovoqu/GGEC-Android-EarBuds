package com.yovo.biz_agent.internal.kernel.security;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.spi.ToolExecutor;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOutcome;

import java.util.List;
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
 * 异步工具调度器：
 * - 工具权限范围校验（仅允许调用当前 Agent 可见工具集）
 * - 三级风险分级：TIER_2_CONSEQUENTIAL_HITL 自动挂起并产出 PendingApproval，人工审批后继续执行
 * - 异步超时保护与异常隔离
 */
public final class ToolDispatcher {

    private static final String TAG = "ToolDispatcher";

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
        executeWithTimeout(target, context, argumentsJson, callback);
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
        executeWithTimeout(suspended.executor(), suspended.context(), finalArgs, suspended.callback());
        return true;
    }

    private void executeWithTimeout(
            @NonNull ToolExecutor executor,
            @NonNull ToolInvocationContext context,
            @NonNull String argumentsJson,
            @NonNull Consumer<ToolOutcome> callback) {
        AtomicBoolean completed = new AtomicBoolean(false);
        long timeoutMs = executor.spec().timeoutMs();
        ScheduledFuture<?> timeoutTask = timerExecutor.schedule(() -> {
            if (completed.compareAndSet(false, true)) {
                logger.w(TAG, "Tool timed out: " + executor.spec().name());
                callback.accept(new ToolOutcome.Failure("TOOL_TIMEOUT", "Tool execution timed out"));
            }
        }, timeoutMs, TimeUnit.MILLISECONDS);

        ioExecutor.execute(() -> {
            try {
                executor.execute(context, argumentsJson, outcome -> {
                    if (completed.compareAndSet(false, true)) {
                        timeoutTask.cancel(false);
                        callback.accept(outcome);
                    }
                });
            } catch (RuntimeException ex) {
                if (completed.compareAndSet(false, true)) {
                    timeoutTask.cancel(false);
                    logger.e(TAG, "Tool execution crashed: " + executor.spec().name(), ex);
                    callback.accept(new ToolOutcome.Failure("TOOL_EXCEPTION", ex.getMessage() != null ? ex.getMessage() : "Tool error"));
                }
            }
        });
    }
}
