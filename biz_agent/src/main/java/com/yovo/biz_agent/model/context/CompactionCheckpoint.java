package com.yovo.biz_agent.model.context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 持久化增量上下文压缩与工具清理锚点检查点：
 * <ul>
 *   <li>{@code upToMessageId}：单调推进的增量压缩边界，绿/黄区直接复用不重算；</li>
 *   <li>{@code clearingAnchorMessageId}：缓存安全的工具结果清理锚点，仅在新增可清理收益达标时前推，
 *       避免每轮滑动窗口反复改写历史前缀击穿 KV Prompt Cache；</li>
 *   <li>{@code offloadedToolArtifacts}：单组溢出卸载时已落盘的工具产物映射（{@code callId -> artifactUri}），
 *       跨轮幂等复用避免重复落盘副本。</li>
 * </ul>
 */
public record CompactionCheckpoint(
        @NonNull String sessionId,
        @NonNull String upToMessageId,
        int compactedMessageCount,
        @NonNull String structuredSummary,
        long createdAtMs,
        @Nullable String clearingAnchorMessageId,
        @NonNull Map<String, String> offloadedToolArtifacts) {

    public CompactionCheckpoint(
            @NonNull String sessionId,
            @NonNull String upToMessageId,
            int compactedMessageCount,
            @NonNull String structuredSummary,
            long createdAtMs) {
        this(sessionId, upToMessageId, compactedMessageCount, structuredSummary, createdAtMs, null, Map.of());
    }

    public CompactionCheckpoint(
            @NonNull String sessionId,
            @NonNull String upToMessageId,
            int compactedMessageCount,
            @NonNull String structuredSummary,
            long createdAtMs,
            @Nullable String clearingAnchorMessageId) {
        this(sessionId, upToMessageId, compactedMessageCount, structuredSummary,
                createdAtMs, clearingAnchorMessageId, Map.of());
    }

    public CompactionCheckpoint {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(upToMessageId, "upToMessageId");
        Objects.requireNonNull(structuredSummary, "structuredSummary");
        compactedMessageCount = Math.max(0, compactedMessageCount);
        if (clearingAnchorMessageId != null && clearingAnchorMessageId.isBlank()) {
            clearingAnchorMessageId = null;
        }
        offloadedToolArtifacts = copyCleanMap(offloadedToolArtifacts);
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
                nextAnchorMessageId,
                offloadedToolArtifacts);
    }

    @NonNull
    public CompactionCheckpoint withOffloadedToolArtifacts(
            @NonNull Map<String, String> nextOffloadedToolArtifacts,
            long updatedAtMs) {
        return new CompactionCheckpoint(
                sessionId,
                upToMessageId,
                compactedMessageCount,
                structuredSummary,
                updatedAtMs,
                clearingAnchorMessageId,
                nextOffloadedToolArtifacts);
    }

    @NonNull
    private static Map<String, String> copyCleanMap(@Nullable Map<String, String> src) {
        if (src == null || src.isEmpty()) {
            return Map.of();
        }
        Map<String, String> copy = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : src.entrySet()) {
            String k = entry.getKey();
            String v = entry.getValue();
            if (k != null && !k.isBlank() && v != null && !v.isBlank()) {
                copy.put(k.trim(), v.trim());
            }
        }
        return copy.isEmpty() ? Map.of() : Collections.unmodifiableMap(copy);
    }
}
