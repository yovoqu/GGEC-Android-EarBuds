package com.yovo.biz_agent.model.memory;

import com.yovo.biz_agent.model.agent.Modality;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/** Tier 2 情景记忆事件（按时间线不可变追加）。 */
public record MemoryEpisode(
        @NonNull String id,
        @NonNull String sessionId,
        @NonNull String agentId,
        @NonNull Modality modality,
        @NonNull String role,
        @NonNull String content,
        double importance,
        boolean consolidated,
        long createdAtMs) {

    public MemoryEpisode {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(agentId, "agentId");
        Objects.requireNonNull(modality, "modality");
        Objects.requireNonNull(role, "role");
        Objects.requireNonNull(content, "content");
        importance = Math.max(0.0, Math.min(1.0, importance));
    }
}
