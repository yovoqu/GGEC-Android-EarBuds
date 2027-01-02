package com.ggec.iot.ui.ai.agent;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.lifecycle.ViewModelProvider;

import com.ggec.iot.domain.ai.model.AiCompanionPreferences;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.ai.settings.AiSettingsEvent;
import com.ggec.iot.ui.common.YoComponents;
import com.ggec.iot.ui.common.YoUi;
import com.ggec.iot.wiring.AppContainer;
import com.yohu.youi.api.feedback.YoToast;

/**
 * GGEC Bot Agent 独立配置页宿主。
 */
public final class AiAgentSettingsActivity extends AppCompatActivity {

    private AiAgentSettingsViewModel viewModel;
    private YoComponents components;
    private AiAgentSettingsScreen screen;

    @NonNull
    public static Intent intent(@NonNull Context context) {
        return new Intent(context, AiAgentSettingsActivity.class);
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        YoUi.edgeToEdge(this);

        viewModel = new ViewModelProvider(this, container().ai().factory())
                .get(AiAgentSettingsViewModel.class);
        components = new YoComponents();
        screen = new AiAgentSettingsScreen(this, AiTheme.of(this), components, new ScreenListener());
        setContentView(screen.view());

        viewModel.uiState().observe(this, state -> {
            if (state == null) {
                return;
            }
            screen.render(state);
            screen.showSaveStatus(state.persistence());
        });
        viewModel.events().observe(this, this::showEvent);
        viewModel.start();
    }

    @NonNull
    private AppContainer container() {
        AppContainer container = AppContainer.from(this);
        if (container == null) {
            throw new IllegalStateException("AppContainer is not installed");
        }
        return container;
    }

    private void showEvent(@NonNull AiSettingsEvent event) {
        if (screen.rendered()) {
            YoToast.show(this, getString(event.message()));
        }
    }

    @Override
    protected void onDestroy() {
        components.close();
        super.onDestroy();
    }

    private final class ScreenListener implements AiAgentSettingsScreen.Listener {

        @Override
        public void onClose() {
            finish();
        }

        @Override
        public void onSelectSensitivity(@NonNull AiCompanionPreferences.Sensitivity sensitivity) {
            viewModel.selectSensitivity(sensitivity);
        }

        @Override
        public void onToggleQuietHours(boolean enabled) {
            viewModel.setQuietHoursEnabled(enabled);
        }

        @Override
        public void onToggleHelpDomain(
                @NonNull AiCompanionPreferences.HelpDomain domain,
                boolean enabled) {
            viewModel.setHelpDomainEnabled(domain, enabled);
        }

        @Override
        public void onToggleDeliveryChannel(
                @NonNull AiCompanionPreferences.DeliveryChannel channel,
                boolean enabled) {
            viewModel.setDeliveryChannelEnabled(channel, enabled);
        }
    }
}
