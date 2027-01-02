package com.yovo.biz_ggec_record.internal.variant;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_ggec_record.api.RecordDevice;
import com.yovo.biz_ggec_record.internal.media.PendantMediaDebugSink;

import java.io.File;
import java.util.List;
import java.util.Objects;

/**
 * Release build-variant bindings for {@code :biz_ggec_record}.
 *
 * <p>All diagnostic capture sinks, debug storage APIs, debug product capabilities, and verbose
 * raw BLE hex packet logs are compiled out / no-op in release builds.</p>
 */
public final class RecordVariantBindings {

    private RecordVariantBindings() {
    }

    public static boolean isDebugFeaturesEnabled() {
        return false;
    }

    public static boolean isVerboseBleHexLoggingEnabled() {
        return false;
    }

    @NonNull
    public static List<RecordDevice.Feature> debugProductFeatures() {
        return List.of();
    }

    @NonNull
    public static PendantMediaDebugSink createMediaDebugSink(@NonNull Context context) {
        Objects.requireNonNull(context, "context");
        return PendantMediaDebugSink.NO_OP;
    }

    @Nullable
    public static File pendantStorageDirectory(@NonNull Context context) {
        Objects.requireNonNull(context, "context");
        return null;
    }

    @NonNull
    public static List<File> listPendantPcmFiles(@NonNull Context context) {
        Objects.requireNonNull(context, "context");
        return List.of();
    }

    @NonNull
    public static List<File> listPendantMediaFiles(@NonNull Context context) {
        Objects.requireNonNull(context, "context");
        return List.of();
    }

    public static int clearPendantStorage(@NonNull Context context) {
        Objects.requireNonNull(context, "context");
        return 0;
    }
}
