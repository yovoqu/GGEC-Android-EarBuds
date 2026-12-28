package com.yovo.lib_ai.speech;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_ai.api.YoAiDiagnostics;
import com.yovo.lib_ai.error.YoAiErrorKind;
import com.yovo.lib_ai.error.YoAiErrors;
import com.yovo.lib_ai.error.YoAiHttpException;
import com.yovo.lib_ai.error.YoAiProtocolException;
import com.yovo.lib_ai.error.YoAiTransportException;
import com.yovo.lib_ai.platform.YoServiceTarget;
import com.yovo.lib_ai.provider.lib_common.network.AiHttpRequest;
import com.yovo.lib_ai.provider.lib_common.network.AiHttpResponse;
import com.yovo.lib_ai.provider.lib_common.network.AiMultipartPart;
import com.yovo.lib_ai.provider.lib_common.network.AiNetworkPort;
import com.yovo.lib_ai.provider.lib_common.network.LibCommonNetworkProvider;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Whisper 兼容转写客户端：{@code POST {baseUrl}/audio/transcriptions}，multipart 上传 wav。
 *
 * <p>重试、退避、Retry-After 解析与超时预算统一交由 {@code lib_common.network} 执行
 * （默认 {@code retryOnTimeout = false}，避免一次读超时后重试翻倍等待时长）。</p>
 */
public final class YoWhisperSpeech implements YoSpeech, AutoCloseable {

    private static final long DEFAULT_CONNECT_TIMEOUT_MILLIS = 10_000L;
    private static final long DEFAULT_READ_TIMEOUT_MILLIS = 120_000L;
    private static final long DEFAULT_WRITE_TIMEOUT_MILLIS = 60_000L;
    private static final int DEFAULT_MAX_RETRIES = 2;
    private static final long DEFAULT_INITIAL_RETRY_DELAY_MILLIS = 200L;
    private static final long DEFAULT_MAX_RETRY_DELAY_MILLIS = 5_000L;
    private static final int MAX_ERROR_BODY_CHARS = 8192;

    private final AiNetworkPort port;
    private final AtomicBoolean closed = new AtomicBoolean();

    /** 供单测注入假网络端口。 */
    YoWhisperSpeech(@NonNull AiNetworkPort port) {
        this.port = Objects.requireNonNull(port, "port");
    }

    @NonNull
    public static Builder builder() {
        return new Builder();
    }

    @NonNull
    @Override
    public YoTranscription transcribe(
            @NonNull String baseUrl,
            @NonNull String apiKey,
            @NonNull YoTranscriptionRequest request) {
        ensureOpen();
        Objects.requireNonNull(request, "request");
        String key = YoServiceTarget.requireText(apiKey, "apiKey");
        String url = SpeechEndpoints.transcriptionUrl(baseUrl);

        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Authorization", "Bearer " + key);
        headers.put("Accept", "application/json");
        headers.put("User-Agent", "lib_ai");

        List<AiMultipartPart> parts = new ArrayList<>();
        parts.add(AiMultipartPart.bytes(
                "file", YoTranscriptionRequest.FILENAME, request.payload(), request.fileContentType()));
        parts.add(AiMultipartPart.text("model", request.model()));
        parts.add(AiMultipartPart.text("response_format", request.responseFormat()));
        if (request.language() != null) {
            parts.add(AiMultipartPart.text("language", request.language()));
        }
        if (request.prompt() != null) {
            parts.add(AiMultipartPart.text("prompt", request.prompt()));
        }
        for (String granularity : request.timestampGranularities()) {
            parts.add(AiMultipartPart.text("timestamp_granularities[]", granularity));
        }
        if (request.stream()) {
            parts.add(AiMultipartPart.text("stream", "true"));
        }
        if (request.diarizationEnabled()) {
            parts.add(AiMultipartPart.text("chunking_strategy", "auto"));
        }
        for (String speaker : request.knownSpeakers()) {
            parts.add(AiMultipartPart.text("known_speaker_names[]", speaker));
        }

        AiHttpResponse response = port.execute(
                AiHttpRequest.builder("POST", url)
                        .headers(headers)
                        .multipartParts(parts)
                        .build());
        if (response.isSuccessful()) {
            return decode(response);
        }
        throw httpException(response);
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            port.close();
        }
    }

    private void ensureOpen() {
        if (closed.get()) {
            throw new IllegalStateException("YoWhisperSpeech is closed");
        }
    }

    @NonNull
    private static YoTranscription decode(AiHttpResponse response) {
        String raw = response.bodyString();
        if (raw.isBlank()) {
            throw new YoAiProtocolException("Transcription response body is empty", raw);
        }
        JSONObject json;
        try {
            json = new JSONObject(raw);
        } catch (JSONException exception) {
            throw new YoAiProtocolException("Transcription response is not a JSON object", raw, exception);
        }
        if (!json.has("text") || json.isNull("text")) {
            throw new YoAiProtocolException("Transcription response has no text field", raw);
        }
        return TranscriptionExtParser.decode(json, raw);
    }

    @NonNull
    private static YoAiHttpException httpException(AiHttpResponse response) {
        int status = response.statusCode();
        String body = response.bodyString();
        String message = "HTTP " + status;
        String type = null;
        if (body.trim().startsWith("{")) {
            try {
                JSONObject json = new JSONObject(body);
                JSONObject error = json.optJSONObject("error");
                if (error != null) {
                    String errorMessage = optText(error, "message");
                    if (errorMessage != null && !errorMessage.isBlank()) {
                        message = errorMessage;
                    }
                    type = optText(error, "type");
                } else {
                    String topMessage = optText(json, "message");
                    if (topMessage != null && !topMessage.isBlank()) {
                        message = topMessage;
                    }
                }
            } catch (JSONException ignored) {
                // 错误体不是 JSON（网关的 HTML 错误页等），保留 "HTTP <status>" 作为消息。
            }
        }
        long retryAfterMs = response.retryAfterMillis() != null
                ? response.retryAfterMillis()
                : YoAiHttpException.parseRetryAfterMs(response.header("Retry-After"));
        YoAiHttpException exception = new YoAiHttpException(
                message,
                status,
                response.requestId(),
                type,
                body.length() <= MAX_ERROR_BODY_CHARS ? body : body.substring(0, MAX_ERROR_BODY_CHARS),
                retryAfterMs);
        YoAiDiagnostics.recordFailure(exception);
        return exception;
    }

    @Nullable
    private static String optText(@NonNull JSONObject json, @NonNull String key) {
        if (!json.has(key) || json.isNull(key)) {
            return null;
        }
        Object value = json.opt(key);
        return value == null || value == JSONObject.NULL ? null : String.valueOf(value);
    }

    /** 少数网关把 {@code duration} 当字符串给；两种都接受，都没有就留 null。 */
    @Nullable
    private static Double optDouble(@NonNull JSONObject json, @NonNull String key) {
        if (!json.has(key) || json.isNull(key)) {
            return null;
        }
        Object value = json.opt(key);
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value instanceof String text) {
            try {
                return Double.valueOf(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    public static final class Builder {

        private long connectTimeoutMillis = DEFAULT_CONNECT_TIMEOUT_MILLIS;
        private long readTimeoutMillis = DEFAULT_READ_TIMEOUT_MILLIS;
        private long writeTimeoutMillis = DEFAULT_WRITE_TIMEOUT_MILLIS;
        private int maxRetries = DEFAULT_MAX_RETRIES;
        private long initialRetryDelayMillis = DEFAULT_INITIAL_RETRY_DELAY_MILLIS;
        private long maxRetryDelayMillis = DEFAULT_MAX_RETRY_DELAY_MILLIS;

        private Builder() {
        }

        @NonNull
        public Builder connectTimeoutMillis(long connectTimeoutMillis) {
            this.connectTimeoutMillis = positive(connectTimeoutMillis, "connectTimeoutMillis");
            return this;
        }

        /** 两次读到数据之间允许的最长间隔，不是整次请求的总时限。 */
        @NonNull
        public Builder readTimeoutMillis(long readTimeoutMillis) {
            this.readTimeoutMillis = positive(readTimeoutMillis, "readTimeoutMillis");
            return this;
        }

        @NonNull
        public Builder writeTimeoutMillis(long writeTimeoutMillis) {
            this.writeTimeoutMillis = positive(writeTimeoutMillis, "writeTimeoutMillis");
            return this;
        }

        @NonNull
        public Builder maxRetries(int maxRetries) {
            if (maxRetries < 0) {
                throw new IllegalArgumentException("maxRetries must be >= 0");
            }
            this.maxRetries = maxRetries;
            return this;
        }

        @NonNull
        public Builder initialRetryDelayMillis(long initialRetryDelayMillis) {
            if (initialRetryDelayMillis < 0) {
                throw new IllegalArgumentException("initialRetryDelayMillis must be >= 0");
            }
            this.initialRetryDelayMillis = initialRetryDelayMillis;
            return this;
        }

        @NonNull
        public Builder maxRetryDelayMillis(long maxRetryDelayMillis) {
            if (maxRetryDelayMillis < 0) {
                throw new IllegalArgumentException("maxRetryDelayMillis must be >= 0");
            }
            this.maxRetryDelayMillis = maxRetryDelayMillis;
            return this;
        }

        @NonNull
        public YoWhisperSpeech build() {
            return new YoWhisperSpeech(LibCommonNetworkProvider.create(
                    connectTimeoutMillis,
                    readTimeoutMillis,
                    writeTimeoutMillis,
                    maxRetries,
                    initialRetryDelayMillis,
                    maxRetryDelayMillis,
                    false));
        }

        private static long positive(long value, String name) {
            if (value <= 0) {
                throw new IllegalArgumentException(name + " must be > 0");
            }
            return value;
        }
    }
}
