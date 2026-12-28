package com.yovo.lib_common.network.internal.interceptor;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_common.log.YoLog;
import com.yovo.lib_common.network.api.NetworkLogger;
import com.yovo.lib_common.network.model.NetworkLogLevel;

import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

import okhttp3.Headers;
import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import okio.BufferedSource;

/**
 * HTTP 日志拦截器（参考 OkHttp HttpLoggingInterceptor）：
 * 支持 NONE/BASIC/HEADERS/BODY，敏感头自动脱敏，跳过 SSE/二进制流响应体打印。
 */
public final class LoggingInterceptor implements Interceptor {

    private static final String TAG = "YoNetwork";
    private static final int MAX_LOG_BODY_BYTES = 16 * 1024;

    private final NetworkLogLevel level;
    @Nullable
    private final NetworkLogger customLogger;
    private final HeaderRedactor redactor;

    public LoggingInterceptor(
            @NonNull NetworkLogLevel level,
            @Nullable NetworkLogger customLogger,
            @NonNull HeaderRedactor redactor) {
        this.level = level;
        this.customLogger = customLogger;
        this.redactor = redactor;
    }

    @NonNull
    @Override
    public Response intercept(@NonNull Chain chain) throws IOException {
        Request request = chain.request();
        if (level == NetworkLogLevel.NONE) {
            return chain.proceed(request);
        }
        boolean logBody = level == NetworkLogLevel.BODY;
        boolean logHeaders = logBody || level == NetworkLogLevel.HEADERS;

        RequestBody requestBody = request.body();
        StringBuilder reqStart = new StringBuilder("--> ")
                .append(request.method())
                .append(' ')
                .append(request.url());
        if (!logHeaders && requestBody != null) {
            reqStart.append(" (").append(requestBody.contentLength()).append("-byte body)");
        }
        log(reqStart.toString());

        if (logHeaders) {
            Headers headers = request.headers();
            for (int i = 0; i < headers.size(); i++) {
                String name = headers.name(i);
                log(name + ": " + redactor.redact(name, headers.value(i)));
            }
            if (logBody && requestBody != null && !hasUnknownEncoding(headers)) {
                Buffer buffer = new Buffer();
                requestBody.writeTo(buffer);
                if (isProbablyUtf8(buffer)) {
                    Charset charset = charsetOf(requestBody.contentType());
                    long size = buffer.size();
                    String text = size > MAX_LOG_BODY_BYTES
                            ? buffer.readString(MAX_LOG_BODY_BYTES, charset) + "...(truncated)"
                            : buffer.readString(charset);
                    log(text);
                } else {
                    log("--> END " + request.method() + " (binary " + requestBody.contentLength() + "-byte body omitted)");
                }
            }
            log("--> END " + request.method());
        }

        long startNs = System.nanoTime();
        Response response;
        try {
            response = chain.proceed(request);
        } catch (IOException exception) {
            log("<-- HTTP FAILED: " + exception);
            throw exception;
        }
        long tookMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs);
        ResponseBody responseBody = response.body();
        long contentLength = responseBody == null ? 0L : responseBody.contentLength();
        String bodySize = contentLength != -1L ? contentLength + "-byte" : "unknown-length";
        log("<-- " + response.code() + " " + response.message() + " " + response.request().url()
                + " (" + tookMs + "ms" + (!logHeaders ? ", " + bodySize + " body" : "") + ")");

        if (logHeaders) {
            Headers headers = response.headers();
            for (int i = 0; i < headers.size(); i++) {
                String name = headers.name(i);
                log(name + ": " + redactor.redact(name, headers.value(i)));
            }
            boolean isSse = isEventStream(response.header("Content-Type"));
            if (!logBody || responseBody == null) {
                log("<-- END HTTP");
            } else if (isSse) {
                log("<-- END HTTP (event-stream body omitted)");
            } else if (hasUnknownEncoding(headers)) {
                log("<-- END HTTP (encoded body omitted)");
            } else {
                BufferedSource source = responseBody.source();
                source.request(MAX_LOG_BODY_BYTES);
                Buffer buffer = source.getBuffer().clone();
                if (isProbablyUtf8(buffer)) {
                    Charset charset = charsetOf(responseBody.contentType());
                    if (buffer.size() > MAX_LOG_BODY_BYTES) {
                        log(buffer.readString(MAX_LOG_BODY_BYTES, charset) + "...(truncated)");
                    } else {
                        log(buffer.readString(charset));
                    }
                    log("<-- END HTTP (" + buffer.size() + "-byte body)");
                } else {
                    log("<-- END HTTP (binary body omitted)");
                }
            }
        }
        return response;
    }

    private void log(@NonNull String message) {
        if (customLogger != null) {
            customLogger.log(TAG, message);
            return;
        }
        try {
            if (YoLog.isInitialized()) {
                YoLog.d(TAG, message);
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Pure JVM unit tests without Android/YoLog runtime safely skip default logging.
        }
    }

    private static boolean isEventStream(@Nullable String contentType) {
        return contentType != null && contentType.toLowerCase(java.util.Locale.ROOT).contains("text/event-stream");
    }

    private static boolean hasUnknownEncoding(@NonNull Headers headers) {
        String encoding = headers.get("Content-Encoding");
        return encoding != null
                && !encoding.equalsIgnoreCase("identity")
                && !encoding.equalsIgnoreCase("gzip");
    }

    private static Charset charsetOf(@Nullable MediaType mediaType) {
        if (mediaType == null) {
            return StandardCharsets.UTF_8;
        }
        Charset charset = mediaType.charset(StandardCharsets.UTF_8);
        return charset == null ? StandardCharsets.UTF_8 : charset;
    }

    static boolean isProbablyUtf8(@NonNull Buffer buffer) {
        try {
            Buffer prefix = new Buffer();
            long byteCount = Math.min(buffer.size(), 64L);
            buffer.copyTo(prefix, 0L, byteCount);
            for (int i = 0; i < 16; i++) {
                if (prefix.exhausted()) {
                    break;
                }
                int codePoint = prefix.readUtf8CodePoint();
                if (Character.isISOControl(codePoint) && !Character.isWhitespace(codePoint)) {
                    return false;
                }
            }
            return true;
        } catch (EOFException ignored) {
            return false;
        }
    }
}
