package com.ggec.iot.record.ui;

import android.animation.ObjectAnimator;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.ProgressBar;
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
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.ggec.iot.R;
import com.ggec.iot.domain.record.model.DeviceRecordStatus;
import com.ggec.iot.domain.record.model.PendantMediaItem;
import com.ggec.iot.domain.record.model.RecordConnectionState;
import com.ggec.iot.domain.record.model.RecordWifiStatus;
import com.ggec.iot.domain.record.model.RecordedAudioFile;
import com.ggec.iot.domain.record.port.RecordControlPort;
import com.ggec.iot.domain.record.port.RecordObserver;
import com.ggec.iot.platform.device.AndroidPcmPlayback;
import com.ggec.iot.platform.device.RecordWifiPasswordStore;
import com.ggec.iot.platform.device.RecordedAudioStore;
import com.ggec.iot.ui.common.WifiSsidScanner;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.HeightRevealAnimator;
import com.ggec.iot.wiring.AppContainer;
import com.google.android.material.button.MaterialButton;
import com.yohu.youi.api.feedback.YoDialog;
import com.yohu.youi.api.feedback.YoToast;

import java.util.ArrayList;
import java.util.List;

/**
 * 「会议录音」正式页：从设备导入会议录音（.media_manifest.json → audios）+ 会议录音列表 + 播放。
 *
 * <p>导入经领域端口 {@link RecordControlPort#startMediaDownload}；文件列举与播放分别由
 * {@link RecordedAudioStore}（platform）与 {@link PcmPlaybackDialog}（UI + AndroidPcmPlayback）
 * 负责——UI 不做文件 IO。</p>
 */
public final class RecordedAudioActivity extends AppCompatActivity {

    private RecordControlPort control;

    private EditText passwordInput;
    private EditText ssidInput;
    private TextView importStatusView;
    private TextView wifiMismatchView;
    private RecordWifiPasswordStore wifiPasswordStore;
    private Spinner ssidSpinner;
    private ArrayAdapter<String> ssidAdapter;
    private final List<String> ssidItems = new ArrayList<>();
    private boolean spinnerUpdating;
    @Nullable
    private String selectedSsid;
    @Nullable
    private WifiSsidScanner ssidScanner;
    private RecyclerView mediaGrid;
    private TextView mediaGridEmpty;
    private AvMediaGridAdapter mediaAdapter;
    @Nullable
    private PcmPlaybackDialog pcmDialog;
    private TextView dirView;
    private View downloadOverlay;
    private TextView downloadTitleView;
    private TextView downloadIpView;
    private ProgressBar downloadProgressBar;
    private TextView downloadCountView;
    private TextView downloadFileView;
    private TextView downloadStatsView;
    private final Handler downloadHideHandler = new Handler(Looper.getMainLooper());
    private final Runnable downloadHideTick = this::hideDownloadOverlay;
    private TextView deviceStatusView;
    private TextView deviceCountView;
    private TextView connectedWifiView;
    private MaterialButton recordToggleButton;
    private View recordingOverlay;
    private View recordingDot;
    private TextView recordingStateView;
    private TextView recordingTimerView;
    @Nullable
    private ObjectAnimator recordingDotAnimator;
    private final Handler recordingTimerHandler = new Handler(Looper.getMainLooper());
    private final Runnable recordingTimerTick = this::updateRecordingTimer;
    private long recordingBaseElapsedMs;
    /** 设备端录音状态：0=未录音，1=录音中（CUSTOM CmdRecordStatus）。 */
    private int deviceRecordingState;
    private boolean recordStopPending;
    private int totalFiles;
    private int successFiles;
    private int failedFiles;

    @NonNull
    private final List<RecordedAudioFile> files = new ArrayList<>();

    private static final int REQ_WRITE_STORAGE = 4401;

    @NonNull
    public static Intent intent(@NonNull Context context) {
        return new Intent(context, RecordedAudioActivity.class);
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_recorded_audio);

        AppContainer container = AppContainer.from(this);
        if (container == null) {
            finish();
            return;
        }
        control = container.device().recordControlPort();
        control.setObserver(sessionObserver);
        wifiPasswordStore = new RecordWifiPasswordStore(getApplicationContext());

        View root = findViewById(android.R.id.content);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });

        passwordInput = findViewById(R.id.recorded_audio_password);
        ssidInput = findViewById(R.id.recorded_audio_ssid);
        wifiMismatchView = findViewById(R.id.recorded_audio_wifi_mismatch);
        importStatusView = findViewById(R.id.recorded_audio_status);
        dirView = findViewById(R.id.recorded_audio_dir);
        mediaGrid = findViewById(R.id.recorded_audio_grid);
        mediaGridEmpty = findViewById(R.id.recorded_audio_grid_empty);
        mediaAdapter = new AvMediaGridAdapter(this, this::onMediaClick);
        mediaGrid.setLayoutManager(new GridLayoutManager(this, 3));
        mediaGrid.setAdapter(mediaAdapter);
        downloadOverlay = findViewById(R.id.recorded_audio_download_overlay);
        downloadTitleView = findViewById(R.id.recorded_audio_download_title);
        downloadIpView = findViewById(R.id.recorded_audio_download_ip);
        downloadProgressBar = findViewById(R.id.recorded_audio_download_progress);
        downloadCountView = findViewById(R.id.recorded_audio_download_count);
        downloadFileView = findViewById(R.id.recorded_audio_download_file);
        downloadStatsView = findViewById(R.id.recorded_audio_download_stats);
        deviceStatusView = findViewById(R.id.recorded_audio_device_status);
        deviceCountView = findViewById(R.id.recorded_audio_device_count);
        connectedWifiView = findViewById(R.id.recorded_audio_connected_wifi);
        recordToggleButton = findViewById(R.id.recorded_audio_record_toggle);
        recordingOverlay = findViewById(R.id.recorded_audio_recording_overlay);
        recordingDot = findViewById(R.id.recorded_audio_rec_dot);
        recordingStateView = findViewById(R.id.recorded_audio_rec_state);
        recordingTimerView = findViewById(R.id.recorded_audio_rec_timer);
        dirView.setText(getString(R.string.record_audio_list_dir,
                RecordedAudioStore.downloadDirPath(this)));

        ssidSpinner = findViewById(R.id.recorded_audio_ssid_spinner);
        ssidItems.add(getString(R.string.record_wifi_provision_spinner_placeholder));
        ssidAdapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_dropdown_item, ssidItems);
        ssidSpinner.setAdapter(ssidAdapter);
        ssidSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (spinnerUpdating || position <= 0 || position >= ssidItems.size()) {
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
                updateWifiMismatch(ssidScanner == null ? null : ssidScanner.connectedSsid());
            }
        });
        ssidScanner = new WifiSsidScanner(this, ssidListener);

        View scanBtn = findViewById(R.id.recorded_audio_scan);
        AppMotion.attachPressFeedback(scanBtn, AppTokens.PRESS_SCALE_PILL);
        scanBtn.setOnClickListener(v -> {
            if (ssidScanner != null) {
                ssidScanner.refresh(true);
            }
        });
        View importBtn = findViewById(R.id.recorded_audio_import);
        AppMotion.attachPressFeedback(importBtn, AppTokens.PRESS_SCALE_CARD);
        importBtn.setOnClickListener(v -> startImport());
        View closeDownloadBtn = findViewById(R.id.recorded_audio_download_close);
        closeDownloadBtn.setOnClickListener(v -> cancelImport());
        AppMotion.attachPressFeedback(closeDownloadBtn, AppTokens.PRESS_SCALE_BUTTON);
        View refreshBtn = findViewById(R.id.recorded_audio_refresh);
        AppMotion.attachPressFeedback(refreshBtn, AppTokens.PRESS_SCALE_PILL);
        refreshBtn.setOnClickListener(v -> reload());
        View clearBtn = findViewById(R.id.recorded_audio_clear);
        AppMotion.attachPressFeedback(clearBtn, AppTokens.PRESS_SCALE_PILL);
        clearBtn.setOnClickListener(v -> confirmClearAll());

        AppMotion.attachPressFeedback(recordToggleButton, AppTokens.PRESS_SCALE_CARD);
        recordToggleButton.setOnClickListener(v -> onRecordToggleClick());
        View recStopBtn = findViewById(R.id.recorded_audio_rec_stop);
        AppMotion.attachPressFeedback(recStopBtn, AppTokens.PRESS_SCALE_PILL);
        recStopBtn.setOnClickListener(v -> onRecordToggleClick());
        updateReadyHint();
        reload();
        // BLE 已连接时，进入页面自动做一次「刷新状态/数量」。
        refreshDeviceRecordState();
        updateRecordToggle();
    }

    /** 参考音视频页：一个按钮按设备端录音状态切换「开始录音 / 停止录音」。 */
    private void onRecordToggleClick() {
        if (!control.isReady()) {
            YoToast.show(this, getString(R.string.record_audio_need_connect));
            return;
        }
        if (deviceRecordingState == 1) {
            recordStopPending = true;
            control.recordStop();
            updateRecordToggle();
            // 停止录音后自动做一次「刷新状态/数量」。
            refreshDeviceRecordState();
            return;
        }
        if (recordStopPending) {
            return;
        }
        deviceRecordingState = 1;
        recordStopPending = false;
        recordingBaseElapsedMs = SystemClock.elapsedRealtime();
        control.recordStart();
        updateRecordToggle();
    }

    private void updateRecordToggle() {
        if (recordToggleButton == null) {
            return;
        }
        if (deviceRecordingState == 1) {
            recordToggleButton.setText(recordStopPending
                    ? R.string.record_device_stopping : R.string.record_device_stop);
            recordToggleButton.setEnabled(!recordStopPending);
        } else {
            recordToggleButton.setText(R.string.record_device_start);
            recordToggleButton.setEnabled(true);
        }
        updateRecordingOverlay();
    }

    /** 录音中悬浮胶囊：红点呼吸 + 计时 + 停止按钮。 */
    private void updateRecordingOverlay() {
        if (recordingOverlay == null) {
            return;
        }
        if (deviceRecordingState != 1) {
            recordingTimerHandler.removeCallbacks(recordingTimerTick);
            stopRecordingPulse();
            AppMotion.setVisibilityScaleFade(recordingOverlay, false,
                    recordingOverlay.isAttachedToWindow() && recordingOverlay.isLaidOut());
            return;
        }
        recordingStateView.setText(recordStopPending
                ? R.string.record_device_stopping : R.string.record_device_recording);
        AppMotion.setVisibilityScaleFade(recordingOverlay, true,
                recordingOverlay.isAttachedToWindow() && recordingOverlay.isLaidOut());
        if (!recordStopPending) {
            startRecordingPulse();
        } else {
            stopRecordingPulse();
        }
        recordingTimerHandler.removeCallbacks(recordingTimerTick);
        updateRecordingTimer();
    }

    private void startRecordingPulse() {
        if (recordingDotAnimator != null || recordingDot == null) {
            return;
        }
        recordingDotAnimator = ObjectAnimator.ofFloat(recordingDot, View.ALPHA, 1f, 0.3f, 1f);
        recordingDotAnimator.setDuration(800L);
        recordingDotAnimator.setRepeatCount(ObjectAnimator.INFINITE);
        recordingDotAnimator.setRepeatMode(ObjectAnimator.REVERSE);
        recordingDotAnimator.start();
    }

    private void stopRecordingPulse() {
        if (recordingDotAnimator != null) {
            recordingDotAnimator.cancel();
            recordingDotAnimator = null;
        }
        if (recordingDot != null) {
            recordingDot.setAlpha(1f);
        }
    }

    private void updateRecordingTimer() {
        if (recordingTimerView == null || deviceRecordingState != 1) {
            return;
        }
        long elapsedMs = Math.max(0L, SystemClock.elapsedRealtime() - recordingBaseElapsedMs);
        int totalSec = (int) (elapsedMs / 1000L);
        recordingTimerView.setText(String.format(java.util.Locale.US, "%02d:%02d",
                totalSec / 60, totalSec % 60));
        recordingTimerHandler.removeCallbacks(recordingTimerTick);
        recordingTimerHandler.postDelayed(recordingTimerTick, 1000L);
    }

    /** 同「刷新状态/数量」按钮：查询设备端录音状态 + 数量。未就绪时静默忽略。 */
    private void refreshDeviceRecordState() {
        if (control != null && control.isReady()) {
            control.refreshRecordStatus();
            control.refreshRecordCount();
        }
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
        if (control != null) {
            control.setObserver(sessionObserver);
        }
        updateReadyHint();
        reload();
        updateRecordToggle();
        refreshConnectedWifi();
    }

    @Override
    protected void onPause() {
        super.onPause();
        stopRecordingPulse();
        recordingTimerHandler.removeCallbacks(recordingTimerTick);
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
        if (requestCode == REQ_WRITE_STORAGE) {
            boolean granted = grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (granted) {
                reload();
            } else {
                YoToast.show(this, getString(R.string.record_audio_storage_permission));
            }
        }
    }

    @Override
    protected void onDestroy() {
        downloadHideHandler.removeCallbacks(downloadHideTick);
        stopRecordingPulse();
        recordingTimerHandler.removeCallbacks(recordingTimerTick);
        if (pcmDialog != null) {
            pcmDialog.dismiss();
            pcmDialog = null;
        }
        if (control != null) {
            control.setObserver(null);
        }
        super.onDestroy();
    }

    // ===================== 导入 =====================

    private void startImport() {
        if (!control.isReady()) {
            YoToast.show(this, getString(R.string.record_audio_need_connect));
            updateReadyHint();
            return;
        }
        if (!ensureStorageAccess()) {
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
        setImportStatus(getString(R.string.record_audio_importing));
        // 先拿一次设备 WiFi 状态（卡片显示设备 ip），再启动下载。
        control.refreshWifiStatus();
        startDownloadProgress(0);
        control.startMediaDownload(ssid, password, RecordedAudioStore.downloadDirPath(this));
    }

    /** 收起已弹出的输入法（点「从设备导入」时调用）。 */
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

    private void updateReadyHint() {
        if (control != null && control.isReady()) {
            if (importStatusView.getText() == null || importStatusView.getText().length() == 0) {
                setImportStatus(getString(R.string.record_audio_ready));
            }
        } else {
            setImportStatus(getString(R.string.record_audio_need_connect));
        }
    }

    private void setImportStatus(@NonNull String text) {
        importStatusView.setText(text);
    }

    // ===================== 下载悬浮卡片 =====================

    /** 取消导入：下发取消并让卡片显示「已取消」后淡出。 */
    private void cancelImport() {
        if (control != null) {
            control.cancelMediaDownload();
        }
        setImportStatus(getString(R.string.record_audio_import_canceled));
        showDownloadResult(R.string.record_audio_download_canceled_title, 800L);
    }

    /** 显示悬浮卡片（居中），并把设备地址刷新为最新。 */
    private void showDownloadOverlay() {
        downloadHideHandler.removeCallbacks(downloadHideTick);
        AppMotion.setVisibilityScaleFade(downloadOverlay, true,
                downloadOverlay.isAttachedToWindow() && downloadOverlay.isLaidOut());
        downloadTitleView.setText(R.string.record_audio_download_title);
        refreshDownloadIp();
    }

    private void hideDownloadOverlay() {
        downloadHideHandler.removeCallbacks(downloadHideTick);
        AppMotion.setVisibilityScaleFade(downloadOverlay, false,
                downloadOverlay.isAttachedToWindow() && downloadOverlay.isLaidOut());
    }

    /** 结束态（完成/失败/取消）：换标题，延迟后淡出。 */
    private void showDownloadResult(int titleRes, long hideDelayMs) {
        if (downloadOverlay.getVisibility() != View.VISIBLE) {
            showDownloadOverlay();
        }
        downloadHideHandler.removeCallbacks(downloadHideTick);
        downloadTitleView.setText(titleRes);
        downloadHideHandler.postDelayed(downloadHideTick, hideDelayMs);
    }

    /** 设备地址：优先取 WIFI CmdStatus 上报的 ip，未知时显示占位。 */
    private void refreshDownloadIp() {
        String ip = control == null ? null : control.wifiStatusIp();
        if (ip == null || ip.isEmpty()) {
            downloadIpView.setText(R.string.record_audio_download_ip_unknown);
        } else {
            downloadIpView.setText(getString(R.string.record_audio_download_ip, ip));
        }
    }

    /** 刷新卡片进度：计数、当前文件、统计。 */
    private void refreshDownloadProgress() {
        int done = Math.min(totalFiles, successFiles + failedFiles);
        int max = Math.max(totalFiles, 1);
        downloadProgressBar.setMax(max);
        downloadProgressBar.setProgress(done);
        int percent = totalFiles <= 0 ? 0 : (int) (done * 100L / totalFiles);
        downloadCountView.setText(getString(R.string.record_audio_download_count,
                done, totalFiles, percent));
        downloadStatsView.setText(getString(R.string.record_audio_download_stats,
                successFiles, failedFiles, Math.max(0, totalFiles - done)));
    }

    private void setDownloadFile(@Nullable String fileName, int index, int total) {
        if (fileName == null || fileName.isEmpty()) {
            downloadFileView.setText("");
        } else {
            downloadFileView.setText(getString(R.string.record_audio_download_file,
                    index, total, fileName));
        }
    }

    /** 开始一轮导入：清零计数并显示卡片。 */
    private void startDownloadProgress(int total) {
        totalFiles = Math.max(total, 0);
        successFiles = 0;
        failedFiles = 0;
        downloadProgressBar.setMax(Math.max(totalFiles, 1));
        downloadProgressBar.setProgress(0);
        downloadFileView.setText("");
        showDownloadOverlay();
        refreshDownloadProgress();
    }

    private final WifiSsidScanner.Listener ssidListener = new WifiSsidScanner.Listener() {
        @Override
        public void onSsids(List<String> ssids, String connectedSsid) {
            applySsids(ssids, connectedSsid);
            updateConnectedWifi(connectedSsid);
        }

        @Override
        public void onHint(int messageRes) {
            YoToast.show(RecordedAudioActivity.this, getString(messageRes));
        }
    };

    /** 显示手机当前连接的 Wi-Fi 热点（未连接/无权限时给出提示文案）。 */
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
        ssidSpinner.setSelection(selectIndex);
        spinnerUpdating = false;
        updateWifiMismatch(connected);
    }

    private void selectSsid(@NonNull String ssid) {
        selectedSsid = ssid;
        ssidInput.setText(ssid);
        fillSavedPassword(ssid);
        updateWifiMismatch(ssidScanner == null ? null : ssidScanner.connectedSsid());
    }

    /** 选中的热点与手机当前 Wi-Fi 不一致时提示「不在同一网络」。 */
    private void updateWifiMismatch(@Nullable String connectedSsid) {
        if (wifiMismatchView == null) {
            return;
        }
        String ssid = resolveSsid();
        boolean mismatch = !TextUtils.isEmpty(ssid)
                && !TextUtils.isEmpty(connectedSsid)
                && !ssid.equals(connectedSsid);
        wifiMismatchView.setVisibility(mismatch ? View.VISIBLE : View.GONE);
    }

    /** 同一 SSID 有保存过密码就自动回填（不覆盖用户已手动修改的内容）。 */
    private void fillSavedPassword(@NonNull String ssid) {
        String saved = wifiPasswordStore.passwordFor(ssid);
        if (saved != null && !saved.isEmpty()) {
            passwordInput.setText(saved);
        }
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

    private final RecordObserver sessionObserver = new RecordObserver() {
        @Override
        public void onConnectionStateChanged(RecordConnectionState state) {
            if (state == RecordConnectionState.READY) {
                setImportStatus(getString(R.string.record_audio_ready));
                control.refreshRecordStatus();
                control.refreshRecordCount();
            }
        }

        @Override
        public void onWifiStatusUpdated(@NonNull RecordWifiStatus status) {
            String st = status.status() == null ? "" : status.status().trim();
            boolean failed = "failed".equalsIgnoreCase(st) || "fail".equalsIgnoreCase(st)
                    || "error".equalsIgnoreCase(st);
            if (!failed) {
                return;
            }
            String cause = status.cause();
            String message = (cause == null || cause.isEmpty())
                    ? getString(R.string.record_audio_wifi_failed_no_cause)
                    : getString(R.string.record_audio_wifi_failed, cause);
            setImportStatus(message);
            showDownloadResult(R.string.record_audio_download_error_title, 2000L);
            YoToast.show(RecordedAudioActivity.this, message);
        }

        @Override
        public void onDeviceRecordStatusUpdated(DeviceRecordStatus status) {
            if (status != null && status.recording()) {
                deviceStatusView.setText(getString(R.string.record_device_status_recording,
                        status.durationSec(), status.filename()));
                if (deviceRecordingState != 1) {
                    // 设备端已在录音（如按键启动）：以设备上报的时长作为计时起点。
                    deviceRecordingState = 1;
                    recordStopPending = false;
                    recordingBaseElapsedMs = SystemClock.elapsedRealtime()
                            - Math.round(Math.max(0.0, status.durationSec()) * 1000L);
                }
            } else {
                deviceStatusView.setText(R.string.record_device_status_idle);
                if (deviceRecordingState == 1) {
                    deviceRecordingState = 0;
                    recordStopPending = false;
                }
            }
            updateRecordToggle();
        }

        @Override
        public void onDeviceRecordStopped(String filename, double durationSec, String url) {
            deviceStatusView.setText(getString(R.string.record_device_stopped, filename, durationSec));
            YoToast.show(RecordedAudioActivity.this,
                    getString(R.string.record_device_stopped, filename, durationSec));
            deviceRecordingState = 0;
            recordStopPending = false;
            updateRecordToggle();
            control.refreshRecordStatus();
            control.refreshRecordCount();
        }

        @Override
        public void onDeviceRecordCountUpdated(int count) {
            deviceCountView.setText(getString(R.string.record_device_count, count));
        }

        @Override
        public void onDownloadStarted() {
            setImportStatus(getString(R.string.record_audio_importing));
            startDownloadProgress(0);
        }

        @Override
        public void onDownloadManifestLoaded(int audioCount) {
            setImportStatus(getString(R.string.record_audio_import_count, audioCount));
            startDownloadProgress(audioCount);
        }

        @Override
        public void onDownloadFileStarted(int index, int total, String fileName) {
            setImportStatus(getString(R.string.record_audio_import_item, index, total, fileName));
            setDownloadFile(fileName, index, total);
        }

        @Override
        public void onDownloadFileProgress(int index, int total, String fileName,
                                           long downloadedBytes, long totalBytes) {
            if (totalBytes > 0) {
                int percent = (int) (downloadedBytes * 100 / totalBytes);
                setImportStatus(getString(R.string.record_audio_import_progress,
                        fileName, percent));
            }
        }

        @Override
        public void onDownloadFileSuccess(int index, int total, String fileName,
                                          String path, long bytes) {
            setImportStatus(getString(R.string.record_audio_import_item_ok,
                    index, total, fileName));
            successFiles++;
            refreshDownloadProgress();
        }

        @Override
        public void onDownloadFileFailed(int index, int total, String fileName, String reason) {
            setImportStatus(getString(R.string.record_audio_import_item_fail, fileName, reason));
            failedFiles++;
            refreshDownloadProgress();
        }

        @Override
        public void onDownloadFinished(int successCount, int failedCount) {
            setImportStatus(getString(R.string.record_audio_import_done, successCount, failedCount));
            YoToast.show(RecordedAudioActivity.this,
                    getString(R.string.record_audio_import_done, successCount, failedCount));
            downloadProgressBar.setProgress(Math.max(totalFiles, 1));
            refreshDownloadProgress();
            downloadFileView.setText("");
            showDownloadResult(R.string.record_audio_download_done_title, 1200L);
            reload();
            refreshCountIfReady();
            // 自动删设备是排队执行的，稍后再刷一次数量更准。
            deviceCountView.postDelayed(RecordedAudioActivity.this::refreshCountIfReady, 1500);
        }

        @Override
        public void onDownloadError(String message) {
            setImportStatus(getString(R.string.record_audio_import_error, message));
            showDownloadResult(R.string.record_audio_download_error_title, 2000L);
            YoToast.show(RecordedAudioActivity.this, message);
        }
    };

    // ===================== 列表 =====================

    private void reload() {
        files.clear();
        files.addAll(RecordedAudioStore.listDownloaded(this));
        dirView.setText(getString(R.string.record_audio_list_dir,
                RecordedAudioStore.downloadDirPath(this)));
        renderList();
    }

    private void refreshCountIfReady() {
        if (control != null && control.isReady()) {
            control.refreshRecordCount();
        }
    }

    private void confirmClearAll() {
        YoDialog.Action ok = YoDialog.Action.positive(
                getString(R.string.record_audio_clear_action), this::clearAllFiles);
        YoDialog.create(this)
                .setTitle(getString(R.string.record_audio_clear_confirm_title))
                .setMessage(getString(R.string.record_audio_clear_confirm_msg))
                .setActions(
                        YoDialog.Action.negative(getString(R.string.record_audio_cancel), null),
                        ok.alert())
                .show();
    }

    private void clearAllFiles() {
        if (pcmDialog != null) {
            pcmDialog.dismiss();
            pcmDialog = null;
        }
        int deleted = RecordedAudioStore.deleteAll(this);
        reload();
        YoToast.show(this, getString(R.string.record_audio_clear_done, deleted));
    }

    /** 写 /sdcard/GGECRecord/audio 需要「所有文件访问」（R+）或 WRITE_EXTERNAL_STORAGE（<R）。 */
    private boolean ensureStorageAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (Environment.isExternalStorageManager()) {
                return true;
            }
            YoToast.show(this, getString(R.string.record_audio_storage_permission));
            Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
            intent.setData(Uri.parse("package:" + getPackageName()));
            try {
                startActivity(intent);
            } catch (Exception e) {
                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            }
            return false;
        }
        if (ContextCompat.checkSelfPermission(this,
                android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED) {
            return true;
        }
        ActivityCompat.requestPermissions(this,
                new String[]{android.Manifest.permission.WRITE_EXTERNAL_STORAGE},
                REQ_WRITE_STORAGE);
        return false;
    }

    private void renderList() {
        List<PendantMediaItem> items = new ArrayList<>(files.size());
        for (RecordedAudioFile file : files) {
            items.add(new PendantMediaItem(file.path(), file.name(), file.sizeBytes(),
                    file.modifiedMs(), PendantMediaItem.Kind.AUDIO));
        }
        mediaAdapter.submit(items);
        boolean animate = mediaGrid.isAttachedToWindow() && mediaGrid.isLaidOut();
        if (items.isEmpty()) {
            AppMotion.crossfadeSwitch(mediaGridEmpty, mediaGrid, animate);
        } else {
            AppMotion.crossfadeSwitch(mediaGrid, mediaGridEmpty, animate);
        }
    }

    /** 会议录音格子点击：复用音视频页的 PCM 播放弹窗。 */
    private void onMediaClick(@NonNull PendantMediaItem item) {
        if (item.sizeBytes() <= 0L) {
            YoToast.show(this, getString(R.string.record_av_debug_pcm_empty));
            return;
        }
        if (pcmDialog != null) {
            pcmDialog.dismiss();
            pcmDialog = null;
        }
        pcmDialog = PcmPlaybackDialog.show(this, item, new AndroidPcmPlayback(this), () -> {
            pcmDialog = null;
            renderList();
        });
    }
}