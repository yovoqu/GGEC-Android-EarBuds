package com.yovo.biz_agent.model.catalog;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/** 单个模型的延迟测速结果。 */
public record LatencyProbeResult(
        @NonNull String modelId,
        @NonNull Status status,
        long firstTokenMillis,
        long totalMillis,
        @Nullable ProviderErrorKind errorKind,
        @Nullable String message,
        int outputTokens) {

    public enum Status {
        OK,
        FAILED,
        TIMEOUT
    }

    public LatencyProbeResult {
        Objects.requireNonNull(modelId, "modelId");
        Objects.requireNonNull(status, "status");
    }
}
