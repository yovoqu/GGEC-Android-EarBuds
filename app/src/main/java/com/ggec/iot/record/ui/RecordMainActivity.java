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
import android.widget.ListView;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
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
import com.ggec.iot.domain.record.model.RecordNearbyDevice;
import com.ggec.iot.domain.record.model.RecordScanFailure;
import com.ggec.iot.domain.record.model.RecordVideoCodec;
import com.ggec.iot.domain.record.port.RecordControlPort;
import com.ggec.iot.domain.record.port.RecordObserver;
import com.ggec.iot.domain.record.port.RecordScanObserver;
import com.ggec.iot.domain.record.port.RecordScanPort;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.HeightRevealAnimator;
import com.ggec.iot.wiring.AppContainer;
import com.google.android.material.button.MaterialButton;
import com.yohu.youi.api.feedback.YoToast;

import java.util.ArrayList;
import java.util.List;

/**
 * Record 独立入口页：深色播放器布局，视频为主、控件沉底。
 *
 * <p>只依赖领域端口 {@link RecordControlPort}/{@link RecordScanPort} 与领域模型；不接触任何
 * biz_ggec_record 类型。装配由 {@link AppContainer}（wiring）完成并注入。</p>
 *
 * <p>可由主壳扫描页经 {@link #EXTRA_MAC} 直达并自动连接，不经 DeviceSession。</p>
 */
public final class RecordMainActivity extends AppCompatActivity {

    public static final String EXTRA_MAC = "extra_mac";
    public static final String EXTRA_NAME = "extra_name";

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
    @Nullable
    private RecordObserver sessionObserver;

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

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_record_main);
        AppContainer container = AppContainer.from(this);
        if (container == null) {
            finish();
            return;
        }
        control = container.device().recordControlPort();
        scan = container.device().recordScanPort();
        permissionRequest = container.device().scanPermissionRequest(this);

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

        View scanBtn = findViewById(R.id.record_scan);
        AppMotion.attachPressFeedback(scanBtn, AppTokens.PRESS_SCALE_CARD);
        scanBtn.setOnClickListener(v -> startScanFlow());
        View stopScanBtn = findViewById(R.id.record_stop_scan);
        AppMotion.attachPressFeedback(stopScanBtn, AppTokens.PRESS_SCALE_CARD);
        stopScanBtn.setOnClickListener(v -> {
            stopScan();
            statusView.setText(R.string.record_status_idle);
            refreshDeviceSection();
        });
        View disconnectBtn = findViewById(R.id.record_disconnect);
        AppMotion.attachPressFeedback(disconnectBtn, AppTokens.PRESS_SCALE_CARD);
        disconnectBtn.setOnClickListener(v -> {
            stopScan();
            control.disconnect();
            AppMotion.setVisibilityFade(videoPlaceholder, true,
                    videoPlaceholder.isAttachedToWindow() && videoPlaceholder.isLaidOut());
        });
        AppMotion.attachPressFeedback(codecH264, AppTokens.PRESS_SCALE_PILL);
        AppMotion.attachPressFeedback(codecH265, AppTokens.PRESS_SCALE_PILL);
        codecH264.setOnClickListener(v -> selectCodec(RecordVideoCodec.H264));
        codecH265.setOnClickListener(v -> selectCodec(RecordVideoCodec.H265));
        AppMotion.attachPressFeedback(muteButton, AppTokens.PRESS_SCALE_PILL);
        muteButton.setOnClickListener(v -> {
            muted = !muted;
            control.setMuted(muted);
            muteButton.setText(muted ? R.string.record_unmute : R.string.record_mute);
            styleChip(muteButton, muted);
        });
        AppMotion.attachPressFeedback(captureButton, AppTokens.PRESS_SCALE_CARD);
        captureButton.setOnClickListener(v -> {
            if (control.isRecording()) {
                control.stopRecording();
            } else {
                control.startRecording();
            }
        });
        View audioListBtn = findViewById(R.id.record_audio_list);
        AppMotion.attachPressFeedback(audioListBtn, AppTokens.PRESS_SCALE_CARD);
        audioListBtn.setOnClickListener(v ->
                startActivity(RecordedAudioActivity.intent(this)));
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

        sessionObserver = new RecordObserver() {
            @Override
            public void onConnectionStateChanged(@NonNull RecordConnectionState state) {
                statusView.setText(labelFor(state));
                boolean playing = state == RecordConnectionState.READY;
                AppMotion.setVisibilityFade(videoPlaceholder, !playing,
                        videoPlaceholder.isAttachedToWindow() && videoPlaceholder.isLaidOut());
                if (!playing) {
                    statsView.setText(R.string.record_stats_idle);
                    resetCaptureButton();
                }
                if (state == RecordConnectionState.READY
                        || state == RecordConnectionState.CONNECTING
                        || state == RecordConnectionState.CONNECTED) {
                    HeightRevealAnimator.setExpanded(deviceList, false,
                            deviceList.isAttachedToWindow() && deviceList.isLaidOut(),
                            AppTokens.DURATION_EDGE);
                    deviceSectionTitle.setVisibility(View.GONE);
                } else {
                    refreshDeviceSection();
                }
            }

            @Override
            public void onConnectionFailed(@NonNull String message) {
                statusView.setText(getString(R.string.record_status_failed, message));
                AppMotion.setVisibilityFade(videoPlaceholder, true,
                        videoPlaceholder.isAttachedToWindow() && videoPlaceholder.isLaidOut());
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
        };
        control.setObserver(sessionObserver);

        maybeStartFromIntent();
        if (control.isReady()) {
            statusView.setText(R.string.record_state_ready);
            videoPlaceholder.setVisibility(View.GONE);
            HeightRevealAnimator.setExpanded(deviceList, false, false, AppTokens.DURATION_EDGE);
            deviceSectionTitle.setVisibility(View.GONE);
        }
    }

    /** Intent：携带 EXTRA_MAC 时直接走 BLE 连接。 */
    private void maybeStartFromIntent() {
        Intent intent = getIntent();
        if (intent == null) {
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
        HeightRevealAnimator.setExpanded(deviceList, false, false, AppTokens.DURATION_EDGE);
        deviceSectionTitle.setVisibility(View.GONE);
        control.connect(mac.trim(), name);
    }

    private void resetCaptureButton() {
        captureButton.setText(R.string.record_capture_start);
        captureButton.setBackgroundTintList(
                android.content.res.ColorStateList.valueOf(getColor(R.color.record_accent)));
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 从「会议录音」等子页返回时重新接管观察者（端口单观察者，子页会临时替换）。
        if (control != null && sessionObserver != null) {
            control.setObserver(sessionObserver);
        }
    }

    @Override
    protected void onDestroy() {
        stopScan();
        bindSurface(null);
        if (control != null) {
            control.setObserver(null);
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
        AppMotion.animateTextColor(button, getColor(selected
                ? R.color.record_accent
                : R.color.record_text_primary), AppTokens.DURATION_EDGE);
    }

    private void bindSurface(@Nullable Surface surface) {
        if (videoSurface != null && videoSurface != surface) {
            videoSurface.release();
        }
        videoSurface = surface;
        if (control != null) {
            control.setVideoSurface(surface);
        }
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
        HeightRevealAnimator.setExpanded(deviceList, false,
                deviceList.isAttachedToWindow() && deviceList.isLaidOut(), AppTokens.DURATION_EDGE);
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
        HeightRevealAnimator.setExpanded(deviceList, show,
                deviceList.isAttachedToWindow() && deviceList.isLaidOut(), AppTokens.DURATION_EDGE);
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
