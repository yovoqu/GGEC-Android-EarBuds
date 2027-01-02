package com.ggec.iot.ui.ai.call;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.lifecycle.ViewModelProvider;

import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.ai.agent.AiAgentSettingsActivity;
import com.ggec.iot.ui.ai.settings.AiSettingsActivity;
import com.ggec.iot.ui.common.YoComponents;
import com.ggec.iot.ui.common.YoUi;
import com.ggec.iot.wiring.AppContainer;
import com.yohu.youi.api.feedback.YoToast;

/**
 * AI 对话模型选择页宿主：展示 ChatGPT / Qwen 两行入口，选中后进入实时语音通话页。
 */
public final class AiVoiceModelSelectActivity extends AppCompatActivity {

    private AiVoiceModelSelectViewModel viewModel;
    private YoComponents components;
    private AiVoiceModelSelectScreen screen;

    @NonNull
    public static Intent intent(@NonNull Context context) {
        return new Intent(context, AiVoiceModelSelectActivity.class);
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        YoUi.edgeToEdge(this);

        viewModel = new ViewModelProvider(this, container().ai().factory())
                .get(AiVoiceModelSelectViewModel.class);
        components = new YoComponents();
        screen = new AiVoiceModelSelectScreen(this, AiTheme.of(this), components,
                new AiVoiceModelSelectScreen.Listener() {
                    @Override
                    public void onBack() {
                        finish();
                    }

                    @Override
                    public void onOpenAgentSettings() {
                        startActivity(AiAgentSettingsActivity.intent(AiVoiceModelSelectActivity.this));
                    }

                    @Override
                    public void onOpenSettings() {
                        startActivity(AiSettingsActivity.intent(AiVoiceModelSelectActivity.this));
                    }

                    @Override
                    public void onToggleAi(boolean enabled) {
                        viewModel.setAiEnabled(enabled);
                    }

                    @Override
                    public void onToggleShowUserBubble(boolean enabled) {
                        viewModel.setShowUserBubbleWithReply(enabled);
                    }

                    @Override
                    public void onSelectVoiceModel(@NonNull String modelId) {
                        viewModel.selectVoiceModel(modelId);
                    }

                    @Override
                    public void onSelectMessageTiming(@NonNull String timingId) {
                        viewModel.selectMessageTiming(timingId);
                    }

                    @Override
                    public void onSelectTurnPolicy(@NonNull String turnPolicyId) {
                        viewModel.selectTurnPolicy(turnPolicyId);
                    }

                    @Override
                    public void onSelectProcessDisplayMode(@NonNull String modeId) {
                        viewModel.selectProcessDisplayMode(modeId);
                    }

                    @Override
                    public void onEnterAiChat() {
                        viewModel.enterAiChat();
                    }
                });
        setContentView(screen.view());

        viewModel.uiState().observe(this, state -> {
            if (state != null) {
                screen.render(state);
            }
        });
        viewModel.openCall().observe(this, open -> {
            if (Boolean.TRUE.equals(open)) {
                startActivity(AiCallActivity.intent(this));
            }
        });
        viewModel.toasts().observe(this, messageRes -> {
            if (messageRes != null) {
                YoToast.show(this, getString(messageRes));
            }
        });
        viewModel.start();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (viewModel != null) {
            viewModel.refreshDeviceCapabilities();
        }
    }

    @Override
    protected void onDestroy() {
        components.close();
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
}
