package com.ggec.iot.wiring;

import android.content.Context;

import androidx.annotation.NonNull;

import com.ggec.iot.debug.DebugMediaStreamHub;
import com.ggec.iot.domain.ai.port.AudioStreamInterceptor;
import com.ggec.iot.domain.ai.port.VisualFrameInterceptor;

/**
 * Debug build-variant hook factory wiring {@link DebugMediaStreamHub}, verbose diagnostics,
 * and local dev secret seeding. Excluded from release builds.
 */
public final class VariantHooksFactory {

    private VariantHooksFactory() {
    }

    @NonNull
    public static AppVariantHooks create() {
        DebugMediaStreamHub hub = new DebugMediaStreamHub();
        return new AppVariantHooks() {
            @NonNull
            @Override
            public AudioStreamInterceptor audioStreamInterceptor() {
                return hub;
            }

            @NonNull
            @Override
            public VisualFrameInterceptor visualFrameInterceptor() {
                return hub;
            }

            @Override
            public boolean verboseDiagnosticsEnabled() {
                return true;
            }

            @Override
            public boolean allowSeededDevSecrets() {
                return true;
            }

            @Override
            public void start(@NonNull Context appContext) {
                hub.start();
            }

            @Override
            public void release() {
                hub.release();
            }
        };
    }
}
