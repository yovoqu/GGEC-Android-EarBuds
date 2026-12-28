package com.yovo.biz_agent.model.media;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Map;
import java.util.Objects;

/**
 * 经 {@code MediaPerceptionHub} 模态处理器采样/加工后对外发出的标准化感知帧。
 */
public record PerceivedMediaFrame(
        @NonNull String sourceId,
        @NonNull MediaModality modality,
        @NonNull String mimeType,
        @NonNull byte[] payload,
        long capturedAtMs,
        @Nullable String textSummary,
        @NonNull Map<String, String> attributes) {

    public PerceivedMediaFrame {
        Objects.requireNonNull(sourceId, "sourceId");
        Objects.requireNonNull(modality, "modality");
        Objects.requireNonNull(mimeType, "mimeType");
        Objects.requireNonNull(payload, "payload");
        payload = payload.clone();
        attributes = Map.copyOf(Objects.requireNonNull(attributes, "attributes"));
    }

    @Override
    @NonNull
    public byte[] payload() {
        return payload.clone();
    }
}
