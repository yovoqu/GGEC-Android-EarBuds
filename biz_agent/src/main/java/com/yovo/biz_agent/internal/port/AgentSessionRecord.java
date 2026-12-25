package com.yovo.biz_agent.internal.port;

import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentSessionSummary;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 跨 Agent 统一的会话完整持久化记录。 */
public record AgentSessionRecord(
        @NonNull String sessionId,
        @NonNull String primaryAgentId,
        @Nullable String title,
        @NonNull List<AgentMessage> messages,
        @NonNull Map<String, String> metadata,
        long createdAtMs,
        long updatedAtMs,
        boolean pinned) {

    public AgentSessionRecord {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(primaryAgentId, "primaryAgentId");
        messages = List.copyOf(Objects.requireNonNull(messages, "messages"));
        metadata = Map.copyOf(Objects.requireNonNull(metadata, "metadata"));
    }

    @NonNull
    public static AgentSessionRecord empty(
            @NonNull String sessionId,
            @NonNull String primaryAgentId,
            long nowMs) {
        return new AgentSessionRecord(sessionId, primaryAgentId, null, List.of(), Map.of(), nowMs, nowMs, false);
    }

    @NonNull
    public AgentSessionSummary toSummary() {
        String preview = null;
        for (int i = messages.size() - 1; i >= 0; i--) {
            String text = messages.get(i).plainText().trim();
            if (!text.isEmpty()) {
                preview = text.length() > 80 ? text.substring(0, 80) : text;
                break;
            }
        }
        return new AgentSessionSummary(
                sessionId, primaryAgentId, title, preview,
                messages.size(), createdAtMs, updatedAtMs, pinned);
    }
}
