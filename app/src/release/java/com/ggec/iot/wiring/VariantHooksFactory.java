package com.ggec.iot.wiring;

import androidx.annotation.NonNull;

/**
 * Release build-variant hook factory returning the zero-overhead {@link AppVariantHooks#NO_OP}.
 */
public final class VariantHooksFactory {

    private VariantHooksFactory() {
    }

    @NonNull
    public static AppVariantHooks create() {
        return AppVariantHooks.NO_OP;
    }
}
