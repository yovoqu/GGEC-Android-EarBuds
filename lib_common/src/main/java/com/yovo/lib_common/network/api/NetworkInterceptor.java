package com.yovo.lib_common.network.api;

import androidx.annotation.NonNull;

import com.yovo.lib_common.network.model.NetworkRequest;
import com.yovo.lib_common.network.model.NetworkResponse;

/**
 * 应用层网络拦截器契约（不暴露 OkHttp Interceptor）。
 */
public interface NetworkInterceptor {

    @NonNull
    NetworkResponse intercept(@NonNull Chain chain);

    interface Chain {
        @NonNull
        NetworkRequest request();

        @NonNull
        NetworkResponse proceed(@NonNull NetworkRequest request);

        long callTimeoutMillis();
    }
}
