package com.ggec.iot.testing.device;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.device.model.ConnectSettlement;
import com.ggec.iot.domain.device.model.ControlValue;
import com.ggec.iot.domain.device.model.DeviceAction;
import com.ggec.iot.domain.device.model.DeviceFailure;
import com.ggec.iot.domain.device.model.DeviceProfileView;
import com.ggec.iot.domain.device.model.DeviceSnapshot;
import com.ggec.iot.domain.device.model.DeviceTarget;
import com.ggec.iot.domain.device.model.DeviceWriteResult;
import com.ggec.iot.domain.device.model.RefreshScope;
import com.ggec.iot.domain.device.model.ScanResult;
import com.ggec.iot.domain.device.port.DeviceCapabilityCatalog;
import com.ggec.iot.domain.device.port.DeviceDriverPort;
import com.ggec.iot.domain.device.port.Subscription;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * 纯 Java 驱动测试替身，用于验证 DeviceInfoCenter / DeviceManagementCenter / DeviceSyncStrategy。
 */
public final class FakeDeviceDriverPort implements DeviceDriverPort {

    private final String driverId;
    private final DeviceCapabilityCatalog catalog;
    private final CopyOnWriteArrayList<Consumer<DeviceSnapshot>> listeners = new CopyOnWriteArrayList<>();

    public final List<RefreshScope> fetchedScopes = new ArrayList<>();
    public final List<DeviceTarget> connectCalls = new ArrayList<>();
    public int disconnectCount;
    public Consumer<ConnectSettlement> pendingConnectSettlement;
    public BiConsumer<RefreshScope, Consumer<DeviceWriteResult>> fetchHandler =
            (scope, cb) -> cb.accept(new DeviceWriteResult.Ok());

    private DeviceSnapshot current = DeviceSnapshot.idle();
    private boolean scanning;

    public FakeDeviceDriverPort(@NonNull String driverId, @NonNull List<DeviceProfileView> profiles) {
        this.driverId = driverId;
        this.catalog = new DeviceCapabilityCatalog() {
            @NonNull
            @Override
            public List<DeviceProfileView> models() {
                return profiles;
            }

            @NonNull
            @Override
            public Optional<DeviceProfileView> model(String modelId) {
                for (DeviceProfileView p : profiles) {
                    if (p.modelId().equals(modelId)) {
                        return Optional.of(p);
                    }
                }
                return Optional.empty();
            }
        };
    }

    public void emitSnapshot(@NonNull DeviceSnapshot snapshot) {
        this.current = snapshot;
        for (Consumer<DeviceSnapshot> listener : listeners) {
            listener.accept(snapshot);
        }
    }

    public void settleReady() {
        Consumer<ConnectSettlement> cb = pendingConnectSettlement;
        pendingConnectSettlement = null;
        if (cb != null) {
            cb.accept(new ConnectSettlement.Ready());
        }
    }

    public void settleFailed(@NonNull DeviceFailure failure) {
        Consumer<ConnectSettlement> cb = pendingConnectSettlement;
        pendingConnectSettlement = null;
        if (cb != null) {
            cb.accept(new ConnectSettlement.Failed(failure));
        }
    }

    @NonNull
    @Override
    public String driverId() {
        return driverId;
    }

    @NonNull
    @Override
    public DeviceCapabilityCatalog catalog() {
        return catalog;
    }

    @NonNull
    @Override
    public DeviceSnapshot snapshot() {
        return current;
    }

    @NonNull
    @Override
    public Subscription observe(@NonNull Consumer<DeviceSnapshot> listener) {
        listeners.addIfAbsent(listener);
        listener.accept(current);
        return () -> listeners.remove(listener);
    }

    @Override
    public void connect(@NonNull DeviceTarget target, @NonNull Consumer<ConnectSettlement> onSettled) {
        connectCalls.add(target);
        pendingConnectSettlement = onSettled;
    }

    @Override
    public void disconnect() {
        disconnectCount++;
        pendingConnectSettlement = null;
        current = DeviceSnapshot.idle();
    }

    @Override
    public void fetch(@NonNull RefreshScope scope, @NonNull Consumer<DeviceWriteResult> callback) {
        fetchedScopes.add(scope);
        fetchHandler.accept(scope, callback);
    }

    @Override
    public void writeWithProgress(@NonNull String capabilityId,
                                  @NonNull ControlValue value,
                                  @NonNull Runnable onStarted,
                                  @NonNull Consumer<DeviceWriteResult> callback) {
        onStarted.run();
        callback.accept(new DeviceWriteResult.Ok());
    }

    @Override
    public void perform(@NonNull DeviceAction action, @NonNull Consumer<DeviceWriteResult> callback) {
        callback.accept(new DeviceWriteResult.Ok());
    }

    @Override
    public void filterModels(@NonNull Set<String> modelIds) {
    }

    @Override
    public void startScanBatch(@NonNull Consumer<List<ScanResult>> onResults,
                               @NonNull Consumer<DeviceFailure> onFailed,
                               @NonNull Runnable onFinished,
                               @NonNull Consumer<ScanResult> onRemoved) {
        scanning = true;
    }

    @Override
    public void stopScan() {
        scanning = false;
    }

    @Override
    public boolean isScanning() {
        return scanning;
    }

    @Override
    public void close() {
        listeners.clear();
    }
}
