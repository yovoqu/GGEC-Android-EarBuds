package com.yovo.biz_agent.internal.kernel.workflow;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.model.workflow.CompensationRecord;
import com.yovo.biz_agent.model.workflow.NodeRetryPolicy;
import com.yovo.biz_agent.model.workflow.WorkflowInterruptException;
import com.yovo.biz_agent.model.workflow.WorkflowNodeState;
import com.yovo.biz_agent.spi.WorkflowDefinition;
import com.yovo.biz_agent.spi.WorkflowExecutionContext;
import com.yovo.biz_agent.spi.WorkflowNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

/**
 * 节点级超时重试与 Saga 逆序补偿控制器。
 */
public final class RetryAndSagaController {

    public static final long DEFAULT_COMPENSATION_TIMEOUT_MS = 15_000L;

    private static final String TAG = "RetryAndSagaController";

    private final ExecutorService nodeWorkerExecutor;
    private final AgentClock clock;
    private final AgentLogger logger;
    private final long compensationTimeoutMs;

    public RetryAndSagaController(
            @NonNull ExecutorService nodeWorkerExecutor,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger) {
        this(nodeWorkerExecutor, clock, logger, DEFAULT_COMPENSATION_TIMEOUT_MS);
    }

    public RetryAndSagaController(
            @NonNull ExecutorService nodeWorkerExecutor,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            long compensationTimeoutMs) {
        this.nodeWorkerExecutor = Objects.requireNonNull(nodeWorkerExecutor, "nodeWorkerExecutor");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.compensationTimeoutMs = Math.max(100L, compensationTimeoutMs);
    }

    public sealed interface NodeExecutionOutcome {
        record Succeeded(@NonNull String nodeId, @NonNull WorkflowNode.StatePatch patch, int attempts)
                implements NodeExecutionOutcome {
        }

        record Interrupted(@NonNull String nodeId, @NonNull WorkflowInterruptException interrupt)
                implements NodeExecutionOutcome {
        }

        record Cancelled(@NonNull String nodeId, @NonNull String reason)
                implements NodeExecutionOutcome {
        }

        record Failed(@NonNull String nodeId, @NonNull String errorMessage, int attempts)
                implements NodeExecutionOutcome {
        }
    }

    public interface RunCancellationView {
        boolean isCancelled();

        @NonNull
        String cancelReason();

        void trackFuture(@NonNull Future<?> future);

        void untrackFuture(@NonNull Future<?> future);

        /** 返回 true 表示在等待期间被取消。 */
        boolean awaitCancel(long waitMs) throws InterruptedException;
    }

    @FunctionalInterface
    public interface NodeStateReporter {
        void onStateChanged(
                @NonNull String nodeId,
                @NonNull WorkflowNodeState previous,
                @NonNull WorkflowNodeState next,
                int attempt,
                @Nullable String detail);
    }

    public record SagaRollbackResult(
            boolean allSucceeded,
            @NonNull List<String> compensatedNodeIds,
            @NonNull List<CompensationRecord> remainingStackInExecutionOrder,
            @Nullable String failureMessage) {
        public SagaRollbackResult {
            compensatedNodeIds = List.copyOf(Objects.requireNonNull(compensatedNodeIds, "compensatedNodeIds"));
            remainingStackInExecutionOrder = List.copyOf(
                    Objects.requireNonNull(remainingStackInExecutionOrder, "remainingStackInExecutionOrder"));
        }
    }

    @NonNull
    public NodeExecutionOutcome executeNode(
            @NonNull WorkflowDefinition.NodeSpec nodeSpec,
            @NonNull WorkflowExecutionContext context,
            @NonNull WorkflowNodeState initialState,
            @NonNull RunCancellationView cancellation,
            @NonNull NodeStateReporter reporter) {
        String nodeId = nodeSpec.nodeId();
        NodeRetryPolicy policy = nodeSpec.retryPolicy();
        WorkflowNodeState currentState = initialState;
        String lastError = "Node execution failed";

        for (int attempt = 1; attempt <= policy.maxAttempts(); attempt++) {
            if (cancellation.isCancelled() || Thread.currentThread().isInterrupted()) {
                reporter.onStateChanged(nodeId, currentState, WorkflowNodeState.CANCELLED,
                        attempt, cancellation.cancelReason());
                return new NodeExecutionOutcome.Cancelled(nodeId, cancellation.cancelReason());
            }

            reporter.onStateChanged(nodeId, currentState, WorkflowNodeState.EXECUTING, attempt, null);
            currentState = WorkflowNodeState.EXECUTING;

            Future<WorkflowNode.StatePatch> future = nodeWorkerExecutor.submit(() -> {
                WorkflowNode.StatePatch patch = nodeSpec.node().execute(context);
                return patch != null ? patch : WorkflowNode.StatePatch.empty();
            });
            cancellation.trackFuture(future);
            try {
                WorkflowNode.StatePatch patch = future.get(policy.nodeTimeoutMs(), TimeUnit.MILLISECONDS);
                if (cancellation.isCancelled()) {
                    reporter.onStateChanged(nodeId, currentState, WorkflowNodeState.CANCELLED,
                            attempt, cancellation.cancelReason());
                    return new NodeExecutionOutcome.Cancelled(nodeId, cancellation.cancelReason());
                }
                reporter.onStateChanged(nodeId, currentState, WorkflowNodeState.SUCCEEDED, attempt, null);
                return new NodeExecutionOutcome.Succeeded(nodeId, patch, attempt);
            } catch (ExecutionException ex) {
                Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                if (cause instanceof WorkflowInterruptException interruptEx) {
                    reporter.onStateChanged(nodeId, currentState, WorkflowNodeState.INTERRUPTED,
                            attempt, interruptEx.prompt());
                    return new NodeExecutionOutcome.Interrupted(nodeId, interruptEx);
                }
                if (cancellation.isCancelled() && (cause instanceof InterruptedException
                        || cause instanceof CancellationException)) {
                    reporter.onStateChanged(nodeId, currentState, WorkflowNodeState.CANCELLED,
                            attempt, cancellation.cancelReason());
                    return new NodeExecutionOutcome.Cancelled(nodeId, cancellation.cancelReason());
                }
                lastError = "Node '" + nodeId + "' failed on attempt " + attempt + "/" + policy.maxAttempts()
                        + ": " + formatThrowable(cause);
                logger.w(TAG, lastError);
                if (!policy.isRetryable(cause)) {
                    logger.w(TAG, "Node '" + nodeId + "' failed with non-retryable exception "
                            + cause.getClass().getSimpleName() + "; aborting further retries");
                    reporter.onStateChanged(nodeId, currentState, WorkflowNodeState.FAILED, attempt, lastError);
                    return new NodeExecutionOutcome.Failed(nodeId, lastError, attempt);
                }
            } catch (TimeoutException ex) {
                future.cancel(true);
                lastError = "Node '" + nodeId + "' timed out after " + policy.nodeTimeoutMs()
                        + "ms on attempt " + attempt + "/" + policy.maxAttempts();
                logger.w(TAG, lastError);
                if (!policy.isRetryable(ex)) {
                    reporter.onStateChanged(nodeId, currentState, WorkflowNodeState.FAILED, attempt, lastError);
                    return new NodeExecutionOutcome.Failed(nodeId, lastError, attempt);
                }
            } catch (CancellationException ex) {
                reporter.onStateChanged(nodeId, currentState, WorkflowNodeState.CANCELLED,
                        attempt, cancellation.cancelReason());
                return new NodeExecutionOutcome.Cancelled(nodeId, cancellation.cancelReason());
            } catch (InterruptedException ex) {
                future.cancel(true);
                if (cancellation.isCancelled()) {
                    reporter.onStateChanged(nodeId, currentState, WorkflowNodeState.CANCELLED,
                            attempt, cancellation.cancelReason());
                    return new NodeExecutionOutcome.Cancelled(nodeId, cancellation.cancelReason());
                }
                Thread.currentThread().interrupt();
                lastError = "Node '" + nodeId + "' interrupted unexpectedly";
                reporter.onStateChanged(nodeId, currentState, WorkflowNodeState.FAILED, attempt, lastError);
                return new NodeExecutionOutcome.Failed(nodeId, lastError, attempt);
            } finally {
                cancellation.untrackFuture(future);
            }

            if (attempt < policy.maxAttempts()) {
                long backoffMs = policy.computeJitteredBackoffMs(
                        attempt, ThreadLocalRandom.current().nextDouble());
                reporter.onStateChanged(nodeId, currentState, WorkflowNodeState.RETRY_WAIT,
                        attempt, "Retrying after " + backoffMs + "ms: " + lastError);
                currentState = WorkflowNodeState.RETRY_WAIT;
                if (backoffMs > 0L) {
                    try {
                        if (cancellation.awaitCancel(backoffMs)) {
                            reporter.onStateChanged(nodeId, currentState, WorkflowNodeState.CANCELLED,
                                    attempt, cancellation.cancelReason());
                            return new NodeExecutionOutcome.Cancelled(nodeId, cancellation.cancelReason());
                        }
                    } catch (InterruptedException ex) {
                        if (cancellation.isCancelled()) {
                            reporter.onStateChanged(nodeId, currentState, WorkflowNodeState.CANCELLED,
                                    attempt, cancellation.cancelReason());
                            return new NodeExecutionOutcome.Cancelled(nodeId, cancellation.cancelReason());
                        }
                        Thread.currentThread().interrupt();
                        reporter.onStateChanged(nodeId, currentState, WorkflowNodeState.FAILED,
                                attempt, "Interrupted during retry backoff");
                        return new NodeExecutionOutcome.Failed(nodeId, "Interrupted during retry backoff", attempt);
                    }
                }
            } else {
                reporter.onStateChanged(nodeId, currentState, WorkflowNodeState.FAILED, attempt, lastError);
                return new NodeExecutionOutcome.Failed(nodeId, lastError, attempt);
            }
        }

        reporter.onStateChanged(nodeId, currentState, WorkflowNodeState.FAILED, policy.maxAttempts(), lastError);
        return new NodeExecutionOutcome.Failed(nodeId, lastError, policy.maxAttempts());
    }

    /** 按已成功节点的逆序（LIFO）依次执行 Saga 补偿处理器，含单补偿器超时保护并在失败时保留未执行栈。 */
    @NonNull
    public SagaRollbackResult executeCompensationStack(
            @NonNull WorkflowDefinition graph,
            @NonNull List<CompensationRecord> stackInExecutionOrder,
            @NonNull Function<String, WorkflowExecutionContext> contextFactory) {
        List<CompensationRecord> remaining = new ArrayList<>(stackInExecutionOrder);
        List<String> compensated = new ArrayList<>();

        for (int i = stackInExecutionOrder.size() - 1; i >= 0; i--) {
            CompensationRecord record = stackInExecutionOrder.get(i);
            if (!graph.hasNode(record.nodeId())) {
                String msg = "COMPENSATION_FAILED: node '" + record.nodeId() + "' not found in graph " + graph.graphId();
                logger.e(TAG, msg, null);
                return new SagaRollbackResult(false, compensated, remaining, msg);
            }
            WorkflowDefinition.NodeSpec spec = graph.requireNode(record.nodeId());
            WorkflowNode.CompensationHandler handler = spec.compensationHandler();
            if (handler == null) {
                remaining.remove(i);
                continue;
            }
            WorkflowExecutionContext compCtx = contextFactory.apply(record.nodeId());
            Future<?> future = nodeWorkerExecutor.submit(() -> {
                handler.compensate(compCtx, record.nodeOutputPatch());
                return null;
            });
            try {
                future.get(compensationTimeoutMs, TimeUnit.MILLISECONDS);
                remaining.remove(i);
                compensated.add(record.nodeId());
                logger.i(TAG, "Saga compensated node=" + record.nodeId()
                        + " atMs=" + clock.nowMs());
            } catch (TimeoutException ex) {
                future.cancel(true);
                String msg = "COMPENSATION_FAILED on node '" + record.nodeId()
                        + "': timed out after " + compensationTimeoutMs + "ms";
                logger.e(TAG, msg, ex);
                return new SagaRollbackResult(false, compensated, remaining, msg);
            } catch (ExecutionException ex) {
                Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                String msg = "COMPENSATION_FAILED on node '" + record.nodeId()
                        + "': " + formatThrowable(cause);
                logger.e(TAG, msg, cause);
                return new SagaRollbackResult(false, compensated, remaining, msg);
            } catch (InterruptedException ex) {
                future.cancel(true);
                Thread.currentThread().interrupt();
                String msg = "COMPENSATION_FAILED on node '" + record.nodeId() + "': interrupted";
                logger.e(TAG, msg, ex);
                return new SagaRollbackResult(false, compensated, remaining, msg);
            } catch (RuntimeException ex) {
                future.cancel(true);
                String msg = "COMPENSATION_FAILED on node '" + record.nodeId()
                        + "': " + formatThrowable(ex);
                logger.e(TAG, msg, ex);
                return new SagaRollbackResult(false, compensated, remaining, msg);
            }
        }
        return new SagaRollbackResult(true, compensated, List.of(), null);
    }

    @NonNull
    private static String formatThrowable(@NonNull Throwable t) {
        String msg = t.getMessage();
        return msg != null && !msg.isBlank()
                ? t.getClass().getSimpleName() + ": " + msg
                : t.getClass().getSimpleName();
    }
}
