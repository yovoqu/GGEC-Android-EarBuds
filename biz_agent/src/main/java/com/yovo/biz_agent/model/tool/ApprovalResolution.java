package com.yovo.biz_agent.model.tool;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * HITL 审批票据裁决载荷（支持人类在批准时修订工具调用参数）。
 */
public record ApprovalResolution(
        @NonNull String ticketId,
        @NonNull ApprovalDecisionKind decision,
        @Nullable String editedArgumentsJson,
        @Nullable String reason) {

    public ApprovalResolution {
        Objects.requireNonNull(ticketId, "ticketId");
        Objects.requireNonNull(decision, "decision");
        if (ticketId.isBlank()) {
            throw new IllegalArgumentException("ticketId must not be blank");
        }
    }

    @NonNull
    public static ApprovalResolution allowOnce(@NonNull String ticketId) {
        return new ApprovalResolution(ticketId, ApprovalDecisionKind.ALLOW_ONCE, null, null);
    }

    @NonNull
    public static ApprovalResolution allowSession(@NonNull String ticketId) {
        return new ApprovalResolution(ticketId, ApprovalDecisionKind.ALLOW_SESSION, null, null);
    }

    @NonNull
    public static ApprovalResolution allowWithEditedArguments(
            @NonNull String ticketId,
            @NonNull ApprovalDecisionKind decision,
            @NonNull String editedArgumentsJson) {
        if (!decision.isApproved()) {
            throw new IllegalArgumentException("decision must be an approval kind: " + decision);
        }
        return new ApprovalResolution(
                ticketId,
                decision,
                Objects.requireNonNull(editedArgumentsJson, "editedArgumentsJson"),
                null);
    }

    @NonNull
    public static ApprovalResolution denyOnce(@NonNull String ticketId, @Nullable String reason) {
        return new ApprovalResolution(ticketId, ApprovalDecisionKind.DENY_ONCE, null, reason);
    }

    @NonNull
    public static ApprovalResolution denyAlways(@NonNull String ticketId, @Nullable String reason) {
        return new ApprovalResolution(ticketId, ApprovalDecisionKind.DENY_ALWAYS, null, reason);
    }

    @NonNull
    public static ApprovalResolution timedOut(@NonNull String ticketId) {
        return new ApprovalResolution(
                ticketId,
                ApprovalDecisionKind.TIMED_OUT,
                null,
                "Approval ticket timed out; safely rejected by default");
    }

    @NonNull
    public static ApprovalResolution revoked(@NonNull String ticketId, @Nullable String reason) {
        return new ApprovalResolution(
                ticketId,
                ApprovalDecisionKind.REVOKED,
                null,
                reason != null && !reason.isBlank() ? reason : "Approval ticket revoked");
    }
}
