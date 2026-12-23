package com.ggec.iot.ui.ai.call;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.view.WindowManager;
import com.yohu.youi.api.feedback.YoToast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.lifecycle.ViewModelProvider;

import com.ggec.iot.domain.ai.model.AiAudioInputSource;
import com.ggec.iot.domain.ai.model.AiAudioTransportMode;
import com.ggec.iot.domain.ai.port.AiAudioRoute;
import com.ggec.iot.platform.ai.DeviceAiSessionCoordinator;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.ai.settings.AiSettingsActivity;
import com.ggec.iot.ui.common.YoUi;
import com.ggec.iot.wiring.AppContainer;

/**
 * 通话页宿主：只处理权限、生命周期和跨页面导航。
 *
 * <p>遵循严格 MVVM 架构：Activity 不持有业务逻辑与控制状态，也不决定「该不该渲染」——
 * 权限被拒是 {@link AiCallUiState.Phase#PERMISSION_DENIED} 这一帧状态，页面照常按状态渲染；
 * 所有状态由 {@link AiCallViewModel} 持有并通过 LiveData 发布，视图事件直接单向委托给 ViewModel。</p>
 */
public final class AiCallActivity extends AppCompatActivity {

    private static final String EXTRA_AUTO_START_FROM_DEVICE = "extra_auto_start_from_device";

    private AiCallViewModel viewModel;
    private AiCallScreen screen;
    private boolean finishing;
    private boolean deviceEndedSession;
    private boolean boundToDeviceSession;
    private boolean pendingSwitchToPhoneMic;
    private final DeviceAiSessionCoordinator.CallTerminationListener terminationListener = () -> {
        deviceEndedSession = true;
        exitPage();
    };

    private final ActivityResultLauncher<String> microphone = registerForActivityResult(
            new ActivityResultContracts.RequestPermission(), granted -> {
                if (pendingSwitchToPhoneMic) {
                    pendingSwitchToPhoneMic = false;
                    if (granted) {
                        viewModel.setInputSource(AiAudioInputSource.PHONE_MIC);
                    }
                    return;
                }
                if (granted) {
                    startCall();
                } else {
                    viewModel.permissionDenied();
                }
            });

    @NonNull
    public static Intent intent(@NonNull Context context) {
        return new Intent(context, AiCallActivity.class);
    }

    /** 由设备端（如 AI 吊坠长按唤醒）触发进入通话页：自动启动通话。 */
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

        viewModel = new ViewModelProvider(this, container().ai().factory())
                .get(AiCallViewModel.class);
        screen = new AiCallScreen(theme, new ScreenListener());
        setContentView(screen.view());

        viewModel.uiState().observe(this, state -> {
            if (!finishing) {
                screen.render(state);
            }
            if (state != null && state.ended() && boundToDeviceSession) {
                DeviceAiSessionCoordinator activeCoordinator = container().ai().deviceAiCoordinator();
                if (activeCoordinator != null) {
                    activeCoordinator.onCallEnded(!deviceEndedSession);
                }
                boundToDeviceSession = false;
            }
        });
        viewModel.toasts().observe(this, messageRes -> {
            if (messageRes != null) {
                YoToast.show(this, getString(messageRes));
            }
        });

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                exitPage();
            }
        });

        DeviceAiSessionCoordinator coordinator = container().ai().deviceAiCoordinator();
        if (coordinator != null) {
            coordinator.registerTerminationListener(terminationListener);
        }
        if (getIntent() != null && getIntent().getBooleanExtra(EXTRA_AUTO_START_FROM_DEVICE, false)) {
            handleStartCall();
        }
    }

    @Override
    protected void onNewIntent(@NonNull Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent.getBooleanExtra(EXTRA_AUTO_START_FROM_DEVICE, false)) {
            deviceEndedSession = false;
            finishing = false;
            handleStartCall();
        }
    }

    @Override
    protected void onDestroy() {
        DeviceAiSessionCoordinator coordinator = container().ai().deviceAiCoordinator();
        if (coordinator != null) {
            coordinator.unregisterTerminationListener(terminationListener);
            if (!isChangingConfigurations() && boundToDeviceSession) {
                coordinator.onCallEnded(!deviceEndedSession);
            }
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
        DeviceAiSessionCoordinator coordinator = container().ai().deviceAiCoordinator();
        boolean privateStream = coordinator != null
                && coordinator.currentAudioTransportMode() == AiAudioTransportMode.DEVICE_PRIVATE_STREAM;
        if (privateStream || hasMicrophone()) {
            startCall();
            return;
        }
        microphone.launch(Manifest.permission.RECORD_AUDIO);
    }

    private void startCall() {
        if (!viewModel.isStarted()) {
            DeviceAiSessionCoordinator coordinator = container().ai().deviceAiCoordinator();
            if (coordinator != null) {
                boundToDeviceSession = coordinator.onCallStarted();
            }
            viewModel.start();
        }
    }

    private void exitPage() {
        if (finishing) {
            return;
        }
        finishing = true;
        viewModel.hangUp();
        DeviceAiSessionCoordinator coordinator = container().ai().deviceAiCoordinator();
        if (coordinator != null && boundToDeviceSession) {
            coordinator.onCallEnded(!deviceEndedSession);
            boundToDeviceSession = false;
        }
        finish();
    }

    private boolean hasMicrophone() {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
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
        public void onStartCall() {
            handleStartCall();
        }

        @Override
        public void onInterrupt() {
            viewModel.interrupt();
        }

        @Override
        public void onAction(@NonNull AiCallUiState.Action action) {
            if (action == AiCallUiState.Action.RETRY) {
                handleStartCall();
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
            if (source == AiAudioInputSource.PHONE_MIC && !hasMicrophone()) {
                pendingSwitchToPhoneMic = true;
                microphone.launch(Manifest.permission.RECORD_AUDIO);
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
        public void onToggleDuplex() {
            viewModel.toggleDuplex();
        }

        @Override
        public void onHangUp() {
            viewModel.hangUp();
            DeviceAiSessionCoordinator coordinator = container().ai().deviceAiCoordinator();
            if (coordinator != null && boundToDeviceSession) {
                coordinator.onCallEnded(!deviceEndedSession);
                boundToDeviceSession = false;
            }
        }
    }
}
