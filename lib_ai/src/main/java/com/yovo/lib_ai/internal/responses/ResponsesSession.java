package com.yovo.lib_ai.internal.responses;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_ai.api.YoAiCall;
import com.yovo.lib_ai.api.YoResponsesConnection;
import com.yovo.lib_ai.platform.YoServiceTarget;
import com.yovo.lib_ai.responses.YoResponsesPolicy;
import com.yovo.lib_ai.error.YoAiException;
import com.yovo.lib_ai.error.YoAiHttpException;
import com.yovo.lib_ai.error.YoAiProtocolException;
import com.yovo.lib_ai.error.YoAiTransportException;
import com.yovo.lib_ai.internal.json.Jsons;
import com.yovo.lib_ai.internal.protocol.ProtocolSupport;
import com.yovo.lib_ai.internal.protocol.WirePaths;
import com.yovo.lib_ai.internal.runtime.OrderedCallbacks;
import com.yovo.lib_ai.provider.lib_common.network.AiNetworkPort;
import com.yovo.lib_ai.provider.lib_common.network.AiWebSocket;
import com.yovo.lib_ai.provider.lib_common.network.AiWebSocketListener;
import com.yovo.lib_ai.responses.YoResponseInput;
import com.yovo.lib_ai.responses.YoResponseRequest;
import com.yovo.lib_ai.responses.YoResponseStreamListener;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Responses 的全双工会话。读帧和发送 create、steer 分开。
 * HTTP SSE 不走这里。
 */
public final class ResponsesSession implements YoResponsesConnection {

    private final ResponsesLaneTable lanes = new ResponsesLaneTable();
    private final OrderedCallbacks callbacks;
    private final YoResponsesPolicy policy;
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile AiWebSocket pipe;

    private ResponsesSession(OrderedCallbacks callbacks, YoResponsesPolicy policy) {
        this.callbacks = callbacks;
        this.policy = policy;
    }

    public static YoResponsesConnection open(
            AiNetworkPort transport,
            YoServiceTarget target,
            YoResponsesPolicy policy,
            OrderedCallbacks callbacks,
            long connectTimeoutMillis) {
        ResponsesSession session = new ResponsesSession(callbacks, policy);
        session.pipe = transport.connectWebSocket(
                webSocketUrl(target.baseUrl()),
                target.headers(),
                new AiWebSocketListener() {
                    @Override
                    public void onTextMessage(@NonNull AiWebSocket webSocket, @NonNull String text) {
                        session.onText(text);
                    }

                    @Override
                    public void onClosed(@NonNull AiWebSocket webSocket, int code, @NonNull String reason) {
                        session.onTransportClosed(new YoAiTransportException(
                                reason == null || reason.isBlank() ? "WebSocket closed" : reason, null));
                    }

                    @Override
                    public void onFailure(
                            @NonNull AiWebSocket webSocket,
                            int httpStatusCode,
                            long retryAfterMs,
                            @NonNull Throwable cause) {
                        if (httpStatusCode > 0) {
                            String message = cause.getMessage() == null || cause.getMessage().isBlank()
                                    ? "WebSocket handshake failed (HTTP " + httpStatusCode + ")"
                                    : cause.getMessage();
                            session.onTransportClosed(new YoAiHttpException(
                                    message, httpStatusCode, null, null, null, retryAfterMs));
                        } else {
                            session.onTransportClosed(cause);
                        }
                    }
                },
                connectTimeoutMillis);
        return session;
    }

    @NonNull
    @Override
    public YoAiCall create(
            @Nullable String streamId,
            @NonNull YoResponseRequest request,
            @NonNull YoResponseStreamListener listener) {
        ensureOpen();
        validateStreamId(streamId);
        String laneKey = streamId == null ? "" : streamId;
        lanes.begin(laneKey, listener);
        try {
            policy.check(request);
            JSONObject body = ResponsesCodec.encodeWebSocket(request, streamId);
            policy.apply(body);
            if (!pipe.sendText(body.toString())) {
                lanes.cancel(laneKey);
                throw new YoAiTransportException("Failed to send response.create over WebSocket", null);
            }
        } catch (JSONException exception) {
            lanes.cancel(laneKey);
            throw new YoAiProtocolException("Failed to encode response.create", null, exception);
        } catch (RuntimeException exception) {
            lanes.cancel(laneKey);
            throw exception;
        }
        return () -> lanes.cancel(laneKey);
    }

    @Override
    public void steer(@NonNull String previousResponseId, @NonNull String inputText) {
        if (previousResponseId.isBlank()) {
            throw new IllegalArgumentException("previousResponseId is required");
        }
        ensureOpen();
        policy.checkSteer(previousResponseId);
        try {
            if (!pipe.sendText(ResponsesCodec.encodeSteer(previousResponseId, inputText).toString())) {
                throw new YoAiTransportException("Failed to send response.steer over WebSocket", null);
            }
        } catch (JSONException exception) {
            throw new YoAiProtocolException("Failed to encode response.steer", null, exception);
        }
    }

    @Override
    public void steer(@NonNull String previousResponseId, @NonNull List<YoResponseInput> inputItems) {
        if (previousResponseId.isBlank()) {
            throw new IllegalArgumentException("previousResponseId is required");
        }
        if (inputItems.isEmpty()) {
            throw new IllegalArgumentException("input is required");
        }
        ensureOpen();
        policy.checkSteer(previousResponseId);
        try {
            if (!pipe.sendText(ResponsesCodec.encodeSteer(previousResponseId, ResponsesCodec.encodeItems(inputItems)).toString())) {
                throw new YoAiTransportException("Failed to send response.steer over WebSocket", null);
            }
        } catch (JSONException exception) {
            throw new YoAiProtocolException("Failed to encode response.steer", null, exception);
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        failOpen(new YoAiTransportException("WebSocket closed", null));
        AiWebSocket socket = pipe;
        if (socket != null) {
            socket.close();
        }
    }

    private void onText(String text) {
        if (closed.get()) {
            return;
        }
        try {
            JSONObject event = unwrap(new JSONObject(text));
            String type = event.optString("type");
            String laneKey = event.has("stream_id") && !event.isNull("stream_id")
                    ? event.optString("stream_id")
                    : "";
            if (ResponsesEvents.ERROR.equals(type) && laneKey.isEmpty()) {
                failOpen(ProtocolSupport.streamErrorException(
                        extractError(event), ResponsesTurn.errorMessage(event), event.toString()));
                return;
            }
            deliver(laneKey, lanes.push(laneKey, event));
        } catch (Exception exception) {
            YoAiException error = exception instanceof YoAiException ai
                    ? ai
                    : new YoAiProtocolException(
                            exception.getMessage() == null ? "Invalid WebSocket event" : exception.getMessage(),
                            text,
                            exception);
            failOpen(error);
        }
    }

    private void onTransportClosed(Throwable cause) {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        YoAiException error = cause instanceof YoAiException ai
                ? ai
                : new YoAiTransportException(
                        cause.getMessage() == null ? "WebSocket failed" : cause.getMessage(),
                        cause);
        failOpen(error);
    }

    private void failOpen(YoAiException error) {
        for (YoResponseStreamListener listener : lanes.failOpen()) {
            callbacks.submit(() -> listener.onFailure(error));
        }
    }

    private void deliver(@Nullable String laneKey, @Nullable ResponsesLaneTable.ResponsesDispatch dispatch) {
        if (dispatch == null) {
            return;
        }
        callbacks.submit(() -> {
            try {
                dispatch.listener.onEvent(dispatch.event);
            } catch (RuntimeException exception) {
                if (laneKey != null) {
                    lanes.cancel(laneKey);
                }
                dispatch.listener.onFailure(new YoAiProtocolException(
                        exception.getMessage() == null ? "Listener failed" : exception.getMessage(),
                        null,
                        exception));
                return;
            }
            if (dispatch.failure != null) {
                dispatch.listener.onFailure(dispatch.failure);
            } else if (dispatch.completed != null) {
                dispatch.listener.onComplete(dispatch.completed);
            }
        });
    }

    private void ensureOpen() {
        if (closed.get()) {
            throw new YoAiTransportException("WebSocket is closed", null);
        }
    }

    static void validateStreamId(@Nullable String streamId) {
        if (streamId == null) {
            return;
        }
        if (streamId.length() < 1 || streamId.length() > 256 || !streamId.matches("[A-Za-z0-9._-]+")) {
            throw new IllegalArgumentException(
                    "streamId must be 1-256 characters of letters, digits, underscore, hyphen, or dot");
        }
    }

    public static String webSocketUrl(String baseUrl) {
        String httpUrl = ProtocolSupport.url(baseUrl, WirePaths.RESPONSES);
        if (httpUrl.startsWith("https://")) {
            return "wss://" + httpUrl.substring("https://".length());
        }
        if (httpUrl.startsWith("http://")) {
            return "ws://" + httpUrl.substring("http://".length());
        }
        return httpUrl;
    }

    @Nullable
    private static JSONObject extractError(JSONObject event) {
        JSONObject error = Jsons.optObject(event, "error");
        if (error != null) {
            return error;
        }
        JSONObject response = Jsons.optObject(event, "response");
        return response == null ? null : Jsons.optObject(response, "error");
    }

    private static JSONObject unwrap(JSONObject event) {
        if ("message".equals(event.optString("type")) && event.optJSONObject("message") != null) {
            JSONObject message = event.optJSONObject("message");
            if (!message.has("stream_id") && event.has("stream_id")) {
                try {
                    message.put("stream_id", event.get("stream_id"));
                } catch (JSONException exception) {
                    throw new YoAiProtocolException("Invalid WebSocket envelope", event.toString(), exception);
                }
            }
            return message;
        }
        return event;
    }
}
