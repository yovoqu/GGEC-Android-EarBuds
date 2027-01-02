package com.ggec.iot.platform.ai.media;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.IOException;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Objects;

/**
 * Android 作用域存储（MediaStore, minSdk 29）相册保存器：
 * 将 JPEG 图像原子写入系统相册 {@code Pictures/GGEC}，无需旧版 {@code WRITE_EXTERNAL_STORAGE} 权限。
 */
public final class AlbumImageSaver {

    public static final String ALBUM_NAME = "GGEC";
    private static final String MIME_JPEG = "image/jpeg";
    private static final int MAX_SLUG_LENGTH = 32;

    public record SaveResult(
            boolean saved,
            @NonNull String albumName,
            @Nullable String mediaUri,
            @Nullable String errorReason) {
    }

    private AlbumImageSaver() {
    }

    @NonNull
    public static SaveResult saveJpegToAlbum(
            @NonNull Context context,
            @NonNull byte[] imageBytes,
            @Nullable String caption) {
        Objects.requireNonNull(context, "context");
        if (imageBytes == null || imageBytes.length == 0) {
            return new SaveResult(false, ALBUM_NAME, null, "Image payload is empty");
        }

        ContentResolver resolver = context.getApplicationContext().getContentResolver();
        long nowMs = System.currentTimeMillis();
        String fileName = buildFileName(nowMs, caption);

        ContentValues values = new ContentValues();
        values.put(MediaStore.Images.Media.DISPLAY_NAME, fileName);
        values.put(MediaStore.Images.Media.MIME_TYPE, MIME_JPEG);
        values.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/" + ALBUM_NAME);
        values.put(MediaStore.Images.Media.DATE_TAKEN, nowMs);
        values.put(MediaStore.Images.Media.IS_PENDING, 1);

        Uri insertedUri = null;
        try {
            insertedUri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
            if (insertedUri == null) {
                return new SaveResult(false, ALBUM_NAME, null, "MediaStore insert returned null URI");
            }
            try (OutputStream out = resolver.openOutputStream(insertedUri)) {
                if (out == null) {
                    deleteQuietly(resolver, insertedUri);
                    return new SaveResult(false, ALBUM_NAME, null, "Unable to open MediaStore output stream");
                }
                out.write(imageBytes);
                out.flush();
            }
            ContentValues publish = new ContentValues();
            publish.put(MediaStore.Images.Media.IS_PENDING, 0);
            int updatedRows = resolver.update(insertedUri, publish, null, null);
            if (updatedRows <= 0) {
                deleteQuietly(resolver, insertedUri);
                return new SaveResult(false, ALBUM_NAME, null, "MediaStore publish update affected 0 rows");
            }
            return new SaveResult(true, ALBUM_NAME, insertedUri.toString(), null);
        } catch (IOException | RuntimeException ex) {
            if (insertedUri != null) {
                deleteQuietly(resolver, insertedUri);
            }
            String reason = ex.getMessage() != null && !ex.getMessage().isBlank()
                    ? ex.getMessage()
                    : ex.getClass().getSimpleName();
            return new SaveResult(false, ALBUM_NAME, null, reason);
        }
    }

    @NonNull
    static String buildFileName(long timestampMs, @Nullable String caption) {
        SimpleDateFormat fmt = new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US);
        String ts = fmt.format(new Date(Math.max(0L, timestampMs)));
        String slug = sanitizeSlug(caption);
        return slug.isEmpty()
                ? "GGEC_" + ts + ".jpg"
                : "GGEC_" + ts + "_" + slug + ".jpg";
    }

    @NonNull
    static String sanitizeSlug(@Nullable String caption) {
        if (caption == null || caption.isBlank()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(MAX_SLUG_LENGTH);
        boolean lastUnderscore = false;
        for (int i = 0; i < caption.length() && sb.length() < MAX_SLUG_LENGTH; i++) {
            char c = caption.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '-') {
                sb.append(c);
                lastUnderscore = false;
            } else if (!lastUnderscore && sb.length() > 0) {
                sb.append('_');
                lastUnderscore = true;
            }
        }
        int end = sb.length();
        while (end > 0 && (sb.charAt(end - 1) == '_' || sb.charAt(end - 1) == '-')) {
            end--;
        }
        return sb.substring(0, end);
    }

    private static void deleteQuietly(@NonNull ContentResolver resolver, @NonNull Uri uri) {
        try {
            resolver.delete(uri, null, null);
        } catch (RuntimeException ignored) {
            // Best-effort cleanup of unpublished pending MediaStore row.
        }
    }
}
