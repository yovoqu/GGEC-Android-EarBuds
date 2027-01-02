package com.ggec.iot.ui.ai.agent;

import androidx.annotation.NonNull;
import androidx.annotation.StringRes;

import com.ggec.iot.domain.ai.model.AiCompanionPreferences;
import com.ggec.iot.domain.ai.model.AiSettingsPersistenceStatus;

import java.util.List;
import java.util.Objects;

/**
 * GGEC Bot Agent 独立配置页界面状态（完全设备无关、模型无关）。
 */
public record AiAgentSettingsUiState(
        boolean loaded,
        boolean loadFailed,
        @NonNull Companion companion,
        @NonNull AiSettingsPersistenceStatus persistence) {

    public AiAgentSettingsUiState {
        Objects.requireNonNull(companion, "companion");
        Objects.requireNonNull(persistence, "persistence");
    }

    /** 主动陪伴行为偏好（4 档灵敏度、免打扰时段、4 大帮助领域、4 种触达渠道）。 */
    public record Companion(
            @NonNull AiCompanionPreferences.Sensitivity sensitivity,
            @NonNull List<SensitivityOption> sensitivityOptions,
            boolean quietHoursEnabled,
            int quietStartHour,
            int quietEndHour,
            @NonNull List<DomainToggle> helpDomains,
            @NonNull List<ChannelToggle> deliveryChannels) {

        public static final Companion DEFAULT = new Companion(
                AiCompanionPreferences.Sensitivity.BALANCED,
                List.of(),
                true,
                AiCompanionPreferences.DEFAULT_QUIET_START_HOUR,
                AiCompanionPreferences.DEFAULT_QUIET_END_HOUR,
                List.of(),
                List.of());

        public Companion {
            Objects.requireNonNull(sensitivity, "sensitivity");
            sensitivityOptions = List.copyOf(Objects.requireNonNull(sensitivityOptions, "sensitivityOptions"));
            helpDomains = List.copyOf(Objects.requireNonNull(helpDomains, "helpDomains"));
            deliveryChannels = List.copyOf(Objects.requireNonNull(deliveryChannels, "deliveryChannels"));
        }

        public boolean controlsEnabled() {
            return sensitivity != AiCompanionPreferences.Sensitivity.OFF;
        }
    }

    public record SensitivityOption(
            @NonNull AiCompanionPreferences.Sensitivity value,
            @StringRes int labelRes,
            boolean selected) {
    }

    public record DomainToggle(
            @NonNull AiCompanionPreferences.HelpDomain domain,
            @StringRes int labelRes,
            boolean enabled) {
    }

    public record ChannelToggle(
            @NonNull AiCompanionPreferences.DeliveryChannel channel,
            @StringRes int labelRes,
            boolean enabled) {
    }

    @NonNull
    public static AiAgentSettingsUiState empty() {
        return new AiAgentSettingsUiState(false, false, Companion.DEFAULT, AiSettingsPersistenceStatus.SAVED);
    }

    @NonNull
    public AiAgentSettingsUiState failedLoading() {
        return new AiAgentSettingsUiState(false, true, companion, persistence);
    }

    @NonNull
    public AiAgentSettingsUiState withPersistence(@NonNull AiSettingsPersistenceStatus next) {
        if (next == persistence) {
            return this;
        }
        return new AiAgentSettingsUiState(loaded, loadFailed, companion, next);
    }
}
