package com.ggec.iot.domain.ai.port;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * 宿主本机相册持久化窄端口（纯 Java，隔离 Android MediaStore 实现，供 {@code provider} 与测试注入）。
 */
@FunctionalInterface
public interface AiAlbumImageSaver {

    record SaveResult(
            boolean saved,
            @NonNull String albumName,
            @Nullable String mediaUri,
            @Nullable String errorReason) {
    }

    @NonNull
    SaveResult saveJpeg(@NonNull byte[] imageBytes, @Nullable String caption);
}
