package com.yovo.biz_agent.model.context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.session.AgentMessage;

import java.util.List;
import java.util.Objects;

/** Context Engine 装配完成的标准输出载荷。 */
public record AssembledPrompt(
        @NonNull List<PromptBlock> systemBlocks,
        @NonNull List<AgentMessage> messages,
        @NonNull ContextBudgetReport budgetReport,
        @Nullable CompactionCheckpoint activeCheckpoint,
        @Nullable String promptCacheKey) {

    public AssembledPrompt {
        systemBlocks = List.copyOf(Objects.requireNonNull(systemBlocks, "systemBlocks"));
        messages = List.copyOf(Objects.requireNonNull(messages, "messages"));
        Objects.requireNonNull(budgetReport, "budgetReport");
    }

    @NonNull
    public String flatSystemPrompt() {
        StringBuilder sb = new StringBuilder();
        for (PromptBlock block : systemBlocks) {
            if (block.text().isBlank()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append("\n\n");
            }
            sb.append(block.text());
        }
        return sb.toString();
    }
}
