package com.yovo.biz_agent.model.context;

import androidx.annotation.NonNull;

import java.util.Objects;

/**
 * 持久化增量上下文压缩检查点：单调推进 {@code upToMessageId}，正常绿区/黄区回合直接复用不重算，保护 KV Prompt Cache。
 */
public record CompactionCheckpoint(
        @NonNull String sessionId,
        @NonNull String upToMessageId,
        int compactedMessageCount,
        @NonNull String structuredSummary,
        long createdAtMs) {

    public CompactionCheckpoint {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(upToMessageId, "upToMessageId");
        Objects.requireNonNull(structuredSummary, "structuredSummary");
        compactedMessageCount = Math.max(0, compactedMessageCount);
    }
}
