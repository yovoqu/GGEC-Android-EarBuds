package com.ggec.iot.domain.device.center;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.device.model.ConnectSettlement;
import com.ggec.iot.domain.device.model.ControlValue;
import com.ggec.iot.domain.device.model.DeviceAction;
import com.ggec.iot.domain.device.model.DeviceFailure;
import com.ggec.iot.domain.device.model.DeviceFormFactor;
import com.ggec.iot.domain.device.model.DeviceProfileView;
import com.ggec.iot.domain.device.model.DeviceSnapshot;
import com.ggec.iot.domain.device.model.DeviceTarget;
import com.ggec.iot.domain.device.model.DeviceWriteResult;
import com.ggec.iot.domain.device.model.RefreshScope;
import com.ggec.iot.domain.device.model.ScanResult;
import com.ggec.iot.domain.device.port.DeviceCapabilityCatalog;
import com.ggec.iot.domain.device.port.DeviceDriverPort;
import com.ggec.iot.domain.device.port.Subscription;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * 回归测试：验证 {@link DeviceScanner} 在切换筛选条件时（尤其是旧驱动在 stopScan 时同步回调 onFinished），
 * 不会误触发旧批次的 onFinished 而导致扫描卡死。
 */
public final class DeviceScannerTest {

    private static final class SyncStopDriver implements DeviceDriverPort {
        private final String id;
        private final DeviceProfileView profile;
        private Runnable onFinished;
        private Consumer<List<ScanResult>> onResults;
        private boolean scanning;

        SyncStopDriver(String id, String modelId) {
            this.id = id;
            this.profile = new DeviceProfileView(modelId, modelId, DeviceFormFactor.EARBUDS, List.of());
        }

        void emit(ScanResult item) {
            if (onResults != null) {
                onResults.accept(List.of(item));
            }
        }

        @NonNull
        @Override
        public String driverId() {
            return id;
        }

        @NonNull
        @Override
        public DeviceCapabilityCatalog catalog() {
            return new DeviceCapabilityCatalog() {
                @NonNull
                @Override
                public List<DeviceProfileView> models() {
                    return List.of(profile);
                }

                @NonNull
                @Override
                public Optional<DeviceProfileView> model(String modelId) {
                    return profile.modelId().equals(modelId) ? Optional.of(profile) : Optional.empty();
                }
            };
        }

        @NonNull
        @Override
        public DeviceSnapshot snapshot() {
            return DeviceSnapshot.idle();
        }

        @NonNull
        @Override
        public Subscription observe(@NonNull Consumer<DeviceSnapshot> listener) {
            return () -> { };
        }

        @Override
        public void connect(@NonNull DeviceTarget target, @NonNull Consumer<ConnectSettlement> onSettled) {
        }

        @Override
        public void disconnect() {
        }

        @Override
        public void fetch(@NonNull RefreshScope scope, @NonNull Consumer<DeviceWriteResult> callback) {
        }

        @Override
        public void writeWithProgress(@NonNull String capabilityId, @NonNull ControlValue value,
                                      @NonNull Runnable onStarted, @NonNull Consumer<DeviceWriteResult> callback) {
        }

        @Override
        public void perform(@NonNull DeviceAction action, @NonNull Consumer<DeviceWriteResult> callback) {
        }

        @Override
        public void filterModels(@NonNull Set<String> modelIds) {
        }

        @Override
        public void startScanBatch(@NonNull Consumer<List<ScanResult>> onResults,
                                   @NonNull Consumer<DeviceFailure> onFailed,
                                   @NonNull Runnable onFinished,
                                   @NonNull Consumer<ScanResult> onRemoved) {
            this.scanning = true;
            this.onResults = onResults;
            this.onFinished = onFinished;
        }

        @Override
        public void stopScan() {
            this.scanning = false;
            Runnable cb = this.onFinished;
            this.onFinished = null;
            if (cb != null) {
                cb.run();
            }
        }

        @Override
        public boolean isScanning() {
            return scanning;
        }

        @Override
        public void close() {
        }
    }

    @Test
    public void switchingFilterAwayFromSyncStopDriverDoesNotBrickScan() {
        SyncStopDriver recordDriver = new SyncStopDriver("record", "AMBIQ");
        SyncStopDriver hsDriver = new SyncStopDriver("hs", "HS02");
        DeviceScanner scanner = new DeviceScanner(new DeviceDriverRegistry(List.of(recordDriver, hsDriver)));

        AtomicInteger finishedCount = new AtomicInteger();
        List<List<ScanResult>> received = new ArrayList<>();

        scanner.filterModels(Set.of("AMBIQ"));
        scanner.startScanBatch(received::add, f -> { }, finishedCount::incrementAndGet, r -> { });
        assertTrue(scanner.isScanning());

        // 切到 HS02：recordDriver.stopScan() 同步回调 onFinished，不得误杀新批次
        scanner.filterModels(Set.of("HS02"));
        assertEquals("旧批次的同步 onFinished 不得误触发外层回调", 0, finishedCount.get());
        assertTrue(scanner.isScanning());

        hsDriver.emit(new ScanResult("HS02", "V12", "AA:BB:CC:DD:EE:FF", -40));
        assertEquals(1, received.size());
        assertEquals("HS02", received.get(0).get(0).modelId());
    }
}
