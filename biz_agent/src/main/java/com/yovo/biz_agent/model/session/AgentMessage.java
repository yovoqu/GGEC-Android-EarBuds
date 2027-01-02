package com.yovo.biz_agent.model.session;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.List;
import java.util.Objects;

/** 跨文本与语音统一的不可变会话消息。 */
public record AgentMessage(
        @NonNull String id,
        @NonNull Role role,
        @NonNull List<ContentPart> parts,
        @NonNull Status status,
        @Nullable String agentId,
        @Nullable String modelLabel,
        @NonNull AgentUsage usage,
        @Nullable AgentError error,
        @Nullable FinishReason finishReason,
        long createdAtMs,
        long updatedAtMs,
        @NonNull MessageOrigin origin) {

    public enum Role {
        SYSTEM,
        USER,
        ASSISTANT,
        TOOL
    }

    /** 显式消息溯源通道，用于严格隔离正常对话、工具执行、主动陪伴提醒与慢脑洞见。 */
    public enum MessageOrigin {
        CONVERSATION,
        TOOL_EXECUTION,
        PROACTIVE_COMPANION,
        SYSTEM2_INSIGHT
    }

    public enum Status {
        PENDING,
        STREAMING,
        COMPLETE,
        STOPPED,
        INTERRUPTED,
        FAILED
    }

    public enum FinishReason {
        STOP,
        LENGTH,
        TOOL_CALLS,
        CONTENT_FILTER,
        CANCELLED,
        UNKNOWN
    }

    public AgentMessage(
            @NonNull String id,
            @NonNull Role role,
            @NonNull List<ContentPart> parts,
            @NonNull Status status,
            @Nullable String agentId,
            @Nullable String modelLabel,
            @NonNull AgentUsage usage,
            @Nullable AgentError error,
            @Nullable FinishReason finishReason,
            long createdAtMs,
            long updatedAtMs) {
        this(
                id,
                role,
                parts,
                status,
                agentId,
                modelLabel,
                usage,
                error,
                finishReason,
                createdAtMs,
                updatedAtMs,
                defaultOriginForRole(role));
    }

    public AgentMessage {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(role, "role");
        parts = List.copyOf(Objects.requireNonNull(parts, "parts"));
        Objects.requireNonNull(status, "status");
        usage = usage == null ? AgentUsage.EMPTY : usage;
        Objects.requireNonNull(origin, "origin");
    }

    @NonNull
    public static MessageOrigin defaultOriginForRole(@NonNull Role role) {
        Objects.requireNonNull(role, "role");
        return role == Role.TOOL ? MessageOrigin.TOOL_EXECUTION : MessageOrigin.CONVERSATION;
    }

    @NonNull
    public String plainText() {
        StringBuilder sb = new StringBuilder();
        for (ContentPart part : parts) {
            if (part instanceof ContentPart.Text text) {
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append(text.text());
            } else if (part instanceof ContentPart.AudioTranscript transcript) {
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append(transcript.transcript());
            }
        }
        return sb.toString();
    }

    @NonNull
    public String reasoningText() {
        StringBuilder sb = new StringBuilder();
        for (ContentPart part : parts) {
            if (part instanceof ContentPart.Reasoning reasoning) {
                sb.append(reasoning.text());
            }
        }
        return sb.toString();
    }

    @NonNull
    public AgentMessage withPartsAndStatus(
            @NonNull List<ContentPart> nextParts,
            @NonNull Status nextStatus,
            @NonNull AgentUsage nextUsage,
            @Nullable AgentError nextError,
            @Nullable FinishReason nextFinishReason,
            long nowMs) {
        return new AgentMessage(
                id, role, nextParts, nextStatus, agentId, modelLabel,
                nextUsage, nextError, nextFinishReason, createdAtMs, nowMs, origin);
    }
}
