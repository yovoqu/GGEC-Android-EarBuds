package com.yovo.biz_agent.model.workflow;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * 一等中断控制流信号：由 {@code WorkflowExecutionContext.interrupt(...)} 抛出，
 * 引擎捕获后不会触发重试，而是立即原子落盘 Checkpoint 并对外发布 PendingApproval。
 */
public final class WorkflowInterruptException extends RuntimeException {

    private final String prompt;
    @Nullable
    private final String inputSchemaJson;

    public WorkflowInterruptException(@NonNull String prompt, @Nullable String inputSchemaJson) {
        super("Workflow interrupted: " + Objects.requireNonNull(prompt, "prompt"));
        this.prompt = prompt;
        this.inputSchemaJson = inputSchemaJson;
    }

    @NonNull
    public String prompt() {
        return prompt;
    }

    @Nullable
    public String inputSchemaJson() {
        return inputSchemaJson;
    }
}
