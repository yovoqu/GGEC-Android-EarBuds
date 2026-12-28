package com.yovo.biz_agent.model.workflow;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/** 一等中断票据：节点调用 interrupt() 时生成并落盘，同时映射为 PendingApproval 发布到治理面。 */
public record WorkflowInterrupt(
        @NonNull String interruptId,
        @NonNull String nodeId,
        @NonNull String prompt,
        @Nullable String inputSchemaJson,
        long createdAtMs) {

    public WorkflowInterrupt {
        Objects.requireNonNull(interruptId, "interruptId");
        Objects.requireNonNull(nodeId, "nodeId");
        Objects.requireNonNull(prompt, "prompt");
        if (interruptId.isBlank()) {
            throw new IllegalArgumentException("interruptId must not be blank");
        }
        if (nodeId.isBlank()) {
            throw new IllegalArgumentException("nodeId must not be blank");
        }
    }
}
