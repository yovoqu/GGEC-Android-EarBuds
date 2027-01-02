package com.yovo.biz_ggec_record.internal.variant;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_ggec_record.internal.media.PendantMediaDebugSink;
import com.yovo.biz_ggec_record.provider.lib_common.log.RecordLog;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Debug-only passive file-capture sink writing {@code .pcm}, {@code .opus}, and
 * {@code _img_N.jpg} / {@code _img_N_crcfail.jpg} snapshots under {@link PendantRecordStorage}.
 */
public final class FileCapturePendantMediaDebugSink implements PendantMediaDebugSink {

    private static final String TAG = "YoRecordDebugSink";

    private final Context appContext;
    private volatile boolean active;
    @Nullable
    private File pcmFile;
    @Nullable
    private BufferedOutputStream pcmOut;
    @Nullable
    private BufferedOutputStream opusOut;
    private long pcmBytes;
    private long opusBytes;
    private int opusFrames;
    private int savedImages;

    public FileCapturePendantMediaDebugSink(@NonNull Context context) {
        Objects.requireNonNull(context, "context");
        Context app = context.getApplicationContext();
        this.appContext = app != null ? app : context;
    }

    @Override
    public boolean isActive() {
        return active;
    }

    @Override
    public synchronized void startSession(@NonNull String sessionPrefix) {
        stopSession();
        File file = PendantRecordStorage.newPcmFile(appContext, sessionPrefix);
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            RecordLog.w(TAG, "无法创建调试落盘目录 " + parent.getAbsolutePath());
            return;
        }
        try {
            pcmOut = new BufferedOutputStream(new FileOutputStream(file));
        } catch (IOException e) {
            RecordLog.w(TAG, "PCM 调试文件打开失败 " + file.getAbsolutePath() + ": " + e.getMessage());
            pcmOut = null;
            return;
        }
        pcmFile = file;
        pcmBytes = 0L;
        opusBytes = 0L;
        opusFrames = 0;
        savedImages = 0;
        openOpusFile(file);
        active = true;
        RecordLog.i(TAG, "PCM 调试文件 " + file.getAbsolutePath());
    }

    @Override
    public synchronized void onOpusPacket(@NonNull byte[] opusBytes) {
        if (!active || opusOut == null || opusBytes.length == 0) {
            return;
        }
        try {
            opusOut.write(opusBytes);
            this.opusBytes += opusBytes.length;
            opusFrames++;
        } catch (IOException e) {
            RecordLog.w(TAG, "Opus 调试写入失败: " + e.getMessage());
            closeQuietly(opusOut);
            opusOut = null;
        }
    }

    @Override
    public synchronized void onPcmFrame(@NonNull byte[] pcm16, int sampleRateHz) {
        if (!active || pcmOut == null || pcm16.length == 0) {
            return;
        }
        try {
            pcmOut.write(pcm16);
            pcmBytes += pcm16.length;
        } catch (IOException e) {
            RecordLog.w(TAG, "PCM 调试写入失败: " + e.getMessage());
            closeQuietly(pcmOut);
            pcmOut = null;
        }
    }

    @Override
    public synchronized void onJpegAssembled(@NonNull byte[] jpegBytes,
                                             boolean crcOk,
                                             int index,
                                             @Nullable Consumer<String> onSavedPath) {
        File audio = pcmFile;
        if (!active || audio == null || jpegBytes.length == 0) {
            return;
        }
        String suffix = crcOk
                ? "_img_" + index + ".jpg"
                : "_img_" + index + "_crcfail.jpg";
        File out = sibling(audio, suffix);
        try (FileOutputStream stream = new FileOutputStream(out)) {
            stream.write(jpegBytes);
        } catch (IOException e) {
            RecordLog.w(TAG, "JPEG 调试写入失败 " + out.getAbsolutePath() + ": " + e.getMessage());
            return;
        }
        savedImages++;
        RecordLog.i(TAG, "JPEG 已保存 bytes=" + jpegBytes.length
                + " crcOk=" + crcOk
                + " saved=" + savedImages
                + " file=" + out.getAbsolutePath());
        if (onSavedPath != null) {
            onSavedPath.accept(out.getAbsolutePath());
        }
    }

    @Override
    public synchronized void stopSession() {
        boolean wasActive = active;
        active = false;
        BufferedOutputStream closingOpus = opusOut;
        opusOut = null;
        if (closingOpus != null) {
            closeQuietly(closingOpus);
            RecordLog.i(TAG, "Opus 调试文件关闭 written=" + opusFrames
                    + " writtenBytes=" + opusBytes);
        }
        BufferedOutputStream closingPcm = pcmOut;
        pcmOut = null;
        if (closingPcm != null) {
            closeQuietly(closingPcm);
            long stereoDurationMs = pcmBytes * 1000L / (16_000L * 2 * 2);
            RecordLog.i(TAG, "PCM 调试文件关闭 bytes=" + pcmBytes
                    + " durationMs=" + stereoDurationMs
                    + " format=16kHz/2ch/16bit"
                    + " images=" + savedImages);
        } else if (wasActive) {
            RecordLog.i(TAG, "调试落盘会话结束 images=" + savedImages);
        }
        pcmFile = null;
        pcmBytes = 0L;
        opusBytes = 0L;
        opusFrames = 0;
        savedImages = 0;
    }

    private void openOpusFile(@NonNull File pcm) {
        File opusFile = sibling(pcm, ".opus");
        try {
            opusOut = new BufferedOutputStream(new FileOutputStream(opusFile));
            RecordLog.i(TAG, "Opus 调试文件 " + opusFile.getAbsolutePath());
        } catch (IOException e) {
            opusOut = null;
            RecordLog.w(TAG, "Opus 调试文件打开失败 " + opusFile.getAbsolutePath());
        }
    }

    private static void closeQuietly(@NonNull BufferedOutputStream out) {
        try {
            out.flush();
            out.close();
        } catch (IOException e) {
            RecordLog.w(TAG, "调试文件关闭失败: " + e.getMessage());
        }
    }

    @NonNull
    private static File sibling(@NonNull File pcm, @NonNull String extension) {
        File parent = pcm.getParentFile();
        String name = pcm.getName();
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        return new File(parent, stem + extension);
    }
}
