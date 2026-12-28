package com.yovo.lib_common.network.api;

import androidx.annotation.Nullable;

/**
 * 可取消的网络调用句柄。
 */
public interface NetworkCall {

    void cancel();

    boolean isCanceled();

    boolean isExecuted();

    @Nullable
    Object tag();
}
