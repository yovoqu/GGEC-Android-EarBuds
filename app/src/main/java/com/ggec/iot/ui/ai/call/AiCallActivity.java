package com.ggec.iot.ui.ai.call;

import android.content.Context;
import android.content.Intent;
import android.view.WindowManager;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.lifecycle.ViewModelProvider;

import com.ggec.iot.R;
import com.ggec.iot.domain.ai.model.AiAudioInputSource;
import com.ggec.iot.domain.ai.model.AiVoiceModel;
import com.ggec.iot.domain.ai.port.AiAudioRoute;
import com.ggec.iot.domain.permission.AppPermissionCapability;
import com.ggec.iot.domain.permission.AppPermissionHost;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.ai.settings.AiSettingsActivity;
import com.ggec.iot.ui.common.YoUi;
import com.ggec.iot.wiring.AppContainer;
import com.yohu.youi.api.feedback.YoToast;

/**
 * 通话页宿主：只处理权限、生命周期和跨页面导航。
 *
 * <p>严格 MVVM + 零断连热交接：点击返回/关闭仅调用 {@link AiCallViewModel#detachUi()}，
 * 若外设持续感知流仍在运行则无缝交回悬浮球；点击显式挂断才调用 {@link AiCallViewModel#hangUp()}。</p>
 */
public final class AiCallActivity extends AppCompatActivity {

    private static final String EXTRA_AUTO_START_FROM_DEVICE = "extra_auto_start_from_device";

    private AiCallViewModel viewModel;
    private AppPermissionHost permissionHost;
    private AiCallScreen screen;
    private boolean finishing;
    private boolean storagePermissionAttempted;

    @NonNull
    public static Intent intent(@NonNull Context context) {
        return new Intent(context, AiCallActivity.class);
    }

    /** 由设备端或悬浮球进入通话页：自动启动或无缝接管活会话。 */
    @NonNull
    public static Intent intentFromDevice(@NonNull Context context) {
        Intent intent = intent(context);
        intent.putExtra(EXTRA_AUTO_START_FROM_DEVICE, true);
        intent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return intent;
    }

    @Override
    protected void onCreate(android.os.Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        AiTheme theme = AiTheme.immersive(this);
        YoUi.edgeToEdge(this);
        WindowInsetsControllerCompat controller = WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        if (controller != null) {
            controller.setAppearanceLightStatusBars(false);
            controller.setAppearanceLightNavigationBars(false);
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        AppContainer container = container();
        viewModel = new ViewModelProvider(this, container.ai().factory())
                .get(AiCallViewModel.class);
        permissionHost = container.openPermissionHost(this);
        screen = new AiCallScreen(theme, new ScreenListener());
        setContentView(screen.view());

        viewModel.uiState().observe(this, state -> {
            if (!finishing && state != null) {
                screen.render(state);
            }
        });
        viewModel.notices().observe(this, notice -> {
            if (notice != null) {
                int messageRes = switch (notice) {
                    case TURN_POLICY_BARGE_IN -> R.string.ai_call_turn_barge_in_hint;
                    case TURN_POLICY_TURN_BY_TURN -> R.string.ai_call_turn_by_turn_hint;
                };
                YoToast.show(this, getString(messageRes));
            }
        });

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                exitPage();
            }
        });

        // 进入 AI 通话页即自动建连或无缝接管活会话，接通后可直接按住中央 AI 形象发送即时消息
        handleStartCall();
    }

    @Override
    protected void onNewIntent(@NonNull Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent.getBooleanExtra(EXTRA_AUTO_START_FROM_DEVICE, false)) {
            finishing = false;
            handleStartCall();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode,
                                           @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        permissionHost.onRequestPermissionsResult(requestCode, permissions, grantResults);
    }

    @Override
    protected void onDestroy() {
        if (!isChangingConfigurations() && !finishing && viewModel != null) {
            viewModel.detachUi();
        }
        if (screen != null) {
            screen.destroy();
        }
        super.onDestroy();
    }

    @NonNull
    private AppContainer container() {
        AppContainer container = AppContainer.from(this);
        if (container == null) {
            throw new IllegalStateException("AppContainer is not installed");
        }
        return container;
    }

    private void handleStartCall() {
        // 启动 AI 对话前优先确保文件访问权限，避免 AV 流启动后无法读写照片。
        if (!permissionHost.isGranted(AppPermissionCapability.FILE_STORAGE)
                && !storagePermissionAttempted) {
            storagePermissionAttempted = true;
            YoToast.show(this, getString(R.string.ai_call_storage_permission_hint));
            permissionHost.request(AppPermissionCapability.FILE_STORAGE, outcome -> {
                if (finishing || isFinishing() || isDestroyed()) {
                    return;
                }
                if (!outcome.granted()) {
                    YoToast.showWarning(this, getString(R.string.ai_call_storage_permission_denied));
                }
                continueStartCallAfterStorage();
            });
            return;
        }
        continueStartCallAfterStorage();
    }

    private void continueStartCallAfterStorage() {
        if (viewModel.canUseExternalDeviceAudio()
                || viewModel.hasActiveRealtimeSession()
                || permissionHost.isGranted(AppPermissionCapability.MICROPHONE)) {
            startCall();
            return;
        }
        permissionHost.request(AppPermissionCapability.MICROPHONE, outcome -> {
            if (finishing || isFinishing() || isDestroyed()) {
                return;
            }
            if (outcome.granted()) {
                startCall();
            } else {
                viewModel.permissionDenied();
            }
        });
    }

    private void startCall() {
        if (!viewModel.isStarted()) {
            viewModel.start();
        }
    }

    private void exitPage() {
        if (finishing) {
            return;
        }
        finishing = true;
        viewModel.detachUi();
        finish();
    }

    private final class ScreenListener implements AiCallScreen.Listener {

        @Override
        public void onClose() {
            exitPage();
        }

        @Override
        public void onOpenSettings() {
            startActivity(AiSettingsActivity.intent(AiCallActivity.this));
        }

        @Override
        public void onSwitchVoiceModel(@NonNull AiVoiceModel model) {
            viewModel.switchVoiceModel(model);
        }

        @Override
        public void onStartCall() {
            storagePermissionAttempted = false;
            handleStartCall();
        }

        @Override
        public void onInterrupt() {
            viewModel.interrupt();
        }

        @Override
        public void onBeginInstantMessage() {
            viewModel.beginInstantMessage();
        }

        @Override
        public void onCommitInstantMessage() {
            viewModel.commitInstantMessage();
        }

        @Override
        public void onCancelInstantMessage() {
            viewModel.cancelInstantMessage();
        }

        @Override
        public void onAction(@NonNull AiCallUiState.Action action) {
            if (action == AiCallUiState.Action.RETRY) {
                viewModel.retry();
            } else if (action == AiCallUiState.Action.SETTINGS) {
                exitPage();
                startActivity(AiSettingsActivity.intent(AiCallActivity.this));
            }
        }

        @Override
        public void onToggleMicMute() {
            viewModel.toggleMicMute();
        }

        @Override
        public void onSelectInputSource(@NonNull AiAudioInputSource source) {
            if (source == AiAudioInputSource.PHONE_MIC
                    && !permissionHost.isGranted(AppPermissionCapability.MICROPHONE)) {
                permissionHost.request(AppPermissionCapability.MICROPHONE, outcome -> {
                    if (outcome.granted()) {
                        viewModel.setInputSource(AiAudioInputSource.PHONE_MIC);
                    }
                });
                return;
            }
            viewModel.setInputSource(source);
        }

        @Override
        public void onSelectAudioRoute(@NonNull AiAudioRoute route) {
            viewModel.setAudioRoute(route);
        }

        @Override
        public void onToggleSubtitles() {
            viewModel.toggleCaptions();
        }

        @Override
        public void onToggleTurnPolicy() {
            viewModel.toggleTurnPolicy();
        }

        @Override
        public void onHangUp() {
            viewModel.hangUp();
        }
    }
}
