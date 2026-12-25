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

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * WY 设备扫描器：
 * <ul>
 *   <li>发现通道：通过 BLE 广播包 Manufacturer Specific Data ({@code AD Type 0xFF}) 中的
 *       {@code GGEC_CES} / {@code GGEC CES} 标识发现设备（型号归属 {@code WY01}），
 *       过滤规则单一定义在本类并下发给 {@link WyBleScanPort}。</li>
 *   <li>经典名解析：严禁与 BLE 扫描并行拉起经典 Inquiry（避免单射频硬件争用与仲裁冲突），
 *       而是通过已配对缓存与 {@link WyClassicRadioPort#resolveClassicName} 轻量只读解析
 *       系统协议栈中的经典蓝牙（BT）名称；对外直接展示 BT 名称，不用 BLE 标识做兜底，
 *       尚未解析时保持 {@code classicName=""}，并在建连就绪后由会话收敛。</li>
 * </ul>
 */
public final class WyClassicScanner {

    private static final String TAG = "WyClassicScanner";
    private static final int AD_TYPE_MANUFACTURER_SPECIFIC_DATA = 0xFF;
    public static final String MODEL_WY01 = "WY01";
    public static final String BLE_NAME_PREFIX = "GGEC_CES";
    private static final String LEGACY_BLE_NAME_PREFIX = "GGEC CES";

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
        WyLog.i(TAG, "启动 WY BLE 扫描 (AD 0xFF: " + BLE_NAME_PREFIX + ")，generation=" + generation);

        cacheBondedClassicNames();

        bleScan.start(WyClassicScanner::extractBleNameFromRaw, new WyBleScanPort.Listener() {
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
                String classicName = resolveClassicName(address);
                // 0xFF 仅用于厂商识别过滤，不作为展示名写入 bleName；WY01 直接展示 BT 名称。
                registry.update(MODEL_WY01, address, "", classicName, rssi, timestampMillis);
                dispatchUpdated(generation);
            }

            @Override
            public void onScanStopped() {
                if (scanSession.end(generation)) {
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
    private String resolveClassicName(@NonNull String address) {
        String key = normalizeAddress(address);
        String cached = classicNamesByAddress.get(key);
        if (cached != null && !cached.isEmpty()) {
            return cached;
        }
        String resolved = radio.resolveClassicName(key).trim();
        if (!resolved.isEmpty()) {
            classicNamesByAddress.put(key, resolved);
            return resolved;
        }
        return "";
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

    @Nullable
    static String extractBleNameFromRaw(@Nullable byte[] rawBytes) {
        if (rawBytes == null || rawBytes.length == 0) {
            return null;
        }
        int pos = 0;
        while (pos < rawBytes.length) {
            int length = rawBytes[pos++] & 0xFF;
            if (length == 0 || pos >= rawBytes.length) {
                break;
            }
            int dataLength = length - 1;
            int fieldType = rawBytes[pos++] & 0xFF;
            if (dataLength < 0 || pos + dataLength > rawBytes.length) {
                break;
            }
            if (fieldType == AD_TYPE_MANUFACTURER_SPECIFIC_DATA && dataLength > 0) {
                String candidate = new String(rawBytes, pos, dataLength, StandardCharsets.UTF_8).trim();
                if (matchesBleName(candidate)) {
                    return candidate;
                }
            }
            pos += dataLength;
        }
        return null;
    }

    static boolean matchesBleName(@Nullable String name) {
        if (name == null) {
            return false;
        }
        String upper = name.trim().toUpperCase(Locale.US);
        return upper.startsWith(BLE_NAME_PREFIX) || upper.startsWith(LEGACY_BLE_NAME_PREFIX);
    }

    public void setFilterRule(@NonNull WyScan.Rule rule) {
        this.currentRule = Objects.requireNonNull(rule, "rule");
        WyScan.Listener l = currentListener;
        if (l != null) {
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
