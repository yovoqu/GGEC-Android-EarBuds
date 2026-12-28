package com.yovo.biz_agent.model.workflow;

import androidx.annotation.NonNull;

import java.util.List;
import java.util.Objects;

/** 工作流图编译期静态校验失败异常。 */
public final class WorkflowValidationException extends IllegalArgumentException {

    private final List<String> violations;

    public WorkflowValidationException(@NonNull List<String> violations) {
        super("Workflow graph validation failed: " + String.join("; ", Objects.requireNonNull(violations, "violations")));
        this.violations = List.copyOf(violations);
    }

    @NonNull
    public List<String> violations() {
        return violations;
    }
}
