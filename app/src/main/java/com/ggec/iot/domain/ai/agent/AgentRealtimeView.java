package com.ggec.iot.domain.ai.agent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.bot.BotVisualState;
import com.ggec.iot.domain.ai.model.AiFailureKind;
import com.ggec.iot.domain.ai.model.AiVoiceModel;
import com.ggec.iot.domain.ai.voice.VoiceDuplex;

import java.util.List;
import java.util.Objects;

/**
 * 活跃实时会话的唯一规范领域只读快照（悬浮球与全屏通话页共享同一真源）。
 * {@code botState} 与 {@code activity} 统一由边界投影器 {@code BotPresentationMapper} 单点计算，
 * 本值对象不重复推导表现状态。
 */
public record AgentRealtimeView(
        @NonNull String sessionId,
        @NonNull String activeAgentId,
        @NonNull AgentRealtimeMode mode,
        @NonNull AgentUiActivity activity,
        @NonNull BotVisualState botState,
        boolean running,
        boolean cloudConnected,
        boolean paused,
        @Nullable String activeModelLabel,
        @Nullable AiVoiceModel activeVoiceModel,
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
        long startedAtMs,
        @Nullable String activeToolName) {

    public AgentRealtimeView {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(activeAgentId, "activeAgentId");
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(activity, "activity");
        Objects.requireNonNull(botState, "botState");
        Objects.requireNonNull(duplex, "duplex");
        turns = List.copyOf(Objects.requireNonNull(turns, "turns"));
    }
}
