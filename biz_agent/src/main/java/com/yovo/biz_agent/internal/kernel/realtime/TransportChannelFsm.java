package com.yovo.biz_agent.internal.kernel.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.model.session.TransportState;

import java.util.Objects;

/**
 * 物理云端通道状态机（内核层 2 · 4 态：{@code DISCONNECTED / CONNECTING / CONNECTED / RECONNECTING}）：
 * <ul>
 *   <li>专注物理双向流通道的握手、重连、离线挂起、GoAway 换轨与单轮排空关闭标记；</li>
 *   <li>与逻辑会话 {@link LogicalSessionController} 与回合状态 {@link TurnEngine} 严格正交。</li>
 * </ul>
 */
final class TransportChannelFsm {

    private static final String TAG = "RealtimeFSM";

    private final AgentLogger logger;
    private TransportState state = TransportState.DISCONNECTED;
    private boolean transportOpened;
    private boolean suspendedOffline;
    private boolean drainClosePending;
    private boolean goAwayDrainPending;

    TransportChannelFsm(@NonNull AgentLogger logger) {
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    @NonNull
    TransportState state() {
        return state;
    }

    boolean isTransportOpened() {
        return transportOpened && state == TransportState.CONNECTED;
    }

    boolean isConnecting() {
        return !transportOpened && (state == TransportState.CONNECTING || state == TransportState.RECONNECTING);
    }

    boolean isSuspendedOffline() {
        return suspendedOffline && state == TransportState.RECONNECTING;
    }

    boolean isDrainClosePending() {
        return drainClosePending;
    }

    boolean isGoAwayDrainPending() {
        return goAwayDrainPending;
    }

    void armGoAwayDrain(@NonNull String detail) {
        goAwayDrainPending = true;
        logger.i(TAG, "[TransportFSM] arm_go_away_drain | state=" + state
                + (detail.isEmpty() ? "" : " | " + detail));
    }

    void clearGoAwayDrain() {
        goAwayDrainPending = false;
    }

    void onConnecting(boolean isReconnect, @NonNull String detail) {
        transportOpened = false;
        suspendedOffline = false;
        goAwayDrainPending = false;
        transition(isReconnect ? TransportState.RECONNECTING : TransportState.CONNECTING,
                isReconnect ? "reconnect_start" : "connect_start", detail);
    }

    void onTransportOpened(@NonNull String detail) {
        transportOpened = true;
        suspendedOffline = false;
        goAwayDrainPending = false;
        transition(TransportState.CONNECTED, "transport_opened", detail);
    }

    void onSuspendOffline(@NonNull String detail) {
        transportOpened = false;
        suspendedOffline = true;
        goAwayDrainPending = false;
        transition(TransportState.RECONNECTING, "network_offline", detail);
    }

    void onReconnectScheduled(@NonNull String detail) {
        transportOpened = false;
        suspendedOffline = false;
        goAwayDrainPending = false;
        transition(TransportState.RECONNECTING, "reconnect_scheduled", detail);
    }

    void armDrainClose(@NonNull String detail) {
        drainClosePending = true;
        logger.i(TAG, "[TransportFSM] arm_drain_close | state=" + state
                + (detail.isEmpty() ? "" : " | " + detail));
    }

    void cancelDrainClose(@NonNull String detail) {
        if (!drainClosePending) {
            return;
        }
        drainClosePending = false;
        logger.i(TAG, "[TransportFSM] cancel_drain_close | state=" + state
                + (detail.isEmpty() ? "" : " | " + detail));
    }

    void onDisconnected(@NonNull String event, @Nullable String detail) {
        transportOpened = false;
        suspendedOffline = false;
        drainClosePending = false;
        goAwayDrainPending = false;
        transition(TransportState.DISCONNECTED, event, detail != null ? detail : "");
    }

    void reset() {
        state = TransportState.DISCONNECTED;
        transportOpened = false;
        suspendedOffline = false;
        drainClosePending = false;
        goAwayDrainPending = false;
    }

    private void transition(@NonNull TransportState next, @NonNull String event, @NonNull String detail) {
        TransportState prev = this.state;
        this.state = next;
        if (prev != next) {
            logger.i(TAG, "[TransportFSM] " + prev + " -> " + next
                    + " | event=" + event + (detail.isEmpty() ? "" : " | " + detail));
        }
    }
}
