package com.yovo.biz_agent.model.session;

import com.yovo.biz_agent.model.agent.AgentArchetype;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.tool.PendingApproval;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.List;
import java.util.Objects;

/** 单条活跃会话的不可变状态快照（悬浮球、通话页、文本页共读，聚合云端流态与交互态双正交维度）。 */
public record AgentSessionSnapshot(
        @NonNull String sessionId,
        @NonNull String activeAgentId,
        @NonNull AgentArchetype archetype,
        @NonNull ExecutionChannel channel,
        @NonNull RealtimeSessionMode mode,
        @NonNull CloudStreamState cloudStreamState,
        @NonNull AgentDialogState dialogState,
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

    public AgentSessionSnapshot(
            @NonNull String sessionId,
            @NonNull String activeAgentId,
            @NonNull AgentArchetype archetype,
            @NonNull ExecutionChannel channel,
            @NonNull RealtimeSessionMode mode,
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
        this(sessionId, activeAgentId, archetype, channel, mode,
                deriveCloudStreamState(lifecycle, activity),
                deriveDialogState(activity, explicitTurnActive, muted),
                lifecycle, activity, activeModelLabel, activeModelRef, duplex, muted,
                visualStreamActive, explicitTurnActive, inputAudioLevel, liveUserText,
                liveAssistantText, messages, pendingApproval, error, startedAtMs, updatedAtMs);
    }

    public AgentSessionSnapshot(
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
        this(sessionId, activeAgentId, archetype, channel, RealtimeSessionMode.INTERACTIVE_CALL,
                deriveCloudStreamState(lifecycle, activity),
                deriveDialogState(activity, explicitTurnActive, muted),
                lifecycle, activity, activeModelLabel, activeModelRef, duplex, muted,
                visualStreamActive, explicitTurnActive, inputAudioLevel, liveUserText,
                liveAssistantText, messages, pendingApproval, error, startedAtMs, updatedAtMs);
    }

    public AgentSessionSnapshot {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(activeAgentId, "activeAgentId");
        Objects.requireNonNull(archetype, "archetype");
        Objects.requireNonNull(channel, "channel");
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(cloudStreamState, "cloudStreamState");
        Objects.requireNonNull(dialogState, "dialogState");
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

    @NonNull
    public static CloudStreamState deriveCloudStreamState(
            @NonNull AgentLifecycleState lifecycle,
            @NonNull AgentActivityState activity) {
        if (lifecycle == AgentLifecycleState.FAILED || activity == AgentActivityState.ERROR) {
            return CloudStreamState.ERROR;
        }
        if (lifecycle == AgentLifecycleState.DRAINING) {
            return CloudStreamState.STOPPING;
        }
        if (lifecycle == AgentLifecycleState.STOPPED) {
            return CloudStreamState.STOPPED;
        }
        if (activity == AgentActivityState.SUSPENDED) {
            return CloudStreamState.RECONNECTING;
        }
        if (lifecycle == AgentLifecycleState.INITIALIZING || activity == AgentActivityState.CONNECTING) {
            return CloudStreamState.CONNECTING;
        }
        return CloudStreamState.CONNECTED;
    }

    @NonNull
    public static AgentDialogState deriveDialogState(
            @NonNull AgentActivityState activity,
            boolean explicitTurnActive,
            boolean muted) {
        if (muted && activity == AgentActivityState.MUTED) {
            return AgentDialogState.MUTED;
        }
        return switch (activity) {
            case IDLE, STANDBY, WAKING, CONNECTING, SUSPENDED, ERROR -> AgentDialogState.IDLE;
            case CONNECTED_READY -> AgentDialogState.CONNECTED_READY;
            case SILENT_LISTENING -> AgentDialogState.SILENT_LISTENING;
            case LISTENING -> AgentDialogState.LISTENING;
            case THINKING -> AgentDialogState.THINKING;
            case SPEAKING -> AgentDialogState.SPEAKING;
            case MUTED -> AgentDialogState.MUTED;
            case ENDED -> AgentDialogState.ENDED;
        };
    }
}
