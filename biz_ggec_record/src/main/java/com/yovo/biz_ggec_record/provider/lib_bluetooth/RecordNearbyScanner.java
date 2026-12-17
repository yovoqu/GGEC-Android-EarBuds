package com.yovo.biz_ggec_record.provider.lib_bluetooth;

import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_ggec_record.api.RecordNearbyObserver;
import com.yovo.biz_ggec_record.api.RecordProductCatalog;
import com.yovo.biz_ggec_record.api.YoRecordNearby;
import com.yovo.biz_ggec_record.model.RecordNearbyDevice;
import com.yovo.biz_ggec_record.model.RecordScanFailure;
import com.yovo.biz_ggec_record.provider.lib_common.log.RecordLog;
import com.yovo.lib_bluetooth.api.YoBleClient;
import com.yovo.lib_bluetooth.model.ble.BleErrorCode;
import com.yovo.lib_bluetooth.model.ble.BleFailure;
import com.yovo.lib_bluetooth.model.ble.BleOperationHandle;
import com.yovo.lib_bluetooth.model.ble.BleScanObserver;
import com.yovo.lib_bluetooth.model.ble.BleScanResult;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 用 {@link YoBleClient#subscribeScan} 扫描附近 Record 设备。
 * 仅接受 BLE 广播名称以 {@code bes_ble} 或 {@code AI_PENDANT} 开头（忽略大小写）的设备。
 */
public final class RecordNearbyScanner implements YoRecordNearby {

    private static final String TAG = "RecordNearbyScanner";
    public static final String ADVERTISING_NAME_HINT = "bes_ble";
    public static final String ADVERTISING_NAME_HINT_AI_PENDANT = "AI_PENDANT";
    private static final String[] ADVERTISING_NAME_PREFIXES = {
            ADVERTISING_NAME_HINT, ADVERTISING_NAME_HINT_AI_PENDANT
    };

    private final YoBleClient client;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Object lock = new Object();
    private final Map<String, RecordNearbyDevice> devices = new LinkedHashMap<>();

    @NonNull
    private Set<String> modelFilter = Set.of();
    @Nullable
    private BleOperationHandle scanHandle;
    @Nullable
    private RecordNearbyObserver observer;

    public RecordNearbyScanner(@NonNull YoBleClient client) {
        this.client = Objects.requireNonNull(client, "client");
    }

    @Override
    public void filterModels(@NonNull Set<String> modelIds) {
        synchronized (lock) {
            modelFilter = Set.copyOf(Objects.requireNonNull(modelIds, "modelIds"));
            devices.entrySet().removeIf(entry -> !acceptsModelLocked(entry.getValue().modelId()));
        }
        publishSnapshot();
    }

    @Override
    public void start(@Nullable RecordNearbyObserver observer) {
        stop();
        this.observer = observer;
        synchronized (lock) {
            devices.clear();
        }
        if (!client.isBleSupported()) {
            RecordLog.w(TAG, "Scan start failed: BLE unsupported");
            dispatchFailure(RecordScanFailure.BLE_UNSUPPORTED);
            return;
        }
        if (!client.isAdapterEnabled()) {
            RecordLog.w(TAG, "Scan start failed: Bluetooth disabled");
            dispatchFailure(RecordScanFailure.BLUETOOTH_DISABLED);
            return;
        }
        RecordLog.i(TAG, "Scan started (filter name prefix \"bes_ble\" / \"AI_PENDANT\")");
        scanHandle = client.subscribeScan(new BleScanObserver() {
            @Override
            public void onDeviceFound(@NonNull BleScanResult result) {
                upsert(result);
            }

            @Override
            public void onScanResultLost(@NonNull BleScanResult lostResult) {
                remove(lostResult);
            }

            @Override
            public void onScanFailed(@NonNull BleFailure failure) {
                RecordLog.w(TAG, "Scan failed: " + failure.errorCode());
                dispatchFailure(mapFailure(failure.errorCode()));
            }
        });
    }

    @Override
    public void stop() {
        BleOperationHandle handle;
        synchronized (lock) {
            handle = scanHandle;
            scanHandle = null;
            devices.clear();
        }
        if (handle != null) {
            handle.cancel();
            RecordLog.i(TAG, "Scan stopped");
        }
        observer = null;
    }

    @Override
    public boolean isScanning() {
        synchronized (lock) {
            return scanHandle != null;
        }
    }

    private void upsert(@NonNull BleScanResult result) {
        String rawName = result.identity().advertisingName();
        String mac = result.identity().deviceId().value();
        if (!matchesAdvertisingName(rawName)) {
            RecordLog.d(TAG, "Scan skip name: name=" + rawName
                    + " mac=" + mac + " rssi=" + result.rssi());
            return;
        }
        if (mac == null || mac.isEmpty()) {
            RecordLog.d(TAG, "Scan skip empty mac: name=" + rawName);
            return;
        }
        String name = rawName == null ? "" : rawName;
        RecordNearbyDevice device = new RecordNearbyDevice(
                RecordProductCatalog.MODEL_AMBIQ, mac, name, result.rssi());
        boolean isNew;
        synchronized (lock) {
            if (!acceptsModelLocked(device.modelId())) {
                RecordLog.d(TAG, "Scan skip model filter: name=" + name
                        + " mac=" + mac + " model=" + device.modelId());
                return;
            }
            String key = mac.toUpperCase(Locale.US);
            isNew = !devices.containsKey(key);
            devices.put(key, device);
        }
        if (isNew) {
            RecordLog.i(TAG, "Scan found: name=" + name + " mac=" + mac
                    + " rssi=" + result.rssi() + " model=" + device.modelId());
        } else {
            RecordLog.d(TAG, "Scan update: name=" + name + " mac=" + mac
                    + " rssi=" + result.rssi());
        }
        publishSnapshot();
    }

    private void remove(@NonNull BleScanResult lost) {
        String mac = lost.identity().deviceId().value();
        if (mac == null || mac.isEmpty()) {
            return;
        }
        boolean removed;
        synchronized (lock) {
            removed = devices.remove(mac.toUpperCase(Locale.US)) != null;
        }
        if (removed) {
            RecordLog.i(TAG, "Scan lost: mac=" + mac);
            publishSnapshot();
        }
    }

    private boolean acceptsModelLocked(@NonNull String modelId) {
        return modelFilter.isEmpty() || modelFilter.contains(modelId);
    }

    static boolean matchesAdvertisingName(@Nullable String name) {
        if (name == null) {
            return false;
        }
        String lower = name.toLowerCase(Locale.US);
        for (String prefix : ADVERTISING_NAME_PREFIXES) {
            if (lower.startsWith(prefix.toLowerCase(Locale.US))) {
                return true;
            }
        }
        return false;
    }

    private void publishSnapshot() {
        List<RecordNearbyDevice> snapshotList;
        synchronized (lock) {
            snapshotList = sortedCopyLocked();
        }
        RecordNearbyObserver current = observer;
        if (current != null) {
            mainHandler.post(() -> current.onDevicesChanged(snapshotList));
        }
    }

    @NonNull
    private List<RecordNearbyDevice> sortedCopyLocked() {
        List<RecordNearbyDevice> list = new ArrayList<>(devices.values());
        list.sort(Comparator.comparingInt(RecordNearbyDevice::rssi).reversed());
        return list;
    }

    private void dispatchFailure(@NonNull RecordScanFailure failure) {
        RecordNearbyObserver current = observer;
        if (current != null) {
            mainHandler.post(() -> current.onScanFailed(failure));
        }
    }

    @NonNull
    private static RecordScanFailure mapFailure(@Nullable BleErrorCode errorCode) {
        if (errorCode == null) {
            return RecordScanFailure.FAILED;
        }
        return switch (errorCode) {
            case BLUETOOTH_DISABLED -> RecordScanFailure.BLUETOOTH_DISABLED;
            case PERMISSION_SCAN_DENIED, PERMISSION_CONNECT_DENIED, PERMISSION_ADVERTISE_DENIED,
                 PERMISSION_LOCATION_DENIED -> RecordScanFailure.PERMISSION_DENIED;
            case BLE_NOT_SUPPORTED, BLUETOOTH_NOT_SUPPORTED, SCAN_FEATURE_UNSUPPORTED ->
                    RecordScanFailure.BLE_UNSUPPORTED;
            case SCAN_THROTTLED -> RecordScanFailure.THROTTLED;
            default -> RecordScanFailure.FAILED;
        };
    }
}
