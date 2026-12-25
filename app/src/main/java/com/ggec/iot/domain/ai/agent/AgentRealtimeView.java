package com.ggec.iot.domain.ai.agent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.model.AiFailureKind;
import com.ggec.iot.domain.ai.model.AiVoiceModel;
import com.ggec.iot.domain.ai.voice.VoiceDuplex;

import java.util.List;
import java.util.Objects;

/** 活跃实时会话的领域只读快照（悬浮球与全屏通话页共享同一真源）。 */
public record AgentRealtimeView(
        @NonNull String sessionId,
        @NonNull String activeAgentId,
        @NonNull AgentRealtimeMode mode,
        @NonNull AgentUiActivity activity,
        boolean running,
        boolean cloudConnected,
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
        long startedAtMs) {

    public AgentRealtimeView(
            @NonNull String sessionId,
            @NonNull String activeAgentId,
            @NonNull AgentRealtimeMode mode,
            @NonNull AgentUiActivity activity,
            boolean running,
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
            long startedAtMs) {
        this(sessionId, activeAgentId, mode, activity, running,
                deriveCloudConnected(activity, running),
                activeModelLabel, activeVoiceModel, duplex,
                muted, visualStreamActive, explicitTurnActive, ambientCompanionAgent,
                audioLevel, liveUserText, liveAssistantText, turns, errorKind, errorDetail, startedAtMs);
    }

    public AgentRealtimeView(
            @NonNull String sessionId,
            @NonNull String activeAgentId,
            @NonNull AgentUiActivity activity,
            boolean running,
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
            long startedAtMs) {
        this(sessionId, activeAgentId,
                ambientCompanionAgent ? AgentRealtimeMode.AMBIENT_COMPANION : AgentRealtimeMode.INTERACTIVE_CALL,
                activity, running, deriveCloudConnected(activity, running),
                activeModelLabel, activeVoiceModel, duplex,
                muted, visualStreamActive, explicitTurnActive, ambientCompanionAgent,
                audioLevel, liveUserText, liveAssistantText, turns, errorKind, errorDetail, startedAtMs);
    }

    public AgentRealtimeView(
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
        this(sessionId, activeAgentId,
                ambientCompanionAgent ? AgentRealtimeMode.AMBIENT_COMPANION : AgentRealtimeMode.INTERACTIVE_CALL,
                activity, running, deriveCloudConnected(activity, running),
                activeModelLabel, null, duplex,
                muted, visualStreamActive, explicitTurnActive, ambientCompanionAgent,
                audioLevel, liveUserText, liveAssistantText, turns, errorKind, errorDetail, startedAtMs);
    }

    private static boolean deriveCloudConnected(@NonNull AgentUiActivity activity, boolean running) {
        if (!running) {
            return false;
        }
        return switch (activity) {
            case CONNECTED_READY, SILENT_LISTENING, LISTENING, THINKING, SPEAKING, MUTED -> true;
            case IDLE, STANDBY, WAKING, CONNECTING, SUSPENDED, ENDED, ERROR -> false;
        };
    }

    public AgentRealtimeView {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(activeAgentId, "activeAgentId");
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(activity, "activity");
        Objects.requireNonNull(duplex, "duplex");
        turns = List.copyOf(Objects.requireNonNull(turns, "turns"));
    }
}
