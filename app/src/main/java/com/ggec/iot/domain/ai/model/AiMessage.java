package com.ggec.iot.domain.ai.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.agent.AgentToolPresentation;

import java.util.Arrays;
import java.util.Objects;

/**
 * 对话里的一条消息。不可变：流式过程中每个增量都生成一个新值，界面靠值比较决定要不要重绘。
 */
public record AiMessage(
        String id,
        AiRole role,
        String text,
        @Nullable String reasoning,
        AiMessageStatus status,
        @Nullable AiMessageFailure failure,
        AiFinishReason finishReason,
        @Nullable String modelLabel,
        long createdAtMillis,
        long elapsedMillis,
        @Nullable AiUsage usage,
        @Nullable byte[] imageBytes,
        @Nullable String imageMimeType,
        @Nullable AgentToolPresentation toolPresentation,
        @NonNull AiMessageOrigin origin) {

    public AiMessage(
            String id,
            AiRole role,
            String text,
            @Nullable String reasoning,
            AiMessageStatus status,
            @Nullable AiMessageFailure failure,
            AiFinishReason finishReason,
            @Nullable String modelLabel,
            long createdAtMillis,
            long elapsedMillis,
            @Nullable AiUsage usage) {
        this(id, role, text, reasoning, status, failure, finishReason, modelLabel,
                createdAtMillis, elapsedMillis, usage, null, null, null, defaultOriginForRole(role));
    }

    public AiMessage(
            String id,
            AiRole role,
            String text,
            @Nullable String reasoning,
            AiMessageStatus status,
            @Nullable AiMessageFailure failure,
            AiFinishReason finishReason,
            @Nullable String modelLabel,
            long createdAtMillis,
            long elapsedMillis,
            @Nullable AiUsage usage,
            @Nullable byte[] imageBytes,
            @Nullable String imageMimeType) {
        this(id, role, text, reasoning, status, failure, finishReason, modelLabel,
                createdAtMillis, elapsedMillis, usage, imageBytes, imageMimeType, null,
                defaultOriginForRole(role));
    }

    public AiMessage(
            String id,
            AiRole role,
            String text,
            @Nullable String reasoning,
            AiMessageStatus status,
            @Nullable AiMessageFailure failure,
            AiFinishReason finishReason,
            @Nullable String modelLabel,
            long createdAtMillis,
            long elapsedMillis,
            @Nullable AiUsage usage,
            @Nullable byte[] imageBytes,
            @Nullable String imageMimeType,
            @Nullable AgentToolPresentation toolPresentation) {
        this(id, role, text, reasoning, status, failure, finishReason, modelLabel,
                createdAtMillis, elapsedMillis, usage, imageBytes, imageMimeType, toolPresentation,
                defaultOriginForRole(role));
    }

    public AiMessage {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(role, "role");
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(finishReason, "finishReason");
        Objects.requireNonNull(origin, "origin");
        reasoning = reasoning == null || reasoning.isEmpty() ? null : reasoning;
        if (role == AiRole.TOOL) {
            imageBytes = null;
            imageMimeType = null;
        } else {
            toolPresentation = null;
            if (imageBytes != null) {
                imageBytes = Arrays.copyOf(imageBytes, imageBytes.length);
            }
        }
    }

    @NonNull
    public static AiMessageOrigin defaultOriginForRole(@NonNull AiRole role) {
        Objects.requireNonNull(role, "role");
        return role == AiRole.TOOL ? AiMessageOrigin.TOOL_EXECUTION : AiMessageOrigin.CONVERSATION;
    }

    public static AiMessage user(String id, String text, long createdAtMillis) {
        return new AiMessage(id, AiRole.USER, text, null, AiMessageStatus.COMPLETE, null,
                AiFinishReason.STOP, null, createdAtMillis, 0L, null, null, null, null,
                AiMessageOrigin.CONVERSATION);
    }

    public static AiMessage assistantPlaceholder(String id, @Nullable String modelLabel, long createdAtMillis) {
        return new AiMessage(id, AiRole.ASSISTANT, "", null, AiMessageStatus.STREAMING, null,
                AiFinishReason.STOP, modelLabel, createdAtMillis, 0L, null, null, null, null,
                AiMessageOrigin.CONVERSATION);
    }

    public boolean user() {
        return role == AiRole.USER;
    }

    public boolean hasImage() {
        return imageBytes != null && imageBytes.length > 0;
    }

    public boolean hasToolPresentation() {
        return toolPresentation != null;
    }

    public boolean streaming() {
        return status == AiMessageStatus.STREAMING;
    }

    public boolean blank() {
        return text.isBlank() && reasoning == null && !hasImage() && toolPresentation == null;
    }

    public AiMessage appendText(String delta) {
        return with(text + delta, reasoning, status, failure, finishReason, elapsedMillis, usage);
    }

    public AiMessage appendReasoning(String delta) {
        return with(text, reasoning == null ? delta : reasoning + delta, status, failure, finishReason,
                elapsedMillis, usage);
    }

    public AiMessage withText(String replacement) {
        return with(replacement, reasoning, status, failure, finishReason, elapsedMillis, usage);
    }

    public AiMessage complete(AiFinishReason finish, @Nullable AiUsage tokens, long elapsed) {
        return with(text, reasoning, AiMessageStatus.COMPLETE, null, finish, elapsed, tokens);
    }

    public AiMessage fail(AiFailureKind kind, long elapsed) {
        return with(text, reasoning, AiMessageStatus.ERROR, new AiMessageFailure(kind),
                finishReason, elapsed, usage);
    }

    public AiMessage stop(long elapsed) {
        return with(text, reasoning, AiMessageStatus.STOPPED, null, finishReason, elapsed, usage);
    }

    @Override
    public byte[] imageBytes() {
        return imageBytes == null ? null : Arrays.copyOf(imageBytes, imageBytes.length);
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof AiMessage that)) {
            return false;
        }
        return createdAtMillis == that.createdAtMillis
                && elapsedMillis == that.elapsedMillis
                && Objects.equals(id, that.id)
                && role == that.role
                && Objects.equals(text, that.text)
                && Objects.equals(reasoning, that.reasoning)
                && status == that.status
                && Objects.equals(failure, that.failure)
                && finishReason == that.finishReason
                && Objects.equals(modelLabel, that.modelLabel)
                && Objects.equals(usage, that.usage)
                && Arrays.equals(imageBytes, that.imageBytes)
                && Objects.equals(imageMimeType, that.imageMimeType)
                && Objects.equals(toolPresentation, that.toolPresentation)
                && origin == that.origin;
    }

    @Override
    public int hashCode() {
        int result = Objects.hash(id, role, text, reasoning, status, failure, finishReason,
                modelLabel, createdAtMillis, elapsedMillis, usage, imageMimeType, toolPresentation, origin);
        result = 31 * result + Arrays.hashCode(imageBytes);
        return result;
    }

    private AiMessage with(
            String newText,
            @Nullable String newReasoning,
            AiMessageStatus newStatus,
            @Nullable AiMessageFailure newFailure,
            AiFinishReason newFinish,
            long newElapsed,
            @Nullable AiUsage newUsage) {
        return new AiMessage(id, role, newText, newReasoning, newStatus, newFailure, newFinish, modelLabel,
                createdAtMillis, newElapsed, newUsage, imageBytes, imageMimeType, toolPresentation, origin);
    }
}
