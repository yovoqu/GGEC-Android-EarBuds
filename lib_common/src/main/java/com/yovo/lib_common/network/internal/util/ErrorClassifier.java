package com.yovo.lib_common.network.internal.util;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_common.network.model.NetworkErrorKind;
import com.yovo.lib_common.network.model.NetworkException;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;

import javax.net.ssl.SSLException;

/**
 * 将底层 IO / 运行时异常归一化为结构化 {@link NetworkException}，并完整保留 cause。
 */
public final class ErrorClassifier {

    private ErrorClassifier() {
    }

    @NonNull
    public static NetworkException classify(
            @NonNull Throwable throwable,
            @Nullable String url,
            boolean cancelled) {
        if (throwable instanceof NetworkException existing) {
            return existing;
        }
        if (cancelled) {
            return NetworkException.cancelled(url, throwable);
        }
        if (isTimeout(throwable)) {
            return NetworkException.timeout(messageOf(throwable, "Request timed out"), url, throwable);
        }
        if (hasCause(throwable, UnknownHostException.class)) {
            return NetworkException.io(NetworkErrorKind.DNS, messageOf(throwable, "DNS resolution failed"), url, throwable);
        }
        if (hasCause(throwable, SSLException.class)) {
            return NetworkException.io(NetworkErrorKind.SSL, messageOf(throwable, "TLS/SSL failure"), url, throwable);
        }
        if (hasCause(throwable, ConnectException.class)) {
            return NetworkException.io(NetworkErrorKind.CONNECT, messageOf(throwable, "Connection failed"), url, throwable);
        }
        if (throwable instanceof IOException) {
            return NetworkException.io(NetworkErrorKind.IO, messageOf(throwable, "Network IO failure"), url, throwable);
        }
        return NetworkException.io(NetworkErrorKind.UNKNOWN, messageOf(throwable, "Unexpected network failure"), url, throwable);
    }

    public static boolean isTimeout(@Nullable Throwable throwable) {
        return hasCause(throwable, SocketTimeoutException.class)
                || hasCause(throwable, InterruptedIOException.class);
    }

    private static boolean hasCause(@Nullable Throwable throwable, @NonNull Class<? extends Throwable> target) {
        Throwable current = throwable;
        for (int depth = 0; current != null && depth < 8; depth++) {
            if (target.isInstance(current)) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    @NonNull
    private static String messageOf(@Nullable Throwable throwable, @NonNull String fallback) {
        if (throwable == null) {
            return fallback;
        }
        String message = throwable.getMessage();
        return (message == null || message.isBlank()) ? fallback : message;
    }
}
