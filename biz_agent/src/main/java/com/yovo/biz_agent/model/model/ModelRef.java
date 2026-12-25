package com.yovo.biz_agent.model.model;

import androidx.annotation.NonNull;

import java.util.Objects;

/** 稳定模型引用（平台/提供方 ID + 模型 ID）。 */
public record ModelRef(@NonNull String providerId, @NonNull String modelId) {
    public ModelRef {
        Objects.requireNonNull(providerId, "providerId");
        Objects.requireNonNull(modelId, "modelId");
    }

    @NonNull
    public String key() {
        return providerId + ":" + modelId;
    }
}
