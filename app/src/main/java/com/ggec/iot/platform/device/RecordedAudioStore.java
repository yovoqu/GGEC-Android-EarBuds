package com.ggec.iot.platform.device;

import android.content.Context;
import android.os.Environment;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.record.model.RecordedAudioFile;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * 会议录音的文件存储：目录定位与列举。文件 IO 收敛在 platform 层，UI 只拿 {@link RecordedAudioFile}。
 *
 * <p>放公共 SD 卡 {@code /sdcard/GGECRecord/audio}（会议录音专用目录），创建失败回落应用外部私有目录。
 */
public final class RecordedAudioStore {

    private static final String PUBLIC_DIR_NAME = "GGECRecord";
    private static final String AUDIO_DIR_NAME = "audio";

    private RecordedAudioStore() {
    }

    /** 下载目录绝对路径（公共 SD 卡 GGECRecord/audio，失败回落私有）。 */
    @NonNull
    public static String downloadDirPath(@NonNull Context context) {
        File publicDir = new File(new File(Environment.getExternalStorageDirectory(), PUBLIC_DIR_NAME),
                AUDIO_DIR_NAME);
        if (ensureDir(publicDir)) {
            return publicDir.getAbsolutePath();
        }
        File base = context.getExternalFilesDir(null);
        if (base == null) {
            base = context.getFilesDir();
        }
        File fallback = new File(new File(base, PUBLIC_DIR_NAME), AUDIO_DIR_NAME);
        ensureDir(fallback);
        return fallback.getAbsolutePath();
    }

    /** 列出下载目录下的 PCM 文件（仅 .pcm），按修改时间新→旧。 */
    @NonNull
    public static List<RecordedAudioFile> listDownloaded(@NonNull Context context) {
        File dir = new File(downloadDirPath(context));
        File[] all = dir.listFiles();
        if (all == null || all.length == 0) {
            return new ArrayList<>();
        }
        List<File> sorted = new ArrayList<>(Arrays.asList(all));
        sorted.removeIf(f -> f == null || !f.isFile() || !isPcmName(f.getName()));
        sorted.sort((a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        List<RecordedAudioFile> out = new ArrayList<>(sorted.size());
        for (File f : sorted) {
            out.add(new RecordedAudioFile(f.getName(), f.getAbsolutePath(), f.length(),
                    f.lastModified()));
        }
        return out;
    }

    /** 会议录音列表只展示 PCM 文件。 */
    private static boolean isPcmName(@NonNull String name) {
        return name.toLowerCase(Locale.US).endsWith(".pcm");
    }

    /** 删除下载目录下所有文件，返回删除数量。 */
    public static int deleteAll(@NonNull Context context) {
        File dir = new File(downloadDirPath(context));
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

    private static boolean ensureDir(@NonNull File dir) {
        if (dir.isDirectory()) {
            return dir.canWrite();
        }
        return dir.mkdirs() && dir.isDirectory();
    }
}
