package com.ggec.iot.record.ui;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.text.InputType;
import android.text.TextUtils;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import com.ggec.iot.R;
import com.ggec.iot.domain.record.model.RecordAvParams;
import com.ggec.iot.domain.record.model.RecordConnectionState;
import com.ggec.iot.domain.record.port.RecordControlPort;
import com.ggec.iot.domain.record.port.RecordObserver;
import com.ggec.iot.wiring.AppContainer;
import com.yohu.youi.api.feedback.YoToast;

/**
 * 码率配置页：AI 音视频流参数 CAMERA CmdAVParams(11) 的查询与设置。
 *
 * <p>设备首页「录音与媒体」页卡进入；可设置 audio_rate(kbps) 与 video_fps(0.2~1)。</p>
 */
public final class AvParamsConfigActivity extends AppCompatActivity {

    private static final int DEFAULT_AUDIO_RATE = 16;
    private static final double DEFAULT_VIDEO_FPS = 0.2;
    private static final double PRESET_FPS_5S = 0.2;
    private static final double PRESET_FPS_1S = 1.0;

    private RecordControlPort control;

    private TextView linkStatusView;
    private TextView currentView;
    private TextView resultView;
    private EditText audioRateInput;
    private EditText videoFpsInput;

    @NonNull
    public static Intent intent(@NonNull Context context) {
        return new Intent(context, AvParamsConfigActivity.class);
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_av_params_config);

        AppContainer container = AppContainer.from(this);
        if (container == null) {
            finish();
            return;
        }
        control = container.device().recordControlPort();

        View root = findViewById(android.R.id.content);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });

        linkStatusView = findViewById(R.id.av_params_link_status);
        currentView = findViewById(R.id.av_params_current);
        resultView = findViewById(R.id.av_params_result);
        audioRateInput = findViewById(R.id.av_params_audio_rate);
        videoFpsInput = findViewById(R.id.av_params_video_fps);
        audioRateInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        videoFpsInput.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        audioRateInput.setText(String.valueOf(DEFAULT_AUDIO_RATE));
        videoFpsInput.setText(String.valueOf(DEFAULT_VIDEO_FPS));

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
                YoToast.show(AvParamsConfigActivity.this, message);
            }

            @Override
            public void onAvParamsUpdated(RecordAvParams params) {
                renderParams(params);
            }
        });

        if (control.isReady()) {
            linkStatusView.setText(R.string.record_state_ready);
            control.refreshAvParams();
        } else {
            linkStatusView.setText(R.string.record_av_params_need_connect);
        }

        findViewById(R.id.av_params_preset_5s).setOnClickListener(v -> applyFpsPreset(PRESET_FPS_5S));
        findViewById(R.id.av_params_preset_1s).setOnClickListener(v -> applyFpsPreset(PRESET_FPS_1S));
        findViewById(R.id.av_params_refresh).setOnClickListener(v -> {
            if (!ensureReady()) {
                return;
            }
            control.refreshAvParams();
        });
        findViewById(R.id.av_params_apply).setOnClickListener(v -> applyParams());
    }

    private void applyFpsPreset(double fps) {
        videoFpsInput.setText(String.valueOf(fps));
        applyParams();
    }

    private boolean ensureReady() {
        if (control.isReady()) {
            return true;
        }
        YoToast.show(this, getString(R.string.record_av_params_need_connect));
        return false;
    }

    private void renderParams(@NonNull RecordAvParams params) {
        if (params.audioRate() == RecordAvParams.UNKNOWN) {
            currentView.setText(R.string.record_av_params_current_unknown);
            return;
        }
        String fps = String.valueOf(params.videoFps());
        audioRateInput.setText(String.valueOf(params.audioRate()));
        videoFpsInput.setText(fps);
        currentView.setText(getString(R.string.record_av_params_current,
                params.audioRate(), fps));
    }

    private void applyParams() {
        if (!ensureReady()) {
            return;
        }
        String rateText = audioRateInput.getText() == null
                ? "" : audioRateInput.getText().toString().trim();
        String fpsText = videoFpsInput.getText() == null
                ? "" : videoFpsInput.getText().toString().trim();
        if (TextUtils.isEmpty(rateText) || TextUtils.isEmpty(fpsText)) {
            YoToast.show(this, getString(R.string.record_av_params_invalid));
            return;
        }
        int rate;
        double fps;
        try {
            rate = Integer.parseInt(rateText);
            fps = Double.parseDouble(fpsText);
        } catch (NumberFormatException e) {
            YoToast.show(this, getString(R.string.record_av_params_invalid));
            return;
        }
        if (rate <= 0 || Double.isNaN(fps) || fps < 0.2 || fps > 1.0) {
            YoToast.show(this, getString(R.string.record_av_params_invalid));
            return;
        }
        control.setAvParams(rate, fps);
        String message = getString(R.string.record_av_params_sent, rate, String.valueOf(fps));
        resultView.setText(message);
        YoToast.show(this, message);
        control.refreshAvParams();
    }

    @Override
    protected void onDestroy() {
        if (control != null) {
            control.setObserver(null);
        }
        super.onDestroy();
    }

    @NonNull
    private String labelFor(@NonNull RecordConnectionState state) {
        return switch (state) {
            case IDLE -> getString(R.string.record_status_idle);
            case CONNECTING -> getString(R.string.record_state_connecting);
            case CONNECTED -> getString(R.string.record_state_connected);
            case READY -> getString(R.string.record_state_ready);
            case DISCONNECTED -> getString(R.string.record_state_disconnected);
        };
    }
}
