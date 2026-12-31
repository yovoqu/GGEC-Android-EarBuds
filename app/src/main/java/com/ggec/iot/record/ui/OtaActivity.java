package com.ggec.iot.record.ui;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import com.ggec.iot.R;
import com.ggec.iot.domain.permission.AppPermissionHost;
import com.ggec.iot.domain.record.model.RecordConnectionState;
import com.ggec.iot.domain.record.model.RecordWifiStatus;
import com.ggec.iot.domain.record.port.RecordControlPort;
import com.ggec.iot.domain.record.port.RecordObserver;
import com.ggec.iot.platform.device.RecordWifiPasswordStore;
import com.ggec.iot.ui.common.WifiSsidScanner;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.HeightRevealAnimator;
import com.ggec.iot.ui.design.motion.LayoutBoundsChoreographer;
import com.ggec.iot.wiring.AppContainer;
import com.google.android.material.button.MaterialButton;
import com.yohu.youi.api.feedback.YoToast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * OTA 页面（升级类型两种）：
 * <ul>
 *   <li><b>系统升级(镜像, mode=0)</b>：按键1「系统升级」= 先 WIFI CmdStart 配网，配网成功后自动下发 OTA CmdStart(0)；
 *       按键2 = OTA CmdStop。</li>
 *   <li><b>应用升级(mode=1)</b>：按键1 = WIFI CmdHttpStart 配网；按键2 = OTA CmdStart(1)；按键3 = OTA CmdStop。</li>
 * </ul>
 * 优先复用主壳已连接的 Record 会话；热点扫描复用 {@link WifiSsidScanner}。
 */
public final class OtaActivity extends AppCompatActivity {

    public static final String EXTRA_MAC = "extra_mac";
    public static final String EXTRA_NAME = "extra_name";

    private static final int TYPE_SYSTEM = 0;
    private static final int TYPE_APP = 1;

    private RecordControlPort control;
    private AppPermissionHost permissionHost;

    private TextView linkStatusView;
    private TextView connectedWifiView;
    private TextView wifiMismatchView;
    private TextView deviceStatusView;
    private TextView otaStatusView;
    private EditText passwordInput;
    private EditText ssidInput;
    private Spinner ssidSpinner;
    private RecordWifiPasswordStore wifiPasswordStore;

    private MaterialButton typeSystemBtn;
    private MaterialButton typeAppBtn;
    private LinearLayout systemActions;
    private LinearLayout appActions;

    private ArrayAdapter<String> ssidAdapter;
    private final List<String> ssidItems = new ArrayList<>();
    private boolean spinnerUpdating;
    @Nullable
    private String selectedSsid;
    @Nullable
    private WifiSsidScanner ssidScanner;

    private int selectedType = TYPE_SYSTEM;
    /** 系统升级点了“按键1”后等待 WiFi 配网成功，再自动下发 OTA CmdStart(0)。 */
    private boolean pendingSystemOta;
    @NonNull
    private RecordWifiStatus lastWifiStatus = RecordWifiStatus.empty();

    @NonNull
    public static Intent intent(@NonNull Context context) {
        return new Intent(context, OtaActivity.class);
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
        setContentView(R.layout.activity_ota);

        AppContainer container = AppContainer.from(this);
        if (container == null) {
            finish();
            return;
        }
        control = container.device().recordControlPort();
        permissionHost = container.openPermissionHost(this);

        View root = findViewById(android.R.id.content);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });

        linkStatusView = findViewById(R.id.ota_link_status);
        connectedWifiView = findViewById(R.id.ota_connected_wifi);
        wifiMismatchView = findViewById(R.id.ota_wifi_mismatch);
        deviceStatusView = findViewById(R.id.ota_device_status);
        otaStatusView = findViewById(R.id.ota_status);
        passwordInput = findViewById(R.id.ota_password);
        ssidInput = findViewById(R.id.ota_ssid_input);
        ssidSpinner = findViewById(R.id.ota_ssid_spinner);
        typeSystemBtn = findViewById(R.id.ota_type_system);
        typeAppBtn = findViewById(R.id.ota_type_app);
        systemActions = findViewById(R.id.ota_system_actions);
        appActions = findViewById(R.id.ota_app_actions);
        wifiPasswordStore = new RecordWifiPasswordStore(getApplicationContext());

        ssidItems.add(getString(R.string.record_wifi_provision_spinner_placeholder));
        ssidAdapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_dropdown_item, ssidItems);
        ssidSpinner.setAdapter(ssidAdapter);
        ssidSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (spinnerUpdating || position <= 0 || position >= ssidItems.size()) {
                    if (!spinnerUpdating && position == 0) {
                        selectedSsid = null;
                        updateWifiMismatch();
                    }
                    return;
                }
                selectSsid(ssidItems.get(position));
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        ssidInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                String text = s == null ? "" : s.toString().trim();
                if (!text.isEmpty()) {
                    fillSavedPassword(text);
                }
                updateWifiMismatch();
            }
        });
        ssidScanner = new WifiSsidScanner(this, permissionHost, ssidListener);

        typeSystemBtn.setOnClickListener(v -> setType(TYPE_SYSTEM));
        typeAppBtn.setOnClickListener(v -> setType(TYPE_APP));
        AppMotion.attachPressFeedback(typeSystemBtn, AppTokens.PRESS_SCALE_PILL);
        AppMotion.attachPressFeedback(typeAppBtn, AppTokens.PRESS_SCALE_PILL);

        View scanBtn = findViewById(R.id.ota_scan);
        AppMotion.attachPressFeedback(scanBtn, AppTokens.PRESS_SCALE_PILL);
        scanBtn.setOnClickListener(v -> {
            if (ssidScanner != null) {
                ssidScanner.refresh(true);
            }
        });

        // 系统升级
        View systemUpgradeBtn = findViewById(R.id.ota_system_upgrade);
        AppMotion.attachPressFeedback(systemUpgradeBtn, AppTokens.PRESS_SCALE_CARD);
        systemUpgradeBtn.setOnClickListener(v -> startSystemUpgrade());
        View systemStopBtn = findViewById(R.id.ota_system_stop);
        AppMotion.attachPressFeedback(systemStopBtn, AppTokens.PRESS_SCALE_CARD);
        systemStopBtn.setOnClickListener(v -> stopOta());

        // 应用升级
        View appProvisionBtn = findViewById(R.id.ota_app_provision);
        AppMotion.attachPressFeedback(appProvisionBtn, AppTokens.PRESS_SCALE_CARD);
        appProvisionBtn.setOnClickListener(v -> provisionWifiHttp());
        View appStartBtn = findViewById(R.id.ota_app_start);
        AppMotion.attachPressFeedback(appStartBtn, AppTokens.PRESS_SCALE_CARD);
        appStartBtn.setOnClickListener(v -> startAppUpgrade());
        View appStopBtn = findViewById(R.id.ota_app_stop);
        AppMotion.attachPressFeedback(appStopBtn, AppTokens.PRESS_SCALE_CARD);
        appStopBtn.setOnClickListener(v -> stopOta());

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
                YoToast.show(OtaActivity.this, message);
            }

            @Override
            public void onWifiStatusUpdated(RecordWifiStatus status) {
                lastWifiStatus = status;
                renderDeviceStatus(status);
                handlePendingSystemOta(status);
            }
        });

        setType(TYPE_SYSTEM);

        if (control.isReady()) {
            linkStatusView.setText(R.string.record_link_ready);
            control.refreshWifiStatus();
        } else {
            linkStatusView.setText(R.string.record_wifi_provision_need_connect);
            maybeConnectFromIntent();
        }
    }

    // ===================== 升级类型 =====================

    private void setType(int type) {
        selectedType = type;
        boolean system = type == TYPE_SYSTEM;
        if (systemActions.getParent() instanceof ViewGroup container
                && container.isAttachedToWindow() && container.isLaidOut()) {
            LayoutBoundsChoreographer.beginStateSwitch(container);
        }
        systemActions.setVisibility(system ? View.VISIBLE : View.GONE);
        appActions.setVisibility(system ? View.GONE : View.VISIBLE);
        AppMotion.animateAlpha(typeSystemBtn, system ? 1f : 0.5f, AppTokens.DURATION_EDGE);
        AppMotion.animateAlpha(typeAppBtn, system ? 0.5f : 1f, AppTokens.DURATION_EDGE);
    }

    // ===================== 系统升级 =====================

    private void startSystemUpgrade() {
        if (!ensureReady()) {
            return;
        }
        if (isWifiReady(lastWifiStatus)) {
            control.otaStart(0);
            otaStatusView.setText(R.string.record_ota_status_system_started);
            YoToast.show(this, getString(R.string.record_ota_sent_start));
            return;
        }
        String ssid = resolveSsid();
        if (TextUtils.isEmpty(ssid)) {
            YoToast.show(this, getString(R.string.record_wifi_provision_ssid_required));
            return;
        }
        pendingSystemOta = true;
        otaStatusView.setText(R.string.record_ota_status_provisioning);
        String password = passwordInput.getText() == null
                ? "" : passwordInput.getText().toString();
        // 记住密码：下次选同一 SSID 自动回填。
        wifiPasswordStore.save(ssid, password);
        hideIme();
        control.wifiStaStart(ssid, password);
        control.refreshWifiStatus();
        YoToast.show(this, getString(R.string.record_wifi_provision_sent));
    }

    private void handlePendingSystemOta(@NonNull RecordWifiStatus status) {
        if (!pendingSystemOta) {
            return;
        }
        String st = status.status() == null ? "" : status.status().trim();
        boolean failed = "failed".equalsIgnoreCase(st) || "fail".equalsIgnoreCase(st)
                || "error".equalsIgnoreCase(st);
        if (failed) {
            pendingSystemOta = false;
            otaStatusView.setText(R.string.record_audio_wifi_failed_no_cause);
            YoToast.show(this, getString(R.string.record_audio_wifi_failed_no_cause));
            return;
        }
        if (isWifiReady(status)) {
            pendingSystemOta = false;
            control.otaStart(0);
            otaStatusView.setText(R.string.record_ota_status_system_started);
            YoToast.show(this, getString(R.string.record_ota_sent_start));
        }
    }

    // ===================== 应用升级 =====================

    private void provisionWifiHttp() {
        if (!ensureReady()) {
            return;
        }
        String ssid = resolveSsid();
        if (TextUtils.isEmpty(ssid)) {
            YoToast.show(this, getString(R.string.record_wifi_provision_ssid_required));
            return;
        }
        String password = passwordInput.getText() == null
                ? "" : passwordInput.getText().toString();
        // 记住密码：下次选同一 SSID 自动回填。
        wifiPasswordStore.save(ssid, password);
        hideIme();
        control.wifiHttpStart(ssid, password);
        control.refreshWifiStatus();
        YoToast.show(this, getString(R.string.record_wifi_provision_sent));
    }

    private void startAppUpgrade() {
        if (!ensureReady()) {
            return;
        }
        control.otaStart(1);
        otaStatusView.setText(R.string.record_ota_status_app_started);
        YoToast.show(this, getString(R.string.record_ota_sent_start));
    }

    // ===================== 通用 =====================

    private void stopOta() {
        if (!ensureReady()) {
            return;
        }
        pendingSystemOta = false;
        control.otaStop();
        otaStatusView.setText(R.string.record_ota_status_stopped);
        YoToast.show(this, getString(R.string.record_ota_sent_stop));
    }

    private boolean isWifiReady(@Nullable RecordWifiStatus status) {
        if (status == null) {
            return false;
        }
        if (status.ip() != null && !status.ip().isEmpty()) {
            return true;
        }
        String httpd = status.httpd() == null ? "" : status.httpd().trim();
        if ("ok".equalsIgnoreCase(httpd) || "1".equals(httpd)) {
            return true;
        }
        String st = status.status() == null ? "" : status.status().trim();
        return "started".equalsIgnoreCase(st) || "ok".equalsIgnoreCase(st);
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (ssidScanner != null) {
            ssidScanner.start();
        }
        refreshConnectedWifi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (ssidScanner != null) {
            ssidScanner.refreshCache();
        }
        refreshConnectedWifi();
        updateWifiMismatch();
    }

    @Override
    protected void onStop() {
        if (ssidScanner != null) {
            ssidScanner.stop();
        }
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        if (control != null) {
            control.setObserver(null);
        }
        super.onDestroy();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (permissionHost != null) {
            permissionHost.onRequestPermissionsResult(requestCode, permissions, grantResults);
        }
    }

    private final WifiSsidScanner.Listener ssidListener = new WifiSsidScanner.Listener() {
        @Override
        public void onSsids(List<String> ssids, String connectedSsid) {
            applySsids(ssids, connectedSsid);
            updateConnectedWifi(connectedSsid);
        }

        @Override
        public void onHint(int messageRes) {
            YoToast.show(OtaActivity.this, getString(messageRes));
        }
    };

    private void applySsids(@NonNull List<String> ssids, @Nullable String connected) {
        String previous = resolveSsid();
        spinnerUpdating = true;
        ssidItems.clear();
        ssidItems.add(getString(R.string.record_wifi_provision_spinner_placeholder));
        ssidItems.addAll(ssids);
        ssidAdapter.notifyDataSetChanged();
        int selectIndex = 0;
        if (!TextUtils.isEmpty(previous)) {
            int found = ssidItems.indexOf(previous);
            if (found > 0) {
                selectIndex = found;
            }
        } else if (!TextUtils.isEmpty(connected)) {
            // 首次进入默认选中手机当前连接的热点。
            int found = ssidItems.indexOf(connected);
            if (found > 0) {
                selectIndex = found;
                selectedSsid = connected;
                ssidInput.setText(connected);
                fillSavedPassword(connected);
            }
        }
        if (selectIndex == 0) {
            selectedSsid = null;
        }
        ssidSpinner.setSelection(selectIndex);
        spinnerUpdating = false;
        updateWifiMismatch();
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

    /** 输入框优先（可手动输入 SSID）；否则回落到下拉选中的热点。 */
    @NonNull
    private String resolveSsid() {
        CharSequence typed = ssidInput == null ? null : ssidInput.getText();
        if (typed != null && !TextUtils.isEmpty(typed.toString().trim())) {
            return typed.toString().trim();
        }
        return selectedSsid == null ? "" : selectedSsid.trim();
    }

    private void selectSsid(@NonNull String ssid) {
        selectedSsid = ssid;
        ssidInput.setText(ssid);
        fillSavedPassword(ssid);
        updateWifiMismatch();
        int index = ssidItems.indexOf(ssid);
        if (index > 0 && ssidSpinner.getSelectedItemPosition() != index) {
            spinnerUpdating = true;
            ssidSpinner.setSelection(index);
            spinnerUpdating = false;
        }
    }

    /** 同一 SSID 有保存过密码就自动回填。 */
    private void fillSavedPassword(@NonNull String ssid) {
        String saved = wifiPasswordStore.passwordFor(ssid);
        if (saved != null && !saved.isEmpty()) {
            passwordInput.setText(saved);
        }
    }

    /** 显示手机当前连接的 Wi-Fi 热点。 */
    private void updateConnectedWifi(@Nullable String connectedSsid) {
        if (connectedWifiView == null) {
            return;
        }
        if (connectedSsid == null || connectedSsid.isEmpty()) {
            connectedWifiView.setText(R.string.record_audio_connected_wifi_unknown);
        } else {
            connectedWifiView.setText(getString(R.string.record_audio_connected_wifi, connectedSsid));
        }
    }

    private void refreshConnectedWifi() {
        updateConnectedWifi(ssidScanner == null ? null : ssidScanner.connectedSsid());
    }

    /** 选中的热点与手机当前 Wi-Fi 不一致时提示「不在同一网络」。 */
    private void updateWifiMismatch() {
        if (wifiMismatchView == null) {
            return;
        }
        String connected = ssidScanner == null ? null : ssidScanner.connectedSsid();
        String ssid = resolveSsid();
        boolean mismatch = !TextUtils.isEmpty(ssid)
                && !TextUtils.isEmpty(connected)
                && !ssid.equals(connected);
        wifiMismatchView.setVisibility(mismatch ? View.VISIBLE : View.GONE);
    }

    /** 收起已弹出的输入法。 */
    private void hideIme() {
        View focused = getCurrentFocus();
        if (focused != null) {
            focused.clearFocus();
        }
        android.view.inputmethod.InputMethodManager ime =
                (android.view.inputmethod.InputMethodManager)
                        getSystemService(Context.INPUT_METHOD_SERVICE);
        if (ime != null) {
            ime.hideSoftInputFromWindow(passwordInput.getWindowToken(), 0);
        }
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
            case READY -> R.string.record_link_ready;
            case DISCONNECTED -> R.string.record_state_disconnected;
        };
    }
}