package com.ggec.iot.domain.ai.port;

import androidx.annotation.NonNull;

/**
 * Pure-Java interceptor SPI for upstream JPEG visual frame streams.
 *
 * <p>Release builds bind directly to {@link #NO_OP} with zero extra threads or allocations.</p>
 */
public interface VisualFrameInterceptor {

    @FunctionalInterface
    interface FrameSink {
        void onJpeg(@NonNull byte[] jpegBytes, long timestampMs);
    }

    interface InterceptedSink extends FrameSink, AutoCloseable {
        @Override
        default void close() {
        }
    }

    VisualFrameInterceptor NO_OP = (sourceId, downstream) -> downstream::onJpeg;

    @NonNull
    InterceptedSink attach(@NonNull String sourceId, @NonNull FrameSink downstream);
}
