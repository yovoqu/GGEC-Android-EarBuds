package com.yovo.biz_agent.model.run;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * 公开领域层的扩展思考（Extended Thinking / Reasoning Effort）配置。
 */
public record ReasoningConfig(
        boolean enabled,
        @NonNull Effort effort,
        @Nullable Integer budgetTokens) {

    public enum Effort {
        MINIMAL,
        LOW,
        MEDIUM,
        HIGH
    }

    public static final ReasoningConfig DISABLED = new ReasoningConfig(false, Effort.LOW, null);

    public ReasoningConfig {
        Objects.requireNonNull(effort, "effort");
        if (budgetTokens != null && budgetTokens <= 0) {
            budgetTokens = null;
        }
    }

    @NonNull
    public static ReasoningConfig of(@NonNull Effort effort) {
        return new ReasoningConfig(true, effort, null);
    }

    @NonNull
    public static ReasoningConfig ofBudget(@NonNull Effort effort, int budgetTokens) {
        return new ReasoningConfig(true, effort, budgetTokens);
    }
}
