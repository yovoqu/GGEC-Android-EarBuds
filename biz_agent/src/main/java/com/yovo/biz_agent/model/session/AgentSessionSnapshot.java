package com.yovo.biz_agent.model.session;

import com.yovo.biz_agent.model.agent.AgentArchetype;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.tool.PendingApproval;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.List;
import java.util.Objects;

/** 单条活跃会话的不可变状态快照（悬浮球、通话页、文本页共读）。 */
public record AgentSessionSnapshot(
        @NonNull String sessionId,
        @NonNull String activeAgentId,
        @NonNull AgentArchetype archetype,
        @NonNull ExecutionChannel channel,
        @NonNull AgentLifecycleState lifecycle,
        @NonNull AgentActivityState activity,
        @Nullable String activeModelLabel,
        @Nullable ModelRef activeModelRef,
        @NonNull AgentDuplex duplex,
        boolean muted,
        boolean visualStreamActive,
        boolean explicitTurnActive,
        float inputAudioLevel,
        @Nullable String liveUserText,
        @Nullable String liveAssistantText,
        @NonNull List<AgentMessage> messages,
        @Nullable PendingApproval pendingApproval,
        @Nullable AgentError error,
        long startedAtMs,
        long updatedAtMs) {

    public AgentSessionSnapshot {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(activeAgentId, "activeAgentId");
        Objects.requireNonNull(archetype, "archetype");
        Objects.requireNonNull(channel, "channel");
        Objects.requireNonNull(lifecycle, "lifecycle");
        Objects.requireNonNull(activity, "activity");
        Objects.requireNonNull(duplex, "duplex");
        inputAudioLevel = Math.max(0f, Math.min(1f, inputAudioLevel));
        messages = List.copyOf(Objects.requireNonNull(messages, "messages"));
    }

    public boolean isRunning() {
        return lifecycle == AgentLifecycleState.INITIALIZING
                || lifecycle == AgentLifecycleState.ACTIVE
                || lifecycle == AgentLifecycleState.DRAINING;
    }
}
