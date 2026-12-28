package com.yovo.biz_appupdate.provider.lib_common.network;

import android.content.Context;

import androidx.annotation.NonNull;

import com.yovo.biz_appupdate.internal.contract.NetworkPolicy;
import com.yovo.lib_common.network.YoNetwork;
import com.yovo.lib_common.network.api.NetworkConnectivity;
import com.yovo.lib_common.network.model.NetworkState;

/**
 * 基于 {@code lib_common.network} 的网络策略实现。
 */
public final class YoNetworkPolicyProvider implements NetworkPolicy {

    private final NetworkConnectivity connectivity;

    public YoNetworkPolicyProvider(@NonNull Context context) {
        this.connectivity = YoNetwork.connectivity(context);
    }

    @Override
    public boolean isWifiConnected() {
        return connectivity.currentState().transportType() == NetworkState.TransportType.WIFI;
    }
}
