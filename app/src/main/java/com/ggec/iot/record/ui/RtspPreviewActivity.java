package com.ggec.iot.record.ui;

import android.content.Context;
import android.content.Intent;
import android.graphics.SurfaceTexture;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import com.ggec.iot.R;
import com.ggec.iot.domain.diagnostics.AppFault;
import com.ggec.iot.domain.diagnostics.AppLog;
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
import com.ggec.iot.wiring.AppContainer;
import com.google.android.material.button.MaterialButton;
import com.yohu.youi.api.feedback.YoToast;

import java.util.ArrayList;
import java.util.List;

/**
 * 独立的 RTSP 预览测试页。
 *
 * <p>不写死 IP：进入页面后主动查 WIFI CmdStatus，取设备 ip 拼
 * {@code rtsp://<ip>:554/ch0/265}。</p>
 */
public final class RtspPreviewActivity extends AppCompatActivity {

    public static final String EXTRA_RTSP = "extra_rtsp";

    private static final String TAG = "RtspPreviewUI";

    private static final int RTSP_PORT = 554;
    private static final String RTSP_PATH = "/ch0/265";
    /** 手动输入 URL 后等 CmdLiveStatus==录制中 的超时。 */
    private static final long LIVE_STATUS_TIMEOUT_MS = 10_000L;
    /** 自动流程查 CmdLiveStatus 超时后的回退（按原逻辑起播）。 */
    private static final long AUTO_LIVE_STATUS_TIMEOUT_MS = 3_000L;

    private RecordControlPort control;
    private AppPermissionHost permissionHost;
    private TextView statusView;
    private TextView switchWifiHintView;
    private TextView videoPlaceholder;
    private MaterialButton rtspActionButton;
    private TextureView videoView;
    @Nullable
    private Surface videoSurface;
    private int surfaceWidth;
    private int surfaceHeight;
    @NonNull
    private String lastRtspUrl = "";
    @Nullable
    private String pendingRtspUrl;
    @Nullable
    private String lastWifiIp;
    private boolean ipMissingToastShown;
    /** 刚下发过 WiFi 配网（wifiStaStart），等 WIFI CmdStatus 回来 → 直接走原逻辑起播，不查 CmdLiveStatus。 */
    private boolean provisionPending;
    /** 配网成功后首次起播的「RTSP 播放失败」不提示（设备还没就绪）。 */
    private boolean suppressProvisionPlayFailure;
    /** 配网成功后的状态文字显示设备 IP（而不是「RTSP 预览中」）。 */
    private boolean provisionIpStatus;

    // ===== 直播状态机 =====
    @NonNull
    private RecordWifiStatus lastWifiStatus = RecordWifiStatus.empty();
    /** 同 ssid 后查 CmdLiveStatus 时挂起的 ip（非空表示等待中）。 */
    @Nullable
    private String liveCheckIp;
    /** 手动输入 URL 后等 CmdLiveStatus==1 的 url（非空表示等待中）。 */
    @Nullable
    private String manualLiveUrl;
    /** 已调用 previewRtsp 起播（防止重复自动起播）。 */
    private boolean previewStarted;
    private final Handler liveStatusHandler = new Handler(Looper.getMainLooper());
    private final Runnable manualLiveTimeout = this::onManualLiveTimeout;
    private final Runnable autoLiveTimeout = this::onAutoLiveTimeout;

    // ===== WiFi 配网（与会议录音页同款）=====
    private TextView connectedWifiView;
    private TextView wifiMismatchView;
    private Spinner ssidSpinner;
    private EditText ssidInput;
    private EditText passwordInput;
    private ArrayAdapter<String> ssidAdapter;
    private final List<String> ssidItems = new ArrayList<>();
    private boolean spinnerUpdating;
    @Nullable
    private String selectedSsid;
    @Nullable
    private WifiSsidScanner ssidScanner;
    private RecordWifiPasswordStore wifiPasswordStore;

    @NonNull
    public static Intent intent(@NonNull Context context) {
        return new Intent(context, RtspPreviewActivity.class);
    }

    @NonNull
    public static Intent intent(@NonNull Context context, @NonNull String rtspUrl) {
        Intent intent = intent(context);
        intent.putExtra(EXTRA_RTSP, rtspUrl);
        return intent;
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_rtsp_preview);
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
            v.setPadding(0, bars.top, 0, bars.bottom);
            return insets;
        });

        statusView = findViewById(R.id.rtsp_status);
        switchWifiHintView = findViewById(R.id.rtsp_switch_wifi_hint);
        videoPlaceholder = findViewById(R.id.rtsp_video_placeholder);
        videoView = findViewById(R.id.rtsp_video);
        connectedWifiView = findViewById(R.id.rtsp_connected_wifi);
        wifiMismatchView = findViewById(R.id.rtsp_wifi_mismatch);
        passwordInput = findViewById(R.id.rtsp_password);
        ssidInput = findViewById(R.id.rtsp_ssid_input);
        ssidSpinner = findViewById(R.id.rtsp_ssid_spinner);
        wifiPasswordStore = new RecordWifiPasswordStore(getApplicationContext());
        setupWifiProvision();

        rtspActionButton = findViewById(R.id.rtsp_action_toggle);
        AppMotion.attachPressFeedback(rtspActionButton, AppTokens.PRESS_SCALE_CARD);
        rtspActionButton.setOnClickListener(v -> onActionClick());
        updateActionButton();

        videoView.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(@NonNull SurfaceTexture surface,
                                                  int width,
                                                  int height) {
                bindSurface(new Surface(surface), width, height);
            }

            @Override
            public void onSurfaceTextureSizeChanged(@NonNull SurfaceTexture surface,
                                                    int width,
                                                    int height) {
                if (videoSurface != null) {
                    bindSurface(videoSurface, width, height);
                }
            }

            @Override
            public boolean onSurfaceTextureDestroyed(@NonNull SurfaceTexture surface) {
                bindSurface(null, 0, 0);
                return true;
            }

            @Override
            public void onSurfaceTextureUpdated(@NonNull SurfaceTexture surface) {
            }
        });

        control.setObserver(new RecordObserver() {
            @Override
            public void onRtspPlaying() {
                AppLog.i(TAG, "onRtspPlaying: hide placeholder");
                suppressProvisionPlayFailure = false;
                videoView.setVisibility(View.VISIBLE);
                AppMotion.setVisibilityFade(videoPlaceholder, false,
                        videoPlaceholder.isAttachedToWindow() && videoPlaceholder.isLaidOut());
                if (provisionIpStatus && lastWifiIp != null && !lastWifiIp.isEmpty()) {
                    statusView.setText(deviceIpStatusText(lastWifiIp));
                } else {
                    statusView.setText(R.string.record_state_rtsp);
                }
            }

            @Override
            public void onSessionError(@NonNull String message) {
                AppLog.e(TAG, "onSessionError: " + message);
                AppFault.report(AppFault.Domain.RTSP, "RTSP_SESSION_ERROR", TAG, message, true, null);
                previewStarted = false;
                videoView.setVisibility(View.INVISIBLE);
                AppMotion.setVisibilityFade(videoPlaceholder, true,
                        videoPlaceholder.isAttachedToWindow() && videoPlaceholder.isLaidOut());
                if (suppressProvisionPlayFailure && message.contains("RTSP 播放失败")) {
                    // 配网成功后设备还没出流，首次起播的「RTSP 播放失败」不提示。
                    suppressProvisionPlayFailure = false;
                    updateActionButton();
                    return;
                }
                suppressProvisionPlayFailure = false;
                statusView.setText(getString(R.string.record_status_failed, message));
                updateActionButton();
            }

            @Override
            public void onWifiStatusUpdated(@NonNull RecordWifiStatus status) {
                applyWifiStatus(status);
            }

            @Override
            public void onLiveStatusUpdated(int status) {
                handleLiveStatus(status);
            }

            @Override
            public void onConnectionStateChanged(@NonNull RecordConnectionState state) {
                if (state == RecordConnectionState.READY && lastRtspUrl.isEmpty()) {
                    requestDeviceIp();
                }
            }
        });

        Intent intent = getIntent();
        String rtsp = intent != null ? intent.getStringExtra(EXTRA_RTSP) : null;
        if (rtsp != null && !rtsp.isBlank()) {
            lastRtspUrl = rtsp.trim();
            pendingRtspUrl = lastRtspUrl;
            statusView.setText(R.string.record_state_rtsp);
            tryStartPendingRtsp();
        } else {
            // 不写死地址：主动查 WIFI CmdStatus 取设备 ip，再拼 RTSP 地址。
            requestDeviceIp();
        }
    }

    // ===================== WiFi 配网（与会议录音页同款） =====================

    private void setupWifiProvision() {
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
        View scanBtn = findViewById(R.id.rtsp_scan);
        AppMotion.attachPressFeedback(scanBtn, AppTokens.PRESS_SCALE_PILL);
        scanBtn.setOnClickListener(v -> {
            if (ssidScanner != null) {
                ssidScanner.refresh(true);
            }
        });
        View provisionBtn = findViewById(R.id.rtsp_provision);
        AppMotion.attachPressFeedback(provisionBtn, AppTokens.PRESS_SCALE_PILL);
        provisionBtn.setOnClickListener(v -> provisionWifi());
    }

    /** 配网：WIFI CmdStart(STA ssid/password)，成功后设备会上报 ip，页面据此自动起播。 */
    private void provisionWifi() {
        if (control == null || !control.isReady()) {
            YoToast.show(this, getString(R.string.record_wifi_provision_need_connect));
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
        statusView.setText(R.string.record_wifi_provision_sent);
        provisionPending = true;
        control.wifiStaStart(ssid, password);
        control.refreshWifiStatus();
        YoToast.show(this, getString(R.string.record_rtsp_provisioned));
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

    private final WifiSsidScanner.Listener ssidListener = new WifiSsidScanner.Listener() {
        @Override
        public void onSsids(List<String> ssids, String connectedSsid) {
            applySsids(ssids, connectedSsid);
            updateConnectedWifi(connectedSsid);
        }

        @Override
        public void onHint(int messageRes) {
            YoToast.show(RtspPreviewActivity.this, getString(messageRes));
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

    /** 主动查询 WIFI CmdStatus，等 onWifiStatusUpdated 拿 ip 拼 RTSP 地址。 */    private void requestDeviceIp() {
        if (control == null) {
            return;
        }
        if (!control.isReady()) {
            statusView.setText(R.string.record_av_debug_need_connect);
            return;
        }
        statusView.setText(R.string.record_rtsp_getting_ip);
        control.refreshWifiStatus();
    }

    private void applyWifiStatus(@NonNull RecordWifiStatus status) {
        lastWifiStatus = status;
        String ip = status.ip() == null ? "" : status.ip().trim();
        if (ip.isEmpty()) {
            if (lastRtspUrl.isEmpty()) {
                statusView.setText(R.string.record_rtsp_ip_missing);
                if (!ipMissingToastShown) {
                    ipMissingToastShown = true;
                    YoToast.show(this, getString(R.string.record_rtsp_ip_missing));
                }
            }
            return;
        }
        ipMissingToastShown = false;
        if (previewStarted || manualLiveUrl != null) {
            hideSwitchWifiHint();
            return;
        }
        // 刚配网成功：直接按 ip 走原逻辑起播，不查 CmdLiveStatus。
        if (provisionPending) {
            provisionPending = false;
            hideSwitchWifiHint();
            suppressProvisionPlayFailure = true;
            provisionIpStatus = true;
            startPreviewFromIp(ip);
            // 配网成功后状态文字显示设备 IP + 设备当前连接的 SSID（而不是「RTSP 预览中」）。
            statusView.setText(deviceIpStatusText(ip));
            return;
        }

        String deviceSsid = status.ssid() == null ? "" : status.ssid().trim();
        String phoneSsid = ssidScanner == null ? null : ssidScanner.connectedSsid();
        if (phoneSsid == null || phoneSsid.isEmpty()) {
            // 手机开热点（设备连手机热点）或读不到手机 WiFi：都无法比对 ssid，
            // 不拦截预览，仅提示后继续按设备 ip 起播。
            hideSwitchWifiHint();
            if (ssidScanner == null || !ssidScanner.isHotspotEnabled()) {
                YoToast.show(this, getString(R.string.record_rtsp_phone_wifi_unknown));
            }
            liveCheckIp = ip;
            liveStatusHandler.removeCallbacks(autoLiveTimeout);
            liveStatusHandler.postDelayed(autoLiveTimeout, AUTO_LIVE_STATUS_TIMEOUT_MS);
            updateActionButton();
            control.refreshLiveStatus();
            return;
        }
        if (!deviceSsid.isEmpty() && !deviceSsid.equals(phoneSsid)) {
            // 设备 ssid 与手机当前 WiFi 不一致 → 红色提示，不起播。
            showSwitchWifiHint(deviceSsid);
            return;
        }
        hideSwitchWifiHint();

        // 同一热点 → 查 CmdLiveStatus：status==1 自动起播；其他情况仍走原逻辑。
        liveCheckIp = ip;
        liveStatusHandler.removeCallbacks(autoLiveTimeout);
        liveStatusHandler.postDelayed(autoLiveTimeout, AUTO_LIVE_STATUS_TIMEOUT_MS);
        updateActionButton();
        control.refreshLiveStatus();
    }

    /** CmdLiveStatus(14) 回调：自动流程 + 手动流程共用。 */
    private void handleLiveStatus(int status) {
        if (manualLiveUrl != null) {
            if (status == 1) {
                String url = manualLiveUrl;
                manualLiveUrl = null;
                liveStatusHandler.removeCallbacks(manualLiveTimeout);
                statusView.setText(R.string.record_state_rtsp);
                pendingRtspUrl = url;
                tryStartPendingRtsp();
                updateActionButton();
            }
            return;
        }
        if (liveCheckIp != null) {
            String ip = liveCheckIp;
            liveCheckIp = null;
            liveStatusHandler.removeCallbacks(autoLiveTimeout);
            if (!previewStarted) {
                // status==1 → 自动起播；其他 → 原逻辑（同样按 ip 拼 URL 起播）。
                startPreviewFromIp(ip);
            }
        }
    }

    /** 自动流程查 CmdLiveStatus 超时：按原逻辑起播兜底。 */
    private void onAutoLiveTimeout() {
        String ip = liveCheckIp;
        liveCheckIp = null;
        if (ip != null && !previewStarted) {
            startPreviewFromIp(ip);
        }
        updateActionButton();
    }

    /** 手动流程等 CmdLiveStatus==录制中 超时：提示重试。 */
    private void onManualLiveTimeout() {
        if (manualLiveUrl == null) {
            return;
        }
        manualLiveUrl = null;
        statusView.setText(R.string.record_rtsp_live_timeout);
        YoToast.show(this, getString(R.string.record_rtsp_live_timeout));
        updateActionButton();
    }

    /** 用设备 ip 拼 RTSP 地址并起播（原逻辑）。 */
    private void startPreviewFromIp(@NonNull String ip) {
        if (previewStarted) {
            return;
        }
        String url = "rtsp://" + ip + ":" + RTSP_PORT + RTSP_PATH;
        AppLog.i(TAG, "WIFI CmdStatus ip=" + ip + " -> " + url);
        lastWifiIp = ip;
        lastRtspUrl = url;
        pendingRtspUrl = url;
        statusView.setText(R.string.record_state_rtsp);
        tryStartPendingRtsp();
        updateActionButton();
    }

    private void showSwitchWifiHint(@NonNull String deviceSsid) {
        switchWifiHintView.setText(getString(R.string.record_rtsp_switch_wifi_hint, deviceSsid));
        HeightRevealAnimator.setExpanded(switchWifiHintView, true,
                switchWifiHintView.isAttachedToWindow() && switchWifiHintView.isLaidOut(),
                AppTokens.DURATION_EDGE);
    }

    private void hideSwitchWifiHint() {
        if (switchWifiHintView != null) {
            HeightRevealAnimator.setExpanded(switchWifiHintView, false,
                    switchWifiHintView.isAttachedToWindow() && switchWifiHintView.isLaidOut(),
                    AppTokens.DURATION_EDGE);
        }
    }

    /** 单按钮点击：预览中/等待中 → 停止；否则 → 弹输入地址框。 */
    private void onActionClick() {
        if (isPreviewActive()) {
            stopPreview();
        } else {
            showRtspInputDialog();
        }
    }

    /** 是否处于「预览中 / 等待起播」状态（决定单按钮文案）。 */
    private boolean isPreviewActive() {
        return previewStarted || pendingRtspUrl != null
                || manualLiveUrl != null || liveCheckIp != null;
    }

    private void updateActionButton() {
        if (rtspActionButton == null) {
            return;
        }
        rtspActionButton.setText(isPreviewActive()
                ? R.string.record_rtsp_stop : R.string.record_rtsp_start_preview);
    }

    /** 配网成功后的状态文字：设备 IP + 设备当前连接的 SSID。 */
    @NonNull
    private String deviceIpStatusText(@NonNull String ip) {
        String ssid = lastWifiStatus.ssid() == null ? "" : lastWifiStatus.ssid().trim();
        if (ssid.isEmpty()) {
            return getString(R.string.record_rtsp_device_ip, ip);
        }
        return getString(R.string.record_rtsp_device_ip_ssid, ip, ssid);
    }

    /** 「停止预览」：发 Camera CmdStop(6) + 停 RTSP 画面，但不断开 BLE。 */
    private void stopPreview() {
        pendingRtspUrl = null;
        manualLiveUrl = null;
        liveCheckIp = null;
        liveStatusHandler.removeCallbacks(manualLiveTimeout);
        liveStatusHandler.removeCallbacks(autoLiveTimeout);
        control.stopLive();
        control.stopRtspPreview();
        previewStarted = false;
        suppressProvisionPlayFailure = false;
        provisionIpStatus = false;
        // 清空预览画面显示：隐藏 TextureView（停止后不残留上一帧）。
        videoView.setVisibility(View.INVISIBLE);
        AppMotion.setVisibilityFade(videoPlaceholder, true,
                videoPlaceholder.isAttachedToWindow() && videoPlaceholder.isLaidOut());
        statusView.setText(R.string.record_rtsp_stopped);
        hideSwitchWifiHint();
        updateActionButton();
    }

    /** 手动输入前校验 WiFi 状态：需有设备 ip 且手机与设备同 ssid。 */
    private boolean validateWifiForManual() {
        if (control == null || !control.isReady()) {
            YoToast.show(this, getString(R.string.record_wifi_provision_need_connect));
            return false;
        }
        RecordWifiStatus status = lastWifiStatus;
        String ip = status.ip() == null ? "" : status.ip().trim();
        if (ip.isEmpty()) {
            YoToast.show(this, getString(R.string.record_rtsp_ip_missing));
            control.refreshWifiStatus();
            return false;
        }
        String deviceSsid = status.ssid() == null ? "" : status.ssid().trim();
        String phoneSsid = ssidScanner == null ? null : ssidScanner.connectedSsid();
        if (phoneSsid == null || phoneSsid.isEmpty()) {
            // 手机开热点 / 读不到手机 WiFi：无法比对，放行（设备 ip 已拿到）。
            hideSwitchWifiHint();
            if (ssidScanner == null || !ssidScanner.isHotspotEnabled()) {
                YoToast.show(this, getString(R.string.record_rtsp_phone_wifi_unknown));
            }
            return true;
        }
        if (!deviceSsid.isEmpty() && !deviceSsid.equals(phoneSsid)) {
            showSwitchWifiHint(deviceSsid);
            return false;
        }
        hideSwitchWifiHint();
        return true;
    }

    private void tryStartPendingRtsp() {
        if (pendingRtspUrl == null || control == null) {
            return;
        }
        if (videoSurface == null || !videoSurface.isValid()
                || surfaceWidth <= 0 || surfaceHeight <= 0) {
            return;
        }
        String url = pendingRtspUrl;
        pendingRtspUrl = null;
        AppLog.i(TAG, "tryStartPendingRtsp url=" + url
                + " surface=" + surfaceWidth + "x" + surfaceHeight);
        previewStarted = true;
        control.previewRtsp(url);
        updateActionButton();
    }

    private void showRtspInputDialog() {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint(R.string.record_rtsp_dialog_hint);
        input.setText(lastRtspUrl);
        input.setSelection(input.getText().length());
        int padH = Math.round(20f * getResources().getDisplayMetrics().density);
        int padV = Math.round(12f * getResources().getDisplayMetrics().density);
        FrameLayout box = new FrameLayout(this);
        box.setPadding(padH, padV, padH, 0);
        box.addView(input, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        new AlertDialog.Builder(this)
                .setTitle(R.string.record_rtsp_dialog_title)
                .setView(box)
                .setPositiveButton(R.string.record_rtsp_play, (dialog, which) -> {
                    String url = input.getText().toString().trim();
                    if (url.isEmpty()) {
                        return;
                    }
                    // 校验 WiFi 状态：有设备 ip 且手机 ssid 与设备一致。
                    if (!validateWifiForManual()) {
                        return;
                    }
                    lastRtspUrl = url;
                    statusView.setText(R.string.record_rtsp_waiting_live);
                    // 手动输入后：先 Camera CmdLive(4)，设备端后续会自行上报 CmdLiveStatus（等 status==1 再起播）。
                    provisionIpStatus = false;
                    liveCheckIp = null;
                    liveStatusHandler.removeCallbacks(autoLiveTimeout);
                    manualLiveUrl = url;
                    control.startLive();
                    liveStatusHandler.removeCallbacks(manualLiveTimeout);
                    liveStatusHandler.postDelayed(manualLiveTimeout, LIVE_STATUS_TIMEOUT_MS);
                    updateActionButton();
                })
                .setNegativeButton(R.string.record_rtsp_cancel, null)
                .show();
    }

    private void bindSurface(@Nullable Surface surface, int width, int height) {
        if (videoSurface != null && videoSurface != surface) {
            videoSurface.release();
        }
        videoSurface = surface;
        surfaceWidth = Math.max(0, width);
        surfaceHeight = Math.max(0, height);
        if (control != null) {
            control.setVideoSurface(surface, surfaceWidth, surfaceHeight);
        }
        tryStartPendingRtsp();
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
        refreshConnectedWifi();
        updateWifiMismatch();
        // 用户切 Wi-Fi 回来后重判（同 ssid 会触发自动起播流程）。
        if (control != null && control.isReady() && !previewStarted) {
            control.refreshWifiStatus();
        }
    }

    @Override
    protected void onStop() {
        if (ssidScanner != null) {
            ssidScanner.stop();
        }
        super.onStop();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (permissionHost != null) {
            permissionHost.onRequestPermissionsResult(requestCode, permissions, grantResults);
        }
    }

    @Override
    protected void onDestroy() {
        liveStatusHandler.removeCallbacks(manualLiveTimeout);
        liveStatusHandler.removeCallbacks(autoLiveTimeout);
        if (control != null) {
            // 直接退出 Live 模式界面：调 Camera CmdStop(6) 停直播，并停画面。
            control.stopLive();
            control.stopRtspPreview();
            // 退出界面同时下发 WIFI CmdHttpStop(4)：关闭设备 http server 并断开 WiFi。
            control.wifiHttpStop();
        }
        previewStarted = false;
        bindSurface(null, 0, 0);
        if (control != null) {
            control.setObserver(null);
        }
        super.onDestroy();
    }
}