package com.ggec.iot.provider.biz_ggec_record.device;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.device.model.BatterySnapshot;
import com.ggec.iot.domain.device.model.ConnectSettlement;
import com.ggec.iot.domain.device.model.ConnectionState;
import com.ggec.iot.domain.device.model.ControlValue;
import com.ggec.iot.domain.device.model.DeviceAction;
import com.ggec.iot.domain.device.model.DeviceExtras;
import com.ggec.iot.domain.device.model.DeviceFailure;
import com.ggec.iot.domain.device.model.DeviceSnapshot;
import com.ggec.iot.domain.device.model.DeviceState;
import com.ggec.iot.domain.device.model.DeviceTarget;
import com.ggec.iot.domain.device.model.DeviceWriteResult;
import com.ggec.iot.domain.device.model.ScanResult;
import com.ggec.iot.domain.device.model.WearState;
import com.ggec.iot.domain.device.port.DeviceLinkPort;
import com.ggec.iot.domain.device.port.Subscription;
import com.yovo.biz_ggec_record.api.RecordConnectionObserver;
import com.yovo.biz_ggec_record.api.RecordNearbyObserver;
import com.yovo.biz_ggec_record.api.RecordRuntime;
import com.yovo.biz_ggec_record.api.RecordSessionObserver;
import com.yovo.biz_ggec_record.api.YoRecordNearby;
import com.yovo.biz_ggec_record.model.RecordConnectionState;
import com.yovo.biz_ggec_record.model.RecordDeviceInfo;
import com.yovo.biz_ggec_record.model.RecordNearbyDevice;
import com.yovo.biz_ggec_record.model.RecordScanFailure;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Record 扫描与 BLE AV 链路适配：把 {@link RecordRuntime} 投影为 {@link DeviceLinkPort}，
 * 使 AI Record 作为独立设备接入 {@code DeviceSession} 与设备首页。
 */
public final class RecordDeviceLinkAdapter implements DeviceLinkPort {

    private final RecordRuntime runtime;
    private final YoRecordNearby nearby;
    private final CopyOnWriteArrayList<Consumer<DeviceSnapshot>> listeners =
            new CopyOnWriteArrayList<>();
    private final Object lock = new Object();

    private volatile DeviceSnapshot current = DeviceSnapshot.idle();
    private volatile boolean scanning;
    @Nullable
    private Consumer<List<ScanResult>> resultsSink;
    @Nullable
    private Consumer<DeviceFailure> failureSink;
    @Nullable
    private List<ScanResult> lastBatch = List.of();
    @NonNull
    private String targetModelId = "";
    @NonNull
    private String targetAddress = "";
    @NonNull
    private String targetName = "";
    @NonNull
    private ConnectionState connectionState = ConnectionState.IDLE;
    @NonNull
    private RecordDeviceInfo deviceInfo = RecordDeviceInfo.empty();
    @Nullable
    private Consumer<ConnectSettlement> connectSettlement;
    private boolean sawConnecting;
    private final RecordSessionObserver sessionObserver = new RecordSessionObserver() {
        @Override
        public void onDeviceInfoUpdated(@NonNull RecordDeviceInfo info) {
            synchronized (lock) {
                deviceInfo = info;
                current = buildSnapshotLocked();
            }
            publishSnapshot();
        }
    };
    private final RecordConnectionObserver connectionObserver = new RecordConnectionObserver() {
        @Override
        public void onConnectionStateChanged(@NonNull RecordConnectionState state) {
            Consumer<ConnectSettlement> settled = null;
            ConnectSettlement outcome = null;
            synchronized (lock) {
                if (connectSettlement != null) {
                    if (state == RecordConnectionState.CONNECTING
                            || state == RecordConnectionState.CONNECTED) {
                        sawConnecting = true;
                    }
                    if (state == RecordConnectionState.DISCONNECTED && !sawConnecting) {
                        return;
                    }
                }
                connectionState = mapConnectionState(state);
                current = buildSnapshotLocked();
                if (state == RecordConnectionState.READY && connectSettlement != null) {
                    settled = connectSettlement;
                    connectSettlement = null;
                    sawConnecting = false;
                    outcome = new ConnectSettlement.Ready();
                } else if (state == RecordConnectionState.DISCONNECTED
                        && connectSettlement != null) {
                    settled = connectSettlement;
                    connectSettlement = null;
                    sawConnecting = false;
                    outcome = new ConnectSettlement.Failed(DeviceFailure.DEVICE_ERROR);
                }
            }
            publishSnapshot();
            if (settled != null) {
                settled.accept(outcome);
            }
        }

        @Override
        public void onConnectionFailed(@NonNull String message) {
            Consumer<ConnectSettlement> settled;
            synchronized (lock) {
                connectionState = ConnectionState.DISCONNECTED;
                current = buildSnapshotLocked();
                settled = connectSettlement;
                connectSettlement = null;
            }
            publishSnapshot();
            if (settled != null) {
                settled.accept(new ConnectSettlement.Failed(DeviceFailure.DEVICE_ERROR));
            }
        }
    };

    public RecordDeviceLinkAdapter(@NonNull RecordRuntime runtime) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.nearby = runtime.nearby();
        this.runtime.client().addConnectionObserver(connectionObserver);
        this.runtime.client().addSessionObserver(sessionObserver);
    }

    @NonNull
    @Override
    public DeviceSnapshot snapshot() {
        return current;
    }

    @NonNull
    @Override
    public Subscription observe(@NonNull Consumer<DeviceSnapshot> listener) {
        Objects.requireNonNull(listener, "listener");
        listeners.add(listener);
        listener.accept(current);
        return () -> listeners.remove(listener);
    }

    @Override
    public void connect(@NonNull DeviceTarget target, @NonNull Consumer<ConnectSettlement> onSettled) {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(onSettled, "onSettled");
        String address = target.id().address();
        String name = !target.name().isEmpty() ? target.name() : target.id().modelId();
        synchronized (lock) {
            targetModelId = target.id().modelId();
            targetAddress = address;
            targetName = name;
            connectionState = ConnectionState.CONNECTING;
            deviceInfo = RecordDeviceInfo.empty();
            connectSettlement = onSettled;
            sawConnecting = false;
            current = buildSnapshotLocked();
        }
        publishSnapshot();
        runtime.client().connect(address, name);
    }

    @Override
    public void disconnect() {
        synchronized (lock) {
            connectSettlement = null;
            sawConnecting = false;
            connectionState = ConnectionState.IDLE;
            deviceInfo = RecordDeviceInfo.empty();
            targetModelId = "";
            targetAddress = "";
            targetName = "";
            current = DeviceSnapshot.idle();
        }
        runtime.client().disconnect();
    }

    @Override
    public void filterModels(@NonNull Set<String> modelIds) {
        nearby.filterModels(Objects.requireNonNull(modelIds, "modelIds"));
    }

    @Override
    public void startScanBatch(@NonNull Consumer<List<ScanResult>> onResults,
                               @NonNull Consumer<DeviceFailure> onFailed,
                               @NonNull Runnable onFinished,
                               @NonNull Consumer<ScanResult> onRemoved) {
        Objects.requireNonNull(onResults, "onResults");
        Objects.requireNonNull(onFailed, "onFailed");
        Objects.requireNonNull(onFinished, "onFinished");
        Objects.requireNonNull(onRemoved, "onRemoved");
        if (scanning) {
            return;
        }
        scanning = true;
        resultsSink = onResults;
        failureSink = onFailed;
        lastBatch = List.of();
        nearby.start(new RecordNearbyObserver() {
            @Override
            public void onDevicesChanged(@NonNull List<RecordNearbyDevice> devices) {
                List<ScanResult> batch = mapBatch(devices);
                List<ScanResult> previous = lastBatch;
                lastBatch = batch;
                for (ScanResult old : previous) {
                    boolean stillThere = false;
                    for (ScanResult next : batch) {
                        if (old.sameDevice(next)) {
                            stillThere = true;
                            break;
                        }
                    }
                    if (!stillThere) {
                        onRemoved.accept(old);
                    }
                }
                onResults.accept(batch);
            }

            @Override
            public void onScanFailed(@NonNull RecordScanFailure failure) {
                scanning = false;
                resultsSink = null;
                Consumer<DeviceFailure> sink = failureSink;
                failureSink = null;
                if (sink != null) {
                    sink.accept(mapFailure(failure));
                }
                onFinished.run();
            }
        });
    }

    @Override
    public void stopScan() {
        if (!scanning && !nearby.isScanning()) {
            return;
        }
        nearby.stop();
        scanning = false;
        resultsSink = null;
        failureSink = null;
        lastBatch = List.of();
    }

    @Override
    public boolean isScanning() {
        return scanning || nearby.isScanning();
    }

    @Override
    public void write(@NonNull String capabilityId, @NonNull ControlValue value,
                      @NonNull Consumer<DeviceWriteResult> callback) {
        if (!runtime.client().isReady()) {
            callback.accept(new DeviceWriteResult.Failed(DeviceFailure.NOT_READY));
            return;
        }
        if ("WEAR_DETECT".equals(capabilityId) && value instanceof ControlValue.Toggle toggle) {
            runtime.client().setHallDetection(toggle.enabled());
            callback.accept(new DeviceWriteResult.Ok());
            return;
        }
        callback.accept(new DeviceWriteResult.Failed(DeviceFailure.UNSUPPORTED_CAPABILITY));
    }

    @Override
    public void perform(@NonNull DeviceAction action,
                        @NonNull Consumer<DeviceWriteResult> callback) {
        if (!runtime.client().isReady()) {
            callback.accept(new DeviceWriteResult.Failed(DeviceFailure.NOT_READY));
            return;
        }
        if (action instanceof DeviceAction.Reboot) {
            runtime.client().factoryReset();
            callback.accept(new DeviceWriteResult.Ok());
            return;
        }
        callback.accept(new DeviceWriteResult.Failed(DeviceFailure.UNSUPPORTED_CAPABILITY));
    }

    @Override
    public void close() {
        stopScan();
        runtime.client().removeConnectionObserver(connectionObserver);
        runtime.client().removeSessionObserver(sessionObserver);
        listeners.clear();
        runtime.close();
    }

    @NonNull
    private DeviceSnapshot buildSnapshotLocked() {
        if (connectionState == ConnectionState.IDLE || targetModelId.isEmpty()) {
            return DeviceSnapshot.idle();
        }
        BatterySnapshot battery = deviceInfo.battery() >= 0
                ? BatterySnapshot.wholeDevice(deviceInfo.battery(), deviceInfo.charger() == 1)
                : BatterySnapshot.unknown();
        Map<String, ControlValue> values = new LinkedHashMap<>();
        if (deviceInfo.hallDetection() >= 0) {
            values.put("WEAR_DETECT", new ControlValue.Toggle(deviceInfo.hallDetection() == 1));
        }
        String displayName = !deviceInfo.btName().isEmpty() ? deviceInfo.btName() : targetName;
        String bleAddress = !targetAddress.isEmpty() ? targetAddress : deviceInfo.btAddr();
        long totalMb = deviceInfo.storageTotalMb() > 0L ? deviceInfo.storageTotalMb() : -1L;
        long usedMb = totalMb > 0L ? deviceInfo.storageUsedMb() : -1L;
        long freeMb = totalMb > 0L ? deviceInfo.storageFreeMb() : -1L;
        DeviceExtras extras = new DeviceExtras(
                deviceInfo.sn(),
                deviceInfo.buildNo() > 0 ? deviceInfo.buildNo() : DeviceExtras.UNKNOWN_INT,
                deviceInfo.ispVersion(),
                deviceInfo.ispBuildNo() > 0 ? deviceInfo.ispBuildNo() : DeviceExtras.UNKNOWN_INT,
                deviceInfo.emmcFirmware(),
                totalMb,
                usedMb,
                freeMb,
                deviceInfo.temperature());
        return new DeviceSnapshot(
                connectionState,
                targetModelId,
                battery,
                WearState.UNKNOWN,
                deviceInfo.firmware(),
                bleAddress,
                displayName,
                "",
                "",
                DeviceSnapshot.UNKNOWN_EAR_COLOR,
                new DeviceState(values),
                Optional.empty(),
                List.of(),
                extras);
    }

    private void publishSnapshot() {
        DeviceSnapshot snapshot = current;
        for (Consumer<DeviceSnapshot> listener : listeners) {
            listener.accept(snapshot);
        }
    }

    @NonNull
    private static ConnectionState mapConnectionState(@NonNull RecordConnectionState state) {
        return switch (state) {
            case CONNECTING, CONNECTED -> ConnectionState.CONNECTING;
            case READY -> ConnectionState.READY;
            case DISCONNECTED -> ConnectionState.DISCONNECTED;
            case IDLE -> ConnectionState.IDLE;
        };
    }

    @NonNull
    private static List<ScanResult> mapBatch(@NonNull List<RecordNearbyDevice> devices) {
        List<ScanResult> batch = new ArrayList<>(devices.size());
        for (RecordNearbyDevice device : devices) {
            batch.add(new ScanResult(
                    device.modelId(),
                    device.name(),
                    device.macAddress(),
                    device.rssi(),
                    ""));
        }
        return List.copyOf(batch);
    }

    @NonNull
    private static DeviceFailure mapFailure(@NonNull RecordScanFailure failure) {
        return switch (failure) {
            case BLUETOOTH_DISABLED -> DeviceFailure.BLUETOOTH_DISABLED;
            case PERMISSION_DENIED -> DeviceFailure.PERMISSION_DENIED;
            case BLE_UNSUPPORTED -> DeviceFailure.BLE_UNSUPPORTED;
            case THROTTLED -> DeviceFailure.SCAN_THROTTLED;
            case FAILED -> DeviceFailure.SCAN_FAILED;
        };
    }
}
