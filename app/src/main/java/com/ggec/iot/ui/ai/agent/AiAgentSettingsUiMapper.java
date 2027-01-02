package com.ggec.iot.ui.ai.agent;

import androidx.annotation.NonNull;

import com.ggec.iot.R;
import com.ggec.iot.domain.ai.model.AiCompanionPreferences;
import com.ggec.iot.domain.ai.model.AiSettings;
import com.ggec.iot.domain.ai.model.AiSettingsPersistenceStatus;

import java.util.List;

/**
 * 领域设置 → GGEC Bot Agent 配置页界面状态纯函数映射器。
 */
public final class AiAgentSettingsUiMapper {

    @NonNull
    public AiAgentSettingsUiState map(@NonNull AiSettings settings) {
        return map(settings, true);
    }

    @NonNull
    public AiAgentSettingsUiState map(@NonNull AiSettings settings, boolean loaded) {
        return new AiAgentSettingsUiState(
                loaded,
                false,
                companion(settings.companionPreferences()),
                AiSettingsPersistenceStatus.SAVED);
    }

    @NonNull
    static AiAgentSettingsUiState.Companion companion(@NonNull AiCompanionPreferences prefs) {
        List<AiAgentSettingsUiState.SensitivityOption> sensitivityOptions = List.of(
                new AiAgentSettingsUiState.SensitivityOption(
                        AiCompanionPreferences.Sensitivity.OFF,
                        R.string.ai_settings_companion_sensitivity_off,
                        prefs.sensitivity() == AiCompanionPreferences.Sensitivity.OFF),
                new AiAgentSettingsUiState.SensitivityOption(
                        AiCompanionPreferences.Sensitivity.RESERVED,
                        R.string.ai_settings_companion_sensitivity_reserved,
                        prefs.sensitivity() == AiCompanionPreferences.Sensitivity.RESERVED),
                new AiAgentSettingsUiState.SensitivityOption(
                        AiCompanionPreferences.Sensitivity.BALANCED,
                        R.string.ai_settings_companion_sensitivity_balanced,
                        prefs.sensitivity() == AiCompanionPreferences.Sensitivity.BALANCED),
                new AiAgentSettingsUiState.SensitivityOption(
                        AiCompanionPreferences.Sensitivity.PROACTIVE,
                        R.string.ai_settings_companion_sensitivity_proactive,
                        prefs.sensitivity() == AiCompanionPreferences.Sensitivity.PROACTIVE));

        List<AiAgentSettingsUiState.DomainToggle> helpDomains = List.of(
                new AiAgentSettingsUiState.DomainToggle(
                        AiCompanionPreferences.HelpDomain.SAFETY_ERROR,
                        R.string.ai_settings_companion_domain_safety,
                        prefs.enabledHelpDomains().contains(AiCompanionPreferences.HelpDomain.SAFETY_ERROR)),
                new AiAgentSettingsUiState.DomainToggle(
                        AiCompanionPreferences.HelpDomain.ENVIRONMENT_OBJECT,
                        R.string.ai_settings_companion_domain_environment,
                        prefs.enabledHelpDomains().contains(AiCompanionPreferences.HelpDomain.ENVIRONMENT_OBJECT)),
                new AiAgentSettingsUiState.DomainToggle(
                        AiCompanionPreferences.HelpDomain.LIFE_EFFICIENCY,
                        R.string.ai_settings_companion_domain_life,
                        prefs.enabledHelpDomains().contains(AiCompanionPreferences.HelpDomain.LIFE_EFFICIENCY)),
                new AiAgentSettingsUiState.DomainToggle(
                        AiCompanionPreferences.HelpDomain.EMOTIONAL_COMPANION,
                        R.string.ai_settings_companion_domain_emotional,
                        prefs.enabledHelpDomains().contains(AiCompanionPreferences.HelpDomain.EMOTIONAL_COMPANION)));

        List<AiAgentSettingsUiState.ChannelToggle> deliveryChannels = List.of(
                new AiAgentSettingsUiState.ChannelToggle(
                        AiCompanionPreferences.DeliveryChannel.VOICE_WHISPER,
                        R.string.ai_settings_companion_channel_voice,
                        prefs.enabledDeliveryChannels().contains(AiCompanionPreferences.DeliveryChannel.VOICE_WHISPER)),
                new AiAgentSettingsUiState.ChannelToggle(
                        AiCompanionPreferences.DeliveryChannel.CHAT_TIMELINE_CARD,
                        R.string.ai_settings_companion_channel_timeline,
                        prefs.enabledDeliveryChannels().contains(AiCompanionPreferences.DeliveryChannel.CHAT_TIMELINE_CARD)),
                new AiAgentSettingsUiState.ChannelToggle(
                        AiCompanionPreferences.DeliveryChannel.ORB_MICRO_BUBBLE,
                        R.string.ai_settings_companion_channel_orb,
                        prefs.enabledDeliveryChannels().contains(AiCompanionPreferences.DeliveryChannel.ORB_MICRO_BUBBLE)),
                new AiAgentSettingsUiState.ChannelToggle(
                        AiCompanionPreferences.DeliveryChannel.SYSTEM_NOTIFICATION,
                        R.string.ai_settings_companion_channel_notification,
                        prefs.enabledDeliveryChannels().contains(AiCompanionPreferences.DeliveryChannel.SYSTEM_NOTIFICATION)));

        return new AiAgentSettingsUiState.Companion(
                prefs.sensitivity(),
                sensitivityOptions,
                prefs.quietHoursEnabled(),
                prefs.quietStartHour(),
                prefs.quietEndHour(),
                helpDomains,
                deliveryChannels);
    }
}
