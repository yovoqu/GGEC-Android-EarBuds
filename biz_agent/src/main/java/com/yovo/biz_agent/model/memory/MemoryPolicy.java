package com.yovo.biz_agent.model.memory;

import androidx.annotation.NonNull;

import java.util.Objects;

/** Agent 级记忆策略声明。 */
public record MemoryPolicy(
        boolean readCoreBlocks,
        boolean retrieveOnTurn,
        boolean recordEpisodes,
        int topK,
        int maxMemoryTokens,
        @NonNull MemoryScope writeScope) {

    public static final MemoryPolicy DEFAULT_CONVERSATIONAL =
            new MemoryPolicy(true, true, true, 5, 700, MemoryScope.GLOBAL);

    public static final MemoryPolicy DISABLED =
            new MemoryPolicy(false, false, false, 0, 0, MemoryScope.GLOBAL);

    public MemoryPolicy {
        topK = Math.max(0, topK);
        maxMemoryTokens = Math.max(0, maxMemoryTokens);
        Objects.requireNonNull(writeScope, "writeScope");
    }
}
