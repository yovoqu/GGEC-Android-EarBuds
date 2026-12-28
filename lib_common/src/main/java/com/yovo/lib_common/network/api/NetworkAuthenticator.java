package com.yovo.lib_common.network.api;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_common.network.model.NetworkRequest;
import com.yovo.lib_common.network.model.NetworkResponse;

/**
 * HTTP 认证质询处理器（例如 401/407 刷新 Token 后构造带新凭证的重试请求）。
 * 返回 {@code null} 表示不再重试认证。
 */
public interface NetworkAuthenticator {

    @Nullable
    NetworkRequest authenticate(@NonNull NetworkResponse response);
}
