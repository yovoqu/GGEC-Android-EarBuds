package com.yovo.biz_agent.internal.kernel.core;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.model.run.RunBudget;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentUsage;

import java.util.Objects;

/**
 * 单次 Agent Run 硬预算闸门：精准管控推理步数、工具调用次数、Handoff 深度、累计 Token 用量与墙钟耗时。
 */
public final class BudgetGovernor {

    public enum LimitKind {
        MAX_REASONING_STEPS,
        MAX_TOOL_CALLS,
        MAX_HANDOFF_DEPTH,
        MAX_INPUT_TOKENS,
        MAX_WALL_TIME
    }

    public sealed interface CheckResult {
        record Allowed() implements CheckResult {
            public static final Allowed INSTANCE = new Allowed();
        }

        record Exceeded(@NonNull LimitKind kind, @NonNull String reason) implements CheckResult {
            public Exceeded {
                Objects.requireNonNull(kind, "kind");
                Objects.requireNonNull(reason, "reason");
            }

            @NonNull
            public AgentError toAgentError() {
                return AgentError.of(AgentError.Kind.BUDGET_EXCEEDED, reason);
            }
        }

        default boolean isAllowed() {
            return this instanceof Allowed;
        }
    }

    private final RunBudget budget;
    private final AgentClock clock;
    private final long startedAtMs;

    private int reasoningSteps;
    private int toolCallCount;
    private int handoffCount;
    private AgentUsage totalUsage = AgentUsage.EMPTY;
    private int wallClockPauseDepth;
    private long wallClockPausedAtMs = -1L;
    private long totalPausedWallTimeMs;

    public BudgetGovernor(@NonNull RunBudget budget, @NonNull AgentClock clock) {
        this.budget = Objects.requireNonNull(budget, "budget");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.startedAtMs = clock.nowMs();
    }

    /** 冻结墙钟计时（用于 {@code AWAITING_APPROVAL} / {@code PAUSED} 等等待外部响应阶段，不消耗 {@code maxWallTimeMs}）。 */
    public synchronized void pauseWallClock() {
        if (wallClockPauseDepth == 0) {
            wallClockPausedAtMs = clock.nowMs();
        }
        wallClockPauseDepth++;
    }

    /** 恢复墙钟计时（与 {@link #pauseWallClock()} 配对使用）。 */
    public synchronized void resumeWallClock() {
        if (wallClockPauseDepth <= 0) {
            return;
        }
        wallClockPauseDepth--;
        if (wallClockPauseDepth == 0 && wallClockPausedAtMs >= 0L) {
            totalPausedWallTimeMs += Math.max(0L, clock.nowMs() - wallClockPausedAtMs);
            wallClockPausedAtMs = -1L;
        }
    }

    public synchronized boolean isWallClockPaused() {
        return wallClockPauseDepth > 0;
    }

    /** 每次进入模型推理步前校验墙钟、推理步数与累计输入 Token 上限。 */
    @NonNull
    public synchronized CheckResult checkBeforeReasoningStep() {
        long elapsed = elapsedMs();
        if (elapsed >= budget.maxWallTimeMs()) {
            return new CheckResult.Exceeded(
                    LimitKind.MAX_WALL_TIME,
                    "Wall-time budget exceeded: elapsed=" + elapsed + "ms, max=" + budget.maxWallTimeMs() + "ms");
        }
        if (reasoningSteps >= budget.maxReasoningSteps()) {
            return new CheckResult.Exceeded(
                    LimitKind.MAX_REASONING_STEPS,
                    "Reasoning step budget exceeded: used=" + reasoningSteps
                            + ", max=" + budget.maxReasoningSteps());
        }
        if (totalUsage.inputTokens() >= budget.maxInputTokens()) {
            return new CheckResult.Exceeded(
                    LimitKind.MAX_INPUT_TOKENS,
                    "Input token budget exceeded: used=" + totalUsage.inputTokens()
                            + ", max=" + budget.maxInputTokens());
        }
        return CheckResult.Allowed.INSTANCE;
    }

    /** 每次派发工具批次前校验墙钟与单 Run 工具调用总数上限。 */
    @NonNull
    public synchronized CheckResult checkBeforeToolCalls(int requestedCalls) {
        int safeCalls = Math.max(0, requestedCalls);
        long elapsed = elapsedMs();
        if (elapsed >= budget.maxWallTimeMs()) {
            return new CheckResult.Exceeded(
                    LimitKind.MAX_WALL_TIME,
                    "Wall-time budget exceeded before tool calls: elapsed=" + elapsed
                            + "ms, max=" + budget.maxWallTimeMs() + "ms");
        }
        if (toolCallCount + safeCalls > budget.maxToolCallsPerRun()) {
            return new CheckResult.Exceeded(
                    LimitKind.MAX_TOOL_CALLS,
                    "Tool call budget exceeded: used=" + toolCallCount
                            + " + requested=" + safeCalls + " > max=" + budget.maxToolCallsPerRun());
        }
        return CheckResult.Allowed.INSTANCE;
    }

    /** 每次执行 Handoff 前校验墙钟与最大交接深度（防乒乓死循环）。 */
    @NonNull
    public synchronized CheckResult checkBeforeHandoff() {
        long elapsed = elapsedMs();
        if (elapsed >= budget.maxWallTimeMs()) {
            return new CheckResult.Exceeded(
                    LimitKind.MAX_WALL_TIME,
                    "Wall-time budget exceeded before handoff: elapsed=" + elapsed
                            + "ms, max=" + budget.maxWallTimeMs() + "ms");
        }
        if (handoffCount >= budget.maxHandoffDepth()) {
            return new CheckResult.Exceeded(
                    LimitKind.MAX_HANDOFF_DEPTH,
                    "Handoff depth budget exceeded: used=" + handoffCount
                            + ", max=" + budget.maxHandoffDepth());
        }
        return CheckResult.Allowed.INSTANCE;
    }

    public synchronized int recordReasoningStep() {
        reasoningSteps++;
        return reasoningSteps;
    }

    public synchronized int recordToolCalls(int count) {
        if (count > 0) {
            toolCallCount += count;
        }
        return toolCallCount;
    }

    public synchronized int recordHandoff() {
        handoffCount++;
        return handoffCount;
    }

    @NonNull
    public synchronized AgentUsage recordUsage(@Nullable AgentUsage stepUsage) {
        if (stepUsage != null && !stepUsage.isEmpty()) {
            totalUsage = totalUsage.plus(stepUsage);
        }
        return totalUsage;
    }

    @NonNull
    public RunBudget budget() {
        return budget;
    }

    public synchronized int reasoningSteps() {
        return reasoningSteps;
    }

    public synchronized int toolCallCount() {
        return toolCallCount;
    }

    public synchronized int handoffCount() {
        return handoffCount;
    }

    @NonNull
    public synchronized AgentUsage totalUsage() {
        return totalUsage;
    }

    public synchronized long elapsedMs() {
        long now = clock.nowMs();
        long currentPause = wallClockPauseDepth > 0 && wallClockPausedAtMs >= 0L
                ? Math.max(0L, now - wallClockPausedAtMs)
                : 0L;
        return Math.max(0L, (now - startedAtMs) - totalPausedWallTimeMs - currentPause);
    }

    public synchronized long remainingWallTimeMs() {
        return Math.max(0L, budget.maxWallTimeMs() - elapsedMs());
    }

    /** 计算派生 Sub-Agent 时可用的受限预算（不超过父 Run 剩余墙钟与 Token 预算）。 */
    @NonNull
    public synchronized RunBudget deriveChildBudget(@Nullable RunBudget override) {
        long remWall = Math.max(1L, remainingWallTimeMs());
        int remInputTokens = Math.max(1, budget.maxInputTokens() - totalUsage.inputTokens());
        int remSteps = Math.max(1, budget.maxReasoningSteps() - reasoningSteps);
        int remTools = Math.max(0, budget.maxToolCallsPerRun() - toolCallCount);
        int remHandoffs = Math.max(0, budget.maxHandoffDepth() - handoffCount);
        RunBudget remainingCeiling = new RunBudget(
                remSteps,
                remTools,
                remHandoffs,
                remInputTokens,
                remWall,
                Math.min(budget.stepTimeoutMs(), remWall),
                budget.maxModelRetries(),
                budget.retryInitialBackoffMs(),
                budget.retryMaxBackoffMs());
        return override == null ? remainingCeiling : override.clampTo(remainingCeiling);
    }
}
