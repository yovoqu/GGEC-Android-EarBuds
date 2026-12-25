package com.yovo.biz_agent.model.memory;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/** 记忆隔离作用域。 */
public record MemoryScope(@NonNull Kind kind, @Nullable String ownerId) {

    public enum Kind {
        GLOBAL_USER,
        AGENT_PRIVATE,
        SESSION_EPHEMERAL
    }

    public static final MemoryScope GLOBAL = new MemoryScope(Kind.GLOBAL_USER, null);

    public MemoryScope {
        Objects.requireNonNull(kind, "kind");
    }

    @NonNull
    public static MemoryScope agentPrivate(@NonNull String agentId) {
        return new MemoryScope(Kind.AGENT_PRIVATE, Objects.requireNonNull(agentId, "agentId"));
    }

    @NonNull
    public static MemoryScope session(@NonNull String sessionId) {
        return new MemoryScope(Kind.SESSION_EPHEMERAL, Objects.requireNonNull(sessionId, "sessionId"));
    }

    @NonNull
    public String wireValue() {
        return ownerId == null || ownerId.isBlank() ? kind.name() : kind.name() + ":" + ownerId;
    }

    @NonNull
    public static MemoryScope parse(@NonNull String wire) {
        int idx = wire.indexOf(':');
        if (idx < 0) {
            return new MemoryScope(Kind.valueOf(wire), null);
        }
        return new MemoryScope(Kind.valueOf(wire.substring(0, idx)), wire.substring(idx + 1));
    }
}
