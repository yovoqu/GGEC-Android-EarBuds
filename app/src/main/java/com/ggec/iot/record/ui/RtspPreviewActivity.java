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
import com.ggec.iot.domain.record.model.RecordConnectionState;
import com.ggec.iot.domain.record.model.RecordWifiStatus;
import com.ggec.iot.domain.record.port.RecordControlPort;
import com.ggec.iot.domain.record.port.RecordObserver;
import com.ggec.iot.record.wiring.RecordGraph;
import com.ggec.iot.wiring.AppContainer;
import com.yohu.youi.api.feedback.YoToast;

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

    /** 主动查询 WIFI CmdStatus，等 onWifiStatusUpdated 拿 ip 拼 RTSP 地址。 */
    private void requestDeviceIp() {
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
