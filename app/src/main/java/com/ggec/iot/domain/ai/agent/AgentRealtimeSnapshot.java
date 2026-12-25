package com.ggec.iot.domain.ai.agent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/** 实时语音与主动陪伴领域快照（悬浮球与全屏通话页唯一共享真源）。 */
public record AgentRealtimeSnapshot(
        boolean globalEnabled,
        boolean networkAvailable,
        @Nullable AgentRealtimeView activeRealtime,
        long revision) {

    public static final AgentRealtimeSnapshot INITIAL =
            new AgentRealtimeSnapshot(true, true, null, 0L);
}
