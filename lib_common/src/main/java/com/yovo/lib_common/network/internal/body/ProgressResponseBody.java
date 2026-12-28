package com.yovo.lib_common.network.internal.body;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_common.network.api.NetworkProgressListener;
import com.yovo.lib_common.network.model.NetworkProgress;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.ResponseBody;
import okio.Buffer;
import okio.BufferedSource;
import okio.ForwardingSource;
import okio.Okio;
import okio.Source;

/**
 * 下载进度包装 ResponseBody（参考 ProgressManager & Fast-Android-Networking）。
 * 使用 System.nanoTime() 以保持纯 JVM 兼容。
 */
public final class ProgressResponseBody extends ResponseBody {

    private final ResponseBody delegate;
    private final NetworkProgressListener listener;
    private final long refreshIntervalMillis;
    @Nullable
    private BufferedSource bufferedSource;

    public ProgressResponseBody(
            @NonNull ResponseBody delegate,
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
    public long contentLength() {
        return delegate.contentLength();
    }

    @NonNull
    @Override
    public BufferedSource source() {
        if (bufferedSource == null) {
            bufferedSource = Okio.buffer(new CountingSource(delegate.source()));
        }
        return bufferedSource;
    }

    private final class CountingSource extends ForwardingSource {
        private final long totalLength = delegate.contentLength();
        private final long startNanos = System.nanoTime();
        private long transferred;
        private long lastNotifyNanos;
        private boolean finished;

        CountingSource(Source delegate) {
            super(delegate);
            this.lastNotifyNanos = startNanos;
        }

        @Override
        public long read(@NonNull Buffer sink, long byteCount) throws IOException {
            long bytesRead = super.read(sink, byteCount);
            if (bytesRead > 0L) {
                transferred += bytesRead;
            }
            long now = System.nanoTime();
            boolean eof = bytesRead == -1L;
            boolean reachedEnd = totalLength > 0L && transferred >= totalLength;
            long elapsedSinceLastMs = TimeUnit.NANOSECONDS.toMillis(now - lastNotifyNanos);
            if ((eof && !finished) || elapsedSinceLastMs >= refreshIntervalMillis || (reachedEnd && !finished)) {
                long elapsedMs = TimeUnit.NANOSECONDS.toMillis(now - startNanos);
                long bps = elapsedMs > 0L ? (transferred * 1000L) / elapsedMs : transferred;
                boolean done = eof || reachedEnd;
                listener.onProgress(new NetworkProgress(transferred, totalLength, bps, elapsedMs, done));
                lastNotifyNanos = now;
                if (done) {
                    finished = true;
                }
            }
            return bytesRead;
        }
    }
}
