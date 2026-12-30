package com.ggec.iot.ui.ai.call.subtitle;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.agent.AgentToolPresentation;

import java.util.Arrays;
import java.util.Objects;

/**
 * 单条字幕回合表现层数据模型 (Presentation Model)。
 *
 * <p>严格遵循 Clean Architecture / MVVM 分层规范：
 * 作为 UI 层的不可变值对象，工具回合统一承载封闭契约 {@link AgentToolPresentation}，
 * UI 层只做穷举分发，杜绝重复条件猜测。</p>
 */
public record AiSubtitleItem(
        @NonNull String id,
        @NonNull Speaker speaker,
        @NonNull String text,
        boolean isFinal,
        @Nullable byte[] imageBytes,
        @Nullable String imageMimeType,
        @Nullable AgentToolPresentation toolPresentation
) {
    public enum Speaker {
        USER,
        AI,
        TOOL
    }

    public AiSubtitleItem(@NonNull String id, @NonNull Speaker speaker,
                          @NonNull String text, boolean isFinal) {
        this(id, speaker, text, isFinal, null, null, null);
    }

    public AiSubtitleItem(@NonNull String id, @NonNull Speaker speaker,
                          @NonNull String text, boolean isFinal,
                          @Nullable byte[] imageBytes, @Nullable String imageMimeType) {
        this(id, speaker, text, isFinal, imageBytes, imageMimeType,
                speaker == Speaker.TOOL ? AgentToolPresentation.from(null, imageBytes, imageMimeType) : null);
    }

    public AiSubtitleItem {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(speaker, "speaker");
        Objects.requireNonNull(text, "text");
        if (speaker == Speaker.TOOL) {
            if (toolPresentation == null && imageBytes != null && imageBytes.length > 0) {
                toolPresentation = AgentToolPresentation.from(null, imageBytes, imageMimeType);
            }
            if (toolPresentation instanceof AgentToolPresentation.MediaCapture media) {
                imageBytes = media.imageBytes();
                imageMimeType = media.mimeType();
            } else {
                imageBytes = null;
                imageMimeType = null;
            }
        } else {
            toolPresentation = null;
            imageBytes = imageBytes != null && imageBytes.length > 0 ? imageBytes.clone() : null;
        }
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

    public boolean hasToolPresentation() {
        return toolPresentation != null;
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
                && Objects.equals(imageMimeType, other.imageMimeType)
                && Objects.equals(toolPresentation, other.toolPresentation);
    }

    @Override
    public int hashCode() {
        int result = Objects.hash(id, speaker, text, isFinal, imageMimeType, toolPresentation);
        result = 31 * result + Arrays.hashCode(imageBytes);
        return result;
    }
}
