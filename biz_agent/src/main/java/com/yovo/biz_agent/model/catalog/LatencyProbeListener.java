package com.yovo.biz_agent.model.catalog;

import androidx.annotation.NonNull;

/** 模型延迟测速回调监听。 */
public interface LatencyProbeListener {

    void onStarted(@NonNull String modelId);

    void onResult(@NonNull LatencyProbeResult result);

    void onComplete(boolean cancelled);
}
