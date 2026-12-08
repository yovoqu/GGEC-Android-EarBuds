package com.yovo.biz_ggec_record.internal.media;

import android.content.Context;
import android.os.Environment;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_ggec_record.provider.lib_common.log.RecordLog;
import com.yovo.lib_ggec_audio.record.RecordFileName;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 挂件媒体落盘目录：优先公共 SD 卡根下 {@code GGECRecord/}，创建失败时回落应用外部 files/record。
 */
public final class PendantRecordStorage {

    private static final String TAG = "PendantStorage";
    public static final String PUBLIC_DIR_NAME = "GGECRecord";

    private PendantRecordStorage() {
    }

    @NonNull
    public static File resolveDir(@NonNull Context context) {
        File publicDir = publicDir();
        if (ensureDir(publicDir)) {
            return publicDir;
        }
        File fallback = appFallbackDir(context);
        ensureDir(fallback);
        RecordLog.w(TAG, "公共目录不可用，回落 " + fallback.getAbsolutePath());
        return fallback;
    }

    @NonNull
    public static File newPcmFile(@NonNull Context context, @Nullable String deviceCode) {
        File dir = resolveDir(context);
        String name = RecordFileName.build(deviceCode, RecordFileName.TYPE_STREAM,
                System.currentTimeMillis(), "pcm");
        return new File(dir, name);
    }

    @NonNull
    public static List<File> listPcmFiles(@NonNull Context context) {
        File dir = resolveDir(context);
        File[] files = dir.listFiles((d, name) -> name != null
                && name.toLowerCase(Locale.US).endsWith(".pcm"));
        if (files == null || files.length == 0) {
            return List.of();
        }
        List<File> out = new ArrayList<>(Arrays.asList(files));
        out.sort((a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        return Collections.unmodifiableList(out);
    }

    @NonNull
    public static File publicDir() {
        File root = Environment.getExternalStorageDirectory();
        return new File(root, PUBLIC_DIR_NAME);
    }

    @NonNull
    private static File appFallbackDir(@NonNull Context context) {
        File base = context.getExternalFilesDir(null);
        if (base == null) {
            base = context.getFilesDir();
        }
        return new File(base, "record");
    }

    private static boolean ensureDir(@Nullable File dir) {
        if (dir == null) {
            return false;
        }
        if (dir.isDirectory()) {
            return dir.canWrite();
        }
        return dir.mkdirs() && dir.isDirectory();
    }
}
