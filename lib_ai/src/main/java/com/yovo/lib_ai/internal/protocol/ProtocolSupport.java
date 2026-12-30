package com.yovo.lib_ai.internal.protocol;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_ai.error.YoAiErrorKind;
import com.yovo.lib_ai.error.YoAiErrors;
import com.yovo.lib_ai.error.YoAiException;
import com.yovo.lib_ai.error.YoAiHttpException;
import com.yovo.lib_ai.error.YoAiProtocolException;
import com.yovo.lib_ai.internal.common.diagnostics.YoAiDiagnosticsBus;
import com.yovo.lib_ai.internal.json.Jsons;
import com.yovo.lib_ai.internal.runtime.CancelToken;
import com.yovo.lib_ai.internal.runtime.OrderedCallbacks;
import com.yovo.lib_ai.internal.security.YoRedactor;
import com.yovo.lib_ai.provider.lib_common.network.AiHttpResponse;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

public final class ProtocolSupport {

    private ProtocolSupport() {
    }

    public static Map<String, String> jsonHeaders(Map<String, String> auth, boolean stream) {
        Map<String, String> headers = new LinkedHashMap<>(auth);
        headers.put("Content-Type", "application/json");
        headers.put("Accept", stream ? "text/event-stream" : "application/json");
        headers.put("User-Agent", "lib_ai");
        return headers;
    }

    public static String url(String baseUrl, String path) {
        String base = baseUrl == null ? "" : baseUrl;
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        if (base.endsWith("/v1") && path != null && path.startsWith("/v1/")) {
            return base + path.substring(3);
        }
        if (base.endsWith("/v1beta") && path != null && path.startsWith("/v1beta/")) {
            return base + path.substring(7);
        }
        if (path != null && !path.startsWith("/")) {
            return base + "/" + path;
        }
        return base + (path == null ? "" : path);
    }

    public static void requireSuccess(AiHttpResponse response) {
        if (response.isSuccessful()) {
            return;
        }
        throw httpException(response);
    }

    public static long resolveRetryAfterMs(@NonNull AiHttpResponse response) {
        Long parsed = response.retryAfterMillis();
        if (parsed != null && parsed >= 0L) {
            return parsed;
        }
        String header = response.header("Retry-After");
        return YoAiHttpException.parseRetryAfterMs(header);
    }

    public static YoAiHttpException httpException(@NonNull AiHttpResponse response) {
        return httpException(
                response.statusCode(),
                response.requestId(),
                response.bodyString(),
                resolveRetryAfterMs(response));
    }

    public static YoAiHttpException httpException(int status, @Nullable String requestId, @Nullable String body) {
        return httpException(status, requestId, body, -1L);
    }

    public static YoAiHttpException httpException(
            int status,
            @Nullable String requestId,
            @Nullable String body,
            long retryAfterMs) {
        String message = "HTTP " + status;
        String type = null;
        if (body != null && body.trim().startsWith("{")) {
            try {
                JSONObject json = new JSONObject(body);
                JSONObject error = Jsons.optObject(json, "error");
                if (error != null) {
                    String errorMessage = Jsons.optString(error, "message");
                    if (errorMessage != null && !errorMessage.isBlank()) {
                        message = errorMessage;
                    }
                    type = resolveErrorType(error);
                } else {
                    String topMessage = Jsons.optString(json, "message");
                    if (topMessage != null && !topMessage.isBlank()) {
                        message = topMessage;
                    }
                }
            } catch (JSONException ignored) {
                message = "HTTP " + status;
            }
        }
        String safeMessage = YoRedactor.redact(message);
        String safeBody = body == null ? null : YoRedactor.redact(Jsons.truncate(body, 8192));
        YoAiHttpException exception = new YoAiHttpException(
                safeMessage, status, requestId, type, safeBody, retryAfterMs);
        YoAiDiagnosticsBus.get().recordFailure(exception);
        return exception;
    }

    /**
     * 将 SSE / WebSocket 流内上报的错误帧分类为 {@link YoAiHttpException}，保留对应的合成状态码与
     * {@link YoAiErrorKind}，避免把可重试的 {@code overloaded_error} / {@code rate_limit_error}
     * 或上游业务错误错误包装为不可重试的 {@link YoAiProtocolException}。
     */
    @NonNull
    public static YoAiHttpException streamErrorException(
            @Nullable JSONObject errorObject,
            @Nullable String fallbackMessage,
            @Nullable String rawEvent) {
        String message = errorObject == null ? null : Jsons.optString(errorObject, "message");
        if (message == null || message.isBlank()) {
            message = (fallbackMessage == null || fallbackMessage.isBlank())
                    ? "Upstream stream error"
                    : fallbackMessage;
        }
        String type = errorObject == null ? null : resolveErrorType(errorObject);
        int status = inferStreamErrorStatus(errorObject, type, message);
        long retryAfterMs = errorObject == null ? -1L : parseStreamRetryAfterMs(errorObject);
        String safeMessage = YoRedactor.redact(message);
        String safeRaw = rawEvent == null ? null : YoRedactor.redact(Jsons.truncate(rawEvent, 8192));
        YoAiHttpException exception = new YoAiHttpException(
                safeMessage, status, null, type, safeRaw, retryAfterMs);
        YoAiDiagnosticsBus.get().recordFailure(exception);
        return exception;
    }

    @Nullable
    private static String resolveErrorType(@NonNull JSONObject error) {
        String code = Jsons.optString(error, "code");
        String type = Jsons.optString(error, "type");
        String status = Jsons.optString(error, "status");
        if (code != null && !code.isBlank() && isSpecificErrorToken(code)) {
            return code;
        }
        if (type != null && !type.isBlank()) {
            return type;
        }
        if (status != null && !status.isBlank()) {
            return status;
        }
        if (code != null && !code.isBlank()) {
            return code;
        }
        return null;
    }

    private static boolean isSpecificErrorToken(@NonNull String token) {
        String lowered = token.trim().toLowerCase(Locale.ROOT);
        if (lowered.isEmpty()) {
            return false;
        }
        // 避免把 Gemini 数字状态码（如 "429"、"400"）压过更具体的 status 字段（如 "RESOURCE_EXHAUSTED"）
        if (isDigitsOnly(lowered)) {
            return false;
        }
        return YoAiErrors.kindOf(new YoAiHttpException("", 400, null, lowered, null)) != YoAiErrorKind.BAD_REQUEST
                || lowered.contains("rate_limit")
                || lowered.contains("resource_exhausted")
                || lowered.contains("invalid_api_key")
                || lowered.contains("authentication")
                || lowered.contains("unauthenticated")
                || lowered.contains("permission")
                || lowered.contains("not_found")
                || lowered.contains("model_not_found")
                || lowered.contains("timeout")
                || lowered.contains("server_error")
                || lowered.contains("internal");
    }

    private static boolean isDigitsOnly(@NonNull String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return !value.isEmpty();
    }

    private static int inferStreamErrorStatus(
            @Nullable JSONObject errorObject,
            @Nullable String type,
            @NonNull String message) {
        if (errorObject != null) {
            int numericCode = errorObject.optInt("code", 0);
            if (numericCode >= 400 && numericCode < 600) {
                return numericCode;
            }
            int numericStatus = errorObject.optInt("status_code", 0);
            if (numericStatus >= 400 && numericStatus < 600) {
                return numericStatus;
            }
        }
        String haystack = ((type == null ? "" : type) + " " + message).toLowerCase(Locale.ROOT);
        if (haystack.contains("overloaded")) {
            return 529;
        }
        if (haystack.contains("rate_limit") || haystack.contains("rate limit")
                || haystack.contains("resource_exhausted") || haystack.contains("too_many_requests")) {
            return 429;
        }
        if (haystack.contains("insufficient_quota") || haystack.contains("quota")
                || haystack.contains("billing") || haystack.contains("balance")) {
            return 402;
        }
        if (haystack.contains("authentication") || haystack.contains("unauthenticated")
                || haystack.contains("invalid_api_key") || haystack.contains("unauthorized")) {
            return 401;
        }
        if (haystack.contains("permission") || haystack.contains("forbidden")) {
            return 403;
        }
        if (haystack.contains("not_found") || haystack.contains("model_not_found")) {
            return 404;
        }
        if (haystack.contains("timeout") || haystack.contains("deadline_exceeded")) {
            return 408;
        }
        if (haystack.contains("content_filter") || haystack.contains("content_policy")
                || haystack.contains("data_inspection") || haystack.contains("context_length")
                || haystack.contains("context_window") || haystack.contains("too_many_tokens")
                || haystack.contains("unsupported") || haystack.contains("not_supported")
                || haystack.contains("unknown_parameter") || haystack.contains("invalid_request")
                || haystack.contains("invalid_argument") || haystack.contains("bad_request")) {
            return 400;
        }
        return 500;
    }

    private static long parseStreamRetryAfterMs(@NonNull JSONObject errorObject) {
        String retryAfter = Jsons.optString(errorObject, "retry_after");
        if (retryAfter != null && !retryAfter.isBlank()) {
            long parsed = YoAiHttpException.parseRetryAfterMs(retryAfter);
            if (parsed >= 0L) {
                return parsed;
            }
        }
        String retryDelay = Jsons.optString(errorObject, "retryDelay");
        if (retryDelay != null && !retryDelay.isBlank()) {
            String trimmed = retryDelay.trim().toLowerCase(Locale.ROOT);
            if (trimmed.endsWith("ms")) {
                try {
                    return Math.max(0L, Math.round(Double.parseDouble(trimmed.substring(0, trimmed.length() - 2).trim())));
                } catch (NumberFormatException ignored) {
                    return -1L;
                }
            }
            if (trimmed.endsWith("s")) {
                return YoAiHttpException.parseRetryAfterMs(trimmed.substring(0, trimmed.length() - 1).trim());
            }
            return YoAiHttpException.parseRetryAfterMs(trimmed);
        }
        return -1L;
    }

    public static void fail(
            OrderedCallbacks callbacks,
            CancelToken token,
            AtomicBoolean settled,
            FailureListener listener,
            YoAiException error) {
        if (token.isCancelled() || !settled.compareAndSet(false, true)) {
            return;
        }
        callbacks.submit(() -> listener.onFailure(error));
    }

    public static YoAiException asAi(Throwable throwable) {
        if (throwable instanceof YoAiException aiException) {
            return aiException;
        }
        if (throwable instanceof JSONException jsonException) {
            return new YoAiProtocolException(jsonException.getMessage(), null, jsonException);
        }
        if (throwable instanceof java.io.IOException) {
            return new com.yovo.lib_ai.error.YoAiTransportException(
                    throwable.getMessage() == null ? "Transport failure" : throwable.getMessage(),
                    throwable);
        }
        return new YoAiProtocolException(
                throwable.getMessage() == null ? "Protocol failure" : throwable.getMessage(),
                null,
                throwable);
    }

    public interface FailureListener {
        void onFailure(YoAiException error);
    }
}
