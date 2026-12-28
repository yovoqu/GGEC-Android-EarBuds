package com.yovo.lib_common.network.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 不可变的 Multipart 表单请求体描述，支持文本字段、字节数组和文件分片。
 */
public final class MultipartBodySpec {

    private final String boundary;
    private final List<Part> parts;

    private MultipartBodySpec(@NonNull String boundary, @NonNull List<Part> parts) {
        this.boundary = boundary;
        this.parts = Collections.unmodifiableList(new ArrayList<>(parts));
    }

    @NonNull
    public static Builder builder() {
        return new Builder();
    }

    @NonNull
    public String boundary() {
        return boundary;
    }

    @NonNull
    public List<Part> parts() {
        return parts;
    }

    public static final class Part {
        public enum Kind {
            TEXT,
            BYTES,
            FILE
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
        @Nullable
        private final File fileValue;

        private Part(
                @NonNull Kind kind,
                @NonNull String name,
                @Nullable String filename,
                @Nullable String contentType,
                @Nullable String textValue,
                @Nullable byte[] bytesValue,
                @Nullable File fileValue) {
            this.kind = kind;
            this.name = name;
            this.filename = filename;
            this.contentType = contentType;
            this.textValue = textValue;
            this.bytesValue = bytesValue == null ? null : bytesValue.clone();
            this.fileValue = fileValue;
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

        @Nullable
        public File fileValue() {
            return fileValue;
        }
    }

    public static final class Builder {
        private String boundary = "YoNet-" + UUID.randomUUID().toString().replace("-", "");
        private final List<Part> parts = new ArrayList<>();

        @NonNull
        public Builder boundary(@NonNull String boundary) {
            if (boundary == null || boundary.isBlank()) {
                throw new IllegalArgumentException("boundary must not be blank");
            }
            this.boundary = boundary;
            return this;
        }

        @NonNull
        public Builder addFormField(@NonNull String name, @NonNull String value) {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(value, "value");
            parts.add(new Part(Part.Kind.TEXT, name, null, null, value, null, null));
            return this;
        }

        @NonNull
        public Builder addBytesPart(
                @NonNull String name,
                @NonNull String filename,
                @NonNull byte[] bytes,
                @Nullable String contentType) {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(filename, "filename");
            Objects.requireNonNull(bytes, "bytes");
            parts.add(new Part(Part.Kind.BYTES, name, filename, contentType, null, bytes, null));
            return this;
        }

        @NonNull
        public Builder addFilePart(
                @NonNull String name,
                @NonNull File file,
                @Nullable String filename,
                @Nullable String contentType) {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(file, "file");
            String effectiveName = (filename == null || filename.isBlank()) ? file.getName() : filename;
            parts.add(new Part(Part.Kind.FILE, name, effectiveName, contentType, null, null, file));
            return this;
        }

        @NonNull
        public MultipartBodySpec build() {
            return new MultipartBodySpec(boundary, parts);
        }
    }
}
