package com.ggec.iot.domain.ai.agent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/** 语音/多模态实时会话单轮字幕视图模型。 */
public record AgentTurnView(
        @NonNull String id,
        boolean user,
        @NonNull String text,
        boolean finalTranscript,
        @Nullable byte[] imageBytes,
        @Nullable String imageMimeType) {

    public AgentTurnView {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(text, "text");
        imageBytes = imageBytes == null ? null : imageBytes.clone();
    }

    public boolean hasImage() {
        return imageBytes != null && imageBytes.length > 0;
    }
}
