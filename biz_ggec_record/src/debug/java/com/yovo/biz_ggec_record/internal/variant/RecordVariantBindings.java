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
 * Debug build-variant bindings for {@code :biz_ggec_record}.
 *
 * <p>Enables passive diagnostic file capture, debug product capabilities, and verbose raw BLE
 * hex packet logging.</p>
 */
public final class RecordVariantBindings {

    private static final List<RecordDevice.Feature> DEBUG_PRODUCT_FEATURES = List.of(
            new RecordDevice.Feature(
                    RecordDevice.Capability.AV_PROTOCOL_DEBUG,
                    RecordDevice.Group.RECORD,
                    RecordDevice.Form.GATE));

    private RecordVariantBindings() {
    }

    public static boolean isDebugFeaturesEnabled() {
        return true;
    }

    public static boolean isVerboseBleHexLoggingEnabled() {
        return true;
    }

    @NonNull
    public static List<RecordDevice.Feature> debugProductFeatures() {
        return DEBUG_PRODUCT_FEATURES;
    }

    @NonNull
    public static PendantMediaDebugSink createMediaDebugSink(@NonNull Context context) {
        return new FileCapturePendantMediaDebugSink(Objects.requireNonNull(context, "context"));
    }

    @Nullable
    public static File pendantStorageDirectory(@NonNull Context context) {
        return PendantRecordStorage.resolveDir(Objects.requireNonNull(context, "context"));
    }

    @NonNull
    public static List<File> listPendantPcmFiles(@NonNull Context context) {
        return PendantRecordStorage.listPcmFiles(Objects.requireNonNull(context, "context"));
    }

    @NonNull
    public static List<File> listPendantMediaFiles(@NonNull Context context) {
        return PendantRecordStorage.listMediaFiles(Objects.requireNonNull(context, "context"));
    }

    public static int clearPendantStorage(@NonNull Context context) {
        return PendantRecordStorage.deleteAll(Objects.requireNonNull(context, "context"));
    }
}
