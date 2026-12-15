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
import com.ggec.iot.domain.record.model.RecordConnectionState;
import com.ggec.iot.domain.record.port.RecordControlPort;
import com.ggec.iot.domain.record.port.RecordObserver;
import com.ggec.iot.record.wiring.RecordGraph;
import com.ggec.iot.wiring.AppContainer;
import com.yohu.youi.api.feedback.YoToast;

/**
 * MTU 调试页（与 WiFi 配网 / OTA 同级的设备首页「更多」页面卡）：
 * BLE 连接成功后手动请求 ATT Exchange MTU（23~512），用于调试。
 */
public final class MtuDebugActivity extends AppCompatActivity {

    @Nullable
    private RecordGraph graph;
    private RecordControlPort control;

    private TextView linkStatusView;
    private TextView resultView;
    private EditText mtuInput;

    @NonNull
    public static Intent intent(@NonNull Context context) {
        return new Intent(context, MtuDebugActivity.class);
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_mtu_debug);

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

        linkStatusView = findViewById(R.id.mtu_link_status);
        resultView = findViewById(R.id.mtu_result);
        mtuInput = findViewById(R.id.mtu_input);
        mtuInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        mtuInput.setText("512");

        control.setObserver(new RecordObserver() {
            @Override
            public void onConnectionStateChanged(RecordConnectionState state) {
                linkStatusView.setText(labelFor(state));
            }

            @Override
            public void onConnectionFailed(String message) {
                linkStatusView.setText(getString(R.string.record_status_failed, message));
            }
        });
        linkStatusView.setText(control.isReady()
                ? getString(R.string.record_state_ready)
                : getString(R.string.record_wifi_provision_need_connect));

        findViewById(R.id.mtu_apply).setOnClickListener(v -> applyMtu());
    }

    private void applyMtu() {
        if (!control.isReady()) {
            YoToast.show(this, getString(R.string.record_wifi_provision_need_connect));
            return;
        }
        String raw = mtuInput.getText() == null ? "" : mtuInput.getText().toString().trim();
        if (TextUtils.isEmpty(raw)) {
            YoToast.show(this, getString(R.string.record_mtu_invalid));
            return;
        }
        int mtu;
        try {
            mtu = Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            YoToast.show(this, getString(R.string.record_mtu_invalid));
            return;
        }
        if (mtu < 23 || mtu > 512) {
            YoToast.show(this, getString(R.string.record_mtu_invalid));
            return;
        }
        control.requestMtu(mtu);
        resultView.setText(getString(R.string.record_mtu_sent, mtu));
        YoToast.show(this, getString(R.string.record_mtu_sent, mtu));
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
