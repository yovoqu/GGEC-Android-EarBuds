package com.ggec.iot.domain.ai.agent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.model.AiFailureKind;
import com.ggec.iot.domain.ai.voice.VoiceDuplex;

import java.util.List;
import java.util.Objects;

/** 活跃实时会话的领域只读快照（悬浮球与全屏通话页共享同一真源）。 */
public record AgentRealtimeView(
        @NonNull String sessionId,
        @NonNull String activeAgentId,
        @NonNull AgentUiActivity activity,
        boolean running,
        @Nullable String activeModelLabel,
        @NonNull VoiceDuplex duplex,
        boolean muted,
        boolean visualStreamActive,
        boolean explicitTurnActive,
        boolean ambientCompanionAgent,
        float audioLevel,
        @Nullable String liveUserText,
        @Nullable String liveAssistantText,
        @NonNull List<AgentTurnView> turns,
        @Nullable AiFailureKind errorKind,
        @Nullable String errorDetail,
        long startedAtMs) {

    public AgentRealtimeView {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(activeAgentId, "activeAgentId");
        Objects.requireNonNull(activity, "activity");
        Objects.requireNonNull(duplex, "duplex");
        turns = List.copyOf(Objects.requireNonNull(turns, "turns"));
    }
}
