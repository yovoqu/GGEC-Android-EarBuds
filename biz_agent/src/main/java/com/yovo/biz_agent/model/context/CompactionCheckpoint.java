package com.yovo.biz_agent.model.context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * 持久化增量上下文压缩与工具清理锚点检查点：
 * <ul>
 *   <li>{@code upToMessageId}：单调推进的增量压缩边界，绿/黄区直接复用不重算；</li>
 *   <li>{@code clearingAnchorMessageId}：缓存安全的工具结果清理锚点，仅在新增可清理收益达标时前推，
 *       避免每轮滑动窗口反复改写历史前缀击穿 KV Prompt Cache。</li>
 * </ul>
 */
public record CompactionCheckpoint(
        @NonNull String sessionId,
        @NonNull String upToMessageId,
        int compactedMessageCount,
        @NonNull String structuredSummary,
        long createdAtMs,
        @Nullable String clearingAnchorMessageId) {

    public CompactionCheckpoint(
            @NonNull String sessionId,
            @NonNull String upToMessageId,
            int compactedMessageCount,
            @NonNull String structuredSummary,
            long createdAtMs) {
        this(sessionId, upToMessageId, compactedMessageCount, structuredSummary, createdAtMs, null);
    }

    public CompactionCheckpoint {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(upToMessageId, "upToMessageId");
        Objects.requireNonNull(structuredSummary, "structuredSummary");
        compactedMessageCount = Math.max(0, compactedMessageCount);
        if (clearingAnchorMessageId != null && clearingAnchorMessageId.isBlank()) {
            clearingAnchorMessageId = null;
        }
    }

    public boolean hasCompactedSummary() {
        return !upToMessageId.isBlank() && !structuredSummary.isBlank();
    }

    @NonNull
    public CompactionCheckpoint withClearingAnchor(@Nullable String nextAnchorMessageId, long updatedAtMs) {
        return new CompactionCheckpoint(
                sessionId,
                upToMessageId,
                compactedMessageCount,
                structuredSummary,
                updatedAtMs,
                nextAnchorMessageId);
    }
}
