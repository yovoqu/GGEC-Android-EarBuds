package com.yovo.biz_ggec_wy.provider.lib_bluetooth;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_ggec_wy.api.WyControl;
import com.yovo.biz_ggec_wy.internal.center.port.WyBleScanPort;
import com.yovo.lib_bluetooth.YoBluetoothSDK;
import com.yovo.lib_bluetooth.api.BleScanSubscription;
import com.yovo.lib_bluetooth.api.YoBleClient;
import com.yovo.lib_bluetooth.model.ble.BleErrorCode;
import com.yovo.lib_bluetooth.model.ble.BleFailure;
import com.yovo.lib_bluetooth.model.ble.BleScanObserver;
import com.yovo.lib_bluetooth.model.ble.BleScanResult;

import java.util.Locale;
import java.util.Objects;

/**
 * BLE scanner adapter for WY devices: subscribes to {@link YoBleClient} and filters
 * advertising packets by the unified BLE advertising name {@code GGEC CES}.
 */
public final class WyBleScanner implements WyBleScanPort {

    public static final String ADVERTISING_NAME = "GGEC CES";

    private final YoBleClient client;
    private final Object lock = new Object();

    @Nullable
    private BleScanSubscription subscription;
    private long generation;

    public WyBleScanner(@NonNull YoBleClient client) {
        this.client = Objects.requireNonNull(client, "client");
    }

    @NonNull
    public static WyBleScanner open(@NonNull Context context) {
        Context app = context.getApplicationContext();
        return new WyBleScanner(YoBluetoothSDK.ble(app != null ? app : context));
    }

    @Override
    public void start(@NonNull Listener listener) {
        Objects.requireNonNull(listener, "listener");
        stop();
        long current;
        synchronized (lock) {
            current = ++generation;
        }
        BleScanSubscription sub = client.subscribeScan(new BleScanObserver() {
            @Override
            public void onDeviceFound(@NonNull BleScanResult result) {
                if (!isCurrent(current)) {
                    return;
                }
                String name = result.identity().advertisingName();
                if (!matchesAdvertisingName(name)) {
                    return;
                }
                listener.onDeviceFound(
                        name.trim(),
                        result.identity().deviceId().value(),
                        result.rssi(),
                        result.observedAtMillis());
            }

            @Override
            public void onScanStopped() {
                if (isCurrent(current)) {
                    listener.onScanStopped();
                }
            }

            @Override
            public void onScanFailed(@NonNull BleFailure failure) {
                if (isCurrent(current)) {
                    listener.onScanFailed(mapFailure(failure));
                }
            }
        });
        synchronized (lock) {
            if (current != generation) {
                sub.cancel();
                return;
            }
            subscription = sub;
        }
        sub.setFrameFilter(result -> matchesAdvertisingName(result.identity().advertisingName()));
    }

    @Override
    public void stop() {
        BleScanSubscription current;
        synchronized (lock) {
            generation++;
            current = subscription;
            subscription = null;
        }
        if (current != null) {
            current.cancel();
        }
    }

    @Override
    public boolean isScanning() {
        return client.isScanning();
    }

    @Override
    public void release() {
        stop();
        client.release();
    }

    private boolean isCurrent(long candidate) {
        synchronized (lock) {
            return candidate == generation;
        }
    }

    static boolean matchesAdvertisingName(@Nullable String name) {
        return name != null && name.trim().toUpperCase(Locale.US).startsWith(ADVERTISING_NAME);
    }

    @NonNull
    private static WyControl.Failure mapFailure(@Nullable BleFailure failure) {
        if (failure == null) {
            return WyControl.Failure.INTERNAL_ERROR;
        }
        BleErrorCode code = failure.errorCode();
        if (code == BleErrorCode.BLUETOOTH_DISABLED) {
            return WyControl.Failure.BLUETOOTH_DISABLED;
        }
        if (code == BleErrorCode.PERMISSION_SCAN_DENIED
                || code == BleErrorCode.PERMISSION_CONNECT_DENIED
                || code == BleErrorCode.PERMISSION_LOCATION_DENIED) {
            return WyControl.Failure.PERMISSION_DENIED;
        }
        return WyControl.Failure.DEVICE_ERROR;
    }
}
