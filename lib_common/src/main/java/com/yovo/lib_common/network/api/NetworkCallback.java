package com.yovo.lib_common.network.api;

import androidx.annotation.NonNull;

import com.yovo.lib_common.network.model.NetworkException;
import com.yovo.lib_common.network.model.NetworkResponse;

/**
 * 异步 HTTP 调用回调。
 */
public interface NetworkCallback {

    void onResponse(@NonNull NetworkResponse response);

    void onFailure(@NonNull NetworkException error);
}
