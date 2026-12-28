package com.yovo.lib_ai.provider.lib_common.network;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 统一 HTTP 请求模型（覆盖 JSON、原始字节、multipart、超时、幂等键与取消）。
 */
public final class AiHttpRequest {

    private final String method;
    private final String url;
    private final Map<String, String> headers;
    @Nullable
    private final String jsonBody;
    @Nullable
    private final byte[] rawBody;
    @Nullable
    private final String contentType;
    private final List<AiMultipartPart> multipartParts;
    @Nullable
    private final Long timeoutMillis;
    @Nullable
    private final String idempotencyKey;
    @Nullable
    private final AiCancellation cancellation;

    private AiHttpRequest(Builder builder) {
        this.method = builder.method;
        this.url = builder.url;
        this.headers = Collections.unmodifiableMap(new LinkedHashMap<>(builder.headers));
        this.jsonBody = builder.jsonBody;
        this.rawBody = builder.rawBody == null ? null : builder.rawBody.clone();
        this.contentType = builder.contentType;
        this.multipartParts = Collections.unmodifiableList(new ArrayList<>(builder.multipartParts));
        this.timeoutMillis = builder.timeoutMillis;
        this.idempotencyKey = builder.idempotencyKey;
        this.cancellation = builder.cancellation;
    }

    @NonNull
    public static Builder builder(@NonNull String method, @NonNull String url) {
        return new Builder(method, url);
    }

    @NonNull
    public String method() {
        return method;
    }

    @NonNull
    public String url() {
        return url;
    }

    @NonNull
    public Map<String, String> headers() {
        return headers;
    }

    @Nullable
    public String jsonBody() {
        return jsonBody;
    }

    @Nullable
    public byte[] rawBody() {
        return rawBody == null ? null : rawBody.clone();
    }

    @Nullable
    public String contentType() {
        return contentType;
    }

    @NonNull
    public List<AiMultipartPart> multipartParts() {
        return multipartParts;
    }

    @Nullable
    public Long timeoutMillis() {
        return timeoutMillis;
    }

    @Nullable
    public String idempotencyKey() {
        return idempotencyKey;
    }

    @Nullable
    public AiCancellation cancellation() {
        return cancellation;
    }

    public static final class Builder {
        private final String method;
        private final String url;
        private final Map<String, String> headers = new LinkedHashMap<>();
        @Nullable
        private String jsonBody;
        @Nullable
        private byte[] rawBody;
        @Nullable
        private String contentType;
        private final List<AiMultipartPart> multipartParts = new ArrayList<>();
        @Nullable
        private Long timeoutMillis;
        @Nullable
        private String idempotencyKey;
        @Nullable
        private AiCancellation cancellation;

        private Builder(@NonNull String method, @NonNull String url) {
            this.method = Objects.requireNonNull(method, "method");
            this.url = Objects.requireNonNull(url, "url");
        }

        @NonNull
        public Builder header(@NonNull String name, @NonNull String value) {
            headers.put(Objects.requireNonNull(name, "name"), Objects.requireNonNull(value, "value"));
            return this;
        }

        @NonNull
        public Builder headers(@Nullable Map<String, String> map) {
            if (map != null) {
                headers.putAll(map);
            }
            return this;
        }

        @NonNull
        public Builder jsonBody(@Nullable String jsonBody) {
            this.jsonBody = jsonBody;
            this.rawBody = null;
            this.multipartParts.clear();
            return this;
        }

        @NonNull
        public Builder rawBody(@Nullable byte[] rawBody, @Nullable String contentType) {
            this.rawBody = rawBody == null ? null : rawBody.clone();
            this.contentType = contentType;
            this.jsonBody = null;
            this.multipartParts.clear();
            return this;
        }

        @NonNull
        public Builder multipartParts(@NonNull List<AiMultipartPart> parts) {
            this.multipartParts.clear();
            this.multipartParts.addAll(Objects.requireNonNull(parts, "parts"));
            this.jsonBody = null;
            this.rawBody = null;
            return this;
        }

        @NonNull
        public Builder timeoutMillis(@Nullable Long timeoutMillis) {
            this.timeoutMillis = timeoutMillis;
            return this;
        }

        @NonNull
        public Builder idempotencyKey(@Nullable String idempotencyKey) {
            this.idempotencyKey = idempotencyKey;
            return this;
        }

        @NonNull
        public Builder cancellation(@Nullable AiCancellation cancellation) {
            this.cancellation = cancellation;
            return this;
        }

        @NonNull
        public AiHttpRequest build() {
            return new AiHttpRequest(this);
        }
    }
}
