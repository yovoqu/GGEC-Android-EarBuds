package com.ggec.iot.provider.biz_ggec_hs.device;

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
import com.ggec.iot.domain.device.model.DualConnectionView;
import com.ggec.iot.domain.device.model.RecordFileView;
import com.ggec.iot.domain.device.model.RefreshScope;
import com.ggec.iot.domain.device.model.ScanResult;
import com.ggec.iot.domain.device.model.WearState;
import com.ggec.iot.domain.device.port.AgentEndpointPort;
import com.ggec.iot.domain.device.port.DeviceCapabilityCatalog;
import com.ggec.iot.domain.device.port.DeviceDriverPort;
import com.ggec.iot.domain.device.port.RecordPort;
import com.ggec.iot.domain.device.port.Subscription;
import com.ggec.iot.provider.biz_ggec_hs.value.HsValueMapper;
import com.ggec.iot.provider.lib_device_skill.DeviceSkillDomainAdapter;
import com.yovo.biz_ggec_hs.YoHsSdk;
import com.yovo.biz_ggec_hs.api.HsControl;
import com.yovo.biz_ggec_hs.api.HsDevice;
import com.yovo.biz_ggec_hs.api.HsScan;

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
 * HS 双模耳机统一驱动实现（实现 {@link DeviceDriverPort}）。
 *
 * <p>扫描结果直接保留完整的 BLE + 经典蓝牙地址/名称，彻底消除旧版的 {@code discoveredRadios} 旁路缓存；
 * 显式信息拉取统一经 {@link #fetch} 转发至 {@code YoHsSdk.fetchDeviceInfo / fetchDualConnection / fetchRecordList}。</p>
 */
public final class HsDeviceDriver implements DeviceDriverPort {

    public static final String DRIVER_ID = "hs";

    private final YoHsSdk sdk;
    private final DeviceCapabilityCatalog catalog;
    private final RecordPort recordPort;
    private final HsAiClipEndpoint agentEndpoint;
    private final Object lock = new Object();
    private final CopyOnWriteArrayList<Consumer<DeviceSnapshot>> listeners = new CopyOnWriteArrayList<>();
    private final Observer observer = new Observer();

    private volatile DeviceSnapshot current = DeviceSnapshot.idle();
    private volatile String lastSkillHash = "";
    private String targetModelId = "";
    private HsDevice.Radios targetRadios = HsDevice.Radios.none();
    @Nullable
    private HsDevice.Snapshot sessionSnapshot;
    private List<RecordFileView> recordFiles = List.of();
    @Nullable
    private Consumer<ConnectSettlement> connectSettlement;
    private boolean connectSawLink;

    public HsDeviceDriver(@NonNull YoHsSdk sdk,
                          @NonNull DeviceCapabilityCatalog catalog,
                          @NonNull RecordPort recordPort) {
        this.sdk = Objects.requireNonNull(sdk, "sdk");
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.recordPort = Objects.requireNonNull(recordPort, "recordPort");
        this.agentEndpoint = new HsAiClipEndpoint(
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
        String bleAddress = target.id().address();
        String classicAddress = target.identity().classicAddress();
        if (classicAddress.isEmpty()) {
            onSettled.accept(new ConnectSettlement.Failed(DeviceFailure.INCOMPLETE_IDENTITY));
            return;
        }
        HsDevice.Radios radios = new HsDevice.Radios(
                bleAddress,
                target.identity().bleName(),
                classicAddress,
                target.identity().classicName());
        synchronized (lock) {
            targetModelId = target.id().modelId();
            targetRadios = radios;
            clearSessionFactsLocked();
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
            targetRadios = HsDevice.Radios.none();
            clearSessionFactsLocked();
            current = DeviceSnapshot.idle();
        }
        sdk.disconnect();
    }

    @Override
    public void fetch(@NonNull RefreshScope scope, @NonNull Consumer<DeviceWriteResult> callback) {
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(callback, "callback");
        HsControl.Callback hsCallback = result -> callback.accept(HsValueMapper.toWriteResult(result));
        switch (scope) {
            case CORE, ALL -> sdk.fetchDeviceInfo(hsCallback);
            case DUAL_CONNECTION -> sdk.fetchDualConnection(hsCallback);
            case RECORD_LIST -> sdk.fetchRecordList(hsCallback);
            case RECORD_STATUS -> callback.accept(new DeviceWriteResult.Failed(DeviceFailure.UNSUPPORTED_CAPABILITY));
        }
    }

    @Override
    public void writeWithProgress(@NonNull String capabilityId,
                                  @NonNull ControlValue value,
                                  @NonNull Runnable onStarted,
                                  @NonNull Consumer<DeviceWriteResult> callback) {
        HsDevice.Capability capability;
        try {
            capability = HsValueMapper.capabilityOf(capabilityId);
        } catch (IllegalArgumentException unsupported) {
            callback.accept(new DeviceWriteResult.Failed(DeviceFailure.UNSUPPORTED_CAPABILITY));
            return;
        }
        sdk.write(capability, HsValueMapper.toHsControlValue(value), new HsControl.Callback() {
            @Override
            public void onStarted() {
                onStarted.run();
            }

            @Override
            public void onResult(HsControl.Outcome<Void> result) {
                callback.accept(HsValueMapper.toWriteResult(result));
            }
        });
    }

    @Override
    public void perform(@NonNull DeviceAction action, @NonNull Consumer<DeviceWriteResult> callback) {
        HsControl.Callback hsCallback = result -> callback.accept(HsValueMapper.toWriteResult(result));
        if (action instanceof DeviceAction.ReadPairedDevices) {
            sdk.fetchDualConnection(hsCallback);
        } else if (action instanceof DeviceAction.ConnectPairedDevice connect) {
            sdk.dualConnection().connectDevice(connect.address(), hsCallback);
        } else if (action instanceof DeviceAction.DisconnectPairedDevice disconnect) {
            sdk.dualConnection().disconnectDevice(disconnect.address(), hsCallback);
        } else if (action instanceof DeviceAction.SetPriorityPairedDevice priority) {
            sdk.dualConnection().setPriorityDevice(priority.address(), hsCallback);
        } else if (action instanceof DeviceAction.ForgetPairedDevice forget) {
            sdk.dualConnection().forgetDevice(forget.address(), hsCallback);
        } else {
            sdk.perform(HsValueMapper.toHsAction(action), hsCallback);
        }
    }

    @Override
    public void filterModels(@NonNull Set<String> modelIds) {
        if (modelIds.isEmpty()) {
            sdk.filter(HsScan.Rule.none());
            return;
        }
        sdk.filter(new HsScan.Rule(Set.of(), Set.of(), Set.copyOf(modelIds),
                false, HsScan.Rule.MIN_RSSI_UNRESTRICTED));
    }

    @Override
    public void startScanBatch(@NonNull Consumer<List<ScanResult>> onResults,
                               @NonNull Consumer<DeviceFailure> onFailed,
                               @NonNull Runnable onFinished,
                               @NonNull Consumer<ScanResult> onRemoved) {
        sdk.startScan(new HsScan.Listener() {
            @Override
            public void onUpdated(@NonNull List<HsScan.Found> devices) {
                List<ScanResult> mapped = new ArrayList<>(devices.size());
                for (HsScan.Found device : devices) {
                    mapped.add(toScanResult(device));
                }
                onResults.accept(List.copyOf(mapped));
            }

            @Override
            public void onLost(@NonNull HsScan.Found device) {
                onRemoved.accept(toScanResult(device));
            }

            @Override
            public void onFailed(@NonNull HsControl.Failure failure) {
                onFailed.accept(HsValueMapper.toFailure(failure));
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
    private static ScanResult toScanResult(@NonNull HsScan.Found device) {
        HsDevice.Radios radios = device.radios();
        String bleAddress = !radios.bleAddress().isEmpty() ? radios.bleAddress() : radios.classicAddress();
        return new ScanResult(
                device.modelId(),
                radios.bleName(),
                bleAddress,
                device.rssi(),
                device.productId(),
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

    private void clearSessionFactsLocked() {
        sessionSnapshot = null;
        recordFiles = List.of();
    }

    @NonNull
    private DeviceSnapshot buildSnapshotLocked() {
        HsDevice.Snapshot snap = sessionSnapshot;
        ConnectionState conn = toConnectionState(snap);
        if (conn != ConnectionState.READY || snap == null) {
            return new DeviceSnapshot(
                    conn,
                    targetModelId.isEmpty() ? null : targetModelId,
                    DeviceFacts.unknown(),
                    targetRadios.bleAddress(),
                    targetRadios.bleName(),
                    targetRadios.classicAddress(),
                    targetRadios.classicName(),
                    DeviceState.empty(),
                    Optional.empty(),
                    List.of());
        }
        HsDevice.Info info = snap.deviceInfo();
        List<DeviceInfoItem> attributes = new ArrayList<>();
        for (HsDevice.Info.AttributeField field : info.attributes()) {
            DeviceInfoKey key = switch (field.key()) {
                case EAR_COLOR -> DeviceInfoKey.EAR_COLOR;
            };
            attributes.add(DeviceInfoItem.text(key, field.value()));
        }
        List<DeviceInfoItem> versions = new ArrayList<>();
        for (HsDevice.Info.VersionField field : info.versions()) {
            DeviceInfoKey key = switch (field.key()) {
                case FIRMWARE -> DeviceInfoKey.FIRMWARE;
            };
            versions.add(DeviceInfoItem.text(key, field.value()));
        }
        DeviceFacts facts = new DeviceFacts(
                toBattery(snap.battery()),
                wearStateOf(info.earInCase()),
                DeviceFacts.UNKNOWN_INT,
                attributes,
                versions);
        Optional<DualConnectionView> dual = snap.dualConnection().map(HsValueMapper::toDualConnectionView);
        return new DeviceSnapshot(
                conn,
                targetModelId.isEmpty() ? null : targetModelId,
                facts,
                targetRadios.bleAddress(),
                targetRadios.bleName(),
                targetRadios.classicAddress(),
                targetRadios.classicName(),
                toDeviceState(snap.values()),
                dual,
                recordFiles);
    }

    private static ConnectionState toConnectionState(@Nullable HsDevice.Snapshot snap) {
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

    private static BatterySnapshot toBattery(HsDevice.Battery battery) {
        return new BatterySnapshot(
                battery.leftLevel(),
                battery.rightLevel(),
                battery.caseLevel(),
                battery.caseCharging());
    }

    private static WearState wearStateOf(HsDevice.Ear earInCase) {
        return earInCase == HsDevice.Ear.BOTH ? WearState.NOT_WORN : WearState.UNKNOWN;
    }

    private static DeviceState toDeviceState(Map<HsDevice.Capability, HsControl.Value> raw) {
        Map<String, ControlValue> mapped = new LinkedHashMap<>();
        for (Map.Entry<HsDevice.Capability, HsControl.Value> entry : raw.entrySet()) {
            mapped.put(entry.getKey().name(), HsValueMapper.toControlValue(entry.getValue()));
        }
        return new DeviceState(mapped);
    }

    private final class Observer implements HsControl.Listener {

        @Override
        public void onConnectionChanged(@NonNull HsControl.State state, @Nullable HsControl.Failure failure) {
            Consumer<ConnectSettlement> callback = null;
            ConnectSettlement outcome = null;
            synchronized (lock) {
                if (state == HsControl.State.DISCONNECTED) {
                    clearSessionFactsLocked();
                    sessionSnapshot = new HsDevice.Snapshot(
                            state,
                            new HsDevice.Battery(-1, -1, -1, false, 0),
                            new HsDevice.Info(HsDevice.Info.UNKNOWN_FIRMWARE,
                                    HsDevice.Info.UNKNOWN_EAR_COLOR, HsDevice.Ear.UNKNOWN),
                            Map.of());
                } else if (sessionSnapshot != null) {
                    sessionSnapshot = new HsDevice.Snapshot(
                            state,
                            sessionSnapshot.battery(),
                            sessionSnapshot.deviceInfo(),
                            sessionSnapshot.values(),
                            sessionSnapshot.dualConnection());
                } else {
                    sessionSnapshot = new HsDevice.Snapshot(
                            state,
                            new HsDevice.Battery(-1, -1, -1, false, 0),
                            new HsDevice.Info(HsDevice.Info.UNKNOWN_FIRMWARE,
                                    HsDevice.Info.UNKNOWN_EAR_COLOR, HsDevice.Ear.UNKNOWN),
                            Map.of());
                }

                if (connectSettlement != null) {
                    if (state == HsControl.State.CONNECTING) {
                        connectSawLink = true;
                    } else if (state == HsControl.State.READY) {
                        callback = connectSettlement;
                        connectSettlement = null;
                        outcome = new ConnectSettlement.Ready();
                    } else if (state == HsControl.State.DISCONNECTED && failure != null) {
                        callback = connectSettlement;
                        connectSettlement = null;
                        outcome = new ConnectSettlement.Failed(HsValueMapper.toFailure(failure));
                    } else if (state == HsControl.State.DISCONNECTED && connectSawLink) {
                        callback = connectSettlement;
                        connectSettlement = null;
                        outcome = new ConnectSettlement.Failed(DeviceFailure.DEVICE_ERROR);
                    }
                }
            }
            publish();
            if (state == HsControl.State.READY) {
                lastSkillHash = currentSkillHash();
                agentEndpoint.notifyConnected();
            } else if (state == HsControl.State.DISCONNECTED) {
                lastSkillHash = "";
                agentEndpoint.notifyDisconnected();
            }
            if (callback != null) {
                callback.accept(outcome);
            }
        }

        @Override
        public void onSnapshotChanged(@NonNull HsDevice.Snapshot snapshot) {
            boolean ready;
            synchronized (lock) {
                sessionSnapshot = snapshot;
                ready = snapshot.connection() == HsControl.State.READY;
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

        @Override
        public void onDeviceEvent(@NonNull HsControl.Event event) {
            if (event instanceof HsControl.Event.RecordFilesChanged changed) {
                synchronized (lock) {
                    recordFiles = HsValueMapper.toRecordFileViews(changed.files());
                }
                publish();
            }
        }
    }
}
