package com.yovo.biz_ggec_record.internal.media;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.function.Consumer;

/**
 * Optional passive diagnostic file-capture tap attached to {@link PendantMediaRecorder}.
 *
 * <p>Implementations must remain purely passive and must never alter production media streaming
 * state, throw uncaught exceptions onto the media worker thread, or drop live media frames.</p>
 */
public interface PendantMediaDebugSink {

    boolean isActive();

    void startSession(@NonNull String sessionPrefix);

    void onOpusPacket(@NonNull byte[] opusBytes);

    void onPcmFrame(@NonNull byte[] pcm16, int sampleRateHz);

    void onJpegAssembled(@NonNull byte[] jpegBytes,
                         boolean crcOk,
                         int index,
                         @Nullable Consumer<String> onSavedPath);

    void stopSession();

    /** Singleton no-op implementation used in release builds and pure in-memory streaming. */
    PendantMediaDebugSink NO_OP = new PendantMediaDebugSink() {
        @Override
        public boolean isActive() {
            return false;
        }

        @Override
        public void startSession(@NonNull String sessionPrefix) {
        }

        @Override
        public void onOpusPacket(@NonNull byte[] opusBytes) {
        }

        @Override
        public void onPcmFrame(@NonNull byte[] pcm16, int sampleRateHz) {
        }

        @Override
        public void onJpegAssembled(@NonNull byte[] jpegBytes,
                                     boolean crcOk,
                                     int index,
                                     @Nullable Consumer<String> onSavedPath) {
        }

        @Override
        public void stopSession() {
        }
    };
}
