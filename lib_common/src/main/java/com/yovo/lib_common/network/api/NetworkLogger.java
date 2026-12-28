package com.yovo.lib_common.network.api;

import androidx.annotation.NonNull;

/**
 * 网络日志输出端口。
 */
public interface NetworkLogger {

    void log(@NonNull String tag, @NonNull String message);
}
