package com.yovo.lib_common.network.model;

import androidx.annotation.NonNull;

/**
 * 当前设备网络连接状态快照。
 */
public final class NetworkState {

    public enum TransportType {
        NONE,
        WIFI,
        CELLULAR,
        ETHERNET,
        VPN,
        OTHER
    }

    private static final NetworkState DISCONNECTED =
            new NetworkState(false, TransportType.NONE, false, false);

    private final boolean connected;
    private final TransportType transportType;
    private final boolean metered;
    private final boolean validated;

    public NetworkState(
            boolean connected,
            @NonNull TransportType transportType,
            boolean metered,
            boolean validated) {
        this.connected = connected;
        this.transportType = transportType;
        this.metered = metered;
        this.validated = validated;
    }

    @NonNull
    public static NetworkState disconnected() {
        return DISCONNECTED;
    }

    public boolean isConnected() {
        return connected;
    }

    @NonNull
    public TransportType transportType() {
        return transportType;
    }

    public boolean isMetered() {
        return metered;
    }

    public boolean isValidated() {
        return validated;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof NetworkState other)) {
            return false;
        }
        return connected == other.connected
                && metered == other.metered
                && validated == other.validated
                && transportType == other.transportType;
    }

    @Override
    public int hashCode() {
        return java.util.Objects.hash(connected, transportType, metered, validated);
    }

    @NonNull
    @Override
    public String toString() {
        return "NetworkState{connected=" + connected + ", transport=" + transportType
                + ", metered=" + metered + ", validated=" + validated + "}";
    }
}
