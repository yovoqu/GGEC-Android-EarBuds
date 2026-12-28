package com.yovo.lib_ai.gemini;

import androidx.annotation.Nullable;

/**
 * Gemini {@code usageMetadata} 的令牌用量快照。
 */
public final class YoGeminiUsage {

    private final int promptTokenCount;
    private final int candidatesTokenCount;
    private final int totalTokenCount;
    @Nullable
    private final Integer thoughtsTokenCount;
    @Nullable
    private final Integer cachedContentTokenCount;

    public YoGeminiUsage(
            int promptTokenCount,
            int candidatesTokenCount,
            int totalTokenCount,
            @Nullable Integer thoughtsTokenCount,
            @Nullable Integer cachedContentTokenCount) {
        this.promptTokenCount = promptTokenCount;
        this.candidatesTokenCount = candidatesTokenCount;
        this.totalTokenCount = totalTokenCount > 0
                ? totalTokenCount
                : promptTokenCount + candidatesTokenCount;
        this.thoughtsTokenCount = thoughtsTokenCount;
        this.cachedContentTokenCount = cachedContentTokenCount;
    }

    public int promptTokenCount() {
        return promptTokenCount;
    }

    public int candidatesTokenCount() {
        return candidatesTokenCount;
    }

    public int totalTokenCount() {
        return totalTokenCount;
    }

    @Nullable
    public Integer thoughtsTokenCount() {
        return thoughtsTokenCount;
    }

    @Nullable
    public Integer cachedContentTokenCount() {
        return cachedContentTokenCount;
    }

    public int inputTokens() {
        return promptTokenCount;
    }

    public int outputTokens() {
        return candidatesTokenCount;
    }

    @Nullable
    public Integer reasoningTokens() {
        return thoughtsTokenCount;
    }

    @Nullable
    public Integer cacheReadInputTokens() {
        return cachedContentTokenCount;
    }
}
