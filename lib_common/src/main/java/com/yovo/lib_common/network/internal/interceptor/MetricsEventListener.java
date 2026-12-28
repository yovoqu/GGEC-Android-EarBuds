package com.yovo.lib_common.network.internal.interceptor;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_common.network.api.NetworkMetricsListener;
import com.yovo.lib_common.network.model.NetworkMetrics;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.Call;
import okhttp3.EventListener;
import okhttp3.Handshake;
import okhttp3.Protocol;
import okhttp3.Response;

/**
 * 采集单次 OkHttp 调用各阶段耗时与字节数：
 * 既写入请求 tag 上的 {@link Holder}（填充 {@code NetworkResponse.metrics()}），
 * 也投递至可选的 {@link NetworkMetricsListener}。
 */
public final class MetricsEventListener extends EventListener {

    /** 挂载在 OkHttp Request tag 上，用于回传单次调用的性能指标快照。 */
    public static final class Holder {
        private final AtomicReference<NetworkMetrics> ref = new AtomicReference<>();

        public void set(@NonNull NetworkMetrics metrics) {
            ref.set(metrics);
        }

        @Nullable
        public NetworkMetrics get() {
            return ref.get();
        }
    }

    @Nullable
    private final NetworkMetricsListener listener;

    private long callStartNs;
    private long dnsStartNs;
    private long dnsEndNs;
    private long connectStartNs;
    private long connectEndNs;
    private long tlsStartNs;
    private long tlsEndNs;
    private long reqStartNs;
    private long reqEndNs;
    private long resStartNs;
    private long resEndNs;
    private long reqBytes;
    private long resBytes;
    private int statusCode;
    @Nullable
    private String protocol;
    private boolean fromCache;

    public MetricsEventListener(@Nullable NetworkMetricsListener listener) {
        this.listener = listener;
    }

    public static Factory factory(@Nullable NetworkMetricsListener listener) {
        return call -> new MetricsEventListener(listener);
    }

    @Override
    public void callStart(@NonNull Call call) {
        callStartNs = System.nanoTime();
    }

    @Override
    public void dnsStart(@NonNull Call call, @NonNull String domainName) {
        dnsStartNs = System.nanoTime();
    }

    @Override
    public void dnsEnd(@NonNull Call call, @NonNull String domainName, @NonNull List<InetAddress> inetAddressList) {
        dnsEndNs = System.nanoTime();
    }

    @Override
    public void connectStart(@NonNull Call call, @NonNull InetSocketAddress inetSocketAddress, @NonNull Proxy proxy) {
        connectStartNs = System.nanoTime();
    }

    @Override
    public void secureConnectStart(@NonNull Call call) {
        tlsStartNs = System.nanoTime();
    }

    @Override
    public void secureConnectEnd(@NonNull Call call, @Nullable Handshake handshake) {
        tlsEndNs = System.nanoTime();
    }

    @Override
    public void connectEnd(
            @NonNull Call call,
            @NonNull InetSocketAddress inetSocketAddress,
            @NonNull Proxy proxy,
            @Nullable Protocol protocol) {
        connectEndNs = System.nanoTime();
    }

    @Override
    public void requestHeadersStart(@NonNull Call call) {
        reqStartNs = System.nanoTime();
    }

    @Override
    public void requestHeadersEnd(@NonNull Call call, @NonNull okhttp3.Request request) {
        reqEndNs = System.nanoTime();
    }

    @Override
    public void requestBodyEnd(@NonNull Call call, long byteCount) {
        reqBytes = byteCount;
        reqEndNs = System.nanoTime();
    }

    @Override
    public void responseHeadersStart(@NonNull Call call) {
        resStartNs = System.nanoTime();
    }

    @Override
    public void responseHeadersEnd(@NonNull Call call, @NonNull Response response) {
        statusCode = response.code();
        protocol = response.protocol().toString();
        fromCache = response.cacheResponse() != null && response.networkResponse() == null;
        resEndNs = System.nanoTime();
        snapshot(call, resEndNs);
    }

    @Override
    public void responseBodyEnd(@NonNull Call call, long byteCount) {
        resBytes = byteCount;
        resEndNs = System.nanoTime();
        snapshot(call, resEndNs);
    }

    @Override
    public void callEnd(@NonNull Call call) {
        NetworkMetrics metrics = snapshot(call, System.nanoTime());
        notifyListener(metrics);
    }

    @Override
    public void callFailed(@NonNull Call call, @NonNull IOException ioe) {
        NetworkMetrics metrics = snapshot(call, System.nanoTime());
        notifyListener(metrics);
    }

    @NonNull
    private NetworkMetrics snapshot(@NonNull Call call, long endNs) {
        NetworkMetrics metrics = new NetworkMetrics(
                call.request().url().toString(),
                call.request().method(),
                statusCode,
                protocol,
                diffMs(dnsStartNs, dnsEndNs),
                diffMs(connectStartNs, connectEndNs),
                diffMs(tlsStartNs, tlsEndNs),
                diffMs(reqStartNs, reqEndNs),
                diffMs(resStartNs, resEndNs),
                diffMs(callStartNs, endNs),
                reqBytes,
                resBytes,
                fromCache);
        Holder holder = call.request().tag(Holder.class);
        if (holder != null) {
            holder.set(metrics);
        }
        return metrics;
    }

    private void notifyListener(@NonNull NetworkMetrics metrics) {
        if (listener == null) {
            return;
        }
        try {
            listener.onCallMetrics(metrics);
        } catch (RuntimeException ignored) {
            // Metrics callbacks must never break call completion.
        }
    }

    private static long diffMs(long startNs, long endNs) {
        if (startNs <= 0L || endNs <= startNs) {
            return 0L;
        }
        return TimeUnit.NANOSECONDS.toMillis(endNs - startNs);
    }
}
