package com.yovo.biz_agent.internal.kernel.realtime;

import androidx.annotation.Nullable;

/**
 * 实时运行态不可变线程安全快照（通过 volatile 发布，供 {@code WakeupEngine} 及外部线程零锁读取，
 * 杜绝跨线程直接访问 {@link RealtimeSessionState} 的非 volatile 可变字段）。
 */
public record RealtimeRuntimeStateView(
        boolean running,
        boolean activelyRunning,
        boolean paused,
        boolean turnInFlight,
        @Nullable String activeSessionId,
        boolean visionUplinkActive) {

    public RealtimeRuntimeStateView(
            boolean running,
            boolean activelyRunning,
            boolean paused,
            boolean turnInFlight,
            @Nullable String activeSessionId) {
        this(running, activelyRunning, paused, turnInFlight, activeSessionId, false);
    }

    public static final RealtimeRuntimeStateView IDLE =
            new RealtimeRuntimeStateView(false, false, false, false, null, false);
}
