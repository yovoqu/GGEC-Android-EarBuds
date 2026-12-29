package com.yovo.biz_agent.internal.kernel.mcp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.McpTransportPort;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 纯 Java 21 标准 JSON-RPC 2.0 双向路由器：
 * <ul>
 *   <li>单调递增请求 ID 生成与 {@link CompletableFuture} 精确关联；</li>
 *   <li>单请求独立超时计时器 + 调用方取消时自动发送 {@code notifications/cancelled}；</li>
 *   <li>兼容同步 JSON 响应与 SSE 异步流式推送响应；</li>
 *   <li>服务端主动通知分发（tools/resources/prompts 列表变更与 resource 更新）；</li>
 *   <li>服务端反向请求路由（{@code ping}、{@code elicitation/create}、{@code sampling/createMessage}）。</li>
 * </ul>
 */
public final class JsonRpc20Dispatcher {

    private static final String TAG = "JsonRpc20Dispatcher";

    public interface NotificationListener {
        void onNotification(@NonNull String method, @Nullable JSONObject params);
    }

    public interface ReverseRequestHandler {
        @NonNull
        CompletableFuture<JSONObject> handleReverseRequest(
                @NonNull String requestId,
                @NonNull String method,
                @Nullable JSONObject params);
    }

    private record PendingCall(
            @NonNull CompletableFuture<JSONObject> future,
            @NonNull ScheduledFuture<?> timeoutFuture) {
    }

    private final McpTransportPort transport;
    private final McpProtocolCodec codec;
    private final ScheduledExecutorService scheduler;
    private final AgentLogger logger;
    private final Supplier<Map<String, String>> extraHeadersSupplier;
    private final AtomicLong idSequence = new AtomicLong(0L);
    private final ConcurrentHashMap<String, PendingCall> pending = new ConcurrentHashMap<>();

    @Nullable
    private volatile NotificationListener notificationListener;
    @Nullable
    private volatile ReverseRequestHandler reverseRequestHandler;

    public JsonRpc20Dispatcher(
            @NonNull McpTransportPort transport,
            @NonNull McpProtocolCodec codec,
            @NonNull ScheduledExecutorService scheduler,
            @NonNull AgentLogger logger,
            @NonNull Supplier<Map<String, String>> extraHeadersSupplier) {
        this.transport = Objects.requireNonNull(transport, "transport");
        this.codec = Objects.requireNonNull(codec, "codec");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.extraHeadersSupplier = Objects.requireNonNull(extraHeadersSupplier, "extraHeadersSupplier");
    }

    public void setNotificationListener(@Nullable NotificationListener listener) {
        this.notificationListener = listener;
    }

    public void setReverseRequestHandler(@Nullable ReverseRequestHandler handler) {
        this.reverseRequestHandler = handler;
    }

    @NonNull
    public String nextRequestId() {
        return Long.toString(idSequence.incrementAndGet());
    }

    /**
     * 发送一条需要 JSON-RPC 响应的请求，并自动关联超时与取消通知。
     */
    @NonNull
    public CompletableFuture<JSONObject> sendRequest(
            @NonNull Function<String, String> requestEncoder,
            long timeoutMs) {
        Objects.requireNonNull(requestEncoder, "requestEncoder");
        String requestId = nextRequestId();
        String payload;
        try {
            payload = requestEncoder.apply(requestId);
        } catch (RuntimeException ex) {
            return McpFutures.failed(ex);
        }

        CompletableFuture<JSONObject> resultFuture = new CompletableFuture<>();
        long effectiveTimeoutMs = Math.max(100L, timeoutMs);
        ScheduledFuture<?> timeoutTask = scheduler.schedule(() -> {
            PendingCall removed = pending.remove(requestId);
            if (removed != null && !removed.future().isDone()) {
                sendCancelledNotificationQuietly(requestId, "Request timed out after " + effectiveTimeoutMs + "ms");
                removed.future().completeExceptionally(
                        new TimeoutException("MCP JSON-RPC request timed out id=" + requestId));
            }
        }, effectiveTimeoutMs, TimeUnit.MILLISECONDS);

        pending.put(requestId, new PendingCall(resultFuture, timeoutTask));

        resultFuture.whenComplete((ignored, error) -> {
            PendingCall removed = pending.remove(requestId);
            if (removed != null) {
                removed.timeoutFuture().cancel(false);
            }
            if (error instanceof CancellationException) {
                sendCancelledNotificationQuietly(requestId, "Cancelled by client");
            }
        });

        transport.sendRequest(payload, safeExtraHeaders()).whenComplete((response, error) -> {
            if (error != null) {
                Throwable unwrapped = unwrap(error);
                failPending(requestId, unwrapped);
                return;
            }
            if (response != null && response.jsonBody() != null && !response.jsonBody().isBlank()) {
                onInboundMessage(response.jsonBody());
            }
        });

        return resultFuture;
    }

    /**
     * 发送单向 JSON-RPC 通知（无响应 ID）。
     */
    @NonNull
    public CompletableFuture<Void> sendNotification(@NonNull String jsonPayload) {
        return transport.sendNotification(Objects.requireNonNull(jsonPayload, "jsonPayload"), safeExtraHeaders());
    }

    /**
     * 消费来自同步 HTTP 回包或 SSE 流的任意一条入站 JSON-RPC 2.0 消息（支持单对象与 Batch 数组 {@code [...]}）。
     */
    public void onInboundMessage(@NonNull String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return;
        }
        String trimmed = rawJson.trim();
        if (trimmed.startsWith("[")) {
            JSONArray batch;
            try {
                batch = new JSONArray(trimmed);
            } catch (JSONException ex) {
                logger.w(TAG, "Ignoring malformed JSON-RPC batch payload: " + ex.getMessage());
                return;
            }
            for (int i = 0; i < batch.length(); i++) {
                JSONObject item = batch.optJSONObject(i);
                if (item != null) {
                    dispatchSingleObject(item);
                } else {
                    logger.w(TAG, "Ignoring non-object element in JSON-RPC batch at index=" + i);
                }
            }
            return;
        }

        JSONObject msg;
        try {
            msg = new JSONObject(trimmed);
        } catch (JSONException ex) {
            logger.w(TAG, "Ignoring malformed JSON-RPC payload: " + ex.getMessage());
            return;
        }
        dispatchSingleObject(msg);
    }

    private void dispatchSingleObject(@NonNull JSONObject msg) {
        boolean hasMethod = msg.has("method") && !msg.isNull("method");
        boolean hasId = msg.has("id") && !msg.isNull("id");

        if (hasMethod && hasId) {
            handleServerReverseRequest(msg);
        } else if (hasMethod) {
            handleServerNotification(msg);
        } else if (hasId) {
            handleRpcResponse(msg);
        } else {
            logger.w(TAG, "Ignoring JSON-RPC message without id or method");
        }
    }

    /**
     * 取消所有在途请求（用于断线重连或优雅关闭，防止调用方无限挂起）。
     */
    public void cancelAllPending(@NonNull Throwable cause) {
        Objects.requireNonNull(cause, "cause");
        for (String requestId : pending.keySet()) {
            PendingCall call = pending.remove(requestId);
            if (call != null) {
                call.timeoutFuture().cancel(false);
                call.future().completeExceptionally(cause);
            }
        }
    }

    public int pendingCount() {
        return pending.size();
    }

    private void handleRpcResponse(@NonNull JSONObject msg) {
        Object rawId = msg.opt("id");
        String key = String.valueOf(rawId);
        PendingCall call = pending.remove(key);
        if (call == null) {
            logger.d(TAG, "Received JSON-RPC response for unknown or expired id=" + key);
            return;
        }
        call.timeoutFuture().cancel(false);

        JSONObject errorObj = msg.optJSONObject("error");
        if (errorObj != null) {
            int code = errorObj.optInt("code", JsonRpc20Exception.INTERNAL_ERROR);
            String message = McpProtocolCodec.optStringOrDefault(errorObj, "message", "Unknown JSON-RPC error");
            Object data = errorObj.has("data") && !errorObj.isNull("data") ? errorObj.opt("data") : null;
            call.future().completeExceptionally(
                    new JsonRpc20Exception(code, message, data != null ? String.valueOf(data) : null));
            return;
        }

        JSONObject resultObj = msg.optJSONObject("result");
        call.future().complete(resultObj != null ? resultObj : new JSONObject());
    }

    private void handleServerNotification(@NonNull JSONObject msg) {
        String method = McpProtocolCodec.optNullableString(msg, "method");
        if (method == null || method.isBlank()) {
            return;
        }
        JSONObject params = msg.optJSONObject("params");
        NotificationListener listener = notificationListener;
        if (listener != null) {
            try {
                listener.onNotification(method, params);
            } catch (RuntimeException ex) {
                logger.e(TAG, "Notification listener failed for method=" + method, ex);
            }
        }
    }

    private void handleServerReverseRequest(@NonNull JSONObject msg) {
        Object rawId = msg.opt("id");
        String requestId = String.valueOf(rawId);
        String method = McpProtocolCodec.optNullableString(msg, "method");
        JSONObject params = msg.optJSONObject("params");

        if (method == null || method.isBlank()) {
            sendReverseError(rawId, JsonRpc20Exception.INVALID_REQUEST, "Missing method", null);
            return;
        }

        if (McpProtocolCodec.METHOD_PING.equals(method)) {
            sendReverseSuccess(rawId, new JSONObject());
            return;
        }

        ReverseRequestHandler handler = reverseRequestHandler;
        if (handler == null) {
            sendReverseError(
                    rawId,
                    JsonRpc20Exception.METHOD_NOT_FOUND,
                    "No handler registered for reverse method: " + method,
                    null);
            return;
        }

        CompletableFuture<JSONObject> responseFuture;
        try {
            responseFuture = handler.handleReverseRequest(requestId, method, params);
        } catch (JsonRpc20Exception ex) {
            sendReverseError(rawId, ex.code(), ex.getMessage() != null ? ex.getMessage() : "Error", ex.dataJson());
            return;
        } catch (RuntimeException ex) {
            sendReverseError(
                    rawId,
                    JsonRpc20Exception.INTERNAL_ERROR,
                    ex.getMessage() != null ? ex.getMessage() : "Internal reverse handler error",
                    null);
            return;
        }

        responseFuture.whenComplete((result, error) -> {
            if (error != null) {
                Throwable cause = unwrap(error);
                if (cause instanceof JsonRpc20Exception rpcEx) {
                    sendReverseError(
                            rawId,
                            rpcEx.code(),
                            rpcEx.getMessage() != null ? rpcEx.getMessage() : "RPC error",
                            rpcEx.dataJson());
                } else {
                    sendReverseError(
                            rawId,
                            JsonRpc20Exception.INTERNAL_ERROR,
                            cause.getMessage() != null ? cause.getMessage() : "Internal error",
                            null);
                }
                return;
            }
            sendReverseSuccess(rawId, result != null ? result : new JSONObject());
        });
    }

    private void sendReverseSuccess(@NonNull Object rawId, @NonNull JSONObject result) {
        String json = codec.encodeJsonRpcResult(rawId, result);
        transport.sendNotification(json, safeExtraHeaders()).exceptionally(ex -> {
            logger.w(TAG, "Failed to send reverse JSON-RPC success id=" + rawId + ": " + ex.getMessage());
            return null;
        });
    }

    private void sendReverseError(
            @Nullable Object rawId,
            int code,
            @NonNull String message,
            @Nullable String dataJson) {
        String json = codec.encodeJsonRpcError(rawId, code, message, dataJson);
        transport.sendNotification(json, safeExtraHeaders()).exceptionally(ex -> {
            logger.w(TAG, "Failed to send reverse JSON-RPC error id=" + rawId + ": " + ex.getMessage());
            return null;
        });
    }

    private void sendCancelledNotificationQuietly(@NonNull String requestId, @NonNull String reason) {
        try {
            String cancelled = codec.encodeCancelledNotification(requestId, reason);
            transport.sendNotification(cancelled, safeExtraHeaders()).exceptionally(ex -> {
                logger.d(TAG, "Ignored error sending notifications/cancelled for id=" + requestId);
                return null;
            });
        } catch (RuntimeException ignored) {
        }
    }

    private void failPending(@NonNull String requestId, @NonNull Throwable error) {
        PendingCall call = pending.remove(requestId);
        if (call != null) {
            call.timeoutFuture().cancel(false);
            call.future().completeExceptionally(error);
        }
    }

    @NonNull
    private Map<String, String> safeExtraHeaders() {
        Map<String, String> headers = extraHeadersSupplier.get();
        return headers != null ? headers : Map.of();
    }

    @NonNull
    private static Throwable unwrap(@NonNull Throwable t) {
        Throwable curr = t;
        while (curr.getCause() != null
                && (curr instanceof java.util.concurrent.CompletionException
                || curr instanceof java.util.concurrent.ExecutionException)) {
            curr = curr.getCause();
        }
        return curr;
    }
}
