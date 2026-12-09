package com.ggec.iot.record.ui;

import android.Manifest;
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
import android.os.Bundle;
import android.text.TextUtils;
import android.util.Log;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import com.ggec.iot.R;
import com.ggec.iot.domain.record.model.RecordConnectionState;
import com.ggec.iot.domain.record.model.RecordWifiStatus;
import com.ggec.iot.domain.record.port.RecordControlPort;
import com.ggec.iot.domain.record.port.RecordObserver;
import com.ggec.iot.record.wiring.RecordGraph;
import com.ggec.iot.wiring.AppContainer;
import com.yohu.youi.api.feedback.YoToast;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/**
 * WiFi STA 配网页：扫描手机附近热点，经 BLE 下发 WIFI CmdStart，并查询/监听 CmdStatus。
 * 优先复用主壳已连接的 Record 会话，不主动断开共享连接。
 */
public final class WifiProvisionActivity extends AppCompatActivity {

    public static final String EXTRA_MAC = "extra_mac";
    public static final String EXTRA_NAME = "extra_name";

    private static final String TAG = "WifiProvision";
    private static final int REQ_WIFI_SCAN = 4201;

    @Nullable
    private RecordGraph graph;
    private RecordControlPort control;

    private TextView linkStatusView;
    private TextView selectedView;
    private TextView deviceStatusView;
    private EditText ssidInput;
    private EditText passwordInput;
    private Spinner ssidSpinner;

    private WifiManager wifiManager;
    private ArrayAdapter<String> ssidAdapter;
    /** index0 为占位「请选择」，其后为 SSID。 */
    private final List<String> ssidItems = new ArrayList<>();
    private boolean spinnerUpdating;

    @Nullable
    private String selectedSsid;

    private final BroadcastReceiver scanReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null
                    || !WifiManager.SCAN_RESULTS_AVAILABLE_ACTION.equals(intent.getAction())) {
                return;
            }
            boolean updated = intent.getBooleanExtra(WifiManager.EXTRA_RESULTS_UPDATED, false);
            Log.i(TAG, "scanReceiver: EXTRA_RESULTS_UPDATED=" + updated);
            applyScanResults(true);
        }
    };

    @NonNull
    public static Intent intent(@NonNull Context context) {
        return new Intent(context, WifiProvisionActivity.class);
    }

    @NonNull
    public static Intent intent(@NonNull Context context,
                                @NonNull String macAddress,
                                @Nullable String name) {
        Intent intent = intent(context);
        intent.putExtra(EXTRA_MAC, macAddress);
        if (name != null && !name.isEmpty()) {
            intent.putExtra(EXTRA_NAME, name);
        }
        return intent;
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_wifi_provision);

        AppContainer container = AppContainer.from(this);
        if (container != null) {
            control = container.device().recordControlPort();
        } else {
            graph = new RecordGraph(getApplicationContext());
            control = graph.control();
        }
        wifiManager = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);

        View root = findViewById(android.R.id.content);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });

        linkStatusView = findViewById(R.id.wifi_provision_link_status);
        selectedView = findViewById(R.id.wifi_provision_selected);
        deviceStatusView = findViewById(R.id.wifi_provision_device_status);
        ssidInput = findViewById(R.id.wifi_provision_ssid_input);
        passwordInput = findViewById(R.id.wifi_provision_password);
        ssidSpinner = findViewById(R.id.wifi_provision_ssid_spinner);

        ssidItems.add(getString(R.string.record_wifi_provision_spinner_placeholder));
        ssidAdapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, ssidItems);
        ssidSpinner.setAdapter(ssidAdapter);
        ssidSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (spinnerUpdating || position <= 0 || position >= ssidItems.size()) {
                    if (!spinnerUpdating && position == 0) {
                        selectedSsid = null;
                        selectedView.setText(R.string.record_wifi_provision_selected_none);
                    }
                    return;
                }
                selectSsid(ssidItems.get(position));
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        findViewById(R.id.wifi_provision_scan).setOnClickListener(v -> startWifiScan());
        findViewById(R.id.wifi_provision_confirm).setOnClickListener(v -> confirmProvision());
        findViewById(R.id.wifi_provision_refresh_status).setOnClickListener(v -> {
            if (!ensureReady()) {
                return;
            }
            control.refreshWifiStatus();
            YoToast.show(this, getString(R.string.record_wifi_provision_querying));
        });

        control.setObserver(new RecordObserver() {
            @Override
            public void onConnectionStateChanged(RecordConnectionState state) {
                linkStatusView.setText(labelFor(state));
            }

            @Override
            public void onConnectionFailed(String message) {
                linkStatusView.setText(getString(R.string.record_status_failed, message));
            }

            @Override
            public void onSessionError(String message) {
                YoToast.show(WifiProvisionActivity.this, message);
            }

            @Override
            public void onWifiStatusUpdated(RecordWifiStatus status) {
                renderDeviceStatus(status);
            }
        });

        if (control.isReady()) {
            linkStatusView.setText(R.string.record_state_ready);
            control.refreshWifiStatus();
        } else {
            linkStatusView.setText(R.string.record_wifi_provision_need_connect);
            maybeConnectFromIntent();
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        IntentFilter filter = new IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(scanReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(scanReceiver, filter);
        }
        // 进入页只读系统缓存，不主动 startScan（避免一进页就耗尽扫描配额）。
        logPermissionSnapshot("onStart");
        if (hasScanPermission()) {
            applyScanResults(false);
        } else {
            Log.w(TAG, "onStart: missing scan permission, skip cache load");
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 从系统 WiFi 页返回后，常能读到系统刚扫到的缓存。
        if (hasScanPermission()) {
            int count = applyScanResults(false);
            Log.i(TAG, "onResume: refresh cache unique=" + count);
        }
    }

    @Override
    protected void onStop() {
        try {
            unregisterReceiver(scanReceiver);
        } catch (IllegalArgumentException ignored) {
            // already unregistered
        }
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        if (control != null) {
            control.setObserver(null);
        }
        if (graph != null) {
            graph.close();
            graph = null;
        }
        super.onDestroy();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode,
                                           @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_WIFI_SCAN) {
            return;
        }
        for (int i = 0; i < permissions.length; i++) {
            int granted = i < grantResults.length ? grantResults[i] : PackageManager.PERMISSION_DENIED;
            Log.i(TAG, "onRequestPermissionsResult: " + permissions[i] + "="
                    + (granted == PackageManager.PERMISSION_GRANTED ? "GRANTED" : "DENIED"));
        }
        logPermissionSnapshot("afterPermissionResult");
        if (hasScanPermission()) {
            startWifiScan();
        } else {
            Log.w(TAG, "onRequestPermissionsResult: scan permission still denied");
            YoToast.show(this, getString(R.string.record_wifi_provision_permission));
        }
    }

    private void maybeConnectFromIntent() {
        Intent intent = getIntent();
        if (intent == null) {
            return;
        }
        String mac = intent.getStringExtra(EXTRA_MAC);
        if (mac == null || mac.isBlank()) {
            return;
        }
        String name = intent.getStringExtra(EXTRA_NAME);
        linkStatusView.setText(R.string.record_state_connecting);
        control.connect(mac.trim(), name == null ? "" : name);
    }

    private boolean ensureReady() {
        if (control.isReady()) {
            return true;
        }
        YoToast.show(this, getString(R.string.record_wifi_provision_need_connect));
        return false;
    }

    private void confirmProvision() {
        if (!ensureReady()) {
            return;
        }
        String ssid = resolveSsid();
        if (TextUtils.isEmpty(ssid)) {
            YoToast.show(this, getString(R.string.record_wifi_provision_ssid_required));
            return;
        }
        String password = passwordInput.getText() == null
                ? ""
                : passwordInput.getText().toString();
        control.wifiStaStart(ssid, password);
        selectedView.setText(getString(R.string.record_wifi_provision_selected, ssid));
        YoToast.show(this, getString(R.string.record_wifi_provision_sent));
        // 下发后主动拉一次状态；后续仍靠 IND 自动刷新。
        control.refreshWifiStatus();
    }

    @NonNull
    private String resolveSsid() {
        CharSequence typed = ssidInput.getText();
        if (typed != null && !TextUtils.isEmpty(typed.toString().trim())) {
            return typed.toString().trim();
        }
        return selectedSsid == null ? "" : selectedSsid;
    }

    private void selectSsid(@NonNull String ssid) {
        selectedSsid = ssid;
        ssidInput.setText(ssid);
        selectedView.setText(getString(R.string.record_wifi_provision_selected, ssid));
        int index = ssidItems.indexOf(ssid);
        if (index > 0 && ssidSpinner.getSelectedItemPosition() != index) {
            spinnerUpdating = true;
            ssidSpinner.setSelection(index);
            spinnerUpdating = false;
        }
    }

    private void startWifiScan() {
        Log.i(TAG, "startWifiScan: click/request");
        logPermissionSnapshot("startWifiScan");
        // 官方：startScan/getScanResults 在任意 API（含 33+）都要 ACCESS_FINE_LOCATION；
        // 仅 NEARBY_WIFI 不能列举 SSID。API 33+ 同时声明/申请 NEARBY_WIFI。
        if (!hasScanPermission()) {
            Log.w(TAG, "startWifiScan: missing FINE(+NEARBY) -> request");
            requestScanPermission();
            YoToast.show(this, getString(R.string.record_wifi_provision_permission));
            return;
        }
        if (wifiManager == null) {
            Log.e(TAG, "startWifiScan: WifiManager is null");
            YoToast.show(this, getString(R.string.record_wifi_provision_scan_failed));
            return;
        }
        boolean wifiEnabled = wifiManager.isWifiEnabled();
        boolean locationOn = isLocationEnabled();
        Log.i(TAG, "startWifiScan: wifiEnabled=" + wifiEnabled
                + " sdk=" + Build.VERSION.SDK_INT
                + " locationEnabled=" + locationOn);
        if (!wifiEnabled) {
            YoToast.show(this, getString(R.string.record_wifi_provision_wifi_off));
            return;
        }
        // getScanResults 还要求系统定位服务开启。
        if (!locationOn) {
            Log.w(TAG, "startWifiScan: location service off (required for WiFi scan list)");
            YoToast.show(this, getString(R.string.record_wifi_provision_location_off));
            return;
        }
        int cached = applyScanResults(false);
        Log.i(TAG, "startWifiScan: cachedUniqueSsids=" + cached);
        boolean started;
        try {
            started = wifiManager.startScan();
            Log.i(TAG, "startWifiScan: WifiManager.startScan()=" + started);
        } catch (SecurityException e) {
            Log.e(TAG, "startWifiScan: startScan SecurityException", e);
            requestScanPermission();
            YoToast.show(this, getString(R.string.record_wifi_provision_permission));
            return;
        }
        if (started) {
            Log.i(TAG, "startWifiScan: waiting for SCAN_RESULTS_AVAILABLE_ACTION");
            scheduleScanResultRecheck(false);
            return;
        }
        if (cached > 0) {
            Log.w(TAG, "startWifiScan: startScan=false, keep cached list size=" + cached);
            return;
        }
        // startScan 失败且无缓存：引导去系统 WiFi 页触发系统扫描，返回后 onResume 刷新。
        Log.w(TAG, "startWifiScan: startScan=false empty cache -> hint system wifi");
        YoToast.show(this, getString(R.string.record_wifi_provision_scan_empty));
    }

    /** startScan 异步/失败时再补读缓存，避免误判为空。 */
    private void scheduleScanResultRecheck(boolean toastIfEmpty) {
        ssidSpinner.postDelayed(() -> {
            int count = applyScanResults(false);
            Log.i(TAG, "scanResultRecheck: unique=" + count + " toastIfEmpty=" + toastIfEmpty);
            if (toastIfEmpty && count == 0) {
                YoToast.show(this, getString(R.string.record_wifi_provision_scan_empty));
            }
        }, 1500L);
    }

    /** @return 下拉中可选 SSID 数量（不含占位项） */
    private int applyScanResults(boolean toastIfEmpty) {
        if (!hasScanPermission()) {
            Log.w(TAG, "applyScanResults: skip, no permission");
            return 0;
        }
        if (wifiManager == null) {
            Log.w(TAG, "applyScanResults: skip, WifiManager null");
            return 0;
        }
        List<ScanResult> results;
        try {
            results = wifiManager.getScanResults();
        } catch (SecurityException e) {
            Log.e(TAG, "applyScanResults: getScanResults SecurityException", e);
            YoToast.show(this, getString(R.string.record_wifi_provision_permission));
            return 0;
        }
        int rawCount = results == null ? -1 : results.size();
        int emptyOrUnknown = 0;
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        String connected = currentConnectedSsid();
        if (!TextUtils.isEmpty(connected)) {
            unique.add(connected);
        }
        if (results != null && !results.isEmpty()) {
            List<ScanResult> sorted = new ArrayList<>(results);
            sorted.sort((a, b) -> Integer.compare(b.level, a.level));
            for (ScanResult result : sorted) {
                if (result == null) {
                    continue;
                }
                String ssid = result.SSID;
                if (TextUtils.isEmpty(ssid) || "<unknown ssid>".equalsIgnoreCase(ssid)) {
                    emptyOrUnknown++;
                    continue;
                }
                unique.add(ssid);
            }
        }
        String previous = selectedSsid;
        spinnerUpdating = true;
        ssidItems.clear();
        ssidItems.add(getString(R.string.record_wifi_provision_spinner_placeholder));
        ssidItems.addAll(unique);
        ssidAdapter.notifyDataSetChanged();
        int selectIndex = 0;
        if (!TextUtils.isEmpty(previous)) {
            int found = ssidItems.indexOf(previous);
            if (found > 0) {
                selectIndex = found;
            }
        } else if (!TextUtils.isEmpty(connected)) {
            int found = ssidItems.indexOf(connected);
            if (found > 0) {
                selectIndex = found;
                selectedSsid = connected;
                ssidInput.setText(connected);
                selectedView.setText(getString(R.string.record_wifi_provision_selected, connected));
            }
        }
        if (selectIndex == 0) {
            selectedSsid = null;
            selectedView.setText(R.string.record_wifi_provision_selected_none);
        }
        ssidSpinner.setSelection(selectIndex);
        spinnerUpdating = false;
        int selectable = Math.max(0, ssidItems.size() - 1);
        Log.i(TAG, "applyScanResults: raw=" + rawCount
                + " emptyOrUnknown=" + emptyOrUnknown
                + " unique=" + unique.size()
                + " connected=" + (connected == null ? "-" : connected)
                + " toastIfEmpty=" + toastIfEmpty
                + " sample=" + sampleSsids(unique, 5));
        if (toastIfEmpty && selectable == 0) {
            YoToast.show(this, getString(R.string.record_wifi_provision_scan_empty));
        }
        return selectable;
    }

    @Nullable
    private String currentConnectedSsid() {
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
            Log.w(TAG, "currentConnectedSsid: SecurityException", e);
            return null;
        }
    }

    private void logPermissionSnapshot(@NonNull String where) {
        int fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION);
        int coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION);
        int nearby = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                ? ContextCompat.checkSelfPermission(this, Manifest.permission.NEARBY_WIFI_DEVICES)
                : PackageManager.PERMISSION_DENIED;
        Log.i(TAG, where
                + " sdk=" + Build.VERSION.SDK_INT
                + " FINE=" + permName(fine)
                + " COARSE=" + permName(coarse)
                + " NEARBY_WIFI=" + (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                ? permName(nearby) : "N/A")
                + " hasScanPermission=" + hasScanPermission()
                + " locationEnabled=" + isLocationEnabled()
                + " wifiEnabled=" + (wifiManager != null && wifiManager.isWifiEnabled()));
    }

    @NonNull
    private static String permName(int result) {
        return result == PackageManager.PERMISSION_GRANTED ? "GRANTED" : "DENIED";
    }

    @NonNull
    private static String sampleSsids(@NonNull LinkedHashSet<String> ssids, int limit) {
        if (ssids.isEmpty()) {
            return "[]";
        }
        StringBuilder sb = new StringBuilder("[");
        int i = 0;
        for (String ssid : ssids) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(ssid);
            i++;
            if (i >= limit) {
                break;
            }
        }
        if (ssids.size() > limit) {
            sb.append(",...");
        }
        sb.append(']');
        return sb.toString();
    }

    private boolean isLocationEnabled() {
        LocationManager lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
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

    /**
     * 列举 SSID：必须 ACCESS_FINE_LOCATION；API 33+ 另需 NEARBY_WIFI_DEVICES。
     */
    private boolean hasScanPermission() {
        boolean fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        if (!fine) {
            return false;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return ContextCompat.checkSelfPermission(this, Manifest.permission.NEARBY_WIFI_DEVICES)
                    == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    private void requestScanPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ActivityCompat.requestPermissions(this, new String[]{
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                    Manifest.permission.NEARBY_WIFI_DEVICES
            }, REQ_WIFI_SCAN);
            return;
        }
        ActivityCompat.requestPermissions(this, new String[]{
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
        }, REQ_WIFI_SCAN);
    }

    private void renderDeviceStatus(@NonNull RecordWifiStatus status) {
        String text = String.format(Locale.US,
                "mode=%s\nstatus=%s\ncause=%s\nssid=%s\nip=%s\nhttpd=%s",
                emptyDash(status.mode()),
                emptyDash(status.status()),
                emptyDash(status.cause()),
                emptyDash(status.ssid()),
                emptyDash(status.ip()),
                emptyDash(status.httpd()));
        deviceStatusView.setText(text);
    }

    @NonNull
    private static String emptyDash(@Nullable String value) {
        return value == null || value.isEmpty() ? "-" : value;
    }

    private int labelFor(RecordConnectionState state) {
        return switch (state) {
            case IDLE -> R.string.record_status_idle;
            case CONNECTING -> R.string.record_state_connecting;
            case CONNECTED -> R.string.record_state_connected;
            case READY -> R.string.record_state_ready;
            case DISCONNECTED -> R.string.record_state_disconnected;
        };
    }
}
