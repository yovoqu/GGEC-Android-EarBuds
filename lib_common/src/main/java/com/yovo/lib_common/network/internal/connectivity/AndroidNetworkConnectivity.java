package com.yovo.lib_common.network.internal.connectivity;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_common.network.api.NetworkConnectivity;
import com.yovo.lib_common.network.model.NetworkState;

import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 基于 ConnectivityManager.registerDefaultNetworkCallback（minSdk 24+）的网络状态监听器。
 */
public final class AndroidNetworkConnectivity implements NetworkConnectivity {

    private final ConnectivityManager connectivityManager;
    private final CopyOnWriteArraySet<Listener> listeners = new CopyOnWriteArraySet<>();
    private final AtomicBoolean registered = new AtomicBoolean();
    private final AtomicBoolean closed = new AtomicBoolean();

    private final ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback() {
        @Override
        public void onAvailable(@NonNull Network network) {
            notifyChanged(currentState());
        }

        @Override
        public void onLost(@NonNull Network network) {
            notifyChanged(currentState());
        }

        @Override
        public void onCapabilitiesChanged(@NonNull Network network, @NonNull NetworkCapabilities caps) {
            notifyChanged(fromCapabilities(caps));
        }
    };

    public AndroidNetworkConnectivity(@NonNull Context context) {
        this.connectivityManager = (ConnectivityManager) context.getApplicationContext()
                .getSystemService(Context.CONNECTIVITY_SERVICE);
    }

    @NonNull
    @Override
    public NetworkState currentState() {
        if (connectivityManager == null) {
            return NetworkState.disconnected();
        }
        Network active = connectivityManager.getActiveNetwork();
        if (active == null) {
            return NetworkState.disconnected();
        }
        NetworkCapabilities caps = connectivityManager.getNetworkCapabilities(active);
        return fromCapabilities(caps);
    }

    @Override
    public boolean isConnected() {
        return currentState().isConnected();
    }

    @Override
    public void addListener(@NonNull Listener listener) {
        if (closed.get()) {
            return;
        }
        listeners.add(listener);
        if (connectivityManager != null && registered.compareAndSet(false, true)) {
            connectivityManager.registerDefaultNetworkCallback(callback);
        }
    }

    @Override
    public void removeListener(@NonNull Listener listener) {
        listeners.remove(listener);
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        listeners.clear();
        if (connectivityManager != null && registered.compareAndSet(true, false)) {
            try {
                connectivityManager.unregisterNetworkCallback(callback);
            } catch (IllegalArgumentException ignored) {
                // Already unregistered.
            }
        }
    }

    private void notifyChanged(@NonNull NetworkState state) {
        for (Listener listener : listeners) {
            listener.onStateChanged(state);
        }
    }

    @NonNull
    private static NetworkState fromCapabilities(@Nullable NetworkCapabilities caps) {
        if (caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
            return NetworkState.disconnected();
        }
        boolean validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
        boolean metered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
        NetworkState.TransportType type;
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
            type = NetworkState.TransportType.WIFI;
        } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
            type = NetworkState.TransportType.CELLULAR;
        } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
            type = NetworkState.TransportType.ETHERNET;
        } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
            type = NetworkState.TransportType.VPN;
        } else {
            type = NetworkState.TransportType.OTHER;
        }
        return new NetworkState(true, type, metered, validated);
    }
}
