package com.yovo.biz_ggec_wy.internal.scan;

import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_ggec_wy.api.WyControl;
import com.yovo.biz_ggec_wy.api.WyScan;
import com.yovo.biz_ggec_wy.internal.center.port.WyBleScanPort;
import com.yovo.biz_ggec_wy.internal.center.port.WyClassicRadioPort;
import com.yovo.biz_ggec_wy.provider.lib_common.log.WyLog;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * WY 设备扫描器：通过 BLE 广播名称 {@code GGEC CES} 发现设备（型号归属 {@code WY01}），
 * 对外输出名称优先取同地址的经典蓝牙名称（来自已配对列表与经典发现缓存），
 * 未获取到时回退为 BLE 广播名；维护附近设备表并派发视图与事件。
 */
public final class WyClassicScanner {

    private static final String TAG = "WyClassicScanner";
    public static final String MODEL_WY01 = "WY01";
    public static final String BLE_NAME_PREFIX = "GGEC CES";

    public interface MainDispatcher {
        void post(@NonNull Runnable r);
    }

    private final WyClassicRadioPort radio;
    private final WyBleScanPort bleScan;
    private final MainDispatcher mainDispatcher;
    private final WyScanSession scanSession = new WyScanSession();
    private final WyNearbyRegistry registry = new WyNearbyRegistry();
    private final Map<String, String> classicNamesByAddress = new ConcurrentHashMap<>();

    @Nullable
    private volatile WyScan.Listener currentListener;
    private volatile WyScan.Rule currentRule = WyScan.Rule.none();
    private volatile long lastFrameAtMillis;

    public WyClassicScanner(@NonNull WyClassicRadioPort radio,
                            @NonNull WyBleScanPort bleScan) {
        this(radio, bleScan, createDefaultDispatcher());
    }

    public WyClassicScanner(@NonNull WyClassicRadioPort radio,
                            @NonNull WyBleScanPort bleScan,
                            @NonNull MainDispatcher mainDispatcher) {
        this.radio = Objects.requireNonNull(radio, "radio");
        this.bleScan = Objects.requireNonNull(bleScan, "bleScan");
        this.mainDispatcher = Objects.requireNonNull(mainDispatcher, "mainDispatcher");
    }

    private static MainDispatcher createDefaultDispatcher() {
        if (Looper.getMainLooper() != null) {
            Handler handler = new Handler(Looper.getMainLooper());
            return handler::post;
        }
        return Runnable::run;
    }

    public boolean isScanning() {
        return scanSession.isScanning();
    }

    public void start(@NonNull WyScan.Listener listener) {
        Objects.requireNonNull(listener, "listener");
        stop();
        this.currentListener = listener;
        registry.clear();
        classicNamesByAddress.clear();
        long generation = scanSession.begin();
        WyLog.i(TAG, "启动 WY BLE 扫描 (GGEC CES)，generation=" + generation);

        cacheBondedClassicNames();
        reportBondedDevices(generation);
        startClassicNameDiscovery(generation);

        bleScan.start(new WyBleScanPort.Listener() {
            @Override
            public void onDeviceFound(@NonNull String name, @NonNull String address,
                                      int rssi, long timestampMillis) {
                if (!scanSession.isCurrent(generation)) {
                    return;
                }
                if (!matchesBleName(name)) {
                    return;
                }
                lastFrameAtMillis = timestampMillis;
                String displayName = resolveDisplayName(address, name);
                registry.update(MODEL_WY01, address, displayName, rssi, timestampMillis);
                dispatchUpdated(generation);
            }

            @Override
            public void onScanStopped() {
                if (scanSession.end(generation)) {
                    radio.stopDiscovery();
                    WyLog.i(TAG, "扫描完成，generation=" + generation);
                    mainDispatcher.post(() -> {
                        WyScan.Listener l = currentListener;
                        if (l != null) {
                            l.onFinished();
                        }
                    });
                }
            }

            @Override
            public void onScanFailed(@NonNull WyControl.Failure failure) {
                if (scanSession.end(generation)) {
                    radio.stopDiscovery();
                    WyLog.e(TAG, "扫描失败，generation=" + generation + ", failure=" + failure);
                    mainDispatcher.post(() -> {
                        WyScan.Listener l = currentListener;
                        if (l != null) {
                            l.onFailed(failure);
                        }
                    });
                }
            }
        });
    }

    public void stop() {
        if (scanSession.isScanning()) {
            WyLog.i(TAG, "停止 WY BLE 扫描");
        }
        scanSession.stop();
        bleScan.stop();
        radio.stopDiscovery();
    }

    private void cacheBondedClassicNames() {
        List<WyClassicRadioPort.BondedDevice> bondedList = radio.getBondedDevices();
        if (bondedList == null || bondedList.isEmpty()) {
            return;
        }
        for (WyClassicRadioPort.BondedDevice dev : bondedList) {
            cacheClassicName(dev.address(), dev.name());
        }
    }

    private void startClassicNameDiscovery(long generation) {
        radio.startDiscovery(new WyClassicRadioPort.DiscoveryListener() {
            @Override
            public void onDeviceDiscovered(@NonNull String name, @NonNull String address,
                                           int rssi, long timestampMillis) {
                if (!scanSession.isCurrent(generation)) {
                    return;
                }
                String trimmed = cacheClassicName(address, name);
                if (trimmed == null) {
                    return;
                }
                if (registry.updateNameIfPresent(address, trimmed)) {
                    dispatchUpdated(generation);
                }
            }

            @Override
            public void onDiscoveryFinished() {
                WyLog.d(TAG, "经典蓝牙名称发现结束，generation=" + generation);
            }

            @Override
            public void onDiscoveryFailed(@NonNull WyControl.Failure failure) {
                WyLog.w(TAG, "经典蓝牙名称发现失败，generation=" + generation + ", failure=" + failure);
            }
        });
    }

    @Nullable
    private String cacheClassicName(@Nullable String address, @Nullable String name) {
        if (address == null || name == null) {
            return null;
        }
        String key = normalizeAddress(address);
        String trimmed = name.trim();
        if (key.isEmpty() || trimmed.isEmpty()) {
            return null;
        }
        classicNamesByAddress.put(key, trimmed);
        return trimmed;
    }

    @NonNull
    private String resolveDisplayName(@NonNull String address, @NonNull String bleName) {
        String classicName = classicNamesByAddress.get(normalizeAddress(address));
        if (classicName != null && !classicName.isEmpty()) {
            return classicName;
        }
        return bleName.trim();
    }

    @NonNull
    private static String normalizeAddress(@NonNull String address) {
        return address.trim().toUpperCase(Locale.US);
    }

    private void dispatchUpdated(long generation) {
        List<WyScan.Found> foundList = view().devices();
        mainDispatcher.post(() -> {
            WyScan.Listener l = currentListener;
            if (l != null && scanSession.isCurrent(generation)) {
                l.onUpdated(foundList);
            }
        });
    }

    private static boolean matchesBleName(@Nullable String name) {
        return name != null && name.trim().toUpperCase(Locale.US).startsWith(BLE_NAME_PREFIX);
    }

    private boolean isModelAccepted(@NonNull String modelId) {
        WyScan.Rule rule = currentRule;
        if (rule == null || rule.modelIds() == null || rule.modelIds().isEmpty()) {
            return true;
        }
        return rule.modelIds().contains(modelId);
    }

    private void reportBondedDevices(long generation) {
        if (!isModelAccepted(MODEL_WY01)) {
            return;
        }
        List<WyClassicRadioPort.BondedDevice> bondedList = radio.getBondedDevices();
        if (bondedList == null || bondedList.isEmpty()) {
            return;
        }
        boolean hasUpdate = false;
        long now = System.currentTimeMillis();
        for (WyClassicRadioPort.BondedDevice dev : bondedList) {
            String name = dev.name();
            String address = dev.address();
            if (!matchesBleName(name)) {
                continue;
            }
            registry.update(MODEL_WY01, address, name.trim(), 0, now);
            hasUpdate = true;
        }
        if (hasUpdate) {
            List<WyScan.Found> foundList = view().devices();
            mainDispatcher.post(() -> {
                WyScan.Listener l = currentListener;
                if (l != null && scanSession.isCurrent(generation)) {
                    l.onUpdated(foundList);
                }
            });
        }
    }

    public void setFilterRule(@NonNull WyScan.Rule rule) {
        this.currentRule = Objects.requireNonNull(rule, "rule");
        WyScan.Listener l = currentListener;
        if (l != null) {
            if (scanSession.isScanning()) {
                reportBondedDevices(scanSession.currentGeneration());
            }
            List<WyScan.Found> found = view().devices();
            mainDispatcher.post(() -> l.onUpdated(found));
        }
    }

    @NonNull
    public WyScan.View view() {
        return registry.buildView(isScanning(), currentRule);
    }

    @NonNull
    public WyScan.Health health() {
        return new WyScan.Health(isScanning(), false, false, lastFrameAtMillis);
    }
}
