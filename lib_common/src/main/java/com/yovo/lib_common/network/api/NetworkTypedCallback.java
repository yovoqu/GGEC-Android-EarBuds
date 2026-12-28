package com.yovo.lib_common.network.api;

import androidx.annotation.NonNull;

import com.yovo.lib_common.network.model.NetworkException;
import com.yovo.lib_common.network.model.NetworkResponse;

/**
 * 类型化异步请求回调。
 */
public interface NetworkTypedCallback<T> {

    void onSuccess(@NonNull T value, @NonNull NetworkResponse response);

    void onFailure(@NonNull NetworkException error);
}
