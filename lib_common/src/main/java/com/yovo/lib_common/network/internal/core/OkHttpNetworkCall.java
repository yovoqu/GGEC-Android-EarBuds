package com.yovo.lib_common.network.internal.core;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_common.network.api.NetworkCall;
import com.yovo.lib_common.network.model.NetworkCancelToken;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.Call;

/**
 * {@link NetworkCall} 实现，封装 OkHttp {@link Call} 与 {@link NetworkCancelToken}。
 */
public final class OkHttpNetworkCall implements NetworkCall {

    @Nullable
    private final Object tag;
    private final NetworkCancelToken cancelToken;
    private final AtomicReference<Call> currentCall = new AtomicReference<>();
    private final AtomicBoolean executed = new AtomicBoolean();
    private final AtomicBoolean canceled = new AtomicBoolean();

    public OkHttpNetworkCall(@Nullable Object tag, @Nullable NetworkCancelToken externalToken) {
        this.tag = tag;
        this.cancelToken = externalToken != null ? externalToken : new NetworkCancelToken();
        this.cancelToken.onCancel(this::cancelInternal);
    }

    @NonNull
    public NetworkCancelToken cancelToken() {
        return cancelToken;
    }

    public void attach(@NonNull Call call) {
        currentCall.set(call);
        if (canceled.get() || cancelToken.isCancelled()) {
            call.cancel();
        }
    }

    public void markExecuted() {
        executed.set(true);
    }

    @Override
    public void cancel() {
        cancelToken.cancel();
        cancelInternal();
    }

    private void cancelInternal() {
        canceled.set(true);
        Call call = currentCall.get();
        if (call != null) {
            call.cancel();
        }
    }

    @Override
    public boolean isCanceled() {
        return canceled.get() || cancelToken.isCancelled();
    }

    @Override
    public boolean isExecuted() {
        return executed.get();
    }

    @Nullable
    @Override
    public Object tag() {
        return tag;
    }
}
