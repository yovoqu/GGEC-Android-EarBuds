package com.ggec.iot.provider.biz_ggec_record.device;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.device.model.BatterySnapshot;
import com.ggec.iot.domain.device.model.ConnectSettlement;
import com.ggec.iot.domain.device.model.ConnectionState;
import com.ggec.iot.domain.device.model.ControlValue;
import com.ggec.iot.domain.device.model.DeviceAction;
import com.ggec.iot.domain.device.model.DeviceFacts;
import com.ggec.iot.domain.device.model.DeviceFailure;
import com.ggec.iot.domain.device.model.DeviceSnapshot;
import com.ggec.iot.domain.device.model.DeviceState;
import com.ggec.iot.domain.device.model.DeviceTarget;
import com.ggec.iot.domain.device.model.DeviceInfoItem;
import com.ggec.iot.domain.device.model.DeviceInfoKey;
import com.ggec.iot.domain.device.model.DeviceWriteResult;
import com.ggec.iot.domain.device.model.RefreshScope;
import com.ggec.iot.domain.device.model.ScanResult;
import com.ggec.iot.domain.device.model.WearState;
import com.ggec.iot.domain.device.port.AgentEndpointPort;
import com.ggec.iot.domain.device.port.DeviceCapabilityCatalog;
import com.ggec.iot.domain.device.port.DeviceDriverPort;
import com.ggec.iot.domain.device.port.RecordPort;
import com.ggec.iot.domain.device.port.Subscription;
import com.yovo.biz_ggec_record.api.RecordControl;
import com.yovo.biz_ggec_record.api.RecordDevice;
import com.yovo.biz_ggec_record.api.RecordNearbyObserver;
import com.yovo.biz_ggec_record.api.RecordRuntime;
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
 * Record 录播挂件（AMBIQ / CG01）统一驱动实现（实现 {@link DeviceDriverPort}）。
 *
 * <p>消费 {@code biz_ggec_record} 规范化后的 {@code watch / fetchDeviceInfo / fetchRecordStatus / write / perform}，
 * 断连自动清空全部实时态，控制命令等待真实设备 ACK 回执。</p>
 */
public final class RecordDeviceDriver implements DeviceDriverPort {

    public static final String DRIVER_ID = "record";

    private final RecordRuntime runtime;
    private final DeviceCapabilityCatalog catalog;
    private final RecordPort recordPort;
    private final RecordAgentEndpoint agentEndpoint;
    private final Object lock = new Object();
    private final CopyOnWriteArrayList<Consumer<DeviceSnapshot>> listeners = new CopyOnWriteArrayList<>();
    private final Observer observer = new Observer();

    private volatile DeviceSnapshot current = DeviceSnapshot.idle();
    private String targetModelId = "";
    private String targetAddress = "";
    private String targetName = "";
    @Nullable
    private RecordDevice.Snapshot sessionSnapshot;
    @Nullable
    private Consumer<ConnectSettlement> connectSettlement;
    private boolean connectSawLink;
    @Nullable
    private Runnable scanFinishedCallback;

    public RecordDeviceDriver(@NonNull RecordRuntime runtime,
                              @NonNull DeviceCapabilityCatalog catalog,
                              @NonNull RecordPort recordPort,
                              @NonNull RecordAgentEndpoint agentEndpoint) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.recordPort = Objects.requireNonNull(recordPort, "recordPort");
        this.agentEndpoint = Objects.requireNonNull(agentEndpoint, "agentEndpoint");
        this.runtime.watch(observer);
    }

    @NonNull
    @Override
    public String driverId() {
        return DRIVER_ID;
    }

    @NonNull
    @Override
    public DeviceCapabilityCatalog catalog() {
        return catalog;
    }

    @NonNull
    @Override
    public RecordPort recordPort() {
        return recordPort;
    }

    @NonNull
    @Override
    public AgentEndpointPort agentEndpoint() {
        return agentEndpoint;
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
        listeners.addIfAbsent(listener);
        listener.accept(current);
        return () -> listeners.remove(listener);
    }

    @Override
    public void connect(@NonNull DeviceTarget target, @NonNull Consumer<ConnectSettlement> onSettled) {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(onSettled, "onSettled");
        String address = target.id().address();
        String name = !target.identity().bleName().isEmpty()
                ? target.identity().bleName()
                : target.id().modelId();
        synchronized (lock) {
            targetModelId = target.id().modelId();
            targetAddress = address;
            targetName = name;
            sessionSnapshot = null;
            connectSettlement = onSettled;
            connectSawLink = false;
            current = buildSnapshotLocked();
        }
        runtime.client().connect(address, target.id().modelId());
    }

    @Override
    public void disconnect() {
        synchronized (lock) {
            connectSettlement = null;
            connectSawLink = false;
            targetModelId = "";
            targetAddress = "";
            targetName = "";
            sessionSnapshot = null;
            current = DeviceSnapshot.idle();
        }
        runtime.client().disconnect();
    }

    @Override
    public void fetch(@NonNull RefreshScope scope, @NonNull Consumer<DeviceWriteResult> callback) {
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(callback, "callback");
        RecordControl.Callback recCb = result -> callback.accept(toWriteResult(result));
        switch (scope) {
            case CORE, ALL -> runtime.fetchDeviceInfo(recCb);
            case RECORD_STATUS -> runtime.fetchRecordStatus(recCb);
            case DUAL_CONNECTION, RECORD_LIST ->
                    callback.accept(new DeviceWriteResult.Failed(DeviceFailure.UNSUPPORTED_CAPABILITY));
        }
    }

    @Override
    public void writeWithProgress(@NonNull String capabilityId,
                                  @NonNull ControlValue value,
                                  @NonNull Runnable onStarted,
                                  @NonNull Consumer<DeviceWriteResult> callback) {
        RecordDevice.Capability cap = tryCapability(capabilityId);
        if (cap == null || !(value instanceof ControlValue.Toggle toggle)) {
            callback.accept(new DeviceWriteResult.Failed(DeviceFailure.UNSUPPORTED_CAPABILITY));
            return;
        }
        runtime.write(cap, new RecordControl.Value.Toggle(toggle.enabled()), new RecordControl.Callback() {
            @Override
            public void onStarted() {
                onStarted.run();
            }

            @Override
            public void onResult(@NonNull RecordControl.Outcome<Void> result) {
                callback.accept(toWriteResult(result));
            }
        });
    }

    @Override
    public void perform(@NonNull DeviceAction action, @NonNull Consumer<DeviceWriteResult> callback) {
        RecordControl.Callback recCb = result -> callback.accept(toWriteResult(result));
        if (action instanceof DeviceAction.Rename rename) {
            runtime.perform(new RecordControl.Action.Rename(rename.name()), recCb);
        } else if (action instanceof DeviceAction.SyncDeviceState) {
            runtime.fetchDeviceInfo(recCb);
        } else {
            callback.accept(new DeviceWriteResult.Failed(DeviceFailure.UNSUPPORTED_CAPABILITY));
        }
    }

    @Override
    public void filterModels(@NonNull Set<String> modelIds) {
        runtime.nearby().filterModels(modelIds);
    }

    @Override
    public void startScanBatch(@NonNull Consumer<List<ScanResult>> onResults,
                               @NonNull Consumer<DeviceFailure> onFailed,
                               @NonNull Runnable onFinished,
                               @NonNull Consumer<ScanResult> onRemoved) {
        synchronized (lock) {
            scanFinishedCallback = onFinished;
        }
        runtime.nearby().start(new RecordNearbyObserver() {
            @Override
            public void onDevicesChanged(@NonNull List<RecordNearbyDevice> devices) {
                List<ScanResult> mapped = new ArrayList<>(devices.size());
                for (RecordNearbyDevice device : devices) {
                    mapped.add(new ScanResult(
                            device.modelId(),
                            device.name(),
                            device.macAddress(),
                            device.rssi()));
                }
                onResults.accept(List.copyOf(mapped));
            }

            @Override
            public void onScanFailed(@NonNull RecordScanFailure failure) {
                onFailed.accept(toScanFailure(failure));
                finishScanLocked();
            }
        });
    }

    @Override
    public void stopScan() {
        runtime.nearby().stop();
        finishScanLocked();
    }

    @Override
    public boolean isScanning() {
        return runtime.nearby().isScanning();
    }

    @Override
    public void close() {
        runtime.unwatch(observer);
        runtime.nearby().stop();
        listeners.clear();
    }

    private void finishScanLocked() {
        Runnable finished;
        synchronized (lock) {
            finished = scanFinishedCallback;
            scanFinishedCallback = null;
        }
        if (finished != null) {
            finished.run();
        }
    }

    private void publish() {
        DeviceSnapshot next;
        synchronized (lock) {
            next = buildSnapshotLocked();
        }
        current = next;
        for (Consumer<DeviceSnapshot> listener : listeners) {
            listener.accept(next);
        }
    }

    @NonNull
    private DeviceSnapshot buildSnapshotLocked() {
        RecordDevice.Snapshot snap = sessionSnapshot;
        ConnectionState conn = toConnectionState(snap);
        if (conn != ConnectionState.READY || snap == null) {
            return new DeviceSnapshot(
                    conn,
                    targetModelId.isEmpty() ? null : targetModelId,
                    DeviceFacts.unknown(),
                    targetAddress,
                    targetName,
                    "",
                    "",
                    DeviceState.empty(),
                    Optional.empty(),
                    List.of());
        }
        RecordDeviceInfo info = snap.deviceInfo();
        BatterySnapshot battery = info.battery() >= 0
                ? BatterySnapshot.wholeDevice(info.battery(), info.charger() == 1)
                : BatterySnapshot.unknown();
        Map<String, ControlValue> values = new LinkedHashMap<>();
        if (info.hallDetection() >= 0) {
            values.put(RecordDevice.Capability.HALL_DETECTION.name(),
                    new ControlValue.Toggle(info.hallDetection() == 1));
        }
        if (info.touchDetection() >= 0) {
            values.put(RecordDevice.Capability.TOUCH_DETECTION.name(),
                    new ControlValue.Toggle(info.touchDetection() == 1));
        }
        List<DeviceInfoItem> attributes = new ArrayList<>();
        for (RecordDeviceInfo.AttributeField field : info.attributes()) {
            DeviceInfoKey key = switch (field.key()) {
                case SERIAL_NUMBER -> DeviceInfoKey.SERIAL_NUMBER;
                case STORAGE -> DeviceInfoKey.STORAGE;
            };
            RecordDeviceInfo.AttributeValue val = field.value();
            if (val instanceof RecordDeviceInfo.AttributeValue.Text t) {
                attributes.add(DeviceInfoItem.text(key, t.value()));
            } else if (val instanceof RecordDeviceInfo.AttributeValue.Storage s) {
                attributes.add(DeviceInfoItem.storage(key, s.usedMb(), s.totalMb(), s.freeMb()));
            }
        }
        List<DeviceInfoItem> versions = new ArrayList<>();
        for (RecordDeviceInfo.VersionField field : info.versions()) {
            DeviceInfoKey key = switch (field.key()) {
                case BUILD_NO -> DeviceInfoKey.BUILD_NO;
            };
            versions.add(DeviceInfoItem.text(key, field.value()));
        }
        DeviceFacts facts = new DeviceFacts(
                battery,
                WearState.UNKNOWN,
                info.temperature(),
                attributes,
                versions);
        String btName = !info.btName().isEmpty() ? info.btName() : targetName;
        return new DeviceSnapshot(
                conn,
                targetModelId.isEmpty() ? null : targetModelId,
                facts,
                targetAddress,
                btName,
                info.btAddr(),
                btName,
                new DeviceState(values),
                Optional.empty(),
                List.of());
    }

    private static ConnectionState toConnectionState(@Nullable RecordDevice.Snapshot snap) {
        if (snap == null) {
            return ConnectionState.IDLE;
        }
        return switch (snap.connection()) {
            case IDLE -> ConnectionState.IDLE;
            case CONNECTING -> ConnectionState.CONNECTING;
            case READY -> ConnectionState.READY;
            case DISCONNECTED -> ConnectionState.DISCONNECTED;
        };
    }

    @Nullable
    private static RecordDevice.Capability tryCapability(@NonNull String capabilityId) {
        if ("WEAR_DETECT".equals(capabilityId)) {
            return RecordDevice.Capability.HALL_DETECTION;
        }
        try {
            return RecordDevice.Capability.valueOf(capabilityId);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static DeviceWriteResult toWriteResult(@NonNull RecordControl.Outcome<?> outcome) {
        if (outcome instanceof RecordControl.Outcome.Ok<?>) {
            return new DeviceWriteResult.Ok();
        }
        if (outcome instanceof RecordControl.Outcome.Err<?> err) {
            return new DeviceWriteResult.Failed(toFailure(err.failure()));
        }
        return new DeviceWriteResult.Failed(DeviceFailure.INTERNAL_ERROR);
    }

    private static DeviceFailure toFailure(@NonNull RecordControl.Failure failure) {
        return switch (failure) {
            case NOT_READY, DISCONNECTED -> DeviceFailure.NOT_READY;
            case TIMEOUT -> DeviceFailure.TIMEOUT;
            case REJECTED -> DeviceFailure.REJECTED;
            case UNSUPPORTED_CAPABILITY -> DeviceFailure.UNSUPPORTED_CAPABILITY;
            case DEVICE_ERROR -> DeviceFailure.DEVICE_ERROR;
            case INTERNAL_ERROR -> DeviceFailure.INTERNAL_ERROR;
        };
    }

    private static DeviceFailure toScanFailure(@NonNull RecordScanFailure failure) {
        return switch (failure) {
            case BLUETOOTH_DISABLED -> DeviceFailure.BLUETOOTH_DISABLED;
            case PERMISSION_DENIED -> DeviceFailure.PERMISSION_DENIED;
            case BLE_UNSUPPORTED, THROTTLED, FAILED -> DeviceFailure.SCAN_FAILED;
        };
    }

    private final class Observer implements RecordControl.Listener {

        @Override
        public void onConnectionChanged(@NonNull RecordControl.State state,
                                        @Nullable RecordControl.Failure failure) {
            Consumer<ConnectSettlement> callback = null;
            ConnectSettlement outcome = null;
            synchronized (lock) {
                if (state == RecordControl.State.DISCONNECTED) {
                    sessionSnapshot = RecordDevice.Snapshot.empty(state);
                } else if (sessionSnapshot == null) {
                    sessionSnapshot = RecordDevice.Snapshot.empty(state);
                } else {
                    sessionSnapshot = new RecordDevice.Snapshot(
                            state,
                            sessionSnapshot.deviceInfo(),
                            sessionSnapshot.avStatus(),
                            sessionSnapshot.wifiStatus(),
                            sessionSnapshot.recordStatus());
                }
                if (connectSettlement != null) {
                    if (state == RecordControl.State.CONNECTING) {
                        connectSawLink = true;
                    } else if (state == RecordControl.State.READY) {
                        callback = connectSettlement;
                        connectSettlement = null;
                        outcome = new ConnectSettlement.Ready();
                    } else if (state == RecordControl.State.DISCONNECTED) {
                        callback = connectSettlement;
                        connectSettlement = null;
                        outcome = new ConnectSettlement.Failed(
                                failure != null ? toFailure(failure) : DeviceFailure.DEVICE_ERROR);
                    }
                }
            }
            publish();
            if (callback != null) {
                callback.accept(outcome);
            }
        }

        @Override
        public void onSnapshotChanged(@NonNull RecordDevice.Snapshot snapshot) {
            synchronized (lock) {
                sessionSnapshot = snapshot;
            }
            publish();
        }
    }
}
