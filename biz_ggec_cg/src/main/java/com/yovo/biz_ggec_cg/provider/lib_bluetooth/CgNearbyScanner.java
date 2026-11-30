package com.yovo.biz_ggec_cg.provider.lib_bluetooth;

import com.yovo.biz_ggec_cg.api.CgScan;
import com.yovo.biz_ggec_cg.internal.center.port.CgNearbyPort;
import com.yovo.lib_bluetooth.api.BleScanSubscription;
import com.yovo.lib_bluetooth.api.YoBleClient;
import com.yovo.lib_bluetooth.model.ble.BleFailure;
import com.yovo.lib_bluetooth.model.ble.BleScanObserver;
import com.yovo.lib_bluetooth.model.ble.BleScanResult;

import java.util.UUID;

/** Nearby scan binding: filters CG01 by its BLE service UUID (fallback: advertising name contains CG). */
public final class CgNearbyScanner implements CgNearbyPort {

    private final YoBleClient client;
    private BleScanSubscription subscription;

    public CgNearbyScanner(YoBleClient client) {
        this.client = client;
    }

    @Override
    public void start(CgScan.Listener listener) {
        if (subscription != null) {
            return;
        }
        subscription = client.subscribeScan(new BleScanObserver() {
            @Override
            public void onDeviceFound(BleScanResult result) {
                listener.onFound(new CgScan.Nearby(
                        result.identity().deviceId().value(),
                        result.identity().advertisingName(),
                        result.rssi()));
            }

            @Override
            public void onScanStopped() {
                listener.onFinished();
            }

            @Override
            public void onScanFailed(BleFailure failure) {
                listener.onFailed(failure.code());
            }
        });
        subscription.setFrameFilter(CgNearbyScanner::matches);
    }

    @Override
    public void stop() {
        if (subscription != null) {
            subscription.cancel();
            subscription = null;
        }
    }

    @Override
    public boolean isScanning() {
        return client.isScanning();
    }

    private static boolean matches(BleScanResult result) {
        UUID service = UUID.fromString(CgScan.SERVICE_UUID);
        for (UUID uuid : result.scanRecord().serviceUuids()) {
            if (service.equals(uuid)) {
                return true;
            }
        }
        String name = result.identity().advertisingName();
        return name != null && name.toUpperCase().contains("CG");
    }
}
