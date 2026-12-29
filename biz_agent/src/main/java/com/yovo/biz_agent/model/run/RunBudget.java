package com.yovo.biz_agent.model.run;

import androidx.annotation.NonNull;

import java.util.Objects;

/**
 * 单次 Agent Run 硬预算约束（步数、工具调用总数、Handoff 深度、累计输入 Token、墙钟耗时、单步超时与退避重试）。
 */
public record RunBudget(
        int maxReasoningSteps,
        int maxToolCallsPerRun,
        int maxHandoffDepth,
        int maxInputTokens,
        long maxWallTimeMs,
        long stepTimeoutMs,
        int maxModelRetries,
        long retryInitialBackoffMs,
        long retryMaxBackoffMs) {

    public static final int DEFAULT_MAX_REASONING_STEPS = 12;
    public static final int DEFAULT_MAX_TOOL_CALLS_PER_RUN = 24;
    public static final int DEFAULT_MAX_HANDOFF_DEPTH = 4;
    public static final int DEFAULT_MAX_INPUT_TOKENS = 64_000;
    public static final long DEFAULT_MAX_WALL_TIME_MS = 120_000L;
    public static final long DEFAULT_STEP_TIMEOUT_MS = 35_000L;
    public static final int DEFAULT_MAX_MODEL_RETRIES = 2;
    public static final long DEFAULT_RETRY_INITIAL_BACKOFF_MS = 600L;
    public static final long DEFAULT_RETRY_MAX_BACKOFF_MS = 8_000L;

    public static final RunBudget DEFAULT = new RunBudget(
            DEFAULT_MAX_REASONING_STEPS,
            DEFAULT_MAX_TOOL_CALLS_PER_RUN,
            DEFAULT_MAX_HANDOFF_DEPTH,
            DEFAULT_MAX_INPUT_TOKENS,
            DEFAULT_MAX_WALL_TIME_MS,
            DEFAULT_STEP_TIMEOUT_MS,
            DEFAULT_MAX_MODEL_RETRIES,
            DEFAULT_RETRY_INITIAL_BACKOFF_MS,
            DEFAULT_RETRY_MAX_BACKOFF_MS);

    public RunBudget(
            int maxReasoningSteps,
            int maxToolCallsPerRun,
            int maxHandoffDepth,
            int maxInputTokens,
            long maxWallTimeMs) {
        this(
                maxReasoningSteps,
                maxToolCallsPerRun,
                maxHandoffDepth,
                maxInputTokens,
                maxWallTimeMs,
                DEFAULT_STEP_TIMEOUT_MS,
                DEFAULT_MAX_MODEL_RETRIES,
                DEFAULT_RETRY_INITIAL_BACKOFF_MS,
                DEFAULT_RETRY_MAX_BACKOFF_MS);
    }

    public RunBudget {
        maxReasoningSteps = Math.max(1, maxReasoningSteps);
        maxToolCallsPerRun = Math.max(0, maxToolCallsPerRun);
        maxHandoffDepth = Math.max(0, maxHandoffDepth);
        maxInputTokens = Math.max(1, maxInputTokens);
        maxWallTimeMs = Math.max(1L, maxWallTimeMs);
        stepTimeoutMs = Math.max(1L, stepTimeoutMs);
        maxModelRetries = Math.max(0, maxModelRetries);
        retryInitialBackoffMs = Math.max(1L, retryInitialBackoffMs);
        retryMaxBackoffMs = Math.max(retryInitialBackoffMs, retryMaxBackoffMs);
    }

    /** 将本预算按上限钳制在另一份预算范围内（用于 Sub-Agent 派生防越权膨胀）。 */
    @NonNull
    public RunBudget clampTo(@NonNull RunBudget ceiling) {
        Objects.requireNonNull(ceiling, "ceiling");
        long clampedWall = Math.min(maxWallTimeMs, ceiling.maxWallTimeMs);
        long clampedInitialBackoff = Math.min(retryInitialBackoffMs, ceiling.retryInitialBackoffMs);
        long clampedMaxBackoff = Math.max(clampedInitialBackoff, Math.min(retryMaxBackoffMs, ceiling.retryMaxBackoffMs));
        return new RunBudget(
                Math.min(maxReasoningSteps, ceiling.maxReasoningSteps),
                Math.min(maxToolCallsPerRun, ceiling.maxToolCallsPerRun),
                Math.min(maxHandoffDepth, ceiling.maxHandoffDepth),
                Math.min(maxInputTokens, ceiling.maxInputTokens),
                clampedWall,
                Math.min(stepTimeoutMs, Math.min(ceiling.stepTimeoutMs, clampedWall)),
                Math.min(maxModelRetries, ceiling.maxModelRetries),
                clampedInitialBackoff,
                clampedMaxBackoff);
    }
}
