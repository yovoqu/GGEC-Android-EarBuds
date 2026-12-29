package com.yovo.lib_ai.gemini;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * Gemini {@code generationConfig.thinkingConfig} 配置：支持 Gemini 2.5 的 {@code thinkingBudget}
 * 与 Gemini 2.5+/3 的 {@code thinkingLevel}（{@code MINIMAL / LOW / MEDIUM / HIGH}），
 * 以及是否回传思考文本 {@code includeThoughts}。
 */
public final class YoGeminiThinkingConfig {

    public enum ThinkingLevel {
        MINIMAL("MINIMAL"),
        LOW("LOW"),
        MEDIUM("MEDIUM"),
        HIGH("HIGH");

        private final String wireValue;

        ThinkingLevel(String wireValue) {
            this.wireValue = wireValue;
        }

        @NonNull
        public String wireValue() {
            return wireValue;
        }
    }

    @Nullable
    private final ThinkingLevel thinkingLevel;
    @Nullable
    private final Integer thinkingBudget;
    @Nullable
    private final Boolean includeThoughts;

    private YoGeminiThinkingConfig(
            @Nullable ThinkingLevel thinkingLevel,
            @Nullable Integer thinkingBudget,
            @Nullable Boolean includeThoughts) {
        this.thinkingLevel = thinkingLevel;
        this.thinkingBudget = thinkingBudget;
        this.includeThoughts = includeThoughts;
    }

    @NonNull
    public static YoGeminiThinkingConfig ofLevel(@NonNull ThinkingLevel level) {
        return ofLevel(level, true);
    }

    @NonNull
    public static YoGeminiThinkingConfig ofLevel(
            @NonNull ThinkingLevel level,
            boolean includeThoughts) {
        return new YoGeminiThinkingConfig(
                Objects.requireNonNull(level, "thinkingLevel"), null, includeThoughts);
    }

    @NonNull
    public static YoGeminiThinkingConfig ofBudget(int thinkingBudget) {
        return ofBudget(thinkingBudget, true);
    }

    @NonNull
    public static YoGeminiThinkingConfig ofBudget(int thinkingBudget, boolean includeThoughts) {
        if (thinkingBudget < -1) {
            throw new IllegalArgumentException("thinkingBudget must be >= -1");
        }
        return new YoGeminiThinkingConfig(null, thinkingBudget, includeThoughts);
    }

    @NonNull
    public static Builder builder() {
        return new Builder();
    }

    @Nullable
    public ThinkingLevel thinkingLevel() {
        return thinkingLevel;
    }

    @Nullable
    public Integer thinkingBudget() {
        return thinkingBudget;
    }

    @Nullable
    public Boolean includeThoughts() {
        return includeThoughts;
    }

    public static final class Builder {
        @Nullable
        private ThinkingLevel thinkingLevel;
        @Nullable
        private Integer thinkingBudget;
        @Nullable
        private Boolean includeThoughts;

        private Builder() {
        }

        @NonNull
        public Builder thinkingLevel(@Nullable ThinkingLevel thinkingLevel) {
            this.thinkingLevel = thinkingLevel;
            return this;
        }

        @NonNull
        public Builder thinkingBudget(@Nullable Integer thinkingBudget) {
            if (thinkingBudget != null && thinkingBudget < -1) {
                throw new IllegalArgumentException("thinkingBudget must be >= -1");
            }
            this.thinkingBudget = thinkingBudget;
            return this;
        }

        @NonNull
        public Builder includeThoughts(@Nullable Boolean includeThoughts) {
            this.includeThoughts = includeThoughts;
            return this;
        }

        @NonNull
        public YoGeminiThinkingConfig build() {
            if (thinkingLevel != null && thinkingBudget != null) {
                throw new IllegalArgumentException(
                        "thinkingLevel and thinkingBudget cannot be set simultaneously");
            }
            if (thinkingLevel == null && thinkingBudget == null && includeThoughts == null) {
                throw new IllegalArgumentException(
                        "At least one of thinkingLevel, thinkingBudget, or includeThoughts is required");
            }
            return new YoGeminiThinkingConfig(thinkingLevel, thinkingBudget, includeThoughts);
        }
    }
}
