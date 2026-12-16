package com.ggec.iot.domain.device.usecase;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.device.center.DeviceScanner;
import com.ggec.iot.domain.device.model.DeviceFailure;
import com.ggec.iot.domain.device.model.ScanResult;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 扫描附近支持的设备（经纯 Java {@link DeviceScanner} 聚合多驱动结果）。
 */
public final class ScanDevices {

    private final DeviceScanner scanner;

    public ScanDevices(@NonNull DeviceScanner scanner) {
        this.scanner = Objects.requireNonNull(scanner, "scanner");
    }

    public void filterModels(@NonNull Set<String> modelIds) {
        scanner.filterModels(modelIds);
    }

    public void startBatch(@NonNull Consumer<List<ScanResult>> onResults,
                           @NonNull Consumer<DeviceFailure> onFailed,
                           @NonNull Runnable onFinished,
                           @NonNull Consumer<ScanResult> onRemoved) {
        scanner.startScanBatch(onResults, onFailed, onFinished, onRemoved);
    }

    public void stop() {
        scanner.stopScan();
    }

    public boolean isScanning() {
        return scanner.isScanning();
    }
}
