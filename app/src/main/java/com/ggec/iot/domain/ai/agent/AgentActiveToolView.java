package com.ggec.iot.domain.ai.agent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * 单个在途工具执行的领域只读视图。
 */
public record AgentActiveToolView(
        @NonNull String callId,
        @NonNull String toolName,
        @NonNull AgentToolCategory category,
        boolean readOnly,
        boolean asyncBackground,
        boolean awaitingApproval,
        @Nullable String progressMessage,
        long startedAtMs) {

    public AgentActiveToolView {
        Objects.requireNonNull(callId, "callId");
        Objects.requireNonNull(toolName, "toolName");
        Objects.requireNonNull(category, "category");
    }
}
