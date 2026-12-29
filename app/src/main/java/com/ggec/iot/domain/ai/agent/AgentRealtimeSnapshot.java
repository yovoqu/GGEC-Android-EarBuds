package com.ggec.iot.domain.ai.agent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/** 实时语音与主动陪伴领域快照（悬浮球与全屏通话页唯一共享真源，统一聚合唤醒态、活跃会话与双脑状态）。 */
public record AgentRealtimeSnapshot(
        boolean globalEnabled,
        boolean networkAvailable,
        @NonNull AgentUiActivity wakeupActivity,
        @Nullable AgentRealtimeView activeRealtime,
        @NonNull AgentDualBrainView dualBrain,
        long revision) {

    public static final AgentRealtimeSnapshot INITIAL = new AgentRealtimeSnapshot(
            true, true, AgentUiActivity.IDLE, null, AgentDualBrainView.EMPTY, 0L);

    public AgentRealtimeSnapshot(
            boolean globalEnabled,
            boolean networkAvailable,
            @NonNull AgentUiActivity wakeupActivity,
            @Nullable AgentRealtimeView activeRealtime,
            long revision) {
        this(globalEnabled, networkAvailable, wakeupActivity, activeRealtime, AgentDualBrainView.EMPTY, revision);
    }

    public AgentRealtimeSnapshot(
            boolean globalEnabled,
            boolean networkAvailable,
            @Nullable AgentRealtimeView activeRealtime,
            long revision) {
        this(globalEnabled, networkAvailable, AgentUiActivity.IDLE, activeRealtime, AgentDualBrainView.EMPTY, revision);
    }

    public AgentRealtimeSnapshot {
        Objects.requireNonNull(wakeupActivity, "wakeupActivity");
        Objects.requireNonNull(dualBrain, "dualBrain");
    }
}
