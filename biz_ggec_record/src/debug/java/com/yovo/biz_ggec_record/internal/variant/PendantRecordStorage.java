package com.yovo.biz_ggec_record.internal.variant;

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
 * Debug-only pendant media (AV debug PCM/Opus/JPEG) storage directory helper.
 * Prefers public SD card {@code GGECRecord/audioimg/}, falling back to app external files dir.
 */
public final class PendantRecordStorage {

    private static final String TAG = "PendantStorage";
    public static final String PUBLIC_DIR_NAME = "GGECRecord";
    public static final String AUDIO_IMG_DIR_NAME = "audioimg";

    private PendantRecordStorage() {
    }

    @NonNull
    public static File resolveDir(@NonNull Context context) {
        File publicDir = new File(publicDir(), AUDIO_IMG_DIR_NAME);
        if (ensureDir(publicDir)) {
            return publicDir;
        }
        File fallback = new File(appFallbackDir(context), AUDIO_IMG_DIR_NAME);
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

    /** AV 调试媒体（图片 + 音频）统一列表，按修改时间新→旧。 */
    @NonNull
    public static List<File> listMediaFiles(@NonNull Context context) {
        File dir = resolveDir(context);
        File[] files = dir.listFiles((d, name) -> name != null
                && (isImageName(name) || isAudioName(name)));
        if (files == null || files.length == 0) {
            return List.of();
        }
        List<File> out = new ArrayList<>(Arrays.asList(files));
        out.sort((a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        return Collections.unmodifiableList(out);
    }

    public static boolean isImageName(@Nullable String name) {
        if (name == null) {
            return false;
        }
        String lower = name.toLowerCase(Locale.US);
        return lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png");
    }

    public static boolean isAudioName(@Nullable String name) {
        if (name == null) {
            return false;
        }
        String lower = name.toLowerCase(Locale.US);
        // 音频 UI 列表只显示 .pcm，.opus 不展示。
        return lower.endsWith(".pcm");
    }

    /** 删除落盘目录下所有文件，返回删除数量。 */
    public static int deleteAll(@NonNull Context context) {
        File dir = resolveDir(context);
        File[] all = dir.listFiles();
        if (all == null) {
            return 0;
        }
        int deleted = 0;
        for (File f : all) {
            if (f != null && f.isFile() && f.delete()) {
                deleted++;
            }
        }
        return deleted;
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
        return new File(base, PUBLIC_DIR_NAME);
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
