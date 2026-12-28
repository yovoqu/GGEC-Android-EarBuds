package com.yovo.lib_common.network.internal.retry;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_common.network.api.NetworkRetryListener;
import com.yovo.lib_common.network.api.NetworkSleeper;
import com.yovo.lib_common.network.internal.util.ErrorClassifier;
import com.yovo.lib_common.network.model.NetworkCancelToken;
import com.yovo.lib_common.network.model.NetworkException;
import com.yovo.lib_common.network.model.NetworkHeaders;
import com.yovo.lib_common.network.model.NetworkRequest;
import com.yovo.lib_common.network.model.NetworkRetryPolicy;

import java.io.IOException;
import java.util.concurrent.ThreadLocalRandom;

import okhttp3.Response;

/**
 * 通用重试执行器：支持 HTTP 状态码重试（复用 {@link NetworkHeaders#parseRetryAfterMillis}）、
 * IO/超时异常重试、指数退避、抖动、可中断休眠与重试回调监听。
 */
public final class RetryExecutor {

    @FunctionalInterface
    public interface Attempt {
        @NonNull
        Response run() throws IOException;
    }

    private final NetworkSleeper defaultSleeper;
    @Nullable
    private final NetworkRetryListener retryListener;

    public RetryExecutor(
            @Nullable NetworkSleeper defaultSleeper,
            @Nullable NetworkRetryListener retryListener) {
        this.defaultSleeper = defaultSleeper != null ? defaultSleeper : Thread::sleep;
        this.retryListener = retryListener;
    }

    @NonNull
    public Response execute(
            @NonNull NetworkRequest request,
            @NonNull String url,
            @NonNull NetworkRetryPolicy policy,
            @Nullable NetworkCancelToken cancelToken,
            @NonNull Attempt attempt) {
        int maxRetries = policy.maxRetries();
        int retryCount = 0;
        while (true) {
            throwIfCancelled(url, cancelToken, null);
            try {
                Response response = attempt.run();
                int code = response.code();
                if (policy.shouldRetryStatus(code) && retryCount < maxRetries) {
                    long delay = computeStatusDelay(response, policy, retryCount);
                    response.close();
                    retryCount++;
                    notifyRetry(request, retryCount, maxRetries, delay, code, null);
                    sleepCancellably(url, cancelToken, delay);
                    continue;
                }
                return response;
            } catch (IOException exception) {
                boolean cancelled = cancelToken != null && cancelToken.isCancelled();
                if (cancelled) {
                    throw NetworkException.cancelled(url, exception);
                }
                boolean isTimeout = ErrorClassifier.isTimeout(exception);
                boolean canRetry = retryCount < maxRetries
                        && ((isTimeout && policy.retryOnTimeout()) || (!isTimeout && policy.retryOnIoException()));
                if (canRetry) {
                    long delay = computeBackoff(policy, retryCount);
                    retryCount++;
                    notifyRetry(request, retryCount, maxRetries, delay, 0, exception);
                    sleepCancellably(url, cancelToken, delay);
                    continue;
                }
                throw ErrorClassifier.classify(exception, url, false);
            }
        }
    }

    private void notifyRetry(
            @NonNull NetworkRequest request,
            int attempt,
            int maxRetries,
            long delayMillis,
            int statusCode,
            @Nullable Throwable cause) {
        if (retryListener == null) {
            return;
        }
        try {
            retryListener.onRetry(request, attempt, maxRetries, delayMillis, statusCode, cause);
        } catch (RuntimeException ignored) {
            // Retry listener must never disrupt request execution.
        }
    }

    private long computeStatusDelay(
            @NonNull Response response,
            @NonNull NetworkRetryPolicy policy,
            int attemptIndex) {
        if (policy.respectRetryAfterHeader()) {
            Long serverDelay = NetworkHeaders.parseRetryAfterMillis(
                    response.header("retry-after-ms"), response.header("Retry-After"));
            if (serverDelay != null) {
                return clamp(serverDelay, policy.maxDelayMillis());
            }
        }
        return computeBackoff(policy, attemptIndex);
    }

    public static long computeBackoff(@NonNull NetworkRetryPolicy policy, int attemptIndex) {
        double raw = policy.initialDelayMillis() * Math.pow(policy.backoffMultiplier(), Math.min(attemptIndex, 30));
        long delay = Double.isInfinite(raw) || raw >= Long.MAX_VALUE ? policy.maxDelayMillis() : (long) raw;
        if (policy.jitterRatio() > 0.0 && delay > 0L) {
            double factor = 1.0 + (ThreadLocalRandom.current().nextDouble() * 2.0 - 1.0) * policy.jitterRatio();
            delay = Math.max(0L, (long) (delay * factor));
        }
        return clamp(delay, policy.maxDelayMillis());
    }

    private static long clamp(long delay, long maxDelay) {
        if (delay < 0L) {
            return 0L;
        }
        return Math.min(delay, maxDelay);
    }

    private void sleepCancellably(
            @NonNull String url,
            @Nullable NetworkCancelToken cancelToken,
            long delayMillis) {
        long remaining = delayMillis;
        while (remaining > 0L) {
            throwIfCancelled(url, cancelToken, null);
            long step = Math.min(remaining, 50L);
            try {
                defaultSleeper.sleep(step);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw NetworkException.cancelled(url, exception);
            }
            remaining -= step;
        }
        throwIfCancelled(url, cancelToken, null);
    }

    private static void throwIfCancelled(
            @NonNull String url,
            @Nullable NetworkCancelToken cancelToken,
            @Nullable Throwable cause) {
        if (cancelToken != null && cancelToken.isCancelled()) {
            throw NetworkException.cancelled(url, cause);
        }
    }
}
