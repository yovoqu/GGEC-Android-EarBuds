package com.yovo.biz_agent.model.session;

import com.yovo.biz_agent.model.memory.MemoryBackendMode;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.wakeup.WakeupState;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.List;
import java.util.Objects;

/** 平台级全局不可变快照（任意 UI 投影面共用唯一真源，聚合全局开关、唤醒态与活跃会话）。 */
public record AgentRuntimeSnapshot(
        boolean globalEnabled,
        boolean networkAvailable,
        @NonNull MemoryBackendMode memoryBackendMode,
        @NonNull WakeupState wakeupState,
        @Nullable AgentSessionSnapshot activeRealtimeSession,
        @Nullable AgentSessionSnapshot activeTextSession,
        @NonNull List<AgentSessionSummary> sessionHistory,
        @NonNull List<PendingApproval> pendingApprovals,
        long revision) {

    public static final AgentRuntimeSnapshot INITIAL = new AgentRuntimeSnapshot(
            true, true, MemoryBackendMode.DOCUMENT_VAULT, WakeupState.DORMANT,
            null, null, List.of(), List.of(), 0L);

    public AgentRuntimeSnapshot(
            boolean globalEnabled,
            boolean networkAvailable,
            @NonNull MemoryBackendMode memoryBackendMode,
            @Nullable AgentSessionSnapshot activeRealtimeSession,
            @Nullable AgentSessionSnapshot activeTextSession,
            @NonNull List<AgentSessionSummary> sessionHistory,
            @NonNull List<PendingApproval> pendingApprovals,
            long revision) {
        this(globalEnabled, networkAvailable, memoryBackendMode, WakeupState.DORMANT,
                activeRealtimeSession, activeTextSession, sessionHistory, pendingApprovals, revision);
    }

    public AgentRuntimeSnapshot {
        Objects.requireNonNull(memoryBackendMode, "memoryBackendMode");
        Objects.requireNonNull(wakeupState, "wakeupState");
        sessionHistory = List.copyOf(Objects.requireNonNull(sessionHistory, "sessionHistory"));
        pendingApprovals = List.copyOf(Objects.requireNonNull(pendingApprovals, "pendingApprovals"));
    }
}
