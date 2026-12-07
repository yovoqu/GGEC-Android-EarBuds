package com.ggec.iot.record.ui;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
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
import com.ggec.iot.domain.record.model.RecordAvParams;
import com.ggec.iot.domain.record.model.RecordAvStatus;
import com.ggec.iot.domain.record.model.RecordConnectionState;
import com.ggec.iot.domain.record.port.RecordControlPort;
import com.ggec.iot.domain.record.port.RecordObserver;
import com.ggec.iot.record.wiring.RecordGraph;
import com.ggec.iot.wiring.AppContainer;
import com.yohu.youi.api.feedback.YoToast;

import java.util.Arrays;

/**
 * CAMERA AI 音视频流协议调试页（§3.7.12–14）。
 * 优先复用主壳已连接的 Record 会话，不主动断开共享连接。
 */
public final class AvProtocolDebugActivity extends AppCompatActivity {

    public static final String EXTRA_MAC = "extra_mac";
    public static final String EXTRA_NAME = "extra_name";

    private static final int DEFAULT_AUDIO_RATE = 32;
    private static final double DEFAULT_VIDEO_FPS = 0.5;
    private static final int RAW_PAYLOAD_BYTES = 500;
    private static final byte RAW_PAYLOAD_FILL = (byte) '1';

    @Nullable
    private RecordGraph graph;
    private RecordControlPort control;
    private TextView statusView;
    private TextView logView;
    private final StringBuilder logBuffer = new StringBuilder();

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
        if (container != null) {
            control = container.device().recordControlPort();
        } else {
            graph = new RecordGraph(getApplicationContext());
            control = graph.control();
        }

        View root = findViewById(android.R.id.content);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });

        statusView = findViewById(R.id.av_debug_status);
        logView = findViewById(R.id.av_debug_log);

        findViewById(R.id.av_debug_get_params).setOnClickListener(v -> {
            if (!ensureReady()) {
                return;
            }
            appendLog("TX refreshAvParams");
            control.refreshAvParams();
        });
        findViewById(R.id.av_debug_set_params).setOnClickListener(v -> {
            if (!ensureReady()) {
                return;
            }
            showSetParamsDialog();
        });
        findViewById(R.id.av_debug_start).setOnClickListener(v -> {
            if (!ensureReady()) {
                return;
            }
            appendLog("TX startAvStream");
            control.startAvStream();
        });
        findViewById(R.id.av_debug_stop).setOnClickListener(v -> {
            if (!ensureReady()) {
                return;
            }
            appendLog("TX stopAvStream");
            control.stopAvStream();
        });
        findViewById(R.id.av_debug_get_status).setOnClickListener(v -> {
            if (!ensureReady()) {
                return;
            }
            appendLog("TX refreshAvStatus");
            control.refreshAvStatus();
        });
        findViewById(R.id.av_debug_send_raw).setOnClickListener(v -> {
            if (!ensureReady()) {
                return;
            }
            byte[] payload = new byte[RAW_PAYLOAD_BYTES];
            Arrays.fill(payload, RAW_PAYLOAD_FILL);
            appendLog("TX raw bytes len=" + payload.length + " fill='"
                    + (char) (RAW_PAYLOAD_FILL & 0xFF) + "'");
            control.sendRawBytes(payload);
        });

        control.setObserver(new RecordObserver() {
            @Override
            public void onConnectionStateChanged(RecordConnectionState state) {
                statusView.setText(labelFor(state));
                appendLog("state=" + state);
            }

            @Override
            public void onConnectionFailed(String message) {
                statusView.setText(getString(R.string.record_status_failed, message));
                appendLog("connect failed: " + message);
            }

            @Override
            public void onSessionError(String message) {
                appendLog("session error: " + message);
                YoToast.show(AvProtocolDebugActivity.this, message);
            }

            @Override
            public void onAvParamsUpdated(RecordAvParams params) {
                appendLog("RX AVParams audio_rate=" + params.audioRate()
                        + " video_fps=" + params.videoFps());
            }

            @Override
            public void onAvStatusUpdated(RecordAvStatus status) {
                appendLog("RX AVStatus status=" + status.status()
                        + " av_type=" + status.avType()
                        + " duration=" + status.duration());
            }
        });

        if (control.isReady()) {
            statusView.setText(R.string.record_state_ready);
            appendLog("session ready");
        } else {
            statusView.setText(R.string.record_av_debug_need_connect);
            maybeConnectFromIntent();
        }
    }

    @Override
    protected void onDestroy() {
        if (control != null) {
            control.setObserver(null);
        }
        if (graph != null) {
            graph.close();
            graph = null;
        }
        super.onDestroy();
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
        appendLog("connect " + mac.trim());
        control.connect(mac.trim(), name == null ? "" : name);
    }

    private boolean ensureReady() {
        if (control.isReady()) {
            return true;
        }
        YoToast.show(this, getString(R.string.record_av_debug_need_connect));
        appendLog("ignored: not ready");
        return false;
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
                    appendLog("TX setAvParams audio_rate=" + rate + " video_fps=" + fps);
                    control.setAvParams(rate, fps);
                })
                .setNegativeButton(R.string.record_rtsp_cancel, null)
                .show();
    }

    private void appendLog(@NonNull String line) {
        if (logBuffer.length() > 0) {
            logBuffer.append('\n');
        }
        logBuffer.append(line);
        logView.setText(logBuffer.toString());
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
