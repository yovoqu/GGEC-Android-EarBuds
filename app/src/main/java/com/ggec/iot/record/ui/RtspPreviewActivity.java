package com.ggec.iot.record.ui;

import android.content.Context;
import android.content.Intent;
import android.graphics.SurfaceTexture;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.Log;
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
import com.ggec.iot.domain.record.model.RecordConnectionState;
import com.ggec.iot.domain.record.model.RecordWifiStatus;
import com.ggec.iot.domain.record.port.RecordControlPort;
import com.ggec.iot.domain.record.port.RecordObserver;
import com.ggec.iot.record.wiring.RecordGraph;
import com.ggec.iot.platform.device.RecordWifiPasswordStore;
import com.ggec.iot.ui.common.WifiSsidScanner;
import com.ggec.iot.wiring.AppContainer;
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

    private RecordGraph graph;
    private RecordControlPort control;
    private TextView statusView;
    private TextView videoPlaceholder;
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

    // ===== WiFi 配网（与会议录音页同款）=====
    private TextView connectedWifiView;
    private TextView wifiMismatchView;
    private Spinner ssidSpinner;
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
        if (container != null) {
            control = container.device().recordControlPort();
        } else {
            graph = new RecordGraph(getApplicationContext());
            control = graph.control();
        }

        View root = findViewById(android.R.id.content);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(0, bars.top, 0, bars.bottom);
            return insets;
        });

        statusView = findViewById(R.id.rtsp_status);
        videoPlaceholder = findViewById(R.id.rtsp_video_placeholder);
        videoView = findViewById(R.id.rtsp_video);
        connectedWifiView = findViewById(R.id.rtsp_connected_wifi);
        wifiMismatchView = findViewById(R.id.rtsp_wifi_mismatch);
        passwordInput = findViewById(R.id.rtsp_password);
        ssidSpinner = findViewById(R.id.rtsp_ssid_spinner);
        wifiPasswordStore = new RecordWifiPasswordStore(getApplicationContext());
        setupWifiProvision();

        findViewById(R.id.rtsp_open_input).setOnClickListener(v -> showRtspInputDialog());
        findViewById(R.id.rtsp_stop).setOnClickListener(v -> {
            pendingRtspUrl = null;
            control.disconnect();
            videoPlaceholder.setVisibility(View.VISIBLE);
            statusView.setText(R.string.record_status_idle);
        });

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
                Log.i(TAG, "onRtspPlaying: hide placeholder");
                videoPlaceholder.setVisibility(View.GONE);
                statusView.setText(R.string.record_state_rtsp);
            }

            @Override
            public void onSessionError(@NonNull String message) {
                Log.e(TAG, "onSessionError: " + message);
                videoPlaceholder.setVisibility(View.VISIBLE);
                statusView.setText(getString(R.string.record_status_failed, message));
            }

            @Override
            public void onWifiStatusUpdated(@NonNull RecordWifiStatus status) {
                applyWifiStatus(status);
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
        ssidScanner = new WifiSsidScanner(this, ssidListener);
        findViewById(R.id.rtsp_scan).setOnClickListener(v -> {
            if (ssidScanner != null) {
                ssidScanner.refresh(true);
            }
        });
        findViewById(R.id.rtsp_provision).setOnClickListener(v -> provisionWifi());
    }

    /** 配网：WIFI CmdStart(STA ssid/password)，成功后设备会上报 ip，页面据此自动起播。 */
    private void provisionWifi() {
        if (control == null || !control.isReady()) {
            YoToast.show(this, getString(R.string.record_wifi_provision_need_connect));
            return;
        }
        String ssid = resolveSsid();
        if (TextUtils.isEmpty(ssid)) {
            YoToast.show(this, getString(R.string.record_audio_ssid_required));
            return;
        }
        String password = passwordInput.getText() == null
                ? "" : passwordInput.getText().toString();
        // 记住密码：下次选同一 SSID 自动回填。
        wifiPasswordStore.save(ssid, password);
        hideIme();
        statusView.setText(R.string.record_wifi_provision_sent);
        control.wifiStaStart(ssid, password);
        control.refreshWifiStatus();
        YoToast.show(this, getString(R.string.record_rtsp_provisioned));
    }

    /** 只取下拉选择的热点。 */
    @NonNull
    private String resolveSsid() {
        return selectedSsid == null ? "" : selectedSsid.trim();
    }

    private void selectSsid(@NonNull String ssid) {
        selectedSsid = ssid;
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
        boolean mismatch = !TextUtils.isEmpty(selectedSsid)
                && !TextUtils.isEmpty(connected)
                && !selectedSsid.equals(connected);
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
        String previous = selectedSsid;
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
        if (ip.equals(lastWifiIp)) {
            return;
        }
        lastWifiIp = ip;
        String url = "rtsp://" + ip + ":" + RTSP_PORT + RTSP_PATH;
        Log.i(TAG, "WIFI CmdStatus ip=" + ip + " -> " + url);
        lastRtspUrl = url;
        pendingRtspUrl = url;
        statusView.setText(R.string.record_state_rtsp);
        tryStartPendingRtsp();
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
        Log.i(TAG, "tryStartPendingRtsp url=" + url
                + " surface=" + surfaceWidth + "x" + surfaceHeight);
        control.previewRtsp(url);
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
                    lastRtspUrl = url;
                    statusView.setText(R.string.record_state_rtsp);
                    if (videoSurface == null || !videoSurface.isValid()) {
                        pendingRtspUrl = url;
                        return;
                    }
                    control.previewRtsp(url);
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
        if (ssidScanner != null) {
            ssidScanner.onRequestPermissionsResult(requestCode, permissions, grantResults);
        }
    }

    @Override
    protected void onDestroy() {
        bindSurface(null, 0, 0);
        if (graph != null) {
            control.setObserver(null);
            graph.close();
            graph = null;
        }
        super.onDestroy();
    }
}
