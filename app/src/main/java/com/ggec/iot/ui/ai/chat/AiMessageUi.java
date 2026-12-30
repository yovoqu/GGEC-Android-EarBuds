package com.ggec.iot.ui.ai.chat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.agent.AgentToolPresentation;
import com.ggec.iot.domain.ai.model.AiFailureKind;
import com.ggec.iot.domain.ai.model.AiProcessDisplayMode;
import com.ggec.iot.domain.ai.model.AiRole;

import java.util.Arrays;
import java.util.Objects;

/**
 * 一条消息在界面上需要的全部信息（区分 {@link AiRole}、支持多模态图片附件、工具调用工作流轨迹与流式阶段展示）。
 * 值相等就代表画面相同，列表据此只刷新变化的那一条。
 */
public record AiMessageUi(
        @NonNull String id,
        @NonNull AiRole role,
        boolean fromUser,
        @NonNull String text,
        @Nullable String reasoning,
        boolean reasoningExpanded,
        boolean streaming,
        @NonNull Notice notice,
        @Nullable AiFailureKind failureKind,
        @NonNull String modelLabel,
        long elapsedMillis,
        int outputTokens,
        boolean canRegenerate,
        boolean canContinue,
        boolean canDelete,
        @Nullable byte[] imageBytes,
        @Nullable String imageMimeType,
        @Nullable AgentToolPresentation toolPresentation,
        @NonNull AiProcessDisplayMode processDisplayMode) {

    /** 消息下方需要额外说明的情况。 */
    public enum Notice {
        NONE,
        STOPPED,
        TRUNCATED,
        FILTERED,
        EMPTY,
        ERROR
    }

    public AiMessageUi {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(role, "role");
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(notice, "notice");
        Objects.requireNonNull(modelLabel, "modelLabel");
        processDisplayMode = processDisplayMode != null ? processDisplayMode : AiProcessDisplayMode.defaultMode();
    }

    public AiMessageUi(
            String id,
            boolean fromUser,
            String text,
            @Nullable String reasoning,
            boolean reasoningExpanded,
            boolean streaming,
            Notice notice,
            @Nullable AiFailureKind failureKind,
            String modelLabel,
            long elapsedMillis,
            int outputTokens,
            boolean canRegenerate,
            boolean canContinue,
            boolean canDelete) {
        this(id, fromUser ? AiRole.USER : AiRole.ASSISTANT, fromUser, text, reasoning,
                reasoningExpanded, streaming, notice, failureKind, modelLabel, elapsedMillis,
                outputTokens, canRegenerate, canContinue, canDelete, null, null, null,
                AiProcessDisplayMode.defaultMode());
    }

    public AiMessageUi(
            @NonNull String id,
            @NonNull AiRole role,
            boolean fromUser,
            @NonNull String text,
            @Nullable String reasoning,
            boolean reasoningExpanded,
            boolean streaming,
            @NonNull Notice notice,
            @Nullable AiFailureKind failureKind,
            @NonNull String modelLabel,
            long elapsedMillis,
            int outputTokens,
            boolean canRegenerate,
            boolean canContinue,
            boolean canDelete,
            @Nullable byte[] imageBytes,
            @Nullable String imageMimeType) {
        this(id, role, fromUser, text, reasoning, reasoningExpanded, streaming, notice, failureKind,
                modelLabel, elapsedMillis, outputTokens, canRegenerate, canContinue, canDelete,
                imageBytes, imageMimeType, null, AiProcessDisplayMode.defaultMode());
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

    public boolean waitingForFirstToken() {
        return streaming && text.isEmpty() && reasoning == null && toolPresentation == null;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof AiMessageUi other)) {
            return false;
        }
        return fromUser == other.fromUser
                && reasoningExpanded == other.reasoningExpanded
                && streaming == other.streaming
                && elapsedMillis == other.elapsedMillis
                && outputTokens == other.outputTokens
                && canRegenerate == other.canRegenerate
                && canContinue == other.canContinue
                && canDelete == other.canDelete
                && id.equals(other.id)
                && role == other.role
                && text.equals(other.text)
                && Objects.equals(reasoning, other.reasoning)
                && notice == other.notice
                && failureKind == other.failureKind
                && modelLabel.equals(other.modelLabel)
                && Arrays.equals(imageBytes, other.imageBytes)
                && Objects.equals(imageMimeType, other.imageMimeType)
                && Objects.equals(toolPresentation, other.toolPresentation)
                && processDisplayMode == other.processDisplayMode;
    }

    @Override
    public int hashCode() {
        int result = Objects.hash(id, role, fromUser, text, reasoning, reasoningExpanded,
                streaming, notice, failureKind, modelLabel, elapsedMillis, outputTokens,
                canRegenerate, canContinue, canDelete, imageMimeType, toolPresentation, processDisplayMode);
        result = 31 * result + Arrays.hashCode(imageBytes);
        return result;
    }
}
