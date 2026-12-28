package com.yovo.lib_common.network.internal.body;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_common.network.api.NetworkProgressListener;
import com.yovo.lib_common.network.model.NetworkProgress;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.RequestBody;
import okio.Buffer;
import okio.BufferedSink;
import okio.ForwardingSink;
import okio.Okio;
import okio.Sink;

/**
 * 上传进度包装 RequestBody（参考 ProgressManager & Fast-Android-Networking）。
 * 使用 System.nanoTime() 以保持纯 JVM 兼容。
 */
public final class ProgressRequestBody extends RequestBody {

    private final RequestBody delegate;
    private final NetworkProgressListener listener;
    private final long refreshIntervalMillis;

    public ProgressRequestBody(
            @NonNull RequestBody delegate,
            @NonNull NetworkProgressListener listener,
            long refreshIntervalMillis) {
        this.delegate = delegate;
        this.listener = listener;
        this.refreshIntervalMillis = Math.max(0L, refreshIntervalMillis);
    }

    @Nullable
    @Override
    public MediaType contentType() {
        return delegate.contentType();
    }

    @Override
    public long contentLength() throws IOException {
        return delegate.contentLength();
    }

    @Override
    public void writeTo(@NonNull BufferedSink sink) throws IOException {
        long totalLength = -1L;
        try {
            totalLength = contentLength();
        } catch (IOException ignored) {
            // Leave totalLength as -1 if unknown.
        }
        CountingSink countingSink = new CountingSink(sink, totalLength);
        BufferedSink bufferedSink = Okio.buffer(countingSink);
        delegate.writeTo(bufferedSink);
        bufferedSink.flush();
        countingSink.finish();
    }

    private final class CountingSink extends ForwardingSink {
        private final long totalLength;
        private final long startNanos = System.nanoTime();
        private long transferred;
        private long lastNotifyNanos;
        private boolean finished;

        CountingSink(Sink delegate, long totalLength) {
            super(delegate);
            this.totalLength = totalLength;
            this.lastNotifyNanos = startNanos;
        }

        @Override
        public void write(@NonNull Buffer source, long byteCount) throws IOException {
            super.write(source, byteCount);
            transferred += byteCount;
            long now = System.nanoTime();
            long elapsedSinceLastMs = TimeUnit.NANOSECONDS.toMillis(now - lastNotifyNanos);
            boolean reachedEnd = totalLength > 0L && transferred >= totalLength;
            if (elapsedSinceLastMs >= refreshIntervalMillis || reachedEnd) {
                emit(now, reachedEnd);
                lastNotifyNanos = now;
                if (reachedEnd) {
                    finished = true;
                }
            }
        }

        void finish() {
            if (!finished) {
                finished = true;
                emit(System.nanoTime(), true);
            }
        }

        private void emit(long nowNanos, boolean done) {
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(nowNanos - startNanos);
            long bps = elapsedMs > 0L ? (transferred * 1000L) / elapsedMs : transferred;
            listener.onProgress(new NetworkProgress(transferred, totalLength, bps, elapsedMs, done));
        }
    }
}
