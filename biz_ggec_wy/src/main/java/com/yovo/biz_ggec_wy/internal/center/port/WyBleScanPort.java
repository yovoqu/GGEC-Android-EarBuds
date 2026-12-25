package com.yovo.biz_ggec_wy.internal.center.port;

import androidx.annotation.NonNull;

import com.yovo.biz_ggec_wy.api.WyControl;

import java.util.function.Function;

/**
 * BLE scan abstraction port for discovering WY devices via BLE advertising.
 */
public interface WyBleScanPort {

    interface Listener {
        void onDeviceFound(@NonNull String name, @NonNull String address, int rssi, long timestampMillis);

        void onScanStopped();

        void onScanFailed(@NonNull WyControl.Failure failure);
    }

    /**
     * 启动扫描。{@code advertisingNameExtractor} 从原始广播载荷（AD TLV bytes）提取
     * 可识别的设备名称；返回 {@code null} 表示该帧不匹配。
     */
    void start(@NonNull Function<byte[], String> advertisingNameExtractor,
               @NonNull Listener listener);

    void stop();

    boolean isScanning();

    void release();
}
