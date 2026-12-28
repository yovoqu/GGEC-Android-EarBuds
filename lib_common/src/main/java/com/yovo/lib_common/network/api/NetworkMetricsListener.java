package com.yovo.lib_common.network.api;

import androidx.annotation.NonNull;

import com.yovo.lib_common.network.model.NetworkMetrics;

/**
 * 单次请求性能指标监听器。
 */
public interface NetworkMetricsListener {

    void onCallMetrics(@NonNull NetworkMetrics metrics);
}
