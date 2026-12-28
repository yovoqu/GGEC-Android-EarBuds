package com.yovo.lib_common.network.internal.sse;

import androidx.annotation.NonNull;

import com.yovo.lib_common.network.api.NetworkSseListener;
import com.yovo.lib_common.network.internal.retry.RetryExecutor;
import com.yovo.lib_common.network.internal.util.ErrorClassifier;
import com.yovo.lib_common.network.model.NetworkCancelToken;
import com.yovo.lib_common.network.model.NetworkErrorKind;
import com.yovo.lib_common.network.model.NetworkException;
import com.yovo.lib_common.network.model.NetworkHeaders;
import com.yovo.lib_common.network.model.NetworkRequest;
import com.yovo.lib_common.network.model.NetworkRetryPolicy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * SSE 流式执行器：建连阶段支持重试，2xx 成功后交由 {@link SseFrameReader} 逐帧派发，
 * 非 2xx 时按 {@link NetworkRequest#maxErrorBodyBytes()} 截断读取错误体并通知失败。
 */
public final class OkHttpSseExecutor {

    private final OkHttpClient client;
    private final RetryExecutor retryExecutor;

    public OkHttpSseExecutor(@NonNull OkHttpClient client, @NonNull RetryExecutor retryExecutor) {
        this.client = client;
        this.retryExecutor = retryExecutor;
    }

    public void execute(
            @NonNull NetworkRequest spec,
            @NonNull Request okRequest,
            @NonNull NetworkRetryPolicy retryPolicy,
            @NonNull NetworkCancelToken cancelToken,
            @NonNull NetworkSseListener listener) {
        String url = okRequest.url().toString();
        Response response;
        try {
            response = retryExecutor.execute(spec, url, retryPolicy, cancelToken, () -> {
                Call call = client.newCall(okRequest);
                if (spec.callTimeoutMillis() != null) {
                    call.timeout().timeout(spec.callTimeoutMillis(), TimeUnit.MILLISECONDS);
                }
                cancelToken.onCancel(call::cancel);
                return call.execute();
            });
        } catch (NetworkException exception) {
            listener.onFailure(exception);
            return;
        }

        try (Response managed = response) {
            NetworkHeaders headers = NetworkHeaders.ofMultiMap(managed.headers().toMultimap());
            if (!managed.isSuccessful()) {
                String errorBody = readTruncatedErrorBody(managed, spec.maxErrorBodyBytes());
                listener.onFailure(NetworkException.http(
                        managed.code(),
                        managed.message(),
                        headers.requestId(),
                        errorBody,
                        NetworkHeaders.parseRetryAfterMillis(
                                managed.header("retry-after-ms"), managed.header("Retry-After")),
                        url));
                return;
            }
            ResponseBody body = managed.body();
            if (body == null) {
                listener.onFailure(new NetworkException(
                        NetworkErrorKind.PROTOCOL, "SSE response has no body", null,
                        managed.code(), headers.requestId(), null, null, url));
                return;
            }
            listener.onOpen(managed.code(), headers);
            SseFrameReader.read(body.source(), listener::onEvent);
            if (cancelToken.isCancelled()) {
                listener.onFailure(NetworkException.cancelled(url, null));
            } else {
                listener.onClosed();
            }
        } catch (IOException exception) {
            boolean cancelled = cancelToken.isCancelled();
            listener.onFailure(ErrorClassifier.classify(exception, url, cancelled));
        }
    }

    @NonNull
    private static String readTruncatedErrorBody(@NonNull Response response, int maxBytes) {
        if (maxBytes <= 0 || response.body() == null) {
            return "";
        }
        try {
            byte[] peeked = response.peekBody(maxBytes).bytes();
            return new String(peeked, StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            return "";
        }
    }
}
