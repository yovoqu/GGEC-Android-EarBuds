package com.yovo.lib_common.network.internal.body;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_common.network.model.MultipartBodySpec;
import com.yovo.lib_common.network.model.NetworkBody;
import com.yovo.lib_common.network.model.NetworkRequest;

import java.util.Map;

import okhttp3.FormBody;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.RequestBody;

/**
 * 将 {@link NetworkBody} 转换为 OkHttp {@link RequestBody}，支持 GZIP 与上传进度包装。
 */
public final class OkHttpBodyConverter {

    private static final RequestBody EMPTY_BODY = RequestBody.create(new byte[0], null);

    private OkHttpBodyConverter() {
    }

    @Nullable
    public static RequestBody toOkHttpBody(
            @NonNull NetworkRequest request,
            long progressRefreshIntervalMillis) {
        NetworkBody spec = request.body();
        RequestBody body = convert(spec);
        if (body == null) {
            return request.method().requiresBody() ? EMPTY_BODY : null;
        }
        if (request.gzipRequest()) {
            body = new GzipRequestBody(body);
        }
        if (request.uploadProgressListener() != null) {
            body = new ProgressRequestBody(body, request.uploadProgressListener(), progressRefreshIntervalMillis);
        }
        return body;
    }

    @Nullable
    private static RequestBody convert(@Nullable NetworkBody spec) {
        if (spec == null) {
            return null;
        }
        return switch (spec.kind()) {
            case EMPTY -> EMPTY_BODY;
            case BYTES -> {
                byte[] bytes = spec.bytes();
                MediaType mediaType = parseMediaType(spec.contentType());
                yield RequestBody.create(bytes == null ? new byte[0] : bytes, mediaType);
            }
            case FILE -> {
                MediaType mediaType = parseMediaType(spec.contentType());
                if (spec.file() == null) {
                    throw new IllegalArgumentException("FILE body requires non-null file");
                }
                yield RequestBody.create(spec.file(), mediaType);
            }
            case FORM -> {
                FormBody.Builder form = new FormBody.Builder();
                Map<String, String> fields = spec.formFields();
                if (fields != null) {
                    for (Map.Entry<String, String> entry : fields.entrySet()) {
                        form.add(entry.getKey(), entry.getValue());
                    }
                }
                yield form.build();
            }
            case MULTIPART -> toMultipart(spec.multipart());
        };
    }

    @NonNull
    private static RequestBody toMultipart(@Nullable MultipartBodySpec spec) {
        if (spec == null) {
            throw new IllegalArgumentException("MULTIPART body requires non-null spec");
        }
        MultipartBody.Builder builder = new MultipartBody.Builder(spec.boundary())
                .setType(MultipartBody.FORM);
        for (MultipartBodySpec.Part part : spec.parts()) {
            switch (part.kind()) {
                case TEXT -> builder.addFormDataPart(part.name(), part.textValue() == null ? "" : part.textValue());
                case BYTES -> {
                    byte[] bytes = part.bytesValue();
                    RequestBody partBody = RequestBody.create(
                            bytes == null ? new byte[0] : bytes, parseMediaType(part.contentType()));
                    builder.addFormDataPart(part.name(), part.filename(), partBody);
                }
                case FILE -> {
                    if (part.fileValue() == null) {
                        throw new IllegalArgumentException("Multipart FILE part requires non-null file");
                    }
                    RequestBody partBody = RequestBody.create(
                            part.fileValue(), parseMediaType(part.contentType()));
                    builder.addFormDataPart(part.name(), part.filename(), partBody);
                }
            }
        }
        return builder.build();
    }

    @Nullable
    private static MediaType parseMediaType(@Nullable String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return null;
        }
        return MediaType.parse(contentType);
    }
}
