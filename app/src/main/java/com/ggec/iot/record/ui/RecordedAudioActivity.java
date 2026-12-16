package com.ggec.iot.record.ui;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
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

import com.ggec.iot.R;
import com.ggec.iot.domain.record.model.DeviceRecordStatus;
import com.ggec.iot.domain.record.model.RecordConnectionState;
import com.ggec.iot.domain.record.model.RecordWifiStatus;
import com.ggec.iot.domain.record.model.RecordedAudioFile;
import com.ggec.iot.domain.record.port.RecordControlPort;
import com.ggec.iot.domain.record.port.RecordObserver;
import com.ggec.iot.platform.device.RecordedAudioPlayer;
import com.ggec.iot.platform.device.RecordedAudioStore;
import com.ggec.iot.record.wiring.RecordGraph;
import com.ggec.iot.ui.common.WifiSsidScanner;
import com.ggec.iot.wiring.AppContainer;
import com.google.android.material.button.MaterialButton;
import com.yohu.youi.api.feedback.YoDialog;
import com.yohu.youi.api.feedback.YoToast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 「录音」正式页：从设备导入会议录音（.media_manifest.json → audios）+ 已下载列表 + 播放。
 *
 * <p>导入经领域端口 {@link RecordControlPort#startMediaDownload}；文件列举与播放分别由
 * {@link RecordedAudioStore}/{@link RecordedAudioPlayer}（platform）负责——UI 不做文件 IO。</p>
 */
public final class RecordedAudioActivity extends AppCompatActivity {

    @Nullable
    private RecordGraph graph;
    private RecordControlPort control;

    private EditText ssidInput;
    private EditText passwordInput;
    private TextView importStatusView;
    private Spinner ssidSpinner;
    private ArrayAdapter<String> ssidAdapter;
    private final List<String> ssidItems = new ArrayList<>();
    private boolean spinnerUpdating;
    @Nullable
    private String selectedSsid;
    @Nullable
    private WifiSsidScanner ssidScanner;
    private LinearLayout listContainer;
    private TextView dirView;
    private ProgressBar progressBar;
    private TextView progressText;
    private TextView deviceStatusView;
    private TextView deviceCountView;
    private int totalFiles;
    private int successFiles;
    private int failedFiles;

    @NonNull
    private final List<RecordedAudioFile> files = new ArrayList<>();
    private RecordedAudioPlayer player;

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
        if (container != null) {
            control = container.device().recordControlPort();
        } else {
            graph = new RecordGraph(getApplicationContext());
            control = graph.control();
        }
        control.setObserver(sessionObserver);
        player = new RecordedAudioPlayer(this);

        View root = findViewById(android.R.id.content);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });

        ssidInput = findViewById(R.id.recorded_audio_ssid);
        passwordInput = findViewById(R.id.recorded_audio_password);
        importStatusView = findViewById(R.id.recorded_audio_status);
        dirView = findViewById(R.id.recorded_audio_dir);
        listContainer = findViewById(R.id.recorded_audio_list);
        progressBar = findViewById(R.id.recorded_audio_progress);
        progressText = findViewById(R.id.recorded_audio_progress_text);
        deviceStatusView = findViewById(R.id.recorded_audio_device_status);
        deviceCountView = findViewById(R.id.recorded_audio_device_count);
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
        ssidScanner = new WifiSsidScanner(this, ssidListener);

        findViewById(R.id.recorded_audio_scan).setOnClickListener(v -> {
            if (ssidScanner != null) {
                ssidScanner.refresh(true);
            }
        });
        findViewById(R.id.recorded_audio_import).setOnClickListener(v -> startImport());
        findViewById(R.id.recorded_audio_cancel_import).setOnClickListener(v -> {
            control.cancelMediaDownload();
            setImportStatus(getString(R.string.record_audio_import_canceled));
        });
        findViewById(R.id.recorded_audio_refresh).setOnClickListener(v -> reload());
        findViewById(R.id.recorded_audio_clear).setOnClickListener(v -> confirmClearAll());

        findViewById(R.id.recorded_audio_record_start).setOnClickListener(v -> {
            if (!control.isReady()) {
                YoToast.show(this, getString(R.string.record_audio_need_connect));
                return;
            }
            control.recordStart();
        });
        findViewById(R.id.recorded_audio_record_stop).setOnClickListener(v -> {
            if (!control.isReady()) {
                YoToast.show(this, getString(R.string.record_audio_need_connect));
                return;
            }
            control.recordStop();
            // 停止录音后自动做一次「刷新状态/数量」。
            refreshDeviceRecordState();
        });
        updateReadyHint();
        reload();
        // BLE 已连接时，进入页面自动做一次「刷新状态/数量」。
        refreshDeviceRecordState();
    }

    /** 同「刷新状态/数量」按钮：查询设备端录音状态 + 数量。未就绪时静默忽略。 */
    private void refreshDeviceRecordState() {
        if (control != null && control.isReady()) {
            control.refreshRecordStatus();
            control.refreshRecordCount();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (control != null) {
            control.setObserver(sessionObserver);
        }
        updateReadyHint();
        reload();
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (ssidScanner != null) {
            ssidScanner.start();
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
        if (player != null) {
            player.release();
        }
        if (control != null) {
            control.setObserver(null);
        }
        if (graph != null) {
            graph.close();
            graph = null;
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
            YoToast.show(this, getString(R.string.record_audio_import_ssid_required));
            return;
        }
        String password = passwordInput.getText() == null
                ? "" : passwordInput.getText().toString();
        setImportStatus(getString(R.string.record_audio_importing));
        control.startMediaDownload(ssid, password, RecordedAudioStore.downloadDirPath(this));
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

    private void updateProgressText() {
        progressText.setText(getString(R.string.record_audio_progress_count, successFiles, totalFiles));
    }

    private void updateProgress() {
        int done = Math.min(totalFiles, successFiles + failedFiles);
        progressBar.setProgress(done);
        updateProgressText();
    }

    private void showProgress(int total) {
        totalFiles = Math.max(total, 0);
        successFiles = 0;
        failedFiles = 0;
        progressBar.setMax(Math.max(totalFiles, 1));
        progressBar.setProgress(0);
        progressBar.setVisibility(View.VISIBLE);
        progressText.setVisibility(View.VISIBLE);
        updateProgressText();
    }

    private void hideProgress() {
        progressBar.setVisibility(View.GONE);
        progressText.setVisibility(View.GONE);
    }

    private final WifiSsidScanner.Listener ssidListener = new WifiSsidScanner.Listener() {
        @Override
        public void onSsids(List<String> ssids, String connectedSsid) {
            applySsids(ssids, connectedSsid);
        }

        @Override
        public void onHint(int messageRes) {
            YoToast.show(RecordedAudioActivity.this, getString(messageRes));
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
            int found = ssidItems.indexOf(connected);
            if (found > 0) {
                selectIndex = found;
                selectedSsid = connected;
                if (ssidInput.getText() == null || ssidInput.getText().length() == 0) {
                    ssidInput.setText(connected);
                }
            }
        }
        ssidSpinner.setSelection(selectIndex);
        spinnerUpdating = false;
    }

    private void selectSsid(@NonNull String ssid) {
        selectedSsid = ssid;
        ssidInput.setText(ssid);
    }

    @NonNull
    private String resolveSsid() {
        CharSequence typed = ssidInput.getText();
        if (typed != null && !TextUtils.isEmpty(typed.toString().trim())) {
            return typed.toString().trim();
        }
        return selectedSsid == null ? "" : selectedSsid;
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
            hideProgress();
            YoToast.show(RecordedAudioActivity.this, message);
        }

        @Override
        public void onDeviceRecordStatusUpdated(DeviceRecordStatus status) {
            if (status != null && status.recording()) {
                deviceStatusView.setText(getString(R.string.record_device_status_recording,
                        status.durationSec(), status.filename()));
            } else {
                deviceStatusView.setText(R.string.record_device_status_idle);
            }
        }

        @Override
        public void onDeviceRecordStopped(String filename, double durationSec, String url) {
            deviceStatusView.setText(getString(R.string.record_device_stopped, filename, durationSec));
            YoToast.show(RecordedAudioActivity.this,
                    getString(R.string.record_device_stopped, filename, durationSec));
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
            showProgress(0);
        }

        @Override
        public void onDownloadManifestLoaded(int audioCount) {
            setImportStatus(getString(R.string.record_audio_import_count, audioCount));
            showProgress(audioCount);
        }

        @Override
        public void onDownloadFileStarted(int index, int total, String fileName) {
            setImportStatus(getString(R.string.record_audio_import_item, index, total, fileName));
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
            updateProgress();
        }

        @Override
        public void onDownloadFileFailed(int index, int total, String fileName, String reason) {
            setImportStatus(getString(R.string.record_audio_import_item_fail, fileName, reason));
            failedFiles++;
            updateProgress();
        }

        @Override
        public void onDownloadFinished(int successCount, int failedCount) {
            setImportStatus(getString(R.string.record_audio_import_done, successCount, failedCount));
            YoToast.show(RecordedAudioActivity.this,
                    getString(R.string.record_audio_import_done, successCount, failedCount));
            progressBar.setProgress(Math.max(totalFiles, 1));
            progressText.setText(getString(R.string.record_audio_import_done, successCount, failedCount));
            reload();
            refreshCountIfReady();
            // 自动删设备是排队执行的，稍后再刷一次数量更准。
            deviceCountView.postDelayed(RecordedAudioActivity.this::refreshCountIfReady, 1500);
        }

        @Override
        public void onDownloadError(String message) {
            setImportStatus(getString(R.string.record_audio_import_error, message));
            hideProgress();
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
        player.stop();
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
        listContainer.removeAllViews();
        if (files.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText(R.string.record_audio_list_empty);
            empty.setTextColor(ContextCompat.getColor(this, R.color.record_text_secondary));
            empty.setTextSize(13f);
            listContainer.addView(empty);
            return;
        }
        for (RecordedAudioFile file : files) {
            listContainer.addView(buildRow(file));
        }
    }

    @NonNull
    private View buildRow(@NonNull RecordedAudioFile file) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        int pad = (int) (8 * getResources().getDisplayMetrics().density);
        row.setPadding(0, pad, 0, pad);

        TextView info = new TextView(this);
        info.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        info.setTextColor(ContextCompat.getColor(this, R.color.record_text_primary));
        info.setTextSize(13f);
        info.setText(getString(R.string.record_audio_item, file.name(), formatSize(file.sizeBytes())));

        boolean playing = player.isPlaying(file.path());
        MaterialButton button = new MaterialButton(this, null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle);
        button.setText(playing ? R.string.record_audio_stop : R.string.record_audio_play);
        button.setOnClickListener(v -> toggle(file));

        row.addView(info);
        row.addView(button);
        return row;
    }

    private void toggle(@NonNull RecordedAudioFile file) {
        if (player.isPlaying(file.path())) {
            player.stop();
            renderList();
            return;
        }
        player.play(file.path(), () -> runOnUiThread(this::renderList));
        renderList();
    }

    @NonNull
    private static String formatSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024 * 1024) {
            return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        }
        return String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0));
    }
}
