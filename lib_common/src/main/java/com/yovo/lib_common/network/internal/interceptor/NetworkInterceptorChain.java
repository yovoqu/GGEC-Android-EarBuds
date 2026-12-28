package com.yovo.lib_common.network.internal.interceptor;

import androidx.annotation.NonNull;

import com.yovo.lib_common.network.api.NetworkInterceptor;
import com.yovo.lib_common.network.model.NetworkRequest;
import com.yovo.lib_common.network.model.NetworkResponse;

import java.util.List;

/**
 * 执行应用层 {@link NetworkInterceptor} 责任链。
 */
public final class NetworkInterceptorChain implements NetworkInterceptor.Chain {

    @FunctionalInterface
    public interface Terminal {
        @NonNull
        NetworkResponse execute(@NonNull NetworkRequest request);
    }

    private final List<NetworkInterceptor> interceptors;
    private final int index;
    private final NetworkRequest request;
    private final long callTimeoutMillis;
    private final Terminal terminal;

    public NetworkInterceptorChain(
            @NonNull List<NetworkInterceptor> interceptors,
            int index,
            @NonNull NetworkRequest request,
            long callTimeoutMillis,
            @NonNull Terminal terminal) {
        this.interceptors = interceptors;
        this.index = index;
        this.request = request;
        this.callTimeoutMillis = callTimeoutMillis;
        this.terminal = terminal;
    }

    @NonNull
    @Override
    public NetworkRequest request() {
        return request;
    }

    @NonNull
    @Override
    public NetworkResponse proceed(@NonNull NetworkRequest nextRequest) {
        if (index >= interceptors.size()) {
            return terminal.execute(nextRequest);
        }
        NetworkInterceptor interceptor = interceptors.get(index);
        NetworkInterceptorChain next = new NetworkInterceptorChain(
                interceptors, index + 1, nextRequest, callTimeoutMillis, terminal);
        return interceptor.intercept(next);
    }

    @Override
    public long callTimeoutMillis() {
        return callTimeoutMillis;
    }
}
