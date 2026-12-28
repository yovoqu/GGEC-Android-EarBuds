package com.yovo.lib_common.network.internal.body;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.IOException;

import okhttp3.MediaType;
import okhttp3.RequestBody;
import okio.BufferedSink;
import okio.GzipSink;
import okio.Okio;

/**
 * GZIP 请求体压缩包装（参考 Fast-Android-Networking GzipRequestInterceptor）。
 */
public final class GzipRequestBody extends RequestBody {

    private final RequestBody delegate;

    public GzipRequestBody(@NonNull RequestBody delegate) {
        this.delegate = delegate;
    }

    @Nullable
    @Override
    public MediaType contentType() {
        return delegate.contentType();
    }

    @Override
    public long contentLength() {
        return -1L;
    }

    @Override
    public void writeTo(@NonNull BufferedSink sink) throws IOException {
        try (BufferedSink gzipSink = Okio.buffer(new GzipSink(sink))) {
            delegate.writeTo(gzipSink);
            gzipSink.flush();
        }
    }
}
