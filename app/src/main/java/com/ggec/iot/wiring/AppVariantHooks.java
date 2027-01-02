package com.ggec.iot.wiring;

import android.content.Context;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.port.AudioStreamInterceptor;
import com.ggec.iot.domain.ai.port.VisualFrameInterceptor;

/**
 * Build-variant capability hook contract supplied by {@link VariantHooksFactory} at the
 * composition root ({@link AppContainer}).
 *
 * <p>Release builds return {@link #NO_OP} directly with zero diagnostics overhead.</p>
 */
public interface AppVariantHooks {

    @NonNull
    default AudioStreamInterceptor audioStreamInterceptor() {
        return AudioStreamInterceptor.NO_OP;
    }

    @NonNull
    default VisualFrameInterceptor visualFrameInterceptor() {
        return VisualFrameInterceptor.NO_OP;
    }

    default boolean verboseDiagnosticsEnabled() {
        return false;
    }

    default boolean allowSeededDevSecrets() {
        return false;
    }

    default void start(@NonNull Context appContext) {
    }

    default void release() {
    }

    AppVariantHooks NO_OP = new AppVariantHooks() {
    };
}
