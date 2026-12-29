package com.ggec.iot.record.ui;

import android.animation.ObjectAnimator;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.InputType;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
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
import com.ggec.iot.domain.record.model.PendantMediaItem;
import com.ggec.iot.domain.record.model.RecordAvParams;
import com.ggec.iot.domain.record.model.RecordAvStatus;
import com.ggec.iot.domain.record.model.RecordConnectionState;
import com.ggec.iot.domain.record.port.RecordControlPort;
import com.ggec.iot.domain.record.port.RecordObserver;
import com.ggec.iot.platform.device.AndroidPcmPlayback;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.wiring.AppContainer;
import com.google.android.material.button.MaterialButton;
import com.yohu.youi.api.feedback.YoToast;

import java.util.List;
import java.util.Locale;

/**
 * CAMERA AI 音视频流协议调试页（§3.7.12–14）。
 * 优先复用主壳已连接的 Record 会话，不主动断开共享连接。
 */
public final class AvProtocolDebugActivity extends AppCompatActivity {

    public static final String EXTRA_MAC = "extra_mac";
    public static final String EXTRA_NAME = "extra_name";

    private static final int DEFAULT_AUDIO_RATE = 32;
    private static final double DEFAULT_VIDEO_FPS = 0.5;
    private static final int REQ_WRITE_STORAGE = 4101;

    private RecordControlPort control;
    private TextView statusView;
    private TextView pcmDirView;
    private RecyclerView mediaGridView;
    private TextView mediaEmptyView;
    private AvMediaGridAdapter mediaAdapter;
    private MaterialButton streamToggleButton;
    private int avStatusState = RecordAvStatus.UNKNOWN;
    private int avStatusType = RecordAvStatus.UNKNOWN;
    private int avStatusDurationSec;
    private View recordingOverlay;
    private View recordingDot;
    private TextView recordingStateView;
    private TextView recordingTimerView;
    @Nullable
    private ObjectAnimator recordingDotAnimator;
    private final Handler recordingTimerHandler = new Handler(Looper.getMainLooper());
    private final Runnable recordingTimerTick = this::updateRecordingTimer;
    private long recordingBaseElapsedMs;
    private int lastRecordingOverlayState = Integer.MIN_VALUE;
    private AndroidPcmPlayback pcmPlayback;
    @Nullable
    private PcmPlaybackDialog pcmDialog;

    @NonNull
    public static Intent intent(@NonNull Context context) {
        return new Intent(context, AvProtocolDebugActivity.class);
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
        setContentView(R.layout.activity_av_protocol_debug);

        AppContainer container = AppContainer.from(this);
        if (container == null) {
            finish();
            return;
        }
        control = container.device().recordControlPort();
        control.setDebugFileCaptureEnabled(true);
        pcmPlayback = new AndroidPcmPlayback(this);

        View root = findViewById(android.R.id.content);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });

        statusView = findViewById(R.id.av_debug_status);
        pcmDirView = findViewById(R.id.av_debug_pcm_dir);
        mediaGridView = findViewById(R.id.av_debug_media_grid);
        mediaEmptyView = findViewById(R.id.av_debug_media_empty);
        mediaAdapter = new AvMediaGridAdapter(this, this::onMediaClick);
        mediaGridView.setLayoutManager(new GridLayoutManager(this, 3));
        mediaGridView.setAdapter(mediaAdapter);
        streamToggleButton = findViewById(R.id.av_debug_stream_toggle);
        recordingOverlay = findViewById(R.id.av_debug_recording_overlay);
        recordingDot = findViewById(R.id.av_debug_rec_dot);
        recordingStateView = findViewById(R.id.av_debug_rec_state);
        recordingTimerView = findViewById(R.id.av_debug_rec_timer);

        View pcmRefreshBtn = findViewById(R.id.av_debug_pcm_refresh);
        AppMotion.attachPressFeedback(pcmRefreshBtn, AppTokens.PRESS_SCALE_PILL);
        pcmRefreshBtn.setOnClickListener(v -> refreshMediaGrid());
        View clearBtn = findViewById(R.id.av_debug_clear);
        AppMotion.attachPressFeedback(clearBtn, AppTokens.PRESS_SCALE_PILL);
        clearBtn.setOnClickListener(v -> confirmClearAll());
        View getParamsBtn = findViewById(R.id.av_debug_get_params);
        AppMotion.attachPressFeedback(getParamsBtn, AppTokens.PRESS_SCALE_CARD);
        getParamsBtn.setOnClickListener(v -> {
            if (!ensureReady()) {
                return;
            }
            control.refreshAvParams();
        });
        View setParamsBtn = findViewById(R.id.av_debug_set_params);
        AppMotion.attachPressFeedback(setParamsBtn, AppTokens.PRESS_SCALE_CARD);
        setParamsBtn.setOnClickListener(v -> {
            if (!ensureReady()) {
                return;
            }
            showSetParamsDialog();
        });
        AppMotion.attachPressFeedback(streamToggleButton, AppTokens.PRESS_SCALE_CARD);
        streamToggleButton.setOnClickListener(v -> onStreamToggleClick());
        View recStopBtn = findViewById(R.id.av_debug_rec_stop);
        AppMotion.attachPressFeedback(recStopBtn, AppTokens.PRESS_SCALE_PILL);
        recStopBtn.setOnClickListener(v -> onStreamToggleClick());
        View getStatusBtn = findViewById(R.id.av_debug_get_status);
        AppMotion.attachPressFeedback(getStatusBtn, AppTokens.PRESS_SCALE_CARD);
        getStatusBtn.setOnClickListener(v -> {
            if (!ensureReady()) {
                return;
            }
            control.refreshAvStatus();
        });
        control.setObserver(new RecordObserver() {
            @Override
            public void onConnectionStateChanged(RecordConnectionState state) {
                statusView.setText(labelFor(state));
                if (state == RecordConnectionState.READY) {
                    control.refreshAvStatus();
                } else {
                    avStatusState = RecordAvStatus.UNKNOWN;
                    avStatusType = RecordAvStatus.UNKNOWN;
                    avStatusDurationSec = 0;
                    updateStreamToggle();
                }
            }

            @Override
            public void onConnectionFailed(String message) {
                statusView.setText(getString(R.string.record_status_failed, message));
            }

            @Override
            public void onSessionError(String message) {
                YoToast.show(AvProtocolDebugActivity.this, message);
            }

            @Override
            public void onAvParamsUpdated(RecordAvParams params) {
            }

            @Override
            public void onAvStatusUpdated(RecordAvStatus status) {
                avStatusState = status.status();
                avStatusType = status.avType();
                avStatusDurationSec = status.duration();
                updateStreamToggle();
            }

            @Override
            public void onPendantOpusStats(long opusBytes, int frames, int dropped, int seqMissing,
                                          boolean finished) {
                if (finished) {
                    refreshMediaGrid();
                }
            }

            @Override
            public void onPendantJpegSaved(@NonNull String absolutePath) {
                refreshMediaGrid();
            }
        });

        if (control.isReady()) {
            statusView.setText(R.string.record_av_debug_state_ready);
            control.refreshAvStatus();
        } else {
            statusView.setText(R.string.record_av_debug_need_connect);
            maybeConnectFromIntent();
        }
        updateStreamToggle();
        ensureStorageAccess();
        refreshMediaGrid();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshMediaGrid();
        updateRecordingOverlay();
    }

    @Override
    protected void onPause() {
        super.onPause();
        stopRecordingPulse();
        recordingTimerHandler.removeCallbacks(recordingTimerTick);
    }

    @Override
    protected void onDestroy() {
        stopRecordingPulse();
        recordingTimerHandler.removeCallbacks(recordingTimerTick);
        if (pcmDialog != null) {
            pcmDialog.dismiss();
            pcmDialog = null;
        }
        if (pcmPlayback != null) {
            pcmPlayback.stop();
        }
        if (control != null) {
            control.setDebugFileCaptureEnabled(false);
            control.setObserver(null);
        }
        super.onDestroy();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode,
                                           @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_WRITE_STORAGE) {
            return;
        }
        if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            refreshMediaGrid();
        } else {
            YoToast.show(this, getString(R.string.record_av_debug_storage_permission));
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
        statusView.setText(R.string.record_state_connecting);
        control.connect(mac.trim(), name == null ? "" : name);
    }

    private boolean ensureReady() {
        if (control.isReady()) {
            return true;
        }
        YoToast.show(this, getString(R.string.record_av_debug_need_connect));
        return false;
    }

    private boolean ensureStorageAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (Environment.isExternalStorageManager()) {
                return true;
            }
            YoToast.show(this, getString(R.string.record_av_debug_storage_permission));
            Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
            intent.setData(Uri.parse("package:" + getPackageName()));
            try {
                startActivity(intent);
            } catch (Exception e) {
                Intent fallback = new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION);
                startActivity(fallback);
            }
            return false;
        }
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED) {
            return true;
        }
        ActivityCompat.requestPermissions(this,
                new String[]{android.Manifest.permission.WRITE_EXTERNAL_STORAGE},
                REQ_WRITE_STORAGE);
        return false;
    }

    private void refreshMediaGrid() {
        String dir = control.pendantStorageDirectory();
        pcmDirView.setText(getString(R.string.record_av_debug_pcm_dir, dir));
        List<PendantMediaItem> items = control.listPendantMediaItems();
        mediaAdapter.submit(items);
        boolean animate = mediaGridView.isAttachedToWindow() && mediaGridView.isLaidOut();
        if (items.isEmpty()) {
            AppMotion.crossfadeSwitch(mediaEmptyView, mediaGridView, animate);
        } else {
            AppMotion.crossfadeSwitch(mediaGridView, mediaEmptyView, animate);
        }
    }

    private void confirmClearAll() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.record_av_debug_clear_confirm_title)
                .setMessage(R.string.record_av_debug_clear_confirm_msg)
                .setPositiveButton(R.string.record_av_debug_clear_action,
                        (dialog, which) -> clearAllFiles())
                .setNegativeButton(R.string.record_audio_cancel, null)
                .show();
    }

    private void clearAllFiles() {
        if (pcmDialog != null) {
            pcmDialog.dismiss();
            pcmDialog = null;
        }
        if (pcmPlayback != null) {
            pcmPlayback.stop();
        }
        int deleted = control.clearPendantStorage();
        refreshMediaGrid();
        YoToast.show(this, getString(R.string.record_av_debug_clear_done, deleted));
    }

    private void onMediaClick(@NonNull PendantMediaItem item) {
        if (item.isImage()) {
            showImagePreview(item);
        } else {
            togglePlay(item);
        }
    }

    private void showImagePreview(@NonNull PendantMediaItem item) {
        ImageView view = new ImageView(this);
        Bitmap bitmap = BitmapFactory.decodeFile(item.absolutePath());
        if (bitmap != null) {
            view.setImageBitmap(bitmap);
        }
        new AlertDialog.Builder(this)
                .setTitle(item.fileName())
                .setView(view)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private void togglePlay(@NonNull PendantMediaItem item) {
        if (item.absolutePath().isEmpty() || item.sizeBytes() <= 0L) {
            YoToast.show(this, getString(R.string.record_av_debug_pcm_empty));
            return;
        }
        if (pcmDialog != null) {
            pcmDialog.dismiss();
            pcmDialog = null;
        }
        pcmDialog = PcmPlaybackDialog.show(this, item, pcmPlayback, () -> {
            pcmDialog = null;
            refreshMediaGrid();
        });
    }

    /** 一个按钮按 AVStatus 状态切换：0/未知→启动流，2→停止流，1/3→过渡中禁用。 */
    private void onStreamToggleClick() {
        if (!ensureReady()) {
            return;
        }
        if (avStatusState == 2) {
            control.stopAvStream();
            avStatusState = 3;
            updateStreamToggle();
            control.refreshAvStatus();
            mediaGridView.postDelayed(this::refreshMediaGrid, 400);
            return;
        }
        if (avStatusState == 1 || avStatusState == 3) {
            return;
        }
        if (!ensureStorageAccess()) {
            return;
        }
        control.startAvStream();
        avStatusState = 1;
        updateStreamToggle();
    }

    private void updateStreamToggle() {
        if (streamToggleButton == null) {
            return;
        }
        switch (avStatusState) {
            case 1 -> {
                streamToggleButton.setText(R.string.record_av_debug_stream_starting);
                streamToggleButton.setEnabled(false);
            }
            case 2 -> {
                streamToggleButton.setText(R.string.record_av_debug_stop);
                streamToggleButton.setEnabled(true);
            }
            case 3 -> {
                streamToggleButton.setText(R.string.record_av_debug_stream_stopping);
                streamToggleButton.setEnabled(false);
            }
            default -> {
                streamToggleButton.setText(R.string.record_av_debug_start);
                streamToggleButton.setEnabled(true);
            }
        }
        updateRecordingOverlay();
    }

    private void updateRecordingOverlay() {
        if (recordingOverlay == null) {
            return;
        }
        int state = avStatusState;
        if (state != 1 && state != 2 && state != 3) {
            recordingTimerHandler.removeCallbacks(recordingTimerTick);
            stopRecordingPulse();
            AppMotion.setVisibilityScaleFade(recordingOverlay, false,
                    recordingOverlay.isAttachedToWindow() && recordingOverlay.isLaidOut());
            lastRecordingOverlayState = state;
            return;
        }
        if (state == 1) {
            recordingStateView.setText(R.string.record_av_debug_stream_starting);
        } else if (state == 2) {
            if (avStatusType == 1) {
                recordingStateView.setText(R.string.record_av_debug_recording_audio_only);
            } else if (avStatusType == 0) {
                recordingStateView.setText(R.string.record_av_debug_recording_av);
            } else {
                recordingStateView.setText(R.string.record_av_debug_recording);
            }
        } else {
            recordingStateView.setText(R.string.record_av_debug_stream_stopping);
        }
        boolean recording = state == 2;
        recordingDot.setVisibility(recording ? View.VISIBLE : View.INVISIBLE);
        recordingTimerView.setVisibility(recording ? View.VISIBLE : View.INVISIBLE);
        if (recording) {
            if (lastRecordingOverlayState != 2) {
                recordingBaseElapsedMs = SystemClock.elapsedRealtime()
                        - Math.max(0, avStatusDurationSec) * 1000L;
            }
            startRecordingTimer();
            startRecordingPulse();
        } else {
            recordingTimerHandler.removeCallbacks(recordingTimerTick);
            stopRecordingPulse();
        }
        AppMotion.setVisibilityScaleFade(recordingOverlay, true,
                recordingOverlay.isAttachedToWindow() && recordingOverlay.isLaidOut());
        lastRecordingOverlayState = state;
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

    private void startRecordingTimer() {
        recordingTimerHandler.removeCallbacks(recordingTimerTick);
        updateRecordingTimer();
    }

    private void updateRecordingTimer() {
        if (recordingTimerView == null || avStatusState != 2) {
            return;
        }
        long elapsedMs = Math.max(0L, SystemClock.elapsedRealtime() - recordingBaseElapsedMs);
        int totalSec = (int) (elapsedMs / 1000L);
        recordingTimerView.setText(String.format(Locale.US, "%02d:%02d",
                totalSec / 60, totalSec % 60));
        recordingTimerHandler.removeCallbacks(recordingTimerTick);
        recordingTimerHandler.postDelayed(recordingTimerTick, 1000L);
    }

    private int dpPx(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void showSetParamsDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);

        EditText rateInput = new EditText(this);
        rateInput.setHint(R.string.record_av_debug_audio_rate_hint);
        rateInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        rateInput.setText(String.valueOf(DEFAULT_AUDIO_RATE));
        box.addView(rateInput);

        EditText fpsInput = new EditText(this);
        fpsInput.setHint(R.string.record_av_debug_video_fps_hint);
        fpsInput.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        fpsInput.setText(String.valueOf(DEFAULT_VIDEO_FPS));
        box.addView(fpsInput);

        new AlertDialog.Builder(this)
                .setTitle(R.string.record_av_debug_set_params)
                .setView(box)
                .setPositiveButton(R.string.record_av_debug_apply, (dialog, which) -> {
                    int rate;
                    double fps;
                    try {
                        rate = Integer.parseInt(rateInput.getText().toString().trim());
                        fps = Double.parseDouble(fpsInput.getText().toString().trim());
                    } catch (NumberFormatException e) {
                        YoToast.show(this, getString(R.string.record_av_debug_invalid_params));
                        return;
                    }
                    control.setAvParams(rate, fps);
                })
                .setNegativeButton(R.string.record_rtsp_cancel, null)
                .show();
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

    @NonNull
    private String labelFor(@NonNull RecordConnectionState state) {
        return switch (state) {
            case IDLE -> getString(R.string.record_status_idle);
            case CONNECTING -> getString(R.string.record_state_connecting);
            case CONNECTED -> getString(R.string.record_state_connected);
            case READY -> getString(R.string.record_av_debug_state_ready);
            case DISCONNECTED -> getString(R.string.record_state_disconnected);
        };
    }
}
