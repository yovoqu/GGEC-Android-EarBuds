package com.yovo.lib_ai.provider.lib_common.network;

import androidx.annotation.NonNull;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 供 lib_ai 单元测试复用的内存假网络端口。
 */
public final class FakeAiNetworkPort implements AiNetworkPort {

    private final ArrayDeque<Object> replies = new ArrayDeque<>();
    private final ArrayDeque<Object> getReplies = new ArrayDeque<>();
    private AiHttpResponse fallbackGet;
    public final List<AiHttpRequest> requests = new ArrayList<>();
    public final List<AiHttpRequest> getRequests = new ArrayList<>();
    public boolean closed;

    public FakeAiNetworkPort reply(@NonNull AiHttpResponse response) {
        replies.add(response);
        return this;
    }

    public FakeAiNetworkPort replyGet(@NonNull AiHttpResponse response) {
        getReplies.add(response);
        return this;
    }

    public FakeAiNetworkPort fallbackGet(@NonNull AiHttpResponse response) {
        this.fallbackGet = response;
        return this;
    }

    public FakeAiNetworkPort fail(@NonNull RuntimeException error) {
        replies.add(error);
        return this;
    }

    public static AiHttpResponse json(int status, String requestId, String body) {
        return new AiHttpResponse(
                status, requestId, "application/json", null,
                body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8), null);
    }

    public static AiHttpResponse bytes(int status, String requestId, byte[] body, String contentType) {
        return new AiHttpResponse(status, requestId, contentType, null, body, null);
    }

    public AiHttpRequest onlyRequest() {
        if (requests.size() != 1) {
            throw new AssertionError("expected 1 request, got " + requests.size());
        }
        return requests.get(0);
    }

    @NonNull
    @Override
    public AiHttpResponse execute(@NonNull AiHttpRequest request) {
        if ("GET".equalsIgnoreCase(request.method()) && (!getReplies.isEmpty() || fallbackGet != null)) {
            getRequests.add(request);
            Object next = getReplies.poll();
            if (next instanceof RuntimeException err) {
                throw err;
            }
            if (next instanceof AiHttpResponse res) {
                return res;
            }
            return fallbackGet;
        }
        requests.add(request);
        Object next = replies.poll();
        if (next == null) {
            throw new AssertionError("unexpected extra request to " + request.method() + " " + request.url());
        }
        if (next instanceof RuntimeException err) {
            throw err;
        }
        return (AiHttpResponse) next;
    }

    @NonNull
    @Override
    public AiHttpResponse streamSse(@NonNull AiHttpRequest request, @NonNull Consumer<AiSseEvent> consumer) {
        throw new AssertionError("unexpected streamSse");
    }

    @NonNull
    @Override
    public AiWebSocket openWebSocket(
            @NonNull String url, @NonNull Map<String, String> headers, @NonNull AiWebSocketListener listener) {
        throw new AssertionError("unexpected openWebSocket");
    }

    @NonNull
    @Override
    public AiWebSocket connectWebSocket(
            @NonNull String url, @NonNull Map<String, String> headers, @NonNull AiWebSocketListener listener,
            long connectTimeoutMillis) {
        throw new AssertionError("unexpected connectWebSocket");
    }

    @NonNull
    @Override
    public AiNetworkPort derive(
            long connectTimeoutMillis, long readTimeoutMillis, long writeTimeoutMillis,
            int maxRetries, long initialRetryDelayMillis, long maxRetryDelayMillis, boolean retryOnTimeout) {
        return this;
    }

    @Override
    public void close() {
        closed = true;
    }
}
