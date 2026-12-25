package com.ggec.iot.domain.ai.agent;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.model.AiConversationSummary;

import java.util.List;
import java.util.Objects;

/** 文本多轮对话与历史摘要领域快照。 */
public record AgentTextChatSnapshot(
        @NonNull AgentTextView activeText,
        @NonNull List<AiConversationSummary> history,
        long revision) {

    public static final AgentTextChatSnapshot INITIAL =
            new AgentTextChatSnapshot(AgentTextView.EMPTY, List.of(), 0L);

    public AgentTextChatSnapshot {
        Objects.requireNonNull(activeText, "activeText");
        history = List.copyOf(Objects.requireNonNull(history, "history"));
    }
}
