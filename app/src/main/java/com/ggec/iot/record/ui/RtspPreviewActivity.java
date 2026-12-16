package com.ggec.iot.record.ui;

import android.content.Context;
import android.content.Intent;
import android.graphics.SurfaceTexture;
import android.os.Bundle;
import android.util.Log;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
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
import com.ggec.iot.domain.record.port.RecordControlPort;
import com.ggec.iot.domain.record.port.RecordObserver;
import com.ggec.iot.wiring.AppContainer;

/**
 * 独立的 RTSP 预览测试页，与 AI Record 设备完全解耦。
 */
public final class RtspPreviewActivity extends AppCompatActivity {

    public static final String EXTRA_RTSP = "extra_rtsp";

    private static final String TAG = "RtspPreviewUI";

    /** 本地联调用的写死测试地址。 */
    private static final String TEST_RTSP_URL = "rtsp://192.168.1.170/microbt265";

    private RecordControlPort control;
    private TextView statusView;
    private TextView videoPlaceholder;
    private TextureView videoView;
    @Nullable
    private Surface videoSurface;
    private int surfaceWidth;
    private int surfaceHeight;
    @NonNull
    private String lastRtspUrl = TEST_RTSP_URL;
    @Nullable
    private String pendingRtspUrl;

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

        View root = findViewById(android.R.id.content);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(0, bars.top, 0, bars.bottom);
            return insets;
        });

        statusView = findViewById(R.id.rtsp_status);
        videoPlaceholder = findViewById(R.id.rtsp_video_placeholder);
        videoView = findViewById(R.id.rtsp_video);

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
        });

        Intent intent = getIntent();
        String rtsp = intent != null ? intent.getStringExtra(EXTRA_RTSP) : null;
        if (rtsp != null && !rtsp.isBlank()) {
            lastRtspUrl = rtsp.trim();
        } else {
            lastRtspUrl = TEST_RTSP_URL;
        }
        // 进入页自动拉起写死/传入的测试地址，等 Surface 就绪后播放。
        pendingRtspUrl = lastRtspUrl;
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
    protected void onDestroy() {
        bindSurface(null, 0, 0);
        if (control != null) {
            control.setObserver(null);
        }
        super.onDestroy();
    }
}
