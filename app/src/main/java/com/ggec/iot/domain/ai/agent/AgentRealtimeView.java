package com.ggec.iot.domain.ai.agent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.bot.BotVisualState;
import com.ggec.iot.domain.ai.model.AiFailureKind;
import com.ggec.iot.domain.ai.model.AiVoiceModel;
import com.ggec.iot.domain.ai.voice.VoiceDuplex;

import java.util.List;
import java.util.Objects;

/** 活跃实时会话的领域只读快照（悬浮球与全屏通话页共享同一真源，内含独立投影的 GGEC Bot 前端表现态）。 */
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

    public AgentRealtimeView(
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
        this(sessionId, activeAgentId, mode, activity, deriveBotState(activity, running, muted),
                running, cloudConnected, false, activeModelLabel, activeVoiceModel, duplex,
                muted, visualStreamActive, explicitTurnActive, ambientCompanionAgent,
                audioLevel, liveUserText, liveAssistantText, turns, errorKind, errorDetail, startedAtMs, null);
    }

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
        this(sessionId, activeAgentId, mode, activity, deriveBotState(activity, running, muted),
                running, deriveCloudConnected(activity, running), false,
                activeModelLabel, activeVoiceModel, duplex,
                muted, visualStreamActive, explicitTurnActive, ambientCompanionAgent,
                audioLevel, liveUserText, liveAssistantText, turns, errorKind, errorDetail, startedAtMs, null);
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
                activity, deriveBotState(activity, running, muted), running, deriveCloudConnected(activity, running), false,
                activeModelLabel, activeVoiceModel, duplex,
                muted, visualStreamActive, explicitTurnActive, ambientCompanionAgent,
                audioLevel, liveUserText, liveAssistantText, turns, errorKind, errorDetail, startedAtMs, null);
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
                activity, deriveBotState(activity, running, muted), running, deriveCloudConnected(activity, running), false,
                activeModelLabel, null, duplex,
                muted, visualStreamActive, explicitTurnActive, ambientCompanionAgent,
                audioLevel, liveUserText, liveAssistantText, turns, errorKind, errorDetail, startedAtMs, null);
    }

    private static boolean deriveCloudConnected(@NonNull AgentUiActivity activity, boolean running) {
        if (!running) {
            return false;
        }
        return switch (activity) {
            case CONNECTED_READY, SILENT_LISTENING, LISTENING, THINKING, SPEAKING, MUTED -> true;
            case IDLE, STANDBY, WAKING, CONNECTING, PAUSED, SUSPENDED, ENDED, ERROR -> false;
        };
    }

    @NonNull
    private static BotVisualState deriveBotState(@NonNull AgentUiActivity activity, boolean running, boolean muted) {
        if (!running) {
            return activity == AgentUiActivity.ERROR ? BotVisualState.ERROR : BotVisualState.SLEEPING;
        }
        if (muted && activity != AgentUiActivity.SPEAKING && activity != AgentUiActivity.THINKING) {
            return BotVisualState.PAUSED;
        }
        return switch (activity) {
            case IDLE, STANDBY, ENDED -> BotVisualState.SLEEPING;
            case WAKING, CONNECTING, SUSPENDED -> BotVisualState.CONNECTING;
            case SILENT_LISTENING -> BotVisualState.OBSERVING;
            case CONNECTED_READY, LISTENING -> BotVisualState.LISTENING;
            case THINKING -> BotVisualState.THINKING;
            case SPEAKING -> BotVisualState.SPEAKING;
            case MUTED, PAUSED -> BotVisualState.PAUSED;
            case ERROR -> BotVisualState.ERROR;
        };
    }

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
