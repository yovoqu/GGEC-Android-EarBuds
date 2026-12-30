package com.ggec.iot.ui.ai.call.subtitle;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Arrays;
import java.util.Objects;

/**
 * 单条字幕回合表现层数据模型 (Presentation Model)。
 *
 * <p>严格遵循 Clean Architecture / MVVM 分层规范：
 * 作为 UI 层的不可变值对象 (Immutable Value Object)，完全解耦领域实体与视图层绘制。
 * 支持纯文本、纯图片以及图文混合消息，并严格区分 {@link Speaker#USER}（用户即时消息）、
 * {@link Speaker#TOOL}（设备/工具拍照）与 {@link Speaker#AI}（助手回复）。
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
        AI,
        TOOL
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

    public boolean isTool() {
        return speaker == Speaker.TOOL;
    }

    public boolean hasImage() {
        return imageBytes != null && imageBytes.length > 0;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof AiSubtitleItem other)) {
            return false;
        }
        return isFinal == other.isFinal
                && id.equals(other.id)
                && speaker == other.speaker
                && text.equals(other.text)
                && Arrays.equals(imageBytes, other.imageBytes)
                && Objects.equals(imageMimeType, other.imageMimeType);
    }

    @Override
    public int hashCode() {
        int result = Objects.hash(id, speaker, text, isFinal, imageMimeType);
        result = 31 * result + Arrays.hashCode(imageBytes);
        return result;
    }
}
