package com.ggec.iot.record.ui;

import android.content.Context;
import android.content.Intent;
import android.graphics.SurfaceTexture;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.ListView;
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
import com.ggec.iot.domain.device.port.ScanPermissionRequest;
import com.ggec.iot.domain.device.port.ScanPermissionResult;
import com.ggec.iot.domain.record.model.RecordConnectionState;
import com.ggec.iot.domain.record.model.RecordLinkStats;
import com.ggec.iot.domain.record.model.RecordPreviewMode;
import com.ggec.iot.domain.record.model.RecordNearbyDevice;
import com.ggec.iot.domain.record.model.RecordScanFailure;
import com.ggec.iot.domain.record.model.RecordVideoCodec;
import com.ggec.iot.domain.record.port.RecordControlPort;
import com.ggec.iot.domain.record.port.RecordObserver;
import com.ggec.iot.domain.record.port.RecordScanObserver;
import com.ggec.iot.domain.record.port.RecordScanPort;
import com.ggec.iot.record.wiring.RecordGraph;
import com.google.android.material.button.MaterialButton;
import com.yohu.youi.api.feedback.YoToast;

import java.util.ArrayList;
import java.util.List;

/**
 * Record 独立入口页：深色播放器布局，视频为主、控件沉底。
 *
 * <p>只依赖领域端口 {@link RecordControlPort}/{@link RecordScanPort} 与领域模型；不接触任何
 * biz_ggec_record 类型。装配由 {@link RecordGraph}（wiring）完成并注入。</p>
 *
 * <p>可由主壳扫描页经 {@link #EXTRA_MAC} 直达并自动连接，不经 DeviceSession。</p>
 */
public final class RecordMainActivity extends AppCompatActivity {

    public static final String EXTRA_MAC = "extra_mac";
    public static final String EXTRA_NAME = "extra_name";
    /** 调试：跳过 BLE，直接测 ExoPlayer RTSP 预览。 */
    public static final String EXTRA_RTSP = "extra_rtsp";

    private RecordGraph graph;
    private RecordControlPort control;
    private RecordScanPort scan;
    private ScanPermissionRequest permissionRequest;
    private TextView statusView;
    private TextView statsView;
    private TextView videoPlaceholder;
    private TextView deviceSectionTitle;
    private TextureView videoView;
    private MaterialButton muteButton;
    private MaterialButton codecH264;
    private MaterialButton codecH265;
    private MaterialButton captureButton;
    private ListView deviceList;
    private DeviceAdapter adapter;
    private final List<RecordNearbyDevice> devices = new ArrayList<>();
    private boolean pendingScan;
    private boolean muted;
    @NonNull
    private RecordVideoCodec videoCodec = RecordVideoCodec.H265;
    @Nullable
    private Surface videoSurface;
    @NonNull
    private RecordPreviewMode previewMode = RecordPreviewMode.BLE_AV;
    @NonNull
    private String lastRtspUrl = "rtsp://";
    @Nullable
    private String pendingRtspUrl;

    @NonNull
    public static Intent intent(@NonNull Context context) {
        return new Intent(context, RecordMainActivity.class);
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

    /** 仅测 ExoPlayer：带 RTSP URL 启动，不连 BLE。 */
    @NonNull
    public static Intent rtspDebugIntent(@NonNull Context context, @NonNull String rtspUrl) {
        Intent intent = intent(context);
        intent.putExtra(EXTRA_RTSP, rtspUrl);
        return intent;
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_record_main);
        graph = new RecordGraph(getApplicationContext());
        control = graph.control();
        scan = graph.scan();
        permissionRequest = graph.scanPermissionRequest(this);

        View root = findViewById(android.R.id.content);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(0, bars.top, 0, bars.bottom);
            return insets;
        });

        statusView = findViewById(R.id.record_status);
        statsView = findViewById(R.id.record_stats);
        videoPlaceholder = findViewById(R.id.record_video_placeholder);
        deviceSectionTitle = findViewById(R.id.record_device_section_title);
        videoView = findViewById(R.id.record_video);
        muteButton = findViewById(R.id.record_mute);
        codecH264 = findViewById(R.id.record_codec_h264);
        codecH265 = findViewById(R.id.record_codec_h265);
        captureButton = findViewById(R.id.record_capture);
        deviceList = findViewById(R.id.record_device_list);

        adapter = new DeviceAdapter();
        deviceList.setAdapter(adapter);
        deviceList.setOnItemClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= devices.size()) {
                return;
            }
            connectDevice(devices.get(position));
        });
        refreshDeviceSection();

        findViewById(R.id.record_scan).setOnClickListener(v -> startScanFlow());
        findViewById(R.id.record_stop_scan).setOnClickListener(v -> {
            stopScan();
            statusView.setText(R.string.record_status_idle);
            refreshDeviceSection();
        });
        findViewById(R.id.record_disconnect).setOnClickListener(v -> {
            stopScan();
            control.disconnect();
            previewMode = RecordPreviewMode.BLE_AV;
            applyPreviewModeUi();
            videoPlaceholder.setVisibility(View.VISIBLE);
        });
        findViewById(R.id.record_rtsp_test).setOnClickListener(v -> showRtspInputDialog());
        codecH264.setOnClickListener(v -> selectCodec(RecordVideoCodec.H264));
        codecH265.setOnClickListener(v -> selectCodec(RecordVideoCodec.H265));
        muteButton.setOnClickListener(v -> {
            muted = !muted;
            control.setMuted(muted);
            muteButton.setText(muted ? R.string.record_unmute : R.string.record_mute);
            styleChip(muteButton, muted);
        });
        captureButton.setOnClickListener(v -> {
            if (control.isRecording()) {
                control.stopRecording();
            } else {
                control.startRecording();
            }
        });
        resetCaptureButton();

        videoView.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(@NonNull SurfaceTexture surface,
                                                  int width,
                                                  int height) {
                bindSurface(new Surface(surface));
            }

            @Override
            public void onSurfaceTextureSizeChanged(@NonNull SurfaceTexture surface,
                                                    int width,
                                                    int height) {
            }

            @Override
            public boolean onSurfaceTextureDestroyed(@NonNull SurfaceTexture surface) {
                bindSurface(null);
                return true;
            }

            @Override
            public void onSurfaceTextureUpdated(@NonNull SurfaceTexture surface) {
            }
        });

        selectCodec(RecordVideoCodec.H265);
        styleChip(muteButton, false);

        control.setObserver(new RecordObserver() {
            @Override
            public void onConnectionStateChanged(@NonNull RecordConnectionState state) {
                if (state != RecordConnectionState.READY) {
                    previewMode = RecordPreviewMode.BLE_AV;
                }
                statusView.setText(statusLabelFor(state));
                boolean playing = state == RecordConnectionState.READY;
                videoPlaceholder.setVisibility(playing ? View.GONE : View.VISIBLE);
                if (!playing) {
                    statsView.setText(R.string.record_stats_idle);
                    resetCaptureButton();
                    applyPreviewModeUi();
                }
                if (state == RecordConnectionState.READY
                        || state == RecordConnectionState.CONNECTING
                        || state == RecordConnectionState.CONNECTED) {
                    deviceList.setVisibility(View.GONE);
                    deviceSectionTitle.setVisibility(View.GONE);
                } else {
                    refreshDeviceSection();
                }
            }

            @Override
            public void onConnectionFailed(@NonNull String message) {
                statusView.setText(getString(R.string.record_status_failed, message));
                videoPlaceholder.setVisibility(View.VISIBLE);
                refreshDeviceSection();
            }

            @Override
            public void onLinkStats(@NonNull RecordLinkStats stats) {
                statsView.setText(getString(R.string.record_stats_format,
                        stats.videoKbps(),
                        stats.videoFps(),
                        stats.audioKbps()));
            }

            @Override
            public void onSessionError(@NonNull String message) {
                statusView.setText(getString(R.string.record_status_failed, message));
            }

            @Override
            public void onRecordingStarted(@NonNull String path) {
                captureButton.setText(R.string.record_capture_stop);
                captureButton.setBackgroundTintList(
                        android.content.res.ColorStateList.valueOf(getColor(R.color.record_danger)));
                statusView.setText(R.string.record_capture_started);
            }

            @Override
            public void onRecordingFinished(@NonNull String path, long bytes, long durationMs) {
                resetCaptureButton();
                long kb = Math.max(1L, bytes / 1024L);
                long sec = Math.max(1L, durationMs / 1000L);
                int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
                String name = slash >= 0 && slash + 1 < path.length() ? path.substring(slash + 1) : path;
                String msg = getString(R.string.record_capture_saved, name, kb, sec);
                statusView.setText(msg);
                YoToast.show(RecordMainActivity.this, msg);
            }

            @Override
            public void onRecordingFailed(@NonNull String message) {
                resetCaptureButton();
                statusView.setText(getString(R.string.record_capture_failed, message));
            }

            @Override
            public void onPreviewModeChanged(@NonNull RecordPreviewMode mode, @NonNull String rtspUrl) {
                previewMode = mode;
                if (mode == RecordPreviewMode.RTSP) {
                    statusView.setText(R.string.record_state_rtsp);
                    videoPlaceholder.setVisibility(View.GONE);
                }
                applyPreviewModeUi();
            }

            @Override
            public void onRtspPlaying() {
                videoPlaceholder.setVisibility(View.GONE);
                statusView.setText(R.string.record_state_rtsp);
                statsView.setText(R.string.record_state_rtsp);
            }
        });

        maybeStartFromIntent();
    }

    /** Intent：优先 EXTRA_RTSP（只测 ExoPlayer）；否则 EXTRA_MAC 走 BLE 连接。 */
    private void maybeStartFromIntent() {
        Intent intent = getIntent();
        if (intent == null) {
            return;
        }
        String rtsp = intent.getStringExtra(EXTRA_RTSP);
        if (rtsp != null && !rtsp.isBlank()) {
            pendingRtspUrl = rtsp.trim();
            statusView.setText(R.string.record_state_rtsp);
            statsView.setText(R.string.record_stats_idle);
            deviceList.setVisibility(View.GONE);
            deviceSectionTitle.setVisibility(View.GONE);
            captureButton.setVisibility(View.GONE);
            tryStartPendingRtsp();
            return;
        }
        String mac = intent.getStringExtra(EXTRA_MAC);
        if (mac == null || mac.isBlank()) {
            return;
        }
        String name = intent.getStringExtra(EXTRA_NAME);
        if (name == null) {
            name = "";
        }
        statusView.setText(R.string.record_state_connecting);
        statsView.setText(R.string.record_stats_idle);
        deviceList.setVisibility(View.GONE);
        deviceSectionTitle.setVisibility(View.GONE);
        control.connect(mac.trim(), name);
    }

    private void tryStartPendingRtsp() {
        if (pendingRtspUrl == null || control == null) {
            return;
        }
        if (videoSurface == null || !videoSurface.isValid()) {
            return;
        }
        String url = pendingRtspUrl;
        pendingRtspUrl = null;
        control.previewRtsp(url);
    }

    private void resetCaptureButton() {
        captureButton.setText(R.string.record_capture_start);
        captureButton.setBackgroundTintList(
                android.content.res.ColorStateList.valueOf(getColor(R.color.record_accent)));
    }

    private void applyPreviewModeUi() {
        boolean rtsp = previewMode == RecordPreviewMode.RTSP;
        int captureVisibility = rtsp ? View.GONE : View.VISIBLE;
        captureButton.setVisibility(captureVisibility);
        codecH264.setVisibility(captureVisibility);
        codecH265.setVisibility(captureVisibility);
    }

    private void showRtspInputDialog() {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint(R.string.record_rtsp_dialog_hint);
        input.setText(lastRtspUrl);
        input.setSelection(input.getText().length());
        int padH = Math.round(20f * getResources().getDisplayMetrics().density);
        int padV = Math.round(12f * getResources().getDisplayMetrics().density);
        android.widget.FrameLayout box = new android.widget.FrameLayout(this);
        box.setPadding(padH, padV, padH, 0);
        box.addView(input, new android.widget.FrameLayout.LayoutParams(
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
                    stopScan();
                    control.startRtspPreview(url);
                })
                .setNegativeButton(R.string.record_rtsp_cancel, null)
                .show();
    }

    @NonNull
    private String statusLabelFor(@NonNull RecordConnectionState state) {
        if (state == RecordConnectionState.READY && previewMode == RecordPreviewMode.RTSP) {
            return getString(R.string.record_state_rtsp);
        }
        return labelFor(state);
    }

    @Override
    protected void onDestroy() {
        stopScan();
        bindSurface(null);
        if (graph != null) {
            control.setObserver(null);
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
        ScanPermissionResult result = permissionRequest.onResult(requestCode, permissions, grantResults);
        if (!result.handled()) {
            return;
        }
        if (result.granted() && pendingScan) {
            pendingScan = false;
            doStartScan();
        } else if (pendingScan) {
            pendingScan = false;
            statusView.setText(getString(R.string.record_status_failed,
                    getString(R.string.device_scan_error_permission)));
        }
    }

    private void selectCodec(@NonNull RecordVideoCodec codec) {
        videoCodec = codec;
        control.setVideoCodec(codec);
        styleChip(codecH264, codec == RecordVideoCodec.H264);
        styleChip(codecH265, codec == RecordVideoCodec.H265);
    }

    private void styleChip(@NonNull MaterialButton button, boolean selected) {
        button.setBackgroundResource(selected
                ? R.drawable.record_chip_selected_bg
                : R.drawable.record_chip_bg);
        button.setTextColor(getColor(selected
                ? R.color.record_accent
                : R.color.record_text_primary));
    }

    private void bindSurface(@Nullable Surface surface) {
        if (videoSurface != null && videoSurface != surface) {
            videoSurface.release();
        }
        videoSurface = surface;
        if (control != null) {
            control.setVideoSurface(surface);
        }
        tryStartPendingRtsp();
    }

    private void startScanFlow() {
        if (permissionRequest.ensureGranted()) {
            doStartScan();
            return;
        }
        pendingScan = true;
        statusView.setText(getString(R.string.record_status_failed,
                getString(R.string.device_scan_error_permission)));
    }

    private void doStartScan() {
        devices.clear();
        adapter.notifyDataSetChanged();
        refreshDeviceSection();
        statusView.setText(getString(R.string.record_status_scanning, 0));
        scan.start(new RecordScanObserver() {
            @Override
            public void onDevicesChanged(@NonNull List<RecordNearbyDevice> next) {
                devices.clear();
                devices.addAll(next);
                adapter.notifyDataSetChanged();
                refreshDeviceSection();
                statusView.setText(getString(R.string.record_status_scanning, devices.size()));
            }

            @Override
            public void onScanFailed(@NonNull RecordScanFailure failure) {
                statusView.setText(getString(R.string.record_status_failed,
                        RecordScanFailureText.of(RecordMainActivity.this, failure)));
            }
        });
    }

    private void connectDevice(@NonNull RecordNearbyDevice device) {
        stopScan();
        statusView.setText(R.string.record_state_connecting);
        statsView.setText(R.string.record_stats_idle);
        deviceList.setVisibility(View.GONE);
        deviceSectionTitle.setVisibility(View.GONE);
        control.connect(device.macAddress(), device.name());
    }

    private void stopScan() {
        pendingScan = false;
        if (scan != null) {
            scan.stop();
        }
    }

    private void refreshDeviceSection() {
        boolean show = !devices.isEmpty();
        deviceSectionTitle.setVisibility(View.VISIBLE);
        deviceSectionTitle.setText(show
                ? getString(R.string.record_nearby_title)
                : getString(R.string.record_nearby_empty));
        deviceList.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    @NonNull
    private String labelFor(@NonNull RecordConnectionState state) {
        return switch (state) {
            case CONNECTING -> getString(R.string.record_state_connecting);
            case CONNECTED -> getString(R.string.record_state_connected);
            case READY -> getString(R.string.record_state_ready);
            case DISCONNECTED -> getString(R.string.record_state_disconnected);
            case IDLE -> getString(R.string.record_status_idle);
        };
    }

    private final class DeviceAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return devices.size();
        }

        @Override
        public RecordNearbyDevice getItem(int position) {
            return devices.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, @Nullable View convertView, @NonNull ViewGroup parent) {
            View row = convertView;
            if (row == null) {
                row = LayoutInflater.from(parent.getContext())
                        .inflate(R.layout.item_record_device, parent, false);
            }
            RecordNearbyDevice device = getItem(position);
            TextView name = row.findViewById(R.id.record_device_name);
            TextView meta = row.findViewById(R.id.record_device_meta);
            String display = device.name().isEmpty()
                    ? getString(R.string.record_unnamed_device)
                    : device.name();
            name.setText(display);
            meta.setText(getString(R.string.record_device_meta, device.macAddress(), device.rssi()));
            return row;
        }
    }
}
