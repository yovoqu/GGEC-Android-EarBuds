package com.yovo.lib_ai.provider.lib_common.network;

import androidx.annotation.NonNull;

/**
 * 轻量级协作取消契约，供统一网络端口使用。
 */
public interface AiCancellation {

    boolean isCancelled();

    void onCancel(@NonNull Runnable action);
}
