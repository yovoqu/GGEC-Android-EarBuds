package com.yovo.biz_appupdate.provider.lib_common.network;

import androidx.annotation.NonNull;

import com.yovo.lib_common.network.YoNetwork;
import com.yovo.lib_common.network.api.NetworkCallback;
import com.yovo.lib_common.network.api.NetworkClient;
import com.yovo.lib_common.network.model.NetworkBody;
import com.yovo.lib_common.network.model.NetworkClientConfig;
import com.yovo.lib_common.network.model.NetworkException;
import com.yovo.lib_common.network.model.NetworkRequest;
import com.yovo.lib_common.network.model.NetworkResponse;
import com.yovo.lib_common.network.model.NetworkRetryPolicy;

import java.util.Map;

/**
 * biz_appupdate 访问 {@code lib_common.network} 的薄封装（异步 POST 表单并在主线程回调）。
 */
public final class YoUpdateHttpClient {

    public interface Callback {
        void onSuccess(@NonNull String body);

        void onError(@NonNull String message);
    }

    private final NetworkClient client;

    public YoUpdateHttpClient() {
        this.client = YoNetwork.newClient(NetworkClientConfig.builder()
                .connectTimeoutMillis(10_000L)
                .readTimeoutMillis(10_000L)
                .writeTimeoutMillis(10_000L)
                .retryPolicy(NetworkRetryPolicy.none())
                .callbackExecutor(YoNetwork.mainThreadExecutor())
                .build());
    }

    public void postForm(
            @NonNull String url,
            @NonNull Map<String, String> params,
            @NonNull Callback callback) {
        NetworkRequest request = NetworkRequest.post(url)
                .body(NetworkBody.form(params))
                .build();
        client.enqueue(request, new NetworkCallback() {
            @Override
            public void onResponse(@NonNull NetworkResponse response) {
                try (NetworkResponse managed = response) {
                    if (!managed.isSuccessful()) {
                        callback.onError("HTTP Error: " + managed.statusCode());
                        return;
                    }
                    callback.onSuccess(managed.bodyString());
                }
            }

            @Override
            public void onFailure(@NonNull NetworkException error) {
                callback.onError(error.getMessage() != null ? error.getMessage() : "check failed");
            }
        });
    }
}
