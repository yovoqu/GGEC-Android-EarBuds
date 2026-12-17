package com.ggec.iot.domain.ai.port;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * 语音通话音频路由状态快照。
 *
 * @param route               当前生效的路由（或已暂存的期望路由）
 * @param bluetoothAvailable  系统当前是否存在可用的蓝牙通话耳机（LE Audio / HFP SCO）
 * @param bluetoothDeviceName 当前可用蓝牙耳机设备名称；不可用或系统未提供时为 null
 */
public record AiAudioRouteSnapshot(
        @NonNull AiAudioRoute route,
        boolean bluetoothAvailable,
        @Nullable String bluetoothDeviceName) {

    public AiAudioRouteSnapshot(
            @NonNull AiAudioRoute route,
            boolean bluetoothAvailable,
            @Nullable String bluetoothDeviceName) {
        this.route = Objects.requireNonNull(route, "route");
        this.bluetoothAvailable = bluetoothAvailable;
        String trimmed = bluetoothDeviceName == null ? "" : bluetoothDeviceName.trim();
        this.bluetoothDeviceName = (!bluetoothAvailable || trimmed.isEmpty()) ? null : trimmed;
    }

    @NonNull
    public static AiAudioRouteSnapshot speaker() {
        return new AiAudioRouteSnapshot(AiAudioRoute.SPEAKER, false, null);
    }
}
