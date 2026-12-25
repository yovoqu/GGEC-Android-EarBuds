package com.yovo.biz_ggec_wy.internal.center.port;

import androidx.annotation.NonNull;

import com.yovo.biz_ggec_wy.api.WyControl;

import java.util.function.Predicate;

/**
 * BLE scan abstraction port for discovering WY devices via BLE advertising.
 */
public interface WyBleScanPort {

    interface Listener {
        void onDeviceFound(@NonNull String name, @NonNull String address, int rssi, long timestampMillis);

        void onScanStopped();

        void onScanFailed(@NonNull WyControl.Failure failure);
    }

    void start(@NonNull Predicate<String> advertisingNameFilter, @NonNull Listener listener);

    void stop();

    boolean isScanning();

    void release();
}
