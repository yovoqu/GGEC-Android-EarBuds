package com.yovo.biz_agent.internal.android.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.catalog.ProviderErrorKind;
import com.yovo.biz_agent.model.catalog.ProviderException;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.lib_ai.error.YoAiErrorKind;
import com.yovo.lib_ai.error.YoAiErrors;
import com.yovo.lib_ai.error.YoAiHttpException;

import java.util.regex.Pattern;

/**
 * `:lib_ai` 异常与错误分类的唯一映射中心（含密钥脱敏与 HTTP 429 Retry-After 透传）。
 */
public final class LibAiErrorMapper {

    private static final int MAX_MESSAGE = 300;
    private static final int MIN_REDACTED_KEY = 8;
    private static final int MAX_CAUSE_DEPTH = 8;
    private static final Pattern TOKEN_LIKE = Pattern.compile("(?:sk-|AIza)[A-Za-z0-9_\\-]{8,}");

    private LibAiErrorMapper() {
    }

    @NonNull
    public static ProviderException toProviderException(@NonNull Throwable error, @Nullable String apiKey) {
        if (error instanceof ProviderException pe) {
            return pe;
        }
        return new ProviderException(
                toProviderKind(YoAiErrors.kindOf(error)),
                redact(error.getMessage(), apiKey),
                error);
    }

    @NonNull
    public static ProviderErrorKind toProviderKind(@Nullable YoAiErrorKind kind) {
        if (kind == null) {
            return ProviderErrorKind.UNKNOWN;
        }
        return switch (kind) {
            case AUTHENTICATION -> ProviderErrorKind.AUTHENTICATION;
            case PERMISSION -> ProviderErrorKind.PERMISSION;
            case QUOTA -> ProviderErrorKind.QUOTA;
            case RATE_LIMITED -> ProviderErrorKind.RATE_LIMITED;
            case NOT_FOUND -> ProviderErrorKind.NOT_FOUND;
            case BAD_REQUEST -> ProviderErrorKind.BAD_REQUEST;
            case CONTENT_FILTERED -> ProviderErrorKind.CONTENT_FILTERED;
            case CONTEXT_LENGTH -> ProviderErrorKind.CONTEXT_LENGTH;
            case UNSUPPORTED_PARAM -> ProviderErrorKind.UNSUPPORTED_PARAM;
            case OVERLOADED -> ProviderErrorKind.OVERLOADED;
            case SERVER -> ProviderErrorKind.SERVER;
            case NETWORK -> ProviderErrorKind.NETWORK;
            case TIMEOUT -> ProviderErrorKind.TIMEOUT;
            case CANCELLED -> ProviderErrorKind.CANCELLED;
            case UNSUPPORTED_CAPABILITY -> ProviderErrorKind.UNSUPPORTED_CAPABILITY;
            case PROTOCOL -> ProviderErrorKind.PROTOCOL;
            case UNKNOWN -> ProviderErrorKind.UNKNOWN;
        };
    }

    @NonNull
    public static AgentError toAgentError(@NonNull Throwable error, @Nullable String apiKey) {
        YoAiErrorKind kind = YoAiErrors.kindOf(error);
        YoAiHttpException http = findHttpException(error);
        long retryAfterMs = (http != null && http.retryAfterMs() >= 0L)
                ? http.retryAfterMs()
                : -1L;
        return toAgentError(kind, error.getMessage(), apiKey, retryAfterMs);
    }

    @NonNull
    public static AgentError toAgentError(
            @Nullable YoAiErrorKind kind,
            @Nullable String rawMessage,
            @Nullable String apiKey) {
        return toAgentError(kind, rawMessage, apiKey, -1L);
    }

    @NonNull
    public static AgentError toAgentError(
            @Nullable YoAiErrorKind kind,
            @Nullable String rawMessage,
            @Nullable String apiKey,
            long retryAfterMs) {
        String safeMsg = redact(rawMessage, apiKey);
        if (kind == null) {
            return AgentError.of(AgentError.Kind.INTERNAL, safeMsg);
        }
        return switch (kind) {
            case AUTHENTICATION, PERMISSION, QUOTA -> AgentError.of(AgentError.Kind.AUTH_INVALID, safeMsg);
            case RATE_LIMITED -> AgentError.rateLimited(safeMsg, retryAfterMs);
            case NETWORK, TIMEOUT -> new AgentError(
                    AgentError.Kind.TRANSPORT_DROPPED,
                    AgentError.Kind.TRANSPORT_DROPPED.name(),
                    safeMsg,
                    true,
                    retryAfterMs);
            case SERVER, OVERLOADED -> new AgentError(
                    AgentError.Kind.UPSTREAM_UNAVAILABLE,
                    AgentError.Kind.UPSTREAM_UNAVAILABLE.name(),
                    safeMsg,
                    true,
                    retryAfterMs);
            case UNSUPPORTED_CAPABILITY, UNSUPPORTED_PARAM, NOT_FOUND ->
                    AgentError.of(AgentError.Kind.MODEL_INCOMPATIBLE, safeMsg);
            case CONTENT_FILTERED -> AgentError.of(AgentError.Kind.GUARDRAIL_BLOCKED, safeMsg);
            case CONTEXT_LENGTH -> AgentError.of(AgentError.Kind.CONTEXT_LENGTH, safeMsg);
            case BAD_REQUEST, PROTOCOL -> AgentError.of(AgentError.Kind.TURN_REJECTED, safeMsg);
            case CANCELLED, UNKNOWN -> AgentError.of(AgentError.Kind.INTERNAL, safeMsg);
        };
    }

    @Nullable
    private static YoAiHttpException findHttpException(@Nullable Throwable error) {
        Throwable current = error;
        for (int depth = 0; current != null && depth < MAX_CAUSE_DEPTH; depth++) {
            if (current instanceof YoAiHttpException http) {
                return http;
            }
            current = current.getCause();
        }
        return null;
    }

    @NonNull
    public static String redact(@Nullable String message, @Nullable String apiKey) {
        if (message == null) {
            return "";
        }
        String clean = message;
        if (apiKey != null && apiKey.length() >= MIN_REDACTED_KEY) {
            clean = clean.replace(apiKey, "***");
        }
        clean = TOKEN_LIKE.matcher(clean).replaceAll("***");
        return clean.length() > MAX_MESSAGE ? clean.substring(0, MAX_MESSAGE) : clean;
    }
}
