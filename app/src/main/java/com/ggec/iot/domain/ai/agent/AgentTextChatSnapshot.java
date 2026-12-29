package com.ggec.iot.domain.ai.agent;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.model.AiConversationSummary;

import java.util.List;
import java.util.Objects;

/** 文本多轮对话、历史摘要与待审批 HITL 票据领域快照。 */
public record AgentTextChatSnapshot(
        @NonNull AgentTextView activeText,
        @NonNull List<AiConversationSummary> history,
        @NonNull List<AgentPendingApproval> pendingApprovals,
        long revision) {

    public static final AgentTextChatSnapshot INITIAL =
            new AgentTextChatSnapshot(AgentTextView.EMPTY, List.of(), List.of(), 0L);

    public AgentTextChatSnapshot(
            @NonNull AgentTextView activeText,
            @NonNull List<AiConversationSummary> history,
            long revision) {
        this(activeText, history, List.of(), revision);
    }

    public AgentTextChatSnapshot {
        Objects.requireNonNull(activeText, "activeText");
        history = List.copyOf(Objects.requireNonNull(history, "history"));
        pendingApprovals = List.copyOf(Objects.requireNonNull(pendingApprovals, "pendingApprovals"));
    }
}
