package com.yovo.lib_ai.provider.lib_common.network;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_ai.error.YoAiTransportException;
import com.yovo.lib_ai.internal.common.diagnostics.YoAiDiagnosticsBus;
import com.yovo.lib_ai.internal.common.diagnostics.YoAiLogger;
import com.yovo.lib_common.network.YoNetwork;
import com.yovo.lib_common.network.api.NetworkClient;
import com.yovo.lib_common.network.api.NetworkRetryListener;
import com.yovo.lib_common.network.api.NetworkSseListener;
import com.yovo.lib_common.network.api.NetworkWebSocket;
import com.yovo.lib_common.network.api.NetworkWebSocketListener;
import com.yovo.lib_common.network.model.HttpMethod;
import com.yovo.lib_common.network.model.MultipartBodySpec;
import com.yovo.lib_common.network.model.NetworkBody;
import com.yovo.lib_common.network.model.NetworkCancelToken;
import com.yovo.lib_common.network.model.NetworkClientConfig;
import com.yovo.lib_common.network.model.NetworkErrorKind;
import com.yovo.lib_common.network.model.NetworkException;
import com.yovo.lib_common.network.model.NetworkHeaders;
import com.yovo.lib_common.network.model.NetworkRequest;
import com.yovo.lib_common.network.model.NetworkResponse;
import com.yovo.lib_common.network.model.NetworkRetryPolicy;
import com.yovo.lib_common.network.model.NetworkSseEvent;
import com.yovo.lib_common.network.model.NetworkWebSocketRequest;

import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * lib_ai 中唯一引用 {@code com.yovo.lib_common.network.*} 的实现类。
 */
public final class LibCommonNetworkProvider implements AiNetworkPort {

    private static final String TAG = "LibCommonNetwork";
    private static final int MAX_ERROR_BODY_BYTES = 8192;
    private static final long REALTIME_CONNECT_TIMEOUT_MS = 25_000L;
    private static final long REALTIME_WRITE_TIMEOUT_MS = 15_000L;
    private static final long REALTIME_PING_INTERVAL_MS = 45_000L;

    private static volatile LibCommonNetworkProvider sharedRealtime;

    private final NetworkClient client;
    private final NetworkClientConfig config;

    private LibCommonNetworkProvider(@NonNull NetworkClient client, @NonNull NetworkClientConfig config) {
        this.client = client;
        this.config = config;
    }

    @NonNull
    public static AiNetworkPort create(
            long connectTimeoutMillis,
            long readTimeoutMillis,
            long writeTimeoutMillis,
            int maxRetries,
            long initialRetryDelayMillis,
            long maxRetryDelayMillis,
            boolean retryOnTimeout) {
        return create(
                connectTimeoutMillis,
                readTimeoutMillis,
                writeTimeoutMillis,
                maxRetries,
                initialRetryDelayMillis,
                maxRetryDelayMillis,
                retryOnTimeout,
                null);
    }

    @NonNull
    public static AiNetworkPort create(
            long connectTimeoutMillis,
            long readTimeoutMillis,
            long writeTimeoutMillis,
            int maxRetries,
            long initialRetryDelayMillis,
            long maxRetryDelayMillis,
            boolean retryOnTimeout,
            @Nullable AiNetworkPort.Sleeper sleeper) {
        NetworkClientConfig config = buildConfig(
                null,
                connectTimeoutMillis,
                readTimeoutMillis,
                writeTimeoutMillis,
                0L,
                maxRetries,
                initialRetryDelayMillis,
                maxRetryDelayMillis,
                retryOnTimeout,
                sleeper);
        return new LibCommonNetworkProvider(YoNetwork.newClient(config), config);
    }

    @NonNull
    public static AiNetworkPort sharedRealtimePort() {
        LibCommonNetworkProvider current = sharedRealtime;
        if (current != null) {
            return current;
        }
        synchronized (LibCommonNetworkProvider.class) {
            if (sharedRealtime == null) {
                NetworkClientConfig config = buildConfig(
                        null,
                        REALTIME_CONNECT_TIMEOUT_MS,
                        0L,
                        REALTIME_WRITE_TIMEOUT_MS,
                        REALTIME_PING_INTERVAL_MS,
                        0,
                        0L,
                        0L,
                        false,
                        null);
                sharedRealtime = new LibCommonNetworkProvider(YoNetwork.newClient(config), config);
            }
            return sharedRealtime;
        }
    }

    @NonNull
    private static NetworkClientConfig buildConfig(
            @Nullable NetworkClientConfig base,
            long connectTimeoutMillis,
            long readTimeoutMillis,
            long writeTimeoutMillis,
            long pingIntervalMillis,
            int maxRetries,
            long initialRetryDelayMillis,
            long maxRetryDelayMillis,
            boolean retryOnTimeout,
            @Nullable AiNetworkPort.Sleeper sleeper) {
        NetworkRetryPolicy retryPolicy = NetworkRetryPolicy.builder()
                .maxRetries(Math.max(0, maxRetries))
                .initialDelayMillis(Math.max(0L, initialRetryDelayMillis))
                .maxDelayMillis(Math.max(0L, maxRetryDelayMillis))
                .retryOnTimeout(retryOnTimeout)
                .build();
        NetworkRetryListener retryListener = (req, attempt, max, delay, status, cause) -> {
            if (status > 0) {
                YoAiLogger.w(TAG, "HTTP " + status + " retry " + attempt + "/" + max
                        + " after " + delay + "ms: " + req.url());
            } else {
                String msg = cause == null ? "IO error" : cause.getClass().getSimpleName() + ": " + cause.getMessage();
                YoAiLogger.w(TAG, "Retry " + attempt + "/" + max + " (" + msg + ") after "
                        + delay + "ms: " + req.url());
            }
        };
        NetworkClientConfig.Builder builder = base != null ? base.toBuilder() : NetworkClientConfig.builder();
        builder.connectTimeoutMillis(connectTimeoutMillis)
                .readTimeoutMillis(readTimeoutMillis)
                .writeTimeoutMillis(writeTimeoutMillis)
                .callTimeoutMillis(0L)
                .pingIntervalMillis(pingIntervalMillis)
                .retryOnConnectionFailure(false)
                .retryPolicy(retryPolicy)
                .retryListener(retryListener);
        if (sleeper != null) {
            builder.sleeper(sleeper::sleep);
        }
        return builder.build();
    }

    @NonNull
    @Override
    public AiHttpResponse execute(@NonNull AiHttpRequest request) {
        NetworkRequest netRequest = toNetworkRequest(request, false);
        try (NetworkResponse response = client.execute(netRequest)) {
            if (!response.isSuccessful()) {
                YoAiLogger.w(TAG, "HTTP " + response.statusCode() + " " + response.url());
            }
            return new AiHttpResponse(
                    response.statusCode(),
                    response.requestId(),
                    response.contentType(),
                    response.retryAfterMillis(),
                    response.bodyBytes(),
                    response.headers().toSingleValueMap());
        } catch (NetworkException exception) {
            YoAiTransportException translated = translate(exception, request.cancellation());
            if (!translated.cancelled()) {
                YoAiLogger.w(TAG, "Request failed (" + exception.kind() + ": "
                        + exception.getMessage() + "): " + request.url());
                YoAiDiagnosticsBus.get().recordFailure(translated);
            }
            throw translated;
        }
    }

    @NonNull
    @Override
    public AiHttpResponse streamSse(@NonNull AiHttpRequest request, @NonNull Consumer<AiSseEvent> consumer) {
        NetworkRequest netRequest = toNetworkRequest(request, true);
        AtomicInteger statusCode = new AtomicInteger(200);
        AtomicReference<NetworkHeaders> openHeaders = new AtomicReference<>(NetworkHeaders.empty());
        AtomicReference<NetworkException> failure = new AtomicReference<>();

        client.executeSse(netRequest, new NetworkSseListener() {
            @Override
            public void onOpen(int code, @NonNull NetworkHeaders headers) {
                statusCode.set(code);
                openHeaders.set(headers);
            }

            @Override
            public void onEvent(@NonNull NetworkSseEvent event) {
                consumer.accept(new AiSseEvent(event.event(), event.data()));
            }

            @Override
            public void onFailure(@NonNull NetworkException error) {
                failure.set(error);
            }
        });

        NetworkException error = failure.get();
        if (error != null) {
            if (error.kind() == NetworkErrorKind.HTTP) {
                YoAiLogger.w(TAG, "HTTP " + error.statusCode() + " " + request.url());
                byte[] errBytes = error.responseBody() == null
                        ? new byte[0]
                        : error.responseBody().getBytes(java.nio.charset.StandardCharsets.UTF_8);
                return new AiHttpResponse(
                        error.statusCode(),
                        error.requestId(),
                        null,
                        error.retryAfterMillis(),
                        errBytes,
                        Collections.emptyMap());
            }
            YoAiTransportException translated = translate(error, request.cancellation());
            if (!translated.cancelled()) {
                YoAiDiagnosticsBus.get().recordFailure(translated);
            }
            throw translated;
        }

        NetworkHeaders headers = openHeaders.get();
        return new AiHttpResponse(
                statusCode.get(),
                headers.requestId(),
                headers.first("Content-Type"),
                headers.retryAfterMillis(),
                null,
                headers.toSingleValueMap());
    }

    @NonNull
    @Override
    public AiWebSocket openWebSocket(
            @NonNull String url,
            @NonNull Map<String, String> headers,
            @NonNull AiWebSocketListener listener) {
        NetworkWebSocketRequest request = NetworkWebSocketRequest.builder(url).headers(headers).build();
        final AiWebSocket[] holder = new AiWebSocket[1];
        NetworkWebSocket socket = client.openWebSocket(request, adaptWebSocketListener(listener, holder));
        if (holder[0] == null) {
            holder[0] = wrapSocket(socket);
        }
        return holder[0];
    }

    @NonNull
    @Override
    public AiWebSocket connectWebSocket(
            @NonNull String url,
            @NonNull Map<String, String> headers,
            @NonNull AiWebSocketListener listener,
            long connectTimeoutMillis) {
        NetworkWebSocketRequest request = NetworkWebSocketRequest.builder(url).headers(headers).build();
        final AiWebSocket[] holder = new AiWebSocket[1];
        try {
            NetworkWebSocket socket = client.connectWebSocket(
                    request,
                    adaptWebSocketListener(listener, holder),
                    connectTimeoutMillis);
            if (holder[0] == null) {
                holder[0] = wrapSocket(socket);
            }
            return holder[0];
        } catch (NetworkException exception) {
            throw translate(exception, null);
        }
    }

    @NonNull
    @Override
    public AiNetworkPort derive(
            long connectTimeoutMillis,
            long readTimeoutMillis,
            long writeTimeoutMillis,
            int maxRetries,
            long initialRetryDelayMillis,
            long maxRetryDelayMillis,
            boolean retryOnTimeout) {
        NetworkClientConfig derivedConfig = buildConfig(
                config,
                connectTimeoutMillis,
                readTimeoutMillis,
                writeTimeoutMillis,
                config.pingIntervalMillis(),
                maxRetries,
                initialRetryDelayMillis,
                maxRetryDelayMillis,
                retryOnTimeout,
                null);
        return new LibCommonNetworkProvider(client.derive(derivedConfig), derivedConfig);
    }

    @Override
    public void close() {
        client.close();
    }

    @NonNull
    private static NetworkWebSocketListener adaptWebSocketListener(
            @NonNull AiWebSocketListener listener,
            @NonNull AiWebSocket[] holder) {
        return new NetworkWebSocketListener() {
            private AiWebSocket wrap(NetworkWebSocket ws) {
                if (holder[0] == null) {
                    holder[0] = wrapSocket(ws);
                }
                return holder[0];
            }

            @Override
            public void onOpen(@NonNull NetworkWebSocket webSocket, int statusCode, @NonNull NetworkHeaders headers) {
                listener.onOpen(wrap(webSocket));
            }

            @Override
            public void onTextMessage(@NonNull NetworkWebSocket webSocket, @NonNull String text) {
                listener.onTextMessage(wrap(webSocket), text);
            }

            @Override
            public void onBinaryMessage(@NonNull NetworkWebSocket webSocket, @NonNull byte[] bytes) {
                listener.onBinaryMessage(wrap(webSocket), bytes);
            }

            @Override
            public void onClosing(@NonNull NetworkWebSocket webSocket, int code, @NonNull String reason) {
                listener.onClosing(wrap(webSocket), code, reason);
            }

            @Override
            public void onClosed(@NonNull NetworkWebSocket webSocket, int code, @NonNull String reason) {
                listener.onClosed(wrap(webSocket), code, reason);
            }

            @Override
            public void onFailure(@NonNull NetworkWebSocket webSocket, @NonNull NetworkException error) {
                Throwable cause = error.getCause() != null ? error.getCause() : error;
                long retryAfterMs = error.retryAfterMillis() != null ? error.retryAfterMillis() : -1L;
                listener.onFailure(wrap(webSocket), error.statusCode(), retryAfterMs, cause);
            }
        };
    }

    @NonNull
    private static AiWebSocket wrapSocket(@NonNull NetworkWebSocket socket) {
        return new AiWebSocket() {
            @Override
            public boolean sendText(@NonNull String text) {
                return socket.sendText(text);
            }

            @Override
            public boolean close(int code, @Nullable String reason) {
                return socket.close(code, reason);
            }

            @Override
            public void cancel() {
                socket.cancel();
            }

            @Override
            public long queueSize() {
                return socket.queueSize();
            }

            @Override
            public void close() {
                socket.close(1000, "bye");
            }
        };
    }

    @NonNull
    private static NetworkRequest toNetworkRequest(@NonNull AiHttpRequest request, boolean sse) {
        NetworkCancelToken netToken = new NetworkCancelToken();
        AiCancellation cancellation = request.cancellation();
        if (cancellation != null) {
            cancellation.onCancel(netToken::cancel);
            if (cancellation.isCancelled()) {
                netToken.cancel();
            }
        }
        NetworkBody body = null;
        if (!request.multipartParts().isEmpty()) {
            MultipartBodySpec.Builder mp = MultipartBodySpec.builder();
            for (AiMultipartPart part : request.multipartParts()) {
                if (part.kind() == AiMultipartPart.Kind.TEXT) {
                    mp.addFormField(part.name(), part.textValue() == null ? "" : part.textValue());
                } else {
                    mp.addBytesPart(
                            part.name(),
                            part.filename() == null ? "file" : part.filename(),
                            part.bytesValue() == null ? new byte[0] : part.bytesValue(),
                            part.contentType());
                }
            }
            body = NetworkBody.multipart(mp.build());
        } else if (request.rawBody() != null) {
            body = NetworkBody.bytes(request.rawBody(), request.contentType());
        } else if (request.jsonBody() != null) {
            body = NetworkBody.json(request.jsonBody());
        }
        return NetworkRequest.builder(HttpMethod.fromName(request.method()), request.url())
                .headers(request.headers())
                .body(body)
                .idempotencyKey(request.idempotencyKey())
                .callTimeoutMillis(request.timeoutMillis())
                .streamResponse(sse)
                .maxErrorBodyBytes(MAX_ERROR_BODY_BYTES)
                .cancelToken(netToken)
                .build();
    }

    @NonNull
    static YoAiTransportException translate(
            @NonNull NetworkException exception,
            @Nullable AiCancellation cancellation) {
        if (exception.isCancelled() || (cancellation != null && cancellation.isCancelled())) {
            return YoAiTransportException.cancelled(exception);
        }
        if (exception.isTimeout()) {
            Throwable cause = exception.getCause();
            if (!hasInterruptedIoCause(cause)) {
                cause = new SocketTimeoutException(exception.getMessage());
            }
            return new YoAiTransportException(
                    exception.getMessage() == null ? "Request timed out" : exception.getMessage(),
                    cause);
        }
        Throwable cause = exception.getCause() != null ? exception.getCause() : exception;
        return new YoAiTransportException(
                exception.getMessage() == null ? "Request failed" : exception.getMessage(),
                cause);
    }

    private static boolean hasInterruptedIoCause(@Nullable Throwable throwable) {
        Throwable current = throwable;
        for (int depth = 0; current != null && depth < 8; depth++) {
            if (current instanceof InterruptedIOException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }
}
