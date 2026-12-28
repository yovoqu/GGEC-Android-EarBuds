package com.yovo.lib_common.network.internal.core;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_common.network.api.NetworkAuthenticator;
import com.yovo.lib_common.network.api.NetworkCall;
import com.yovo.lib_common.network.api.NetworkCallback;
import com.yovo.lib_common.network.api.NetworkClient;
import com.yovo.lib_common.network.api.NetworkDecoder;
import com.yovo.lib_common.network.api.NetworkDns;
import com.yovo.lib_common.network.api.NetworkSseListener;
import com.yovo.lib_common.network.api.NetworkTypedCallback;
import com.yovo.lib_common.network.api.NetworkWebSocket;
import com.yovo.lib_common.network.api.NetworkWebSocketListener;
import com.yovo.lib_common.network.internal.body.OkHttpBodyConverter;
import com.yovo.lib_common.network.internal.body.ProgressResponseBody;
import com.yovo.lib_common.network.internal.cache.CacheStrategyExecutor;
import com.yovo.lib_common.network.internal.cookie.OkHttpCookieJarAdapter;
import com.yovo.lib_common.network.internal.interceptor.HeaderRedactor;
import com.yovo.lib_common.network.internal.interceptor.LoggingInterceptor;
import com.yovo.lib_common.network.internal.interceptor.MetricsEventListener;
import com.yovo.lib_common.network.internal.interceptor.NetworkInterceptorChain;
import com.yovo.lib_common.network.internal.retry.RetryExecutor;
import com.yovo.lib_common.network.internal.sse.OkHttpSseExecutor;
import com.yovo.lib_common.network.internal.ssl.SslConfigurator;
import com.yovo.lib_common.network.internal.util.ErrorClassifier;
import com.yovo.lib_common.network.internal.util.UrlBuilder;
import com.yovo.lib_common.network.internal.websocket.BlockingWebSocketConnector;
import com.yovo.lib_common.network.internal.websocket.OkHttpNetworkWebSocket;
import com.yovo.lib_common.network.model.HttpMethod;
import com.yovo.lib_common.network.model.NetworkCacheMode;
import com.yovo.lib_common.network.model.NetworkCancelToken;
import com.yovo.lib_common.network.model.NetworkClientConfig;
import com.yovo.lib_common.network.model.NetworkErrorKind;
import com.yovo.lib_common.network.model.NetworkException;
import com.yovo.lib_common.network.model.NetworkHeaders;
import com.yovo.lib_common.network.model.NetworkProxyConfig;
import com.yovo.lib_common.network.model.NetworkRequest;
import com.yovo.lib_common.network.model.NetworkResponse;
import com.yovo.lib_common.network.model.NetworkRetryPolicy;
import com.yovo.lib_common.network.model.NetworkSseEvent;
import com.yovo.lib_common.network.model.NetworkWebSocketRequest;

import java.io.Closeable;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.Cache;
import okhttp3.CacheControl;
import okhttp3.Call;
import okhttp3.ConnectionPool;
import okhttp3.Credentials;
import okhttp3.Dispatcher;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * {@link NetworkClient} 的 OkHttp 核心实现。
 * 派生客户端通过 {@code ownsPool = false} 共享底层连接池、Dispatcher 与异步线程池，
 * 避免关闭子客户端时误伤父客户端资源。
 */
public final class OkHttpNetworkClient implements NetworkClient {

    private static final int MAX_AUTH_ATTEMPTS = 3;
    private static final int DOWNLOAD_BUFFER_SIZE = 16 * 1024;

    private final NetworkClientConfig config;
    private final OkHttpClient okHttpClient;
    private final DomainRouter domainRouter;
    private final CallTagRegistry tagRegistry;
    private final RetryExecutor retryExecutor;
    private final CacheStrategyExecutor cacheExecutor;
    private final OkHttpSseExecutor sseExecutor;
    private final ExecutorService asyncExecutor;
    private final ScheduledExecutorService reconnectScheduler;
    private final boolean ownsPool;
    private final AtomicBoolean closed = new AtomicBoolean();

    public OkHttpNetworkClient(@NonNull NetworkClientConfig config) {
        this(
                config,
                buildOkHttpClient(config, null),
                new DomainRouter(config.baseUrl(), config.domains()),
                new CallTagRegistry(),
                Executors.newCachedThreadPool(runnable -> {
                    Thread thread = new Thread(runnable, "yo-network-async");
                    thread.setDaemon(true);
                    return thread;
                }),
                Executors.newSingleThreadScheduledExecutor(runnable -> {
                    Thread thread = new Thread(runnable, "yo-network-ws-reconnect");
                    thread.setDaemon(true);
                    return thread;
                }),
                true);
    }

    private OkHttpNetworkClient(
            @NonNull NetworkClientConfig config,
            @NonNull OkHttpClient okHttpClient,
            @NonNull DomainRouter domainRouter,
            @NonNull CallTagRegistry tagRegistry,
            @NonNull ExecutorService asyncExecutor,
            @NonNull ScheduledExecutorService reconnectScheduler,
            boolean ownsPool) {
        this.config = config;
        this.okHttpClient = okHttpClient;
        this.domainRouter = domainRouter;
        this.tagRegistry = tagRegistry;
        this.retryExecutor = new RetryExecutor(config.sleeper(), config.retryListener());
        this.cacheExecutor = new CacheStrategyExecutor(config.cacheStore());
        this.sseExecutor = new OkHttpSseExecutor(okHttpClient, retryExecutor);
        this.asyncExecutor = asyncExecutor;
        this.reconnectScheduler = reconnectScheduler;
        this.ownsPool = ownsPool;
    }

    @NonNull
    private static OkHttpClient buildOkHttpClient(
            @NonNull NetworkClientConfig config,
            @Nullable OkHttpClient parent) {
        OkHttpClient.Builder builder = parent != null ? parent.newBuilder() : new OkHttpClient.Builder();
        builder.connectTimeout(config.connectTimeoutMillis(), TimeUnit.MILLISECONDS)
                .readTimeout(config.readTimeoutMillis(), TimeUnit.MILLISECONDS)
                .writeTimeout(config.writeTimeoutMillis(), TimeUnit.MILLISECONDS)
                .callTimeout(config.callTimeoutMillis(), TimeUnit.MILLISECONDS)
                .pingInterval(config.pingIntervalMillis(), TimeUnit.MILLISECONDS)
                .followRedirects(config.followRedirects())
                .followSslRedirects(config.followSslRedirects())
                .retryOnConnectionFailure(config.retryOnConnectionFailure());

        if (parent == null) {
            Dispatcher dispatcher = new Dispatcher();
            dispatcher.setMaxRequests(config.maxRequests());
            dispatcher.setMaxRequestsPerHost(config.maxRequestsPerHost());
            builder.dispatcher(dispatcher);
            builder.connectionPool(new ConnectionPool(
                    config.maxIdleConnections(),
                    config.keepAliveDurationMillis(),
                    TimeUnit.MILLISECONDS));
        }

        builder.interceptors().clear();
        HeaderRedactor redactor = new HeaderRedactor(config.redactedHeaders());
        builder.addInterceptor(new LoggingInterceptor(config.logLevel(), config.logger(), redactor));

        if (config.cookieStore() != null) {
            builder.cookieJar(new OkHttpCookieJarAdapter(config.cookieStore()));
        }
        if (config.httpCacheDir() != null) {
            builder.cache(new Cache(config.httpCacheDir(), config.httpCacheMaxBytes()));
        }
        if (config.dns() != null) {
            NetworkDns customDns = config.dns();
            builder.dns(hostname -> {
                List<InetAddress> result = customDns.lookup(hostname);
                if (result == null || result.isEmpty()) {
                    throw new UnknownHostException("Empty DNS result for " + hostname);
                }
                return result;
            });
        }
        if (config.sslConfig() != null) {
            SslConfigurator.apply(builder, config.sslConfig());
        }
        if (config.proxyConfig() != null) {
            NetworkProxyConfig proxy = config.proxyConfig();
            builder.proxy(proxy.toJavaProxy());
            if (proxy.username() != null && proxy.password() != null) {
                builder.proxyAuthenticator((route, response) -> {
                    String credential = Credentials.basic(proxy.username(), proxy.password());
                    return response.request().newBuilder()
                            .header("Proxy-Authorization", credential)
                            .build();
                });
            }
        }
        if (config.authenticator() != null) {
            NetworkAuthenticator authenticator = config.authenticator();
            builder.authenticator((route, response) -> {
                if (authRetryCount(response) >= MAX_AUTH_ATTEMPTS) {
                    return null;
                }
                NetworkHeaders headers = NetworkHeaders.ofMultiMap(response.headers().toMultimap());
                NetworkResponse challenge = new NetworkResponse(
                        response.code(),
                        response.message(),
                        response.request().url().toString(),
                        headers,
                        null,
                        null,
                        false,
                        response.protocol().toString(),
                        null,
                        null);
                NetworkRequest updated = authenticator.authenticate(challenge);
                if (updated == null) {
                    return null;
                }
                Request.Builder retryReq = response.request().newBuilder();
                for (Map.Entry<String, List<String>> entry : updated.headers().toMultiMap().entrySet()) {
                    retryReq.removeHeader(entry.getKey());
                    for (String value : entry.getValue()) {
                        retryReq.addHeader(entry.getKey(), value);
                    }
                }
                return retryReq.build();
            });
        }
        // Always install MetricsEventListener so NetworkResponse.metrics() is populated.
        builder.eventListenerFactory(MetricsEventListener.factory(config.metricsListener()));
        return builder.build();
    }

    private static int authRetryCount(@NonNull Response response) {
        int count = 1;
        Response prior = response.priorResponse();
        while (prior != null) {
            count++;
            prior = prior.priorResponse();
        }
        return count;
    }

    @NonNull
    @Override
    public NetworkResponse execute(@NonNull NetworkRequest request) {
        Objects.requireNonNull(request, "request");
        ensureOpen();
        NetworkRequest prepared = prepareRequest(request);
        long timeoutMs = prepared.callTimeoutMillis() != null
                ? prepared.callTimeoutMillis()
                : config.callTimeoutMillis();
        NetworkInterceptorChain chain = new NetworkInterceptorChain(
                config.interceptors(),
                0,
                prepared,
                timeoutMs,
                this::executeTerminal);
        return chain.proceed(prepared);
    }

    @NonNull
    @Override
    public <T> T execute(@NonNull NetworkRequest request, @NonNull NetworkDecoder<T> decoder) {
        Objects.requireNonNull(decoder, "decoder");
        try (NetworkResponse response = execute(request)) {
            if (!response.isSuccessful()) {
                throw NetworkException.http(
                        response.statusCode(),
                        response.statusMessage(),
                        response.requestId(),
                        response.bodyString(),
                        response.retryAfterMillis(),
                        response.url());
            }
            return decodeWith(response, decoder);
        }
    }

    @NonNull
    @Override
    public NetworkCall enqueue(@NonNull NetworkRequest request, @NonNull NetworkCallback callback) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(callback, "callback");
        ensureOpen();
        OkHttpNetworkCall handle = new OkHttpNetworkCall(request.tag(), request.cancelToken());
        NetworkRequest tracked = request.toBuilder().cancelToken(handle.cancelToken()).build();
        asyncExecutor.execute(() -> {
            if (handle.isCanceled()) {
                dispatchCallback(() -> callback.onFailure(NetworkException.cancelled(tracked.url(), null)));
                return;
            }
            try {
                handle.markExecuted();
                NetworkResponse response = execute(tracked);
                if (handle.isCanceled()) {
                    response.closeQuietly();
                    dispatchCallback(() -> callback.onFailure(NetworkException.cancelled(tracked.url(), null)));
                } else {
                    dispatchCallback(() -> callback.onResponse(response));
                }
            } catch (NetworkException error) {
                dispatchCallback(() -> callback.onFailure(error));
            } catch (RuntimeException error) {
                NetworkException classified = ErrorClassifier.classify(error, tracked.url(), handle.isCanceled());
                dispatchCallback(() -> callback.onFailure(classified));
            }
        });
        return handle;
    }

    @NonNull
    @Override
    public <T> NetworkCall enqueue(
            @NonNull NetworkRequest request,
            @NonNull NetworkDecoder<T> decoder,
            @NonNull NetworkTypedCallback<T> callback) {
        Objects.requireNonNull(decoder, "decoder");
        Objects.requireNonNull(callback, "callback");
        return enqueue(request, new NetworkCallback() {
            @Override
            public void onResponse(@NonNull NetworkResponse response) {
                try (NetworkResponse managed = response) {
                    if (!managed.isSuccessful()) {
                        callback.onFailure(NetworkException.http(
                                managed.statusCode(),
                                managed.statusMessage(),
                                managed.requestId(),
                                managed.bodyString(),
                                managed.retryAfterMillis(),
                                managed.url()));
                        return;
                    }
                    T value = decodeWith(managed, decoder);
                    callback.onSuccess(value, managed);
                } catch (NetworkException error) {
                    callback.onFailure(error);
                }
            }

            @Override
            public void onFailure(@NonNull NetworkException error) {
                callback.onFailure(error);
            }
        });
    }

    @NonNull
    @Override
    public File downloadToFile(@NonNull NetworkRequest request, @NonNull File destination) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(destination, "destination");
        File parent = destination.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory()) {
            throw new NetworkException(
                    NetworkErrorKind.IO, "Cannot create directory: " + parent, null, 0, null, null, null, request.url());
        }
        NetworkRequest streamReq = request.toBuilder().streamResponse(true).build();
        try (NetworkResponse response = execute(streamReq)) {
            if (!response.isSuccessful()) {
                throw NetworkException.http(
                        response.statusCode(),
                        response.statusMessage(),
                        response.requestId(),
                        response.bodyString(),
                        response.retryAfterMillis(),
                        response.url());
            }
            InputStream in = response.bodyStream();
            if (in == null) {
                throw new NetworkException(
                        NetworkErrorKind.PROTOCOL, "Download response has no body", null,
                        response.statusCode(), response.requestId(), null, null, response.url());
            }
            File temp = new File(parent != null ? parent : destination.getAbsoluteFile().getParentFile(),
                    destination.getName() + ".part");
            try (FileOutputStream out = new FileOutputStream(temp)) {
                byte[] buffer = new byte[DOWNLOAD_BUFFER_SIZE];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    if (streamReq.cancelToken() != null && streamReq.cancelToken().isCancelled()) {
                        throw NetworkException.cancelled(response.url(), null);
                    }
                    out.write(buffer, 0, read);
                }
                out.flush();
            } catch (IOException exception) {
                temp.delete();
                throw ErrorClassifier.classify(
                        exception,
                        response.url(),
                        streamReq.cancelToken() != null && streamReq.cancelToken().isCancelled());
            } catch (RuntimeException exception) {
                temp.delete();
                throw exception;
            }
            if (destination.exists() && !destination.delete()) {
                temp.delete();
                throw new NetworkException(
                        NetworkErrorKind.IO, "Cannot replace destination file: " + destination,
                        null, 0, null, null, null, response.url());
            }
            if (!temp.renameTo(destination)) {
                temp.delete();
                throw new NetworkException(
                        NetworkErrorKind.IO, "Cannot rename temp file to: " + destination,
                        null, 0, null, null, null, response.url());
            }
            return destination;
        }
    }

    @Override
    public void executeSse(@NonNull NetworkRequest request, @NonNull NetworkSseListener listener) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(listener, "listener");
        ensureOpen();
        NetworkRequest prepared = prepareRequest(request);
        long timeoutMs = prepared.callTimeoutMillis() != null
                ? prepared.callTimeoutMillis()
                : config.callTimeoutMillis();
        NetworkInterceptorChain chain = new NetworkInterceptorChain(
                config.interceptors(),
                0,
                prepared,
                timeoutMs,
                intercepted -> {
                    String resolvedUrl = resolveUrl(intercepted);
                    Request okRequest = buildOkHttpRequest(intercepted, resolvedUrl, true, null);
                    NetworkRetryPolicy retryPolicy = intercepted.retryPolicy() != null
                            ? intercepted.retryPolicy() : config.retryPolicy();
                    NetworkCancelToken token = intercepted.cancelToken() != null
                            ? intercepted.cancelToken() : new NetworkCancelToken();
                    sseExecutor.execute(intercepted, okRequest, retryPolicy, token, listener);
                    return new NetworkResponse(
                            200, "SSE", resolvedUrl, NetworkHeaders.empty(), null, null, false, null, null, null);
                });
        try {
            chain.proceed(prepared);
        } catch (NetworkException exception) {
            listener.onFailure(exception);
        }
    }

    @NonNull
    @Override
    public NetworkCall streamSse(@NonNull NetworkRequest request, @NonNull NetworkSseListener listener) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(listener, "listener");
        ensureOpen();
        OkHttpNetworkCall handle = new OkHttpNetworkCall(request.tag(), request.cancelToken());
        NetworkRequest tracked = request.toBuilder().cancelToken(handle.cancelToken()).build();
        NetworkSseListener dispatched = new NetworkSseListener() {
            @Override
            public void onOpen(int statusCode, @NonNull NetworkHeaders headers) {
                dispatchCallback(() -> listener.onOpen(statusCode, headers));
            }

            @Override
            public void onEvent(@NonNull NetworkSseEvent event) {
                dispatchCallback(() -> listener.onEvent(event));
            }

            @Override
            public void onFailure(@NonNull NetworkException error) {
                dispatchCallback(() -> listener.onFailure(error));
            }

            @Override
            public void onClosed() {
                dispatchCallback(listener::onClosed);
            }
        };
        asyncExecutor.execute(() -> {
            handle.markExecuted();
            executeSse(tracked, dispatched);
        });
        return handle;
    }

    @NonNull
    @Override
    public NetworkWebSocket openWebSocket(
            @NonNull NetworkWebSocketRequest request,
            @NonNull NetworkWebSocketListener listener) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(listener, "listener");
        ensureOpen();
        String url = UrlBuilder.normalizeWebSocketUrl(domainRouter.resolve(request.url(), request.domainName()));
        OkHttpClient wsClient = clientForWebSocket(request);
        Request okRequest = buildWebSocketRequest(request, url);
        AtomicReference<NetworkWebSocket> ref = new AtomicReference<>();
        OkHttpNetworkWebSocket socket = OkHttpNetworkWebSocket.open(
                wsClient,
                okRequest,
                listener,
                config.webSocketReconnectPolicy(),
                reconnectScheduler,
                () -> {
                    NetworkWebSocket current = ref.get();
                    if (current != null) {
                        tagRegistry.unregisterWebSocket(current, request.tag());
                    }
                });
        ref.set(socket);
        tagRegistry.registerWebSocket(socket, request.tag());
        return socket;
    }

    @NonNull
    @Override
    public NetworkWebSocket connectWebSocket(
            @NonNull NetworkWebSocketRequest request,
            @NonNull NetworkWebSocketListener listener,
            long connectTimeoutMillis) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(listener, "listener");
        ensureOpen();
        if (connectTimeoutMillis <= 0L) {
            throw new IllegalArgumentException("connectTimeoutMillis must be > 0");
        }
        String url = UrlBuilder.normalizeWebSocketUrl(domainRouter.resolve(request.url(), request.domainName()));
        OkHttpClient wsClient = clientForWebSocket(request);
        Request okRequest = buildWebSocketRequest(request, url);
        AtomicReference<NetworkWebSocket> ref = new AtomicReference<>();
        NetworkWebSocket socket = BlockingWebSocketConnector.connect(
                wsClient,
                okRequest,
                listener,
                connectTimeoutMillis,
                () -> {
                    NetworkWebSocket current = ref.get();
                    if (current != null) {
                        tagRegistry.unregisterWebSocket(current, request.tag());
                    }
                });
        ref.set(socket);
        tagRegistry.registerWebSocket(socket, request.tag());
        return socket;
    }

    @NonNull
    @Override
    public NetworkClient derive(@NonNull NetworkClientConfig overrides) {
        Objects.requireNonNull(overrides, "overrides");
        ensureOpen();
        OkHttpClient derivedOkHttp = buildOkHttpClient(overrides, okHttpClient);
        DomainRouter derivedRouter = new DomainRouter(
                overrides.baseUrl() != null ? overrides.baseUrl() : domainRouter.defaultBaseUrl(),
                overrides.domains().isEmpty() ? domainRouter.snapshot() : overrides.domains());
        return new OkHttpNetworkClient(
                overrides, derivedOkHttp, derivedRouter, tagRegistry, asyncExecutor, reconnectScheduler, false);
    }

    @Override
    public void putDomain(@NonNull String domainName, @NonNull String baseUrl) {
        domainRouter.putDomain(domainName, baseUrl);
    }

    @Override
    public void removeDomain(@NonNull String domainName) {
        domainRouter.removeDomain(domainName);
    }

    @Override
    public void cancelByTag(@NonNull Object tag) {
        tagRegistry.cancelByTag(tag);
    }

    @Override
    public void cancelAll() {
        tagRegistry.cancelAll();
    }

    @Override
    public int activeCallCount() {
        return tagRegistry.activeCount();
    }

    @Override
    public boolean isClosed() {
        return closed.get();
    }

    @NonNull
    @Override
    public NetworkClientConfig config() {
        return config;
    }

    @Override
    public void clearCache() {
        if (config.cacheStore() != null) {
            config.cacheStore().clear();
        }
        Cache httpCache = okHttpClient.cache();
        if (httpCache != null) {
            try {
                httpCache.evictAll();
            } catch (IOException ignored) {
                // Best-effort cache eviction.
            }
        }
    }

    @Override
    public void clearCookies() {
        if (config.cookieStore() != null) {
            config.cookieStore().clearAll();
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        if (ownsPool) {
            tagRegistry.cancelAll();
            reconnectScheduler.shutdownNow();
            asyncExecutor.shutdownNow();
            okHttpClient.dispatcher().cancelAll();
            okHttpClient.dispatcher().executorService().shutdown();
            okHttpClient.connectionPool().evictAll();
        }
    }

    @NonNull
    private NetworkRequest prepareRequest(@NonNull NetworkRequest request) {
        NetworkRequest.Builder builder = request.toBuilder();
        // Resolve baseUrl / domainName BEFORE interceptors see the request.
        String resolvedBase = domainRouter.resolve(request.url(), request.domainName());
        builder.url(resolvedBase).domainName(null);

        // Merge default query params without overwriting per-request params.
        if (!config.defaultQueryParams().isEmpty()) {
            Map<String, String> merged = new LinkedHashMap<>(config.defaultQueryParams());
            merged.putAll(request.queryParams());
            builder.queryParams(merged);
        }

        // Merge default headers without overwriting per-request headers.
        if (!config.defaultHeaders().isEmpty()) {
            NetworkHeaders.Builder headerBuilder = config.defaultHeaders().toBuilder();
            headerBuilder.putAll(request.headers());
            builder.headers(headerBuilder.build());
        }

        if (request.idempotencyKey() != null && !request.headers().contains("Idempotency-Key")) {
            builder.header("Idempotency-Key", request.idempotencyKey());
        }
        return builder.build();
    }

    @NonNull
    private NetworkResponse executeTerminal(@NonNull NetworkRequest request) {
        String resolvedUrl = resolveUrl(request);
        return cacheExecutor.execute(request, resolvedUrl, () -> performHttp(request, resolvedUrl));
    }

    @NonNull
    private NetworkResponse performHttp(@NonNull NetworkRequest request, @NonNull String resolvedUrl) {
        OkHttpClient effectiveClient = clientForRequest(request);
        MetricsEventListener.Holder metricsHolder = new MetricsEventListener.Holder();
        Request okRequest = buildOkHttpRequest(request, resolvedUrl, false, metricsHolder);
        NetworkRetryPolicy retryPolicy = request.retryPolicy() != null ? request.retryPolicy() : config.retryPolicy();
        NetworkCancelToken token = request.cancelToken() != null ? request.cancelToken() : new NetworkCancelToken();

        AtomicReference<Call> lastCallRef = new AtomicReference<>();
        boolean unregisterOnClose = false;
        try {
            Response response = retryExecutor.execute(request, resolvedUrl, retryPolicy, token, () -> {
                Call call = effectiveClient.newCall(okRequest);
                if (request.callTimeoutMillis() != null) {
                    call.timeout().timeout(request.callTimeoutMillis(), TimeUnit.MILLISECONDS);
                }
                Call prev = lastCallRef.getAndSet(call);
                if (prev != null) {
                    tagRegistry.unregister(prev, request.tag());
                }
                tagRegistry.register(call, request.tag());
                token.onCancel(call::cancel);
                return call.execute();
            });
            Call activeCall = lastCallRef.get();
            try {
                NetworkResponse netResponse = toNetworkResponse(
                        request, response, activeCall, request.tag(), metricsHolder);
                unregisterOnClose = request.streamResponse() && response.isSuccessful() && response.body() != null;
                return netResponse;
            } catch (IOException exception) {
                response.close();
                throw ErrorClassifier.classify(exception, resolvedUrl, token.isCancelled());
            }
        } finally {
            Call activeCall = lastCallRef.get();
            if (!unregisterOnClose && activeCall != null) {
                tagRegistry.unregister(activeCall, request.tag());
            }
        }
    }

    @NonNull
    private NetworkResponse toNetworkResponse(
            @NonNull NetworkRequest request,
            @NonNull Response response,
            @Nullable Call activeCall,
            @Nullable Object tag,
            @NonNull MetricsEventListener.Holder metricsHolder)
            throws IOException {
        NetworkHeaders headers = NetworkHeaders.ofMultiMap(response.headers().toMultimap());
        boolean fromCache = response.cacheResponse() != null && response.networkResponse() == null;
        String protocol = response.protocol().toString();
        String url = response.request().url().toString();
        ResponseBody body = response.body();

        if (request.streamResponse() && response.isSuccessful()) {
            if (body == null) {
                return new NetworkResponse(
                        response.code(), response.message(), url, headers, null, null,
                        fromCache, protocol, metricsHolder.get(), response);
            }
            ResponseBody effectiveBody = request.downloadProgressListener() != null
                    ? new ProgressResponseBody(body, request.downloadProgressListener(),
                            config.progressRefreshIntervalMillis())
                    : body;
            Closeable closeable = () -> {
                try {
                    response.close();
                } finally {
                    if (activeCall != null) {
                        tagRegistry.unregister(activeCall, tag);
                    }
                }
            };
            return new NetworkResponse(
                    response.code(), response.message(), url, headers, null,
                    effectiveBody.byteStream(), fromCache, protocol, metricsHolder.get(), closeable);
        }

        byte[] bodyBytes = new byte[0];
        if (body != null) {
            if (response.isSuccessful()) {
                ResponseBody effectiveBody = request.downloadProgressListener() != null
                        ? new ProgressResponseBody(body, request.downloadProgressListener(),
                                config.progressRefreshIntervalMillis())
                        : body;
                bodyBytes = effectiveBody.bytes();
            } else {
                int maxBytes = request.maxErrorBodyBytes();
                if (maxBytes > 0) {
                    bodyBytes = response.peekBody(maxBytes).bytes();
                }
            }
        }
        response.close();
        return new NetworkResponse(
                response.code(), response.message(), url, headers, bodyBytes, null,
                fromCache, protocol, metricsHolder.get(), null);
    }

    private <T> T decodeWith(@NonNull NetworkResponse response, @NonNull NetworkDecoder<T> decoder) {
        try {
            return Objects.requireNonNull(decoder.decode(response), "decoder returned null");
        } catch (NetworkException existing) {
            throw existing;
        } catch (Exception exception) {
            throw new NetworkException(
                    NetworkErrorKind.PARSE,
                    exception.getMessage() == null ? "Failed to decode response" : exception.getMessage(),
                    exception,
                    response.statusCode(),
                    response.requestId(),
                    response.bodyString(),
                    response.retryAfterMillis(),
                    response.url());
        }
    }

    private void dispatchCallback(@NonNull Runnable runnable) {
        Executor executor = config.callbackExecutor();
        if (executor != null) {
            executor.execute(runnable);
        } else {
            runnable.run();
        }
    }

    @NonNull
    private String resolveUrl(@NonNull NetworkRequest request) {
        String base = domainRouter.resolve(request.url(), request.domainName());
        return UrlBuilder.appendQueryParams(base, request.queryParams());
    }

    @NonNull
    private OkHttpClient clientForRequest(@NonNull NetworkRequest request) {
        if (request.connectTimeoutMillis() == null
                && request.readTimeoutMillis() == null
                && request.writeTimeoutMillis() == null
                && request.callTimeoutMillis() == null) {
            return okHttpClient;
        }
        OkHttpClient.Builder builder = okHttpClient.newBuilder();
        if (request.connectTimeoutMillis() != null) {
            builder.connectTimeout(request.connectTimeoutMillis(), TimeUnit.MILLISECONDS);
        }
        if (request.readTimeoutMillis() != null) {
            builder.readTimeout(request.readTimeoutMillis(), TimeUnit.MILLISECONDS);
        }
        if (request.writeTimeoutMillis() != null) {
            builder.writeTimeout(request.writeTimeoutMillis(), TimeUnit.MILLISECONDS);
        }
        if (request.callTimeoutMillis() != null) {
            builder.callTimeout(request.callTimeoutMillis(), TimeUnit.MILLISECONDS);
        }
        return builder.build();
    }

    @NonNull
    private OkHttpClient clientForWebSocket(@NonNull NetworkWebSocketRequest request) {
        if (request.pingIntervalMillis() == null && request.connectTimeoutMillis() == null) {
            return okHttpClient;
        }
        OkHttpClient.Builder builder = okHttpClient.newBuilder();
        if (request.pingIntervalMillis() != null) {
            builder.pingInterval(request.pingIntervalMillis(), TimeUnit.MILLISECONDS);
        }
        if (request.connectTimeoutMillis() != null) {
            builder.connectTimeout(request.connectTimeoutMillis(), TimeUnit.MILLISECONDS);
        }
        return builder.build();
    }

    @NonNull
    private Request buildOkHttpRequest(
            @NonNull NetworkRequest request,
            @NonNull String resolvedUrl,
            boolean sse,
            @Nullable MetricsEventListener.Holder metricsHolder) {
        Request.Builder builder = new Request.Builder().url(resolvedUrl);
        for (Map.Entry<String, List<String>> entry : request.headers().toMultiMap().entrySet()) {
            for (String value : entry.getValue()) {
                builder.addHeader(entry.getKey(), value);
            }
        }
        if (request.idempotencyKey() != null && !request.headers().contains("Idempotency-Key")) {
            builder.header("Idempotency-Key", request.idempotencyKey());
        }
        if (sse && !request.headers().contains("Accept")) {
            builder.header("Accept", "text/event-stream");
        }
        if (request.gzipRequest() && !request.headers().contains("Content-Encoding") && request.body() != null) {
            builder.header("Content-Encoding", "gzip");
        }
        if (request.cachePolicy().mode() == NetworkCacheMode.NO_CACHE && !sse) {
            builder.cacheControl(CacheControl.FORCE_NETWORK);
        }
        if (request.tag() != null) {
            builder.tag(request.tag());
        }
        if (metricsHolder != null) {
            builder.tag(MetricsEventListener.Holder.class, metricsHolder);
        }
        RequestBody body = OkHttpBodyConverter.toOkHttpBody(request, config.progressRefreshIntervalMillis());
        builder.method(request.method().name(), body);
        return builder.build();
    }

    @NonNull
    private static Request buildWebSocketRequest(
            @NonNull NetworkWebSocketRequest request,
            @NonNull String url) {
        Request.Builder builder = new Request.Builder().url(url);
        for (Map.Entry<String, List<String>> entry : request.headers().toMultiMap().entrySet()) {
            for (String value : entry.getValue()) {
                builder.addHeader(entry.getKey(), value);
            }
        }
        if (request.tag() != null) {
            builder.tag(request.tag());
        }
        return builder.build();
    }

    private void ensureOpen() {
        if (closed.get()) {
            throw new IllegalStateException("NetworkClient is closed");
        }
    }
}
