package com.ggec.iot.ui.ai.agent;

import androidx.annotation.NonNull;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import com.ggec.iot.R;
import com.ggec.iot.domain.ai.model.AiCompanionPreferences;
import com.ggec.iot.domain.ai.model.AiFailure;
import com.ggec.iot.domain.ai.model.AiFailureKind;
import com.ggec.iot.domain.ai.model.AiSettings;
import com.ggec.iot.domain.ai.model.AiSettingsChanges;
import com.ggec.iot.domain.ai.model.AiSettingsPersistenceStatus;
import com.ggec.iot.domain.ai.model.AiValidationException;
import com.ggec.iot.domain.ai.port.Subscription;
import com.ggec.iot.domain.ai.usecase.LoadAiSettings;
import com.ggec.iot.domain.ai.usecase.ObserveAiSettings;
import com.ggec.iot.domain.ai.usecase.ObserveAiSettingsPersistence;
import com.ggec.iot.domain.ai.usecase.SaveAiSettings;
import com.ggec.iot.ui.ai.common.AiMessages;
import com.ggec.iot.ui.ai.settings.AiSettingsEvent;
import com.yovo.lib_common.event.OneShotLiveData;

import java.util.Objects;
import java.util.function.UnaryOperator;

/**
 * GGEC Bot Agent 独立配置页 ViewModel（严禁耦合具体模型凭据或硬件设备参数）。
 */
public final class AiAgentSettingsViewModel extends ViewModel {

    private final LoadAiSettings loadSettings;
    private final ObserveAiSettings observeSettings;
    private final ObserveAiSettingsPersistence observePersistence;
    private final SaveAiSettings saveSettings;
    private final AiAgentSettingsUiMapper mapper;

    private final MutableLiveData<AiAgentSettingsUiState> uiState =
            new MutableLiveData<>(AiAgentSettingsUiState.empty());
    private final OneShotLiveData<AiSettingsEvent> events = new OneShotLiveData<>();

    private volatile AiSettings latest = AiSettings.EMPTY;
    private volatile AiSettingsPersistenceStatus persistence = AiSettingsPersistenceStatus.SAVED;
    private boolean started;
    private boolean loaded;
    private Subscription subscription;
    private Subscription persistenceSubscription;

    public AiAgentSettingsViewModel(
            @NonNull LoadAiSettings loadSettings,
            @NonNull ObserveAiSettings observeSettings,
            @NonNull ObserveAiSettingsPersistence observePersistence,
            @NonNull SaveAiSettings saveSettings,
            @NonNull AiAgentSettingsUiMapper mapper) {
        this.loadSettings = Objects.requireNonNull(loadSettings, "loadSettings");
        this.observeSettings = Objects.requireNonNull(observeSettings, "observeSettings");
        this.observePersistence = Objects.requireNonNull(observePersistence, "observePersistence");
        this.saveSettings = Objects.requireNonNull(saveSettings, "saveSettings");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    @NonNull
    public LiveData<AiAgentSettingsUiState> uiState() {
        return uiState;
    }

    @NonNull
    public LiveData<AiSettingsEvent> events() {
        return events;
    }

    public void start() {
        if (started) {
            return;
        }
        started = true;
        subscription = observeSettings.execute(this::onSettings);
        persistenceSubscription = observePersistence.execute(status -> {
            if (status == AiSettingsPersistenceStatus.FAILED
                    || status == AiSettingsPersistenceStatus.SAVED) {
                persistence = status;
                publish();
            }
        });
        loadSettings.executeAsync().whenComplete((settings, failure) -> {
            if (failure != null) {
                loaded = false;
                AiAgentSettingsUiState current = uiState.getValue();
                uiState.postValue(current == null
                        ? AiAgentSettingsUiState.empty().failedLoading()
                        : current.failedLoading());
                events.postValue(AiSettingsEvent.toast(AiMessages.failure(AiFailureKind.STORAGE)));
                return;
            }
            onSettings(settings);
            publish();
        });
    }

    public void selectSensitivity(@NonNull AiCompanionPreferences.Sensitivity sensitivity) {
        Objects.requireNonNull(sensitivity, "sensitivity");
        apply(settings -> AiSettingsChanges.companionPreferences(
                settings.companionPreferences().withSensitivity(sensitivity)).apply(settings));
    }

    public void setQuietHoursEnabled(boolean enabled) {
        apply(settings -> AiSettingsChanges.companionPreferences(
                settings.companionPreferences().withQuietHoursEnabled(enabled)).apply(settings));
    }

    public void setHelpDomainEnabled(@NonNull AiCompanionPreferences.HelpDomain domain, boolean enabled) {
        Objects.requireNonNull(domain, "domain");
        apply(settings -> AiSettingsChanges.companionPreferences(
                settings.companionPreferences().withHelpDomainEnabled(domain, enabled)).apply(settings));
    }

    public void setDeliveryChannelEnabled(
            @NonNull AiCompanionPreferences.DeliveryChannel channel,
            boolean enabled) {
        Objects.requireNonNull(channel, "channel");
        apply(settings -> AiSettingsChanges.companionPreferences(
                settings.companionPreferences().withDeliveryChannelEnabled(channel, enabled)).apply(settings));
    }

    private void apply(@NonNull UnaryOperator<AiSettings> change) {
        if (!loaded) {
            return;
        }
        try {
            saveSettings.execute(change);
        } catch (AiValidationException invalid) {
            events.postValue(AiSettingsEvent.toast(AiMessages.validation(invalid.error())));
        } catch (AiFailure failure) {
            events.postValue(AiSettingsEvent.toast(AiMessages.failure(failure.kind())));
        } catch (IllegalArgumentException invalid) {
            events.postValue(AiSettingsEvent.toast(R.string.ai_settings_value_invalid));
        }
    }

    private void onSettings(@NonNull AiSettings settings) {
        latest = settings;
        loaded = true;
        publish();
    }

    private void publish() {
        AiAgentSettingsUiState mapped = mapper.map(latest, loaded).withPersistence(persistence);
        if (!Objects.equals(uiState.getValue(), mapped)) {
            uiState.postValue(mapped);
        }
    }

    @Override
    protected void onCleared() {
        if (subscription != null) {
            subscription.cancel();
        }
        if (persistenceSubscription != null) {
            persistenceSubscription.cancel();
        }
    }
}
