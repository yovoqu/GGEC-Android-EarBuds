package com.yovo.lib_ai.responses;

import androidx.annotation.Nullable;

import java.math.BigDecimal;

/**
 * Responses 协议的用量。协议本身就带合计，所以这里保留平台给的合计；
 * 缓存命中的令牌藏在 {@code input_tokens_details.cached_tokens} 里，单独取出来。
 */
public final class YoResponseUsage {

    private final int inputTokens;
    private final int outputTokens;
    private final int totalTokens;

    @Nullable
    private final Integer cachedInputTokens;
    @Nullable
    private final Integer cacheCreationInputTokens;
    @Nullable
    private final Integer reasoningTokens;
    @Nullable
    private final BigDecimal cost;

    /**
     * 只有三项令牌数的精简构造器，缓存、思考与费用保持未知。
     */
    public YoResponseUsage(int inputTokens, int outputTokens, int totalTokens) {
        this(inputTokens, outputTokens, totalTokens, null, null, null, null);
    }

    public YoResponseUsage(
            int inputTokens,
            int outputTokens,
            int totalTokens,
            @Nullable Integer cachedInputTokens,
            @Nullable Integer cacheCreationInputTokens,
            @Nullable BigDecimal cost) {
        this(inputTokens, outputTokens, totalTokens,
                cachedInputTokens, cacheCreationInputTokens, null, cost);
    }

    public YoResponseUsage(
            int inputTokens,
            int outputTokens,
            int totalTokens,
            @Nullable Integer cachedInputTokens,
            @Nullable Integer cacheCreationInputTokens,
            @Nullable Integer reasoningTokens,
            @Nullable BigDecimal cost) {
        this.inputTokens = inputTokens;
        this.outputTokens = outputTokens;
        this.totalTokens = totalTokens;
        this.cachedInputTokens = cachedInputTokens;
        this.cacheCreationInputTokens = cacheCreationInputTokens;
        this.reasoningTokens = reasoningTokens;
        this.cost = cost;
    }

    public int inputTokens() {
        return inputTokens;
    }

    public int outputTokens() {
        return outputTokens;
    }

    public int totalTokens() {
        return totalTokens;
    }

    @Nullable
    public Integer cachedInputTokens() {
        return cachedInputTokens;
    }

    /**
     * {@link #cachedInputTokens()} 的规范别名，对应跨协议统一的读缓存令牌数。
     */
    @Nullable
    public Integer cacheReadInputTokens() {
        return cachedInputTokens;
    }

    @Nullable
    public Integer cacheCreationInputTokens() {
        return cacheCreationInputTokens;
    }

    /** 思考过程 token，来自 {@code output_tokens_details.reasoning_tokens}。 */
    @Nullable
    public Integer reasoningTokens() {
        return reasoningTokens;
    }

    @Nullable
    public BigDecimal cost() {
        return cost;
    }
}
