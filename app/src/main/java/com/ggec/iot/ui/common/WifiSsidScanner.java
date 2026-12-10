package com.ggec.iot.ui.common;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.text.TextUtils;
import android.util.Log;

import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.ggec.iot.R;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * 可复用的 WiFi 热点扫描器（与「WiFi 配网」页同一套规则）：
 * 需要 ACCESS_FINE_LOCATION（API33+ 另需 NEARBY_WIFI_DEVICES），getScanResults 还要求系统定位开启。
 *
 * <p>调用方负责：{@link #start()} / {@link #stop()} 跟随生命周期；把
 * {@code onRequestPermissionsResult} 转给 {@link #onRequestPermissionsResult}；
 * 点扫描调用 {@link #refresh(boolean)}。扫描结果经 {@link Listener#onSsids} 回调（含当前已连接热点）。</p>
 */
public final class WifiSsidScanner {

    private static final String TAG = "WifiSsidScanner";
    private static final int REQ_SCAN = 4301;

    /** 权限/开关类提示，交给调用方映射文案（R.string）。 */
    public interface Listener {
        void onSsids(List<String> ssids, String connectedSsid);

        void onHint(int messageRes);
    }

    private final Activity host;
    private final Listener listener;
    private final WifiManager wifiManager;
    private boolean registered;

    private final BroadcastReceiver scanReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null
                    || !WifiManager.SCAN_RESULTS_AVAILABLE_ACTION.equals(intent.getAction())) {
                return;
            }
            Log.i(TAG, "SCAN_RESULTS_AVAILABLE_ACTION updated="
                    + intent.getBooleanExtra(WifiManager.EXTRA_RESULTS_UPDATED, false));
            emitCollect();
        }
    };

    public WifiSsidScanner(Activity host, Listener listener) {
        this.host = host;
        this.listener = listener;
        this.wifiManager = (WifiManager) host.getApplicationContext()
                .getSystemService(Context.WIFI_SERVICE);
    }

    /** 注册扫描结果广播并先读一次系统缓存。 */
    public void start() {
        if (!registered) {
            IntentFilter filter = new IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                host.registerReceiver(scanReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                host.registerReceiver(scanReceiver, filter);
            }
            registered = true;
        }
        if (hasScanPermission()) {
            emitCollect();
        }
    }

    public void stop() {
        if (registered) {
            try {
                host.unregisterReceiver(scanReceiver);
            } catch (IllegalArgumentException ignored) {
                // already unregistered
            }
            registered = false;
        }
    }

    /** 仅读系统缓存并回调（不主动 startScan，避免消耗扫描配额）。 */
    public void refreshCache() {
        if (hasScanPermission()) {
            emitCollect();
        }
    }

    /** 主动扫描；userInitiated 时缺失权限/开关会提示并申请。 */
    public void refresh(boolean userInitiated) {
        if (!hasScanPermission()) {
            if (userInitiated) {
                requestScanPermission();
                listener.onHint(R.string.record_wifi_provision_permission);
            }
            return;
        }
        if (wifiManager == null) {
            listener.onHint(R.string.record_wifi_provision_scan_failed);
            return;
        }
        if (!wifiManager.isWifiEnabled()) {
            listener.onHint(R.string.record_wifi_provision_wifi_off);
            return;
        }
        if (!isLocationEnabled()) {
            listener.onHint(R.string.record_wifi_provision_location_off);
            return;
        }
        int cached = emitCollect();
        boolean started;
        try {
            started = wifiManager.startScan();
        } catch (SecurityException e) {
            Log.e(TAG, "startScan SecurityException", e);
            requestScanPermission();
            listener.onHint(R.string.record_wifi_provision_permission);
            return;
        }
        if (!started && cached == 0 && userInitiated) {
            listener.onHint(R.string.record_wifi_provision_scan_empty);
        }
    }

    public boolean onRequestPermissionsResult(int requestCode, String[] permissions,
                                              int[] grantResults) {
        if (requestCode != REQ_SCAN) {
            return false;
        }
        if (hasScanPermission()) {
            refresh(true);
        } else {
            listener.onHint(R.string.record_wifi_provision_permission);
        }
        return true;
    }

    /** 去重后的 SSID 列表（含当前已连接）。返回可选项数量。 */
    private int emitCollect() {
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        String connected = connectedSsid();
        if (!TextUtils.isEmpty(connected)) {
            unique.add(connected);
        }
        if (hasScanPermission() && wifiManager != null) {
            List<ScanResult> results;
            try {
                results = wifiManager.getScanResults();
            } catch (SecurityException e) {
                results = null;
            }
            if (results != null) {
                List<ScanResult> sorted = new ArrayList<>(results);
                sorted.sort((a, b) -> Integer.compare(b.level, a.level));
                for (ScanResult r : sorted) {
                    if (r == null) {
                        continue;
                    }
                    String ssid = r.SSID;
                    if (TextUtils.isEmpty(ssid) || "<unknown ssid>".equalsIgnoreCase(ssid)) {
                        continue;
                    }
                    unique.add(ssid);
                }
            }
        }
        listener.onSsids(new ArrayList<>(unique), connected);
        return unique.size();
    }

    public String connectedSsid() {
        if (wifiManager == null) {
            return null;
        }
        try {
            WifiInfo info = wifiManager.getConnectionInfo();
            if (info == null) {
                return null;
            }
            String ssid = info.getSSID();
            if (TextUtils.isEmpty(ssid) || "<unknown ssid>".equalsIgnoreCase(ssid)) {
                return null;
            }
            if (ssid.startsWith("\"") && ssid.endsWith("\"") && ssid.length() >= 2) {
                ssid = ssid.substring(1, ssid.length() - 1);
            }
            return TextUtils.isEmpty(ssid) ? null : ssid;
        } catch (SecurityException e) {
            return null;
        }
    }

    public static int requestScanPermissionCode() {
        return REQ_SCAN;
    }

    private boolean hasScanPermission() {
        boolean fine = ContextCompat.checkSelfPermission(host,
                Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        if (!fine) {
            return false;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return ContextCompat.checkSelfPermission(host,
                    Manifest.permission.NEARBY_WIFI_DEVICES) == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    private void requestScanPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ActivityCompat.requestPermissions(host, new String[]{
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                    Manifest.permission.NEARBY_WIFI_DEVICES
            }, REQ_SCAN);
        } else {
            ActivityCompat.requestPermissions(host, new String[]{
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
            }, REQ_SCAN);
        }
    }

    private boolean isLocationEnabled() {
        LocationManager lm = (LocationManager) host.getSystemService(Context.LOCATION_SERVICE);
        if (lm == null) {
            return true;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && lm.isLocationEnabled()) {
            return true;
        }
        try {
            return lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
                    || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER);
        } catch (Exception e) {
            return true;
        }
    }
}
