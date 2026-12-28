package com.yovo.lib_common.network.internal.websocket;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_common.network.api.NetworkWebSocket;
import com.yovo.lib_common.network.api.NetworkWebSocketListener;
import com.yovo.lib_common.network.model.NetworkErrorKind;
import com.yovo.lib_common.network.model.NetworkException;
import com.yovo.lib_common.network.model.NetworkHeaders;

import java.util.ArrayDeque;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;

/**
 * 阻塞等待握手完成的 WebSocket 连接器，握手期间暂存待发帧。
 */
public final class BlockingWebSocketConnector {

    private BlockingWebSocketConnector() {
    }

    @NonNull
    public static NetworkWebSocket connect(
            @NonNull OkHttpClient client,
            @NonNull Request request,
            @NonNull NetworkWebSocketListener listener,
            long connectTimeoutMillis,
            @Nullable Runnable onTerminated) {
        String url = request.url().toString();
        BufferedSocket handle = new BufferedSocket(onTerminated);
        CountDownLatch opened = new CountDownLatch(1);
        AtomicReference<NetworkException> failure = new AtomicReference<>();

        WebSocket created = client.newWebSocket(request, new WebSocketListener() {
            @Override
            public void onOpen(@NonNull WebSocket webSocket, @NonNull Response response) {
                handle.attach(webSocket);
                opened.countDown();
                listener.onOpen(handle, response.code(), NetworkHeaders.ofMultiMap(response.headers().toMultimap()));
            }

            @Override
            public void onMessage(@NonNull WebSocket webSocket, @NonNull String text) {
                listener.onTextMessage(handle, text);
            }

            @Override
            public void onMessage(@NonNull WebSocket webSocket, @NonNull ByteString bytes) {
                listener.onBinaryMessage(handle, bytes.toByteArray());
            }

            @Override
            public void onClosing(@NonNull WebSocket webSocket, int code, @NonNull String reason) {
                listener.onClosing(handle, code, reason);
            }

            @Override
            public void onClosed(@NonNull WebSocket webSocket, int code, @NonNull String reason) {
                handle.markClosed();
                listener.onClosed(handle, code, reason);
            }

            @Override
            public void onFailure(@NonNull WebSocket webSocket, @NonNull Throwable t, @Nullable Response response) {
                NetworkException error = OkHttpNetworkWebSocket.toNetworkException(url, t, response);
                failure.compareAndSet(null, error);
                handle.markClosed();
                opened.countDown();
                listener.onFailure(handle, error);
            }
        });

        try {
            if (!opened.await(connectTimeoutMillis, TimeUnit.MILLISECONDS)) {
                created.cancel();
                handle.markClosed();
                throw NetworkException.timeout("WebSocket connect timed out", url, null);
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            created.cancel();
            handle.markClosed();
            throw NetworkException.cancelled(url, exception);
        }

        if (!handle.isAttached()) {
            NetworkException error = failure.get();
            if (error != null) {
                throw error;
            }
            throw new NetworkException(
                    NetworkErrorKind.CONNECT, "WebSocket connect failed", null, 0, null, null, null, url);
        }
        return handle;
    }

    private static final class BufferedSocket implements NetworkWebSocket {
        private final Object lock = new Object();
        private final ArrayDeque<Object> pending = new ArrayDeque<>();
        private final AtomicReference<WebSocket> socket = new AtomicReference<>();
        private final AtomicBoolean closed = new AtomicBoolean();
        private final AtomicBoolean terminatedNotified = new AtomicBoolean();
        @Nullable
        private final Runnable onTerminated;

        BufferedSocket(@Nullable Runnable onTerminated) {
            this.onTerminated = onTerminated;
        }

        private void notifyTerminated() {
            if (onTerminated != null && terminatedNotified.compareAndSet(false, true)) {
                onTerminated.run();
            }
        }

        void attach(@NonNull WebSocket webSocket) {
            socket.set(webSocket);
            synchronized (lock) {
                Object item;
                while ((item = pending.pollFirst()) != null) {
                    if (item instanceof String text) {
                        webSocket.send(text);
                    } else if (item instanceof byte[] bytes) {
                        webSocket.send(ByteString.of(bytes));
                    }
                }
            }
        }

        boolean isAttached() {
            return socket.get() != null;
        }

        void markClosed() {
            closed.set(true);
            synchronized (lock) {
                pending.clear();
            }
            notifyTerminated();
        }

        @Override
        public boolean sendText(@NonNull String text) {
            if (closed.get()) {
                return false;
            }
            WebSocket current = socket.get();
            if (current == null) {
                synchronized (lock) {
                    current = socket.get();
                    if (current == null) {
                        if (closed.get()) {
                            return false;
                        }
                        pending.addLast(text);
                        return true;
                    }
                }
            }
            return current.send(text);
        }

        @Override
        public boolean sendBinary(@NonNull byte[] bytes) {
            if (closed.get()) {
                return false;
            }
            WebSocket current = socket.get();
            if (current == null) {
                synchronized (lock) {
                    current = socket.get();
                    if (current == null) {
                        if (closed.get()) {
                            return false;
                        }
                        pending.addLast(bytes.clone());
                        return true;
                    }
                }
            }
            return current.send(ByteString.of(bytes));
        }

        @Override
        public boolean close(int code, @Nullable String reason) {
            if (!closed.compareAndSet(false, true)) {
                return false;
            }
            WebSocket current = socket.getAndSet(null);
            synchronized (lock) {
                pending.clear();
            }
            boolean result = current != null && current.close(code, reason);
            notifyTerminated();
            return result;
        }

        @Override
        public void cancel() {
            closed.set(true);
            WebSocket current = socket.getAndSet(null);
            synchronized (lock) {
                pending.clear();
            }
            if (current != null) {
                current.cancel();
            }
            notifyTerminated();
        }

        @Override
        public long queueSize() {
            WebSocket current = socket.get();
            return current == null ? 0L : current.queueSize();
        }

        @Override
        public void close() {
            close(1000, "bye");
        }
    }
}
