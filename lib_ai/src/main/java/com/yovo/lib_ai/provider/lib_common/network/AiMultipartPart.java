package com.yovo.lib_ai.provider.lib_common.network;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * 统一的 Multipart 表单分片模型。
 */
public final class AiMultipartPart {

    public enum Kind {
        TEXT,
        BYTES
    }

    private final Kind kind;
    private final String name;
    @Nullable
    private final String filename;
    @Nullable
    private final String contentType;
    @Nullable
    private final String textValue;
    @Nullable
    private final byte[] bytesValue;

    private AiMultipartPart(
            @NonNull Kind kind,
            @NonNull String name,
            @Nullable String filename,
            @Nullable String contentType,
            @Nullable String textValue,
            @Nullable byte[] bytesValue) {
        this.kind = kind;
        this.name = Objects.requireNonNull(name, "name");
        this.filename = filename;
        this.contentType = contentType;
        this.textValue = textValue;
        this.bytesValue = bytesValue == null ? null : bytesValue.clone();
    }

    @NonNull
    public static AiMultipartPart text(@NonNull String name, @NonNull String value) {
        return new AiMultipartPart(Kind.TEXT, name, null, null, Objects.requireNonNull(value, "value"), null);
    }

    @NonNull
    public static AiMultipartPart bytes(
            @NonNull String name,
            @NonNull String filename,
            @NonNull byte[] bytes,
            @Nullable String contentType) {
        return new AiMultipartPart(
                Kind.BYTES,
                name,
                Objects.requireNonNull(filename, "filename"),
                contentType,
                null,
                Objects.requireNonNull(bytes, "bytes"));
    }

    @NonNull
    public Kind kind() {
        return kind;
    }

    @NonNull
    public String name() {
        return name;
    }

    @Nullable
    public String filename() {
        return filename;
    }

    @Nullable
    public String contentType() {
        return contentType;
    }

    @Nullable
    public String textValue() {
        return textValue;
    }

    @Nullable
    public byte[] bytesValue() {
        return bytesValue == null ? null : bytesValue.clone();
    }
}
