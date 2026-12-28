package com.yovo.lib_common.network.internal.websocket;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_common.network.api.NetworkWebSocket;
import com.yovo.lib_common.network.api.NetworkWebSocketListener;
import com.yovo.lib_common.network.internal.util.ErrorClassifier;
import com.yovo.lib_common.network.model.NetworkErrorKind;
import com.yovo.lib_common.network.model.NetworkException;
import com.yovo.lib_common.network.model.NetworkHeaders;
import com.yovo.lib_common.network.model.NetworkWebSocketReconnectPolicy;

import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;

/**
 * OkHttp WebSocket ↔ {@link NetworkWebSocket} 适配器。
 * 支持注册表生命周期回调以及可选的指数退避自动重连。
 */
public final class OkHttpNetworkWebSocket implements NetworkWebSocket {

    private final OkHttpClient client;
    private final Request request;
    private final String url;
    private final NetworkWebSocketListener listener;
    private final NetworkWebSocketReconnectPolicy reconnectPolicy;
    @Nullable
    private final ScheduledExecutorService scheduler;
    @Nullable
    private final Runnable onTerminated;

    private final AtomicReference<WebSocket> delegateRef = new AtomicReference<>();
    private final AtomicBoolean localClosed = new AtomicBoolean();
    private final AtomicBoolean terminatedNotified = new AtomicBoolean();
    private final AtomicInteger reconnectAttempts = new AtomicInteger();
    private final AtomicReference<ScheduledFuture<?>> pendingReconnect = new AtomicReference<>();

    private OkHttpNetworkWebSocket(
            @NonNull OkHttpClient client,
            @NonNull Request request,
            @NonNull NetworkWebSocketListener listener,
            @NonNull NetworkWebSocketReconnectPolicy reconnectPolicy,
            @Nullable ScheduledExecutorService scheduler,
            @Nullable Runnable onTerminated) {
        this.client = client;
        this.request = request;
        this.url = request.url().toString();
        this.listener = listener;
        this.reconnectPolicy = reconnectPolicy;
        this.scheduler = scheduler;
        this.onTerminated = onTerminated;
    }

    @NonNull
    public static OkHttpNetworkWebSocket open(
            @NonNull OkHttpClient client,
            @NonNull Request request,
            @NonNull NetworkWebSocketListener listener,
            @NonNull NetworkWebSocketReconnectPolicy reconnectPolicy,
            @Nullable ScheduledExecutorService scheduler,
            @Nullable Runnable onTerminated) {
        OkHttpNetworkWebSocket handle = new OkHttpNetworkWebSocket(
                client, request, listener, reconnectPolicy, scheduler, onTerminated);
        handle.connectNow();
        return handle;
    }

    private void connectNow() {
        if (localClosed.get()) {
            return;
        }
        WebSocket socket = client.newWebSocket(request, new WebSocketListener() {
            @Override
            public void onOpen(@NonNull WebSocket webSocket, @NonNull Response response) {
                reconnectAttempts.set(0);
                listener.onOpen(
                        OkHttpNetworkWebSocket.this,
                        response.code(),
                        NetworkHeaders.ofMultiMap(response.headers().toMultimap()));
            }

            @Override
            public void onMessage(@NonNull WebSocket webSocket, @NonNull String text) {
                listener.onTextMessage(OkHttpNetworkWebSocket.this, text);
            }

            @Override
            public void onMessage(@NonNull WebSocket webSocket, @NonNull ByteString bytes) {
                listener.onBinaryMessage(OkHttpNetworkWebSocket.this, bytes.toByteArray());
            }

            @Override
            public void onClosing(@NonNull WebSocket webSocket, int code, @NonNull String reason) {
                listener.onClosing(OkHttpNetworkWebSocket.this, code, reason);
                // Complete peer-initiated close handshake without marking localClosed so reconnect still fires.
                webSocket.close(code, reason);
            }

            @Override
            public void onClosed(@NonNull WebSocket webSocket, int code, @NonNull String reason) {
                listener.onClosed(OkHttpNetworkWebSocket.this, code, reason);
                if (!tryScheduleReconnect()) {
                    notifyTerminated();
                }
            }

            @Override
            public void onFailure(@NonNull WebSocket webSocket, @NonNull Throwable t, @Nullable Response response) {
                NetworkException error = toNetworkException(url, t, response);
                listener.onFailure(OkHttpNetworkWebSocket.this, error);
                if (!tryScheduleReconnect()) {
                    notifyTerminated();
                }
            }
        });
        delegateRef.set(socket);
        if (localClosed.get()) {
            socket.cancel();
        }
    }

    private boolean tryScheduleReconnect() {
        if (localClosed.get() || !reconnectPolicy.isEnabled() || scheduler == null || scheduler.isShutdown()) {
            return false;
        }
        int attempt = reconnectAttempts.getAndIncrement();
        if (attempt >= reconnectPolicy.maxReconnectAttempts()) {
            return false;
        }
        long delayMs = reconnectPolicy.delayForAttempt(attempt);
        try {
            ScheduledFuture<?> future = scheduler.schedule(this::connectNow, delayMs, TimeUnit.MILLISECONDS);
            ScheduledFuture<?> prev = pendingReconnect.getAndSet(future);
            if (prev != null) {
                prev.cancel(false);
            }
            if (localClosed.get()) {
                future.cancel(false);
                return false;
            }
            return true;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private void notifyTerminated() {
        if (onTerminated != null && terminatedNotified.compareAndSet(false, true)) {
            onTerminated.run();
        }
    }

    private void cancelPendingReconnect() {
        ScheduledFuture<?> future = pendingReconnect.getAndSet(null);
        if (future != null) {
            future.cancel(false);
        }
    }

    @Override
    public boolean sendText(@NonNull String text) {
        WebSocket delegate = delegateRef.get();
        return !localClosed.get() && delegate != null && delegate.send(text);
    }

    @Override
    public boolean sendBinary(@NonNull byte[] bytes) {
        WebSocket delegate = delegateRef.get();
        return !localClosed.get() && delegate != null && delegate.send(ByteString.of(bytes));
    }

    @Override
    public boolean close(int code, @Nullable String reason) {
        localClosed.set(true);
        cancelPendingReconnect();
        WebSocket delegate = delegateRef.get();
        boolean result = delegate != null && delegate.close(code, reason);
        notifyTerminated();
        return result;
    }

    @Override
    public void cancel() {
        localClosed.set(true);
        cancelPendingReconnect();
        WebSocket delegate = delegateRef.get();
        if (delegate != null) {
            delegate.cancel();
        }
        notifyTerminated();
    }

    @Override
    public long queueSize() {
        WebSocket delegate = delegateRef.get();
        return delegate == null ? 0L : delegate.queueSize();
    }

    @Override
    public void close() {
        if (localClosed.compareAndSet(false, true)) {
            cancelPendingReconnect();
            WebSocket delegate = delegateRef.get();
            if (delegate != null) {
                delegate.close(1000, "bye");
            }
            notifyTerminated();
        }
    }

    @NonNull
    public static NetworkException toNetworkException(
            @NonNull String url,
            @NonNull Throwable throwable,
            @Nullable Response response) {
        if (response != null) {
            NetworkHeaders headers = NetworkHeaders.ofMultiMap(response.headers().toMultimap());
            String message = throwable.getMessage();
            if (message == null || message.isBlank()) {
                message = "WebSocket handshake failed (HTTP " + response.code() + ")";
            }
            return new NetworkException(
                    NetworkErrorKind.HTTP,
                    message,
                    throwable,
                    response.code(),
                    headers.requestId(),
                    null,
                    headers.retryAfterMillis(),
                    url);
        }
        return ErrorClassifier.classify(throwable, url, false);
    }
}
