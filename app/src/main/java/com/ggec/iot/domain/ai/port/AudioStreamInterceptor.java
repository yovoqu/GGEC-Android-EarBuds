package com.ggec.iot.domain.ai.port;

import androidx.annotation.NonNull;

/**
 * Pure-Java interceptor SPI for upstream PCM16 audio streams.
 *
 * <p>Release builds bind directly to {@link #NO_OP} with zero extra threads or allocations.</p>
 */
public interface AudioStreamInterceptor {

    @FunctionalInterface
    interface FrameSink {
        void onPcm16(@NonNull byte[] pcm16, int sampleRateHz, long timestampMs);
    }

    interface InterceptedSink extends FrameSink, AutoCloseable {
        @Override
        default void close() {
        }
    }

    AudioStreamInterceptor NO_OP = (streamId, downstream) -> downstream::onPcm16;

    @NonNull
    InterceptedSink attach(@NonNull String streamId, @NonNull FrameSink downstream);
}
