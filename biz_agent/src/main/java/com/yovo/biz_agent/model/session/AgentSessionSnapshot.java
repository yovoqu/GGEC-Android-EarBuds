package com.yovo.biz_agent.model.session;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.agent.AgentArchetype;
import com.yovo.biz_agent.model.media.MediaModality;
import com.yovo.biz_agent.model.media.MediaPerceptionSnapshot;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.tool.PendingApproval;

import java.util.List;
import java.util.Objects;

/**
 * 单条会话的不可变内核运行事实快照（零 UI/产品展示概念，由三层正交运行态构成）：
 * <ul>
 *   <li>层 1 逻辑会话：{@link SessionPhase}（{@code STANDBY / RUNNING / PAUSED}）+ {@link RealtimeSessionMode}；</li>
 *   <li>层 2 物理通道：{@link TransportState}（{@code DISCONNECTED / CONNECTING / CONNECTED / RECONNECTING}）；</li>
 *   <li>层 3 实时回合：{@link AgentTurnState}（{@code IDLE / THINKING / SPEAKING}）× {@link AudioGateState}（{@code OPEN / HOLDING / GATED / MUTED}）。</li>
 * </ul>
 */
public record AgentSessionSnapshot(
        @NonNull String sessionId,
        @NonNull String activeAgentId,
        @NonNull AgentArchetype archetype,
        @NonNull ExecutionChannel channel,
        @NonNull RealtimeSessionMode mode,
        @NonNull SessionPhase sessionPhase,
        @NonNull TransportState transportState,
        @NonNull AgentTurnState turnState,
        @NonNull AudioGateState audioGate,
        @Nullable String activeModelLabel,
        @Nullable ModelRef activeModelRef,
        @NonNull AgentDuplex duplex,
        boolean muted,
        @NonNull MediaPerceptionSnapshot mediaPerception,
        boolean userSpeaking,
        float inputAudioLevel,
        @Nullable String liveUserText,
        @Nullable String liveAssistantText,
        @NonNull List<AgentMessage> messages,
        @Nullable PendingApproval pendingApproval,
        @Nullable AgentError error,
        long startedAtMs,
        long updatedAtMs,
        @Nullable String activeToolName,
        @Nullable String resumptionHandle) {

    public AgentSessionSnapshot {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(activeAgentId, "activeAgentId");
        Objects.requireNonNull(archetype, "archetype");
        Objects.requireNonNull(channel, "channel");
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(sessionPhase, "sessionPhase");
        Objects.requireNonNull(transportState, "transportState");
        Objects.requireNonNull(turnState, "turnState");
        Objects.requireNonNull(audioGate, "audioGate");
        Objects.requireNonNull(duplex, "duplex");
        Objects.requireNonNull(mediaPerception, "mediaPerception");
        inputAudioLevel = Math.max(0f, Math.min(1f, inputAudioLevel));
        messages = List.copyOf(Objects.requireNonNull(messages, "messages"));
    }

    public boolean hasActiveModality(@NonNull MediaModality modality) {
        return mediaPerception.hasActiveModality(modality);
    }

    /** 逻辑会话是否仍处于存活周期（RUNNING 或 PAUSED 均属于活跃逻辑会话）。 */
    public boolean isRunning() {
        return sessionPhase == SessionPhase.RUNNING || sessionPhase == SessionPhase.PAUSED;
    }

    public boolean isPaused() {
        return sessionPhase == SessionPhase.PAUSED;
    }

    public boolean isConnected() {
        return transportState == TransportState.CONNECTED;
    }

    public boolean isExplicitTurnActive() {
        return audioGate == AudioGateState.HOLDING;
    }

    public boolean isAmbientCompanionMode() {
        return mode == RealtimeSessionMode.AMBIENT_COMPANION;
    }

    public boolean isInteractiveCallMode() {
        return mode == RealtimeSessionMode.INTERACTIVE_CALL;
    }
}
