package com.yovo.biz_agent.model.session;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.cognition.WorkingBeliefSnapshot;
import com.yovo.biz_agent.model.memory.MemoryBackendMode;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.wakeup.WakeupStandbyStatus;

import java.util.List;
import java.util.Objects;

/** 平台级全局不可变运行快照（纯内核运行事实真源，零 UI/产品状态耦合）。 */
public record AgentRuntimeSnapshot(
        boolean globalEnabled,
        boolean networkAvailable,
        @NonNull MemoryBackendMode memoryBackendMode,
        @NonNull WakeupStandbyStatus wakeupStandbyStatus,
        @Nullable AgentSessionSnapshot activeRealtimeSession,
        @Nullable AgentSessionSnapshot activeTextSession,
        @NonNull List<AgentSessionSummary> sessionHistory,
        @NonNull List<PendingApproval> pendingApprovals,
        @NonNull WorkingBeliefSnapshot workingBelief,
        long revision) {

    public static final AgentRuntimeSnapshot INITIAL = new AgentRuntimeSnapshot(
            true, true, MemoryBackendMode.DOCUMENT_VAULT, WakeupStandbyStatus.DORMANT,
            null, null, List.of(), List.of(), WorkingBeliefSnapshot.EMPTY, 0L);

    public AgentRuntimeSnapshot {
        Objects.requireNonNull(memoryBackendMode, "memoryBackendMode");
        Objects.requireNonNull(wakeupStandbyStatus, "wakeupStandbyStatus");
        sessionHistory = List.copyOf(Objects.requireNonNull(sessionHistory, "sessionHistory"));
        pendingApprovals = List.copyOf(Objects.requireNonNull(pendingApprovals, "pendingApprovals"));
        Objects.requireNonNull(workingBelief, "workingBelief");
    }
}
