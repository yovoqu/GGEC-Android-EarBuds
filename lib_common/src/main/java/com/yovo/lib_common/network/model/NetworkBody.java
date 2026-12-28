package com.yovo.lib_common.network.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 不可变 HTTP 请求体描述。
 */
public final class NetworkBody {

    public enum Kind {
        EMPTY,
        BYTES,
        FILE,
        FORM,
        MULTIPART
    }

    public static final String CONTENT_TYPE_JSON = "application/json; charset=utf-8";
    public static final String CONTENT_TYPE_TEXT = "text/plain; charset=utf-8";
    public static final String CONTENT_TYPE_OCTET_STREAM = "application/octet-stream";

    private static final NetworkBody EMPTY =
            new NetworkBody(Kind.EMPTY, null, new byte[0], null, null, null);

    private final Kind kind;
    @Nullable
    private final String contentType;
    @Nullable
    private final byte[] bytes;
    @Nullable
    private final File file;
    @Nullable
    private final Map<String, String> formFields;
    @Nullable
    private final MultipartBodySpec multipart;

    private NetworkBody(
            @NonNull Kind kind,
            @Nullable String contentType,
            @Nullable byte[] bytes,
            @Nullable File file,
            @Nullable Map<String, String> formFields,
            @Nullable MultipartBodySpec multipart) {
        this.kind = kind;
        this.contentType = contentType;
        this.bytes = bytes;
        this.file = file;
        this.formFields = formFields;
        this.multipart = multipart;
    }

    @NonNull
    public static NetworkBody empty() {
        return EMPTY;
    }

    @NonNull
    public static NetworkBody json(@NonNull String json) {
        Objects.requireNonNull(json, "json");
        return text(json, CONTENT_TYPE_JSON);
    }

    @NonNull
    public static NetworkBody text(@NonNull String text, @Nullable String contentType) {
        Objects.requireNonNull(text, "text");
        String effective = (contentType == null || contentType.isBlank()) ? CONTENT_TYPE_TEXT : contentType;
        return new NetworkBody(Kind.BYTES, effective, text.getBytes(StandardCharsets.UTF_8), null, null, null);
    }

    @NonNull
    public static NetworkBody bytes(@NonNull byte[] bytes, @Nullable String contentType) {
        Objects.requireNonNull(bytes, "bytes");
        String effective = (contentType == null || contentType.isBlank()) ? CONTENT_TYPE_OCTET_STREAM : contentType;
        return new NetworkBody(Kind.BYTES, effective, bytes.clone(), null, null, null);
    }

    @NonNull
    public static NetworkBody file(@NonNull File file, @Nullable String contentType) {
        Objects.requireNonNull(file, "file");
        String effective = (contentType == null || contentType.isBlank()) ? CONTENT_TYPE_OCTET_STREAM : contentType;
        return new NetworkBody(Kind.FILE, effective, null, file, null, null);
    }

    @NonNull
    public static NetworkBody form(@NonNull Map<String, String> fields) {
        Objects.requireNonNull(fields, "fields");
        Map<String, String> copy = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : fields.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                copy.put(entry.getKey(), entry.getValue());
            }
        }
        return new NetworkBody(Kind.FORM, "application/x-www-form-urlencoded", null, null,
                Collections.unmodifiableMap(copy), null);
    }

    @NonNull
    public static NetworkBody multipart(@NonNull MultipartBodySpec spec) {
        Objects.requireNonNull(spec, "spec");
        return new NetworkBody(Kind.MULTIPART, "multipart/form-data; boundary=" + spec.boundary(),
                null, null, null, spec);
    }

    @NonNull
    public Kind kind() {
        return kind;
    }

    @Nullable
    public String contentType() {
        return contentType;
    }

    @Nullable
    public byte[] bytes() {
        return bytes == null ? null : bytes.clone();
    }

    @Nullable
    public File file() {
        return file;
    }

    @Nullable
    public Map<String, String> formFields() {
        return formFields;
    }

    @Nullable
    public MultipartBodySpec multipart() {
        return multipart;
    }
}
