package com.ggec.earbuds.provider.biz_ggec_cg.device;

import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.earbuds.domain.device.model.BatterySnapshot;
import com.ggec.earbuds.domain.device.model.ConnectSettlement;
import com.ggec.earbuds.domain.device.model.ConnectionState;
import com.ggec.earbuds.domain.device.model.ControlValue;
import com.ggec.earbuds.domain.device.model.DeviceAction;
import com.ggec.earbuds.domain.device.model.DeviceFailure;
import com.ggec.earbuds.domain.device.model.DeviceSnapshot;
import com.ggec.earbuds.domain.device.model.DeviceState;
import com.ggec.earbuds.domain.device.model.DeviceTarget;
import com.ggec.earbuds.domain.device.model.DeviceWriteResult;
import com.ggec.earbuds.domain.device.model.ScanResult;
import com.ggec.earbuds.domain.device.model.WearState;
import com.ggec.earbuds.domain.device.port.DeviceLinkPort;
import com.ggec.earbuds.domain.device.port.Subscription;
import com.ggec.earbuds.provider.biz_ggec_cg.value.CgValueMapper;
import com.yovo.biz_ggec_cg.CgSdk;
import com.yovo.biz_ggec_cg.api.CgControl;
import com.yovo.biz_ggec_cg.api.CgDevice;
import com.yovo.biz_ggec_cg.api.CgScan;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Projects {@code biz_ggec_cg} scan/session facts into the APP {@link DeviceLinkPort}.
 * Biz events -> DeviceSnapshot / ScanResult only; no protocol bytes, no model table, no retry.
 */
public final class CgDeviceLinkAdapter implements DeviceLinkPort {

    private static final long SCAN_WINDOW_MS = 20_000L;

    private final CgSdk sdk;
    private final CopyOnWriteArrayList<Consumer<DeviceSnapshot>> listeners = new CopyOnWriteArrayList<>();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Observer observer = new Observer();

    private volatile DeviceSnapshot current = DeviceSnapshot.idle();
    private String targetBle = "";
    private String targetBleName = "";
    private String targetClassic = "";
    private String targetClassicName = "";
    private boolean connectSawLink;
    @Nullable
    private Consumer<ConnectSettlement> connectSettlement;
    @Nullable
    private Runnable pendingScanTimeout;

    public CgDeviceLinkAdapter(@NonNull CgSdk sdk) {
        this.sdk = Objects.requireNonNull(sdk, "sdk");
        this.sdk.watch(observer);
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
        targetBle = target.id().address();
        targetBleName = !target.identity().bleName().isEmpty()
                ? target.identity().bleName() : target.name();
        targetClassic = target.identity().classicAddress();
        targetClassicName = target.identity().classicName();
        connectSawLink = false;
        connectSettlement = onSettled;
        sdk.connect(targetBle, targetClassic == null ? "" : targetClassic);
        publish();
    }

    @Override
    public void disconnect() {
        connectSettlement = null;
        connectSawLink = false;
        targetBle = "";
        targetBleName = "";
        targetClassic = "";
        targetClassicName = "";
        sdk.disconnect();
        publish();
    }

    @Override
    public void startScanBatch(@NonNull Consumer<List<ScanResult>> onResults,
                               @NonNull Consumer<DeviceFailure> onFailed,
                               @NonNull Runnable onFinished,
                               @NonNull Consumer<ScanResult> onRemoved) {
        cancelScanTimeout();
        final boolean[] finished = {false};
        Runnable finish = () -> {
            cancelScanTimeout();
            if (!finished[0]) {
                finished[0] = true;
                onFinished.run();
            }
        };
        sdk.startScan(new CgScan.Listener() {
            @Override
            public void onFound(CgScan.Nearby device) {
                onResults.accept(List.of(toScanResult(device)));
            }

            @Override
            public void onFinished() {
                finish.run();
            }

            @Override
            public void onFailed(String code) {
                onFailed.accept(DeviceFailure.SCAN_FAILED);
                finish.run();
            }
        });
        Runnable timeout = () -> {
            sdk.stopScan();
            finish.run();
        };
        pendingScanTimeout = timeout;
        mainHandler.postDelayed(timeout, SCAN_WINDOW_MS);
    }

    @Override
    public void stopScan() {
        cancelScanTimeout();
        sdk.stopScan();
    }

    @Override
    public boolean isScanning() {
        return sdk.scanning();
    }

    @Override
    public void filterModels(@NonNull Set<String> modelIds) {
        // Single-model endpoint: the gateway already gates scan start by catalog model ids.
    }

    @Override
    public void write(@NonNull String capabilityId, @NonNull ControlValue value,
                      @NonNull Consumer<DeviceWriteResult> callback) {
        Optional<CgDevice.Capability> capability = CgValueMapper.capabilityOf(capabilityId);
        if (capability.isEmpty()) {
            callback.accept(new DeviceWriteResult.Failed(DeviceFailure.UNSUPPORTED_CAPABILITY));
            return;
        }
        CgControl.Value cgValue = CgValueMapper.toCgControlValue(value);
        sdk.write(capability.get(), cgValue,
                (code, data, message) -> callback.accept(CgValueMapper.toWriteResult(code, message)));
    }

    @Override
    public void perform(@NonNull DeviceAction action, @NonNull Consumer<DeviceWriteResult> callback) {
        if (action instanceof DeviceAction.SyncDeviceState) {
            callback.accept(new DeviceWriteResult.Ok());
            return;
        }
        callback.accept(new DeviceWriteResult.Failed(DeviceFailure.UNSUPPORTED_CAPABILITY));
    }

    @Override
    public void close() {
        cancelScanTimeout();
        sdk.unwatch(observer);
        sdk.stopScan();
        listeners.clear();
    }

    private void cancelScanTimeout() {
        Runnable timeout = pendingScanTimeout;
        if (timeout != null) {
            mainHandler.removeCallbacks(timeout);
            pendingScanTimeout = null;
        }
    }

    @NonNull
    private ScanResult toScanResult(@NonNull CgScan.Nearby device) {
        return new ScanResult(firstModelId(), device.name(), device.address(), device.rssi(), "CG");
    }

    @NonNull
    private String firstModelId() {
        List<CgDevice.Product> products = sdk.products();
        return products.isEmpty() ? "CG01" : products.get(0).modelId();
    }

    private void publish() {
        DeviceSnapshot next = buildSnapshot();
        current = next;
        for (Consumer<DeviceSnapshot> listener : listeners) {
            listener.accept(next);
        }
    }

    @NonNull
    private DeviceSnapshot buildSnapshot() {
        CgDevice.Snapshot snapshot = sdk.snapshot();
        BatterySnapshot battery = new BatterySnapshot(
                BatterySnapshot.UNKNOWN, BatterySnapshot.UNKNOWN,
                snapshot.battery().level(), snapshot.battery().chargerState() == 1);
        DeviceState state = CgValueMapper.toDeviceState(snapshot.values());
        String classicAddr = (targetClassic != null && !targetClassic.isEmpty())
                ? targetClassic : snapshot.deviceInfo().btAddress();
        String classicName = (targetClassicName != null && !targetClassicName.isEmpty())
                ? targetClassicName : snapshot.deviceInfo().btName();
        return new DeviceSnapshot(
                toConnectionState(snapshot.connection()),
                firstModelId(),
                battery,
                WearState.UNKNOWN,
                snapshot.deviceInfo().firmware(),
                targetBle,
                targetBleName,
                classicAddr == null ? "" : classicAddr,
                classicName == null ? "" : classicName,
                DeviceSnapshot.UNKNOWN_EAR_COLOR,
                state,
                Optional.empty(),
                List.of());
    }

    @NonNull
    private static ConnectionState toConnectionState(@NonNull CgControl.State state) {
        return switch (state) {
            case IDLE -> ConnectionState.IDLE;
            case CONNECTING -> ConnectionState.CONNECTING;
            case READY -> ConnectionState.READY;
            case FAILED -> ConnectionState.DISCONNECTED;
        };
    }

    private final class Observer implements CgControl.Listener {

        @Override
        public void onStateChanged(@NonNull CgControl.State state) {
            Consumer<ConnectSettlement> callback = null;
            ConnectSettlement outcome = null;
            if (connectSettlement != null) {
                if (state == CgControl.State.CONNECTING) {
                    connectSawLink = true;
                } else if (state == CgControl.State.READY) {
                    callback = connectSettlement;
                    connectSettlement = null;
                    outcome = new ConnectSettlement.Ready();
                } else if (state == CgControl.State.FAILED) {
                    callback = connectSettlement;
                    connectSettlement = null;
                    outcome = new ConnectSettlement.Failed(DeviceFailure.DEVICE_ERROR);
                } else if (state == CgControl.State.IDLE && connectSawLink) {
                    callback = connectSettlement;
                    connectSettlement = null;
                    outcome = new ConnectSettlement.Failed(DeviceFailure.DEVICE_ERROR);
                }
            }
            publish();
            if (callback != null) {
                callback.accept(outcome);
            }
        }

        @Override
        public void onSnapshotChanged(@NonNull CgDevice.Snapshot snapshot) {
            publish();
        }
    }
}
