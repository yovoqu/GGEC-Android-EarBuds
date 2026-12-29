package com.ggec.iot.provider.biz_ggec_wy.device;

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
import com.ggec.iot.provider.biz_ggec_wy.value.WyValueMapper;
import com.ggec.iot.provider.lib_device_skill.DeviceSkillDomainAdapter;
import com.yovo.biz_ggec_wy.YoWySdk;
import com.yovo.biz_ggec_wy.api.WyControl;
import com.yovo.biz_ggec_wy.api.WyDevice;
import com.yovo.biz_ggec_wy.api.WyScan;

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
 * WY 经典蓝牙耳机统一驱动实现（实现 {@link DeviceDriverPort}）。
 *
 * <p>断连时严格清空电量/固件/能力值，显式信息拉取经 {@link #fetch} 转发至 {@code YoWySdk.fetchDeviceInfo}。</p>
 */
public final class WyDeviceDriver implements DeviceDriverPort {

    public static final String DRIVER_ID = "wy";

    private final YoWySdk sdk;
    private final DeviceCapabilityCatalog catalog;
    private final RecordPort recordPort;
    private final WyAiClipEndpoint agentEndpoint;
    private final Object lock = new Object();
    private final CopyOnWriteArrayList<Consumer<DeviceSnapshot>> listeners = new CopyOnWriteArrayList<>();
    private final Observer observer = new Observer();

    private volatile DeviceSnapshot current = DeviceSnapshot.idle();
    private volatile String lastSkillHash = "";
    private String targetModelId = "";
    private WyDevice.Radios targetRadios = WyDevice.Radios.none();
    @Nullable
    private WyDevice.Snapshot sessionSnapshot;
    @Nullable
    private Consumer<ConnectSettlement> connectSettlement;
    private boolean connectSawLink;

    public WyDeviceDriver(@NonNull YoWySdk sdk,
                          @NonNull DeviceCapabilityCatalog catalog,
                          @NonNull RecordPort recordPort) {
        this.sdk = Objects.requireNonNull(sdk, "sdk");
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.recordPort = Objects.requireNonNull(recordPort, "recordPort");
        this.agentEndpoint = new WyAiClipEndpoint(
                () -> current.connection(),
                DeviceSkillDomainAdapter.adapt(sdk.deviceSkill()));
        this.sdk.watch(observer);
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
        String bleAddr = target.id().address();
        String classicAddr = target.identity().hasClassicAddress()
                ? target.identity().classicAddress()
                : bleAddr;
        WyDevice.Radios radios = new WyDevice.Radios(
                bleAddr,
                target.identity().bleName(),
                classicAddr,
                target.identity().classicName());
        synchronized (lock) {
            targetModelId = target.id().modelId();
            targetRadios = radios;
            sessionSnapshot = null;
            connectSettlement = onSettled;
            connectSawLink = false;
            current = buildSnapshotLocked();
        }
        sdk.connect(target.id().modelId(), radios);
    }

    @Override
    public void disconnect() {
        synchronized (lock) {
            connectSettlement = null;
            connectSawLink = false;
            targetModelId = "";
            targetRadios = WyDevice.Radios.none();
            sessionSnapshot = null;
            current = DeviceSnapshot.idle();
        }
        sdk.disconnect();
    }

    @Override
    public void fetch(@NonNull RefreshScope scope, @NonNull Consumer<DeviceWriteResult> callback) {
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(callback, "callback");
        if (scope == RefreshScope.CORE || scope == RefreshScope.ALL) {
            sdk.fetchDeviceInfo(result -> callback.accept(WyValueMapper.toWriteResult(result)));
        } else {
            callback.accept(new DeviceWriteResult.Failed(DeviceFailure.UNSUPPORTED_CAPABILITY));
        }
    }

    @Override
    public void writeWithProgress(@NonNull String capabilityId,
                                  @NonNull ControlValue value,
                                  @NonNull Runnable onStarted,
                                  @NonNull Consumer<DeviceWriteResult> callback) {
        Optional<WyDevice.Capability> capability = WyValueMapper.tryCapabilityOf(capabilityId);
        if (capability.isEmpty()) {
            callback.accept(new DeviceWriteResult.Failed(DeviceFailure.UNSUPPORTED_CAPABILITY));
            return;
        }
        sdk.write(capability.get(), WyValueMapper.toWyControlValue(value), new WyControl.Callback() {
            @Override
            public void onStarted() {
                onStarted.run();
            }

            @Override
            public void onResult(WyControl.Outcome<Void> result) {
                callback.accept(WyValueMapper.toWriteResult(result));
            }
        });
    }

    @Override
    public void perform(@NonNull DeviceAction action, @NonNull Consumer<DeviceWriteResult> callback) {
        Optional<WyControl.Action> wyAction = WyValueMapper.tryToWyAction(action);
        if (wyAction.isEmpty()) {
            callback.accept(new DeviceWriteResult.Failed(DeviceFailure.UNSUPPORTED_CAPABILITY));
            return;
        }
        sdk.perform(wyAction.get(), result -> callback.accept(WyValueMapper.toWriteResult(result)));
    }

    @Override
    public void filterModels(@NonNull Set<String> modelIds) {
        if (modelIds.isEmpty()) {
            sdk.filter(WyScan.Rule.none());
            return;
        }
        sdk.filter(new WyScan.Rule(Set.of(), Set.of(), Set.copyOf(modelIds),
                WyScan.Rule.MIN_RSSI_UNRESTRICTED));
    }

    @Override
    public void startScanBatch(@NonNull Consumer<List<ScanResult>> onResults,
                               @NonNull Consumer<DeviceFailure> onFailed,
                               @NonNull Runnable onFinished,
                               @NonNull Consumer<ScanResult> onRemoved) {
        sdk.startScan(new WyScan.Listener() {
            @Override
            public void onUpdated(@NonNull List<WyScan.Found> devices) {
                List<ScanResult> mapped = new ArrayList<>(devices.size());
                for (WyScan.Found device : devices) {
                    mapped.add(toScanResult(device));
                }
                onResults.accept(List.copyOf(mapped));
            }

            @Override
            public void onLost(@NonNull WyScan.Found device) {
                onRemoved.accept(toScanResult(device));
            }

            @Override
            public void onFailed(@NonNull WyControl.Failure failure) {
                onFailed.accept(WyValueMapper.toFailure(failure));
            }

            @Override
            public void onFinished() {
                onFinished.run();
            }
        });
    }

    @Override
    public void stopScan() {
        sdk.stopScan();
    }

    @Override
    public boolean isScanning() {
        return sdk.scanning();
    }

    @Override
    public void close() {
        sdk.unwatch(observer);
        sdk.stopScan();
        listeners.clear();
    }

    @NonNull
    private static ScanResult toScanResult(@NonNull WyScan.Found device) {
        WyDevice.Radios radios = device.radios();
        String bleAddress = !radios.bleAddress().isEmpty() ? radios.bleAddress() : radios.classicAddress();
        // WY01 直接展示 BT（经典蓝牙）名称，不用 BLE Name 做兜底。
        return new ScanResult(
                device.modelId(),
                "",
                bleAddress,
                device.rssi(),
                "",
                radios.classicAddress(),
                radios.classicName());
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
        WyDevice.Snapshot snap = sessionSnapshot;
        ConnectionState conn = toConnectionState(snap);
        WyDevice.Radios radios = targetRadios;
        if (conn == ConnectionState.READY) {
            WyDevice.Radios liveRadios = sdk.peer().radios();
            if (!liveRadios.classicAddress().isEmpty()) {
                radios = liveRadios;
                targetRadios = liveRadios;
            }
        }
        String bleAddress = !radios.bleAddress().isEmpty() ? radios.bleAddress() : radios.classicAddress();
        if (conn != ConnectionState.READY || snap == null) {
            return new DeviceSnapshot(
                    conn,
                    targetModelId.isEmpty() ? null : targetModelId,
                    DeviceFacts.unknown(),
                    bleAddress,
                    "",
                    radios.classicAddress(),
                    radios.classicName(),
                    DeviceState.empty(),
                    Optional.empty(),
                    List.of());
        }
        WyDevice.Battery bat = snap.battery();
        Map<String, ControlValue> mapped = new LinkedHashMap<>();
        for (Map.Entry<WyDevice.Capability, WyControl.Value> entry : snap.values().entrySet()) {
            mapped.put(entry.getKey().name(), WyValueMapper.toControlValue(entry.getValue()));
        }
        WyDevice.Info info = snap.deviceInfo();
        List<DeviceInfoItem> versions = new ArrayList<>();
        for (WyDevice.Info.VersionField field : info.versions()) {
            DeviceInfoKey key = switch (field.key()) {
                case FIRMWARE -> DeviceInfoKey.FIRMWARE;
                case HARDWARE -> DeviceInfoKey.HARDWARE_VERSION;
            };
            versions.add(DeviceInfoItem.text(key, field.value()));
        }
        DeviceFacts facts = new DeviceFacts(
                new BatterySnapshot(bat.leftLevel(), bat.rightLevel(), bat.caseLevel(), bat.caseCharging()),
                WearState.UNKNOWN,
                DeviceFacts.UNKNOWN_INT,
                List.of(),
                versions);
        return new DeviceSnapshot(
                conn,
                targetModelId.isEmpty() ? null : targetModelId,
                facts,
                bleAddress,
                "",
                radios.classicAddress(),
                radios.classicName(),
                new DeviceState(mapped),
                Optional.empty(),
                List.of());
    }

    private static ConnectionState toConnectionState(@Nullable WyDevice.Snapshot snap) {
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

    private final class Observer implements WyControl.Listener {

        @Override
        public void onConnectionChanged(@NonNull WyControl.State state, @Nullable WyControl.Failure failure) {
            Consumer<ConnectSettlement> callback = null;
            ConnectSettlement outcome = null;
            synchronized (lock) {
                if (state == WyControl.State.DISCONNECTED) {
                    sessionSnapshot = new WyDevice.Snapshot(
                            state, WyDevice.Battery.unknown(), WyDevice.Info.unknown(), Map.of());
                } else if (sessionSnapshot != null) {
                    sessionSnapshot = new WyDevice.Snapshot(
                            state, sessionSnapshot.battery(), sessionSnapshot.deviceInfo(), sessionSnapshot.values());
                } else {
                    sessionSnapshot = new WyDevice.Snapshot(
                            state, WyDevice.Battery.unknown(), WyDevice.Info.unknown(), Map.of());
                }
                if (connectSettlement != null) {
                    if (state == WyControl.State.CONNECTING) {
                        connectSawLink = true;
                    } else if (state == WyControl.State.READY) {
                        callback = connectSettlement;
                        connectSettlement = null;
                        outcome = new ConnectSettlement.Ready();
                    } else if (state == WyControl.State.DISCONNECTED && connectSawLink) {
                        callback = connectSettlement;
                        connectSettlement = null;
                        outcome = new ConnectSettlement.Failed(failure != null
                                ? WyValueMapper.toFailure(failure)
                                : DeviceFailure.DEVICE_ERROR);
                    }
                }
            }
            publish();
            if (state == WyControl.State.READY) {
                lastSkillHash = currentSkillHash();
                agentEndpoint.notifyConnected();
            } else if (state == WyControl.State.DISCONNECTED) {
                lastSkillHash = "";
                agentEndpoint.notifyDisconnected();
            }
            if (callback != null) {
                callback.accept(outcome);
            }
        }

        @Override
        public void onSnapshotChanged(@NonNull WyDevice.Snapshot snapshot) {
            boolean ready;
            synchronized (lock) {
                sessionSnapshot = snapshot;
                ready = snapshot.connection() == WyControl.State.READY;
            }
            publish();
            if (ready) {
                String hash = currentSkillHash();
                if (!hash.isEmpty() && !hash.equals(lastSkillHash)) {
                    lastSkillHash = hash;
                    agentEndpoint.notifyToolsChanged();
                }
            }
        }

        private String currentSkillHash() {
            com.ggec.iot.domain.device.skill.DomainDeviceSkill skill = agentEndpoint.deviceSkill();
            return skill != null ? skill.describe().contentHash() : "";
        }
    }
}
