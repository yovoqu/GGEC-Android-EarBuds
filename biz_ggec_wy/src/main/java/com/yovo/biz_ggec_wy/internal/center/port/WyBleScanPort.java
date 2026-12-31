package com.yovo.biz_ggec_wy.internal.center.port;

import androidx.annotation.NonNull;

import com.yovo.biz_ggec_wy.api.WyControl;

import java.util.function.Predicate;

/**
 * BLE scan abstraction port for discovering WY devices via BLE advertising.
 */
public interface WyBleScanPort {

    interface Listener {
        void onDeviceFound(@NonNull String bleName, @NonNull String address, int rssi, long timestampMillis);

        void onScanStopped();

        void onScanFailed(@NonNull WyControl.Failure failure);
    }

    /**
     * 启动扫描。{@code advertisingMatcher} 根据原始广播载荷（AD TLV bytes）判断该帧是否属于 WY 设备；
     * 命中后回调 {@link Listener#onDeviceFound}，传入扫描到的 BLE 设备名（未广播时为空串）。
     */
    void start(@NonNull Predicate<byte[]> advertisingMatcher,
               @NonNull Listener listener);

    void stop();

    boolean isScanning();

    void release();
}
