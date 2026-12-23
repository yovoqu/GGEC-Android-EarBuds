package com.ggec.iot.ui.ai.call.subtitle;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * 单条字幕回合表现层数据模型 (Presentation Model)。
 *
 * <p>严格遵循 Clean Architecture / MVVM 分层规范：
 * 作为 UI 层的不可变值对象 (Immutable Value Object)，完全解耦领域实体与视图层绘制。
 * 支持纯文本、纯图片以及图文混合消息。
 */
public record AiSubtitleItem(
        @NonNull String id,
        @NonNull Speaker speaker,
        @NonNull String text,
        boolean isFinal,
        @Nullable byte[] imageBytes,
        @Nullable String imageMimeType
) {
    public enum Speaker {
        USER,
        AI
    }

    public AiSubtitleItem(@NonNull String id, @NonNull Speaker speaker,
                          @NonNull String text, boolean isFinal) {
        this(id, speaker, text, isFinal, null, null);
    }

    public AiSubtitleItem {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(speaker, "speaker");
        Objects.requireNonNull(text, "text");
        imageBytes = imageBytes != null && imageBytes.length > 0 ? imageBytes.clone() : null;
    }

    public boolean isUser() {
        return speaker == Speaker.USER;
    }

    public boolean hasImage() {
        return imageBytes != null && imageBytes.length > 0;
    }
}
