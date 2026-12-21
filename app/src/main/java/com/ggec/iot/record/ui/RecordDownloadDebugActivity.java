package com.ggec.iot.record.ui;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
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
import com.ggec.iot.domain.record.model.RecordConnectionState;
import com.ggec.iot.domain.record.port.RecordControlPort;
import com.ggec.iot.domain.record.port.RecordObserver;
import com.ggec.iot.platform.device.RecordedAudioStore;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.wiring.AppContainer;
import com.yohu.youi.api.feedback.YoToast;

import java.util.Locale;

/**
 * 录音下载调试页：填 SSID/密码 → {@code CmdHttpStart(STA)} 启动设备 WiFi + http server →
 * 拉取 {@code .media_manifest.json} → 逐个下载 {@code audios}，日志区显示全过程。
 *
 * <p>优先复用主壳已连接的 Record 会话，不主动断开共享连接。</p>
 */
public final class RecordDownloadDebugActivity extends AppCompatActivity {

    public static final String EXTRA_MAC = "extra_mac";
    public static final String EXTRA_NAME = "extra_name";

    private RecordControlPort control;

    private TextView statusView;
    private TextView logView;
    private TextView dirView;
    private EditText ssidInput;
    private EditText passwordInput;

    private final StringBuilder logBuffer = new StringBuilder();
    private int lastProgressPercent = -1;

    @NonNull
    public static Intent intent(@NonNull Context context) {
        return new Intent(context, RecordDownloadDebugActivity.class);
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
        setContentView(R.layout.activity_record_download_debug);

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

        statusView = findViewById(R.id.record_download_status);
        logView = findViewById(R.id.record_download_log);
        dirView = findViewById(R.id.record_download_dir);
        ssidInput = findViewById(R.id.record_download_ssid);
        passwordInput = findViewById(R.id.record_download_password);

        String dir = RecordedAudioStore.downloadDirPath(this);
        dirView.setText(getString(R.string.record_download_debug_dir, dir));

        View startBtn = findViewById(R.id.record_download_start);
        AppMotion.attachPressFeedback(startBtn, AppTokens.PRESS_SCALE_CARD);
        startBtn.setOnClickListener(v -> startDownload());
        View cancelBtn = findViewById(R.id.record_download_cancel);
        AppMotion.attachPressFeedback(cancelBtn, AppTokens.PRESS_SCALE_CARD);
        cancelBtn.setOnClickListener(v -> {
            appendLog("TX cancelMediaDownload");
            control.cancelMediaDownload();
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
            }

            @Override
            public void onDownloadStarted() {
                appendLog("下载开始：等待设备 WiFi 就绪…");
            }

            @Override
            public void onDownloadManifestLoaded(int audioCount) {
                appendLog("清单解析完成：audios=" + audioCount);
            }

            @Override
            public void onDownloadFileStarted(int index, int total, String fileName) {
                lastProgressPercent = -1;
                appendLog("下载 " + index + "/" + total + " " + fileName);
            }

            @Override
            public void onDownloadFileProgress(int index, int total, String fileName,
                                               long downloadedBytes, long totalBytes) {
                if (totalBytes > 0) {
                    int percent = (int) (downloadedBytes * 100 / totalBytes);
                    if (percent / 10 != lastProgressPercent / 10 || percent == 100) {
                        lastProgressPercent = percent;
                        appendLog(String.format(Locale.US, "  %s %d%% (%d/%d)", fileName, percent,
                                downloadedBytes, totalBytes));
                    }
                }
            }

            @Override
            public void onDownloadFileSuccess(int index, int total, String fileName,
                                              String path, long bytes) {
                appendLog("完成 " + index + "/" + total + " " + fileName + " -> " + path
                        + " (" + bytes + " B)");
            }

            @Override
            public void onDownloadFileFailed(int index, int total, String fileName, String reason) {
                appendLog("失败 " + index + "/" + total + " " + fileName + " : " + reason);
            }

            @Override
            public void onDownloadFinished(int successCount, int failedCount) {
                appendLog("全部结束：成功 " + successCount + "，失败 " + failedCount);
                YoToast.show(RecordDownloadDebugActivity.this,
                        getString(R.string.record_download_debug_finished, successCount, failedCount));
            }

            @Override
            public void onDownloadError(String message) {
                appendLog("下载错误：" + message);
                YoToast.show(RecordDownloadDebugActivity.this, message);
            }
        });

        if (control.isReady()) {
            statusView.setText(R.string.record_state_ready);
            appendLog("session ready");
        } else {
            statusView.setText(R.string.record_download_debug_need_connect);
            maybeConnectFromIntent();
        }
    }

    @Override
    protected void onDestroy() {
        if (control != null) {
            control.setObserver(null);
        }
        super.onDestroy();
    }

    private void startDownload() {
        if (!control.isReady()) {
            YoToast.show(this, getString(R.string.record_download_debug_need_connect));
            appendLog("ignored: not ready");
            return;
        }
        String ssid = ssidInput.getText() == null ? "" : ssidInput.getText().toString().trim();
        if (TextUtils.isEmpty(ssid)) {
            YoToast.show(this, getString(R.string.record_download_debug_ssid_required));
            return;
        }
        String password = passwordInput.getText() == null
                ? "" : passwordInput.getText().toString();
        String dir = RecordedAudioStore.downloadDirPath(this);
        appendLog("TX startMediaDownload ssid=" + ssid + " dir=" + dir);
        control.startMediaDownload(ssid, password, dir);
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
