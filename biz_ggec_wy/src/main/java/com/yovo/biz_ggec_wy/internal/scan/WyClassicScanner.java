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
import java.util.Objects;

/**
 * WY 设备扫描器：
 * <ul>
 *   <li>设备识别：仅通过 BLE 广播包 Manufacturer Specific Data（{@code AD Type 0xFF}）中的
 *       固定厂商标识 {@code GGEC}（{@code 0x47474543}，兼容旧版 {@code GGEC_CES} / {@code GGEC CES}）
 *       按 AD TLV 动态遍历识别 {@code WY01} 设备；过滤规则单一定义在本类并下发给 {@link WyBleScanPort}，
 *       不依赖 {@code AD Type 0x09} 的内容、前缀、长度或字段顺序。</li>
 *   <li>设备名称：{@code AD Type 0x09}（Complete Local Name）为动态变化的 BLE 设备名，
 *       直接透传并随最新广播帧实时更新（{@code bleName}），不再读取或展示经典蓝牙名称；
 *       未扫描到 BLE 名称时保持空串 {@code ""}，严禁兜底。</li>
 * </ul>
 */
public final class WyClassicScanner {

    private static final String TAG = "WyClassicScanner";
    private static final int AD_TYPE_MANUFACTURER_SPECIFIC_DATA = 0xFF;
    public static final String MODEL_WY01 = "WY01";
    public static final String ADV_MARKER = "GGEC";
    private static final String LEGACY_ADV_MARKER_UNDERSCORE = "GGEC_CES";
    private static final String LEGACY_ADV_MARKER_SPACE = "GGEC CES";

    public interface MainDispatcher {
        void post(@NonNull Runnable r);
    }

    private final WyBleScanPort bleScan;
    private final MainDispatcher mainDispatcher;
    private final WyScanSession scanSession = new WyScanSession();
    private final WyNearbyRegistry registry = new WyNearbyRegistry();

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
        Objects.requireNonNull(radio, "radio");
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
        long generation = scanSession.begin();
        WyLog.i(TAG, "启动 WY BLE 扫描 (AD 0xFF: " + ADV_MARKER + ")，generation=" + generation);

        bleScan.start(WyClassicScanner::matchesAdvertisingData, new WyBleScanPort.Listener() {
            @Override
            public void onDeviceFound(@NonNull String bleName, @NonNull String address,
                                      int rssi, long timestampMillis) {
                if (!scanSession.isCurrent(generation)) {
                    return;
                }
                lastFrameAtMillis = timestampMillis;
                // ADV 0xFF 仅用于区分 WY01 设备；展示名直接使用扫描到的 BLE 名称，不再使用经典蓝牙名。
                registry.update(MODEL_WY01, address, bleName.trim(), "", rssi, timestampMillis);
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

    private void dispatchUpdated(long generation) {
        List<WyScan.Found> foundList = view().devices();
        mainDispatcher.post(() -> {
            WyScan.Listener l = currentListener;
            if (l != null && scanSession.isCurrent(generation)) {
                l.onUpdated(foundList);
            }
        });
    }

    static boolean matchesAdvertisingData(@Nullable byte[] rawBytes) {
        return extractAdvMarkerFromRaw(rawBytes) != null;
    }

    @Nullable
    static String extractAdvMarkerFromRaw(@Nullable byte[] rawBytes) {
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
                if (matchesAdvMarker(candidate)) {
                    return candidate;
                }
            }
            pos += dataLength;
        }
        return null;
    }

    static boolean matchesAdvMarker(@Nullable String marker) {
        if (marker == null) {
            return false;
        }
        String upper = marker.trim().toUpperCase(Locale.US);
        return upper.equals(ADV_MARKER)
                || upper.startsWith(LEGACY_ADV_MARKER_UNDERSCORE)
                || upper.startsWith(LEGACY_ADV_MARKER_SPACE);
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
