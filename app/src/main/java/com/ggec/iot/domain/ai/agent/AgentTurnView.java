package com.ggec.iot.domain.ai.agent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.model.AiRole;

import java.util.Arrays;
import java.util.Objects;

/**
 * 语音/多模态实时会话单轮字幕视图模型。
 *
 * <p>严格区分 {@link AiRole#USER}（用户语音/显式图文）、{@link AiRole#TOOL}（封闭契约 {@link AgentToolPresentation}）
 * 与 {@link AiRole#ASSISTANT}（助手回复），并实现值语义 {@code equals/hashCode}，
 * 避免每帧刷新因 {@code byte[]} 引用不等触发无意义重绘与滚动重置。</p>
 */
public record AgentTurnView(
        @NonNull String id,
        @NonNull AiRole role,
        boolean user,
        @NonNull String text,
        boolean finalTranscript,
        @Nullable byte[] imageBytes,
        @Nullable String imageMimeType,
        @Nullable AgentToolPresentation toolPresentation) {

    public AgentTurnView(
            @NonNull String id,
            boolean user,
            @NonNull String text,
            boolean finalTranscript,
            @Nullable byte[] imageBytes,
            @Nullable String imageMimeType) {
        this(id, user ? AiRole.USER : AiRole.ASSISTANT, user, text, finalTranscript,
                imageBytes, imageMimeType, null);
    }

    public AgentTurnView(
            @NonNull String id,
            @NonNull AiRole role,
            boolean user,
            @NonNull String text,
            boolean finalTranscript,
            @Nullable byte[] imageBytes,
            @Nullable String imageMimeType) {
        this(id, role, user, text, finalTranscript, imageBytes, imageMimeType,
                role == AiRole.TOOL ? AgentToolPresentation.from(null, imageBytes, imageMimeType) : null);
    }

    public AgentTurnView {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(role, "role");
        Objects.requireNonNull(text, "text");
        user = role == AiRole.USER;
        if (role == AiRole.TOOL) {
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

    public boolean isTool() {
        return role == AiRole.TOOL;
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
        if (!(o instanceof AgentTurnView other)) {
            return false;
        }
        return user == other.user
                && finalTranscript == other.finalTranscript
                && id.equals(other.id)
                && role == other.role
                && text.equals(other.text)
                && Arrays.equals(imageBytes, other.imageBytes)
                && Objects.equals(imageMimeType, other.imageMimeType)
                && Objects.equals(toolPresentation, other.toolPresentation);
    }

    @Override
    public int hashCode() {
        int result = Objects.hash(id, role, user, text, finalTranscript, imageMimeType, toolPresentation);
        result = 31 * result + Arrays.hashCode(imageBytes);
        return result;
    }
}
