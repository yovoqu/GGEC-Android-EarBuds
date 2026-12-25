package com.ggec.iot.ui.ai.call;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import com.ggec.iot.R;
import com.ggec.iot.domain.ai.agent.AgentControlPort;
import com.ggec.iot.domain.ai.agent.AgentModelOption;
import com.ggec.iot.domain.ai.model.AiFailure;
import com.ggec.iot.domain.ai.model.AiFailureKind;
import com.ggec.iot.domain.ai.model.AiSettings;
import com.ggec.iot.domain.ai.model.AiSettingsChanges;
import com.ggec.iot.domain.ai.model.AiVoiceConfig;
import com.ggec.iot.domain.ai.model.AiVoiceModel;
import com.ggec.iot.domain.ai.port.Subscription;
import com.ggec.iot.domain.ai.usecase.LoadAiSettings;
import com.ggec.iot.domain.ai.usecase.ObserveAiSettings;
import com.ggec.iot.domain.ai.usecase.SaveAiSettings;
import com.ggec.iot.ui.ai.common.AiMessages;
import com.yovo.lib_common.event.OneShotLiveData;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * 语音对话模型选择页 ViewModel：仅依赖窄端口 {@link AgentControlPort}，动态查询兼容模型与同步全局 AI 开关。
 */
public final class AiVoiceModelSelectViewModel extends ViewModel {

    private final LoadAiSettings loadSettings;
    private final ObserveAiSettings observeSettings;
    private final SaveAiSettings saveSettings;
    private final AgentControlPort controlPort;

    private final MutableLiveData<AiVoiceModelSelectUiState> uiState =
            new MutableLiveData<>(AiVoiceModelSelectUiState.empty());
    private final OneShotLiveData<Boolean> openCall = new OneShotLiveData<>();
    private final OneShotLiveData<Integer> toasts = new OneShotLiveData<>();

    private boolean started;
    private volatile boolean settingsLoaded;
    private Subscription subscription;
    private Subscription aiEnableSubscription;
    private volatile AiSettings latestSettings = AiSettings.EMPTY;
    private volatile boolean latestAiEnabled;

    public AiVoiceModelSelectViewModel(@NonNull LoadAiSettings loadSettings,
                                       @NonNull ObserveAiSettings observeSettings,
                                       @NonNull SaveAiSettings saveSettings,
                                       @NonNull AgentControlPort controlPort) {
        this.loadSettings = Objects.requireNonNull(loadSettings, "loadSettings");
        this.observeSettings = Objects.requireNonNull(observeSettings, "observeSettings");
        this.saveSettings = Objects.requireNonNull(saveSettings, "saveSettings");
        this.controlPort = Objects.requireNonNull(controlPort, "controlPort");
        this.latestAiEnabled = this.controlPort.isGlobalEnabled();
    }

    @NonNull
    public LiveData<AiVoiceModelSelectUiState> uiState() {
        return uiState;
    }

    @NonNull
    public LiveData<Boolean> openCall() {
        return openCall;
    }

    @NonNull
    public LiveData<Integer> toasts() {
        return toasts;
    }

    public void start() {
        if (started) {
            return;
        }
        started = true;
        latestAiEnabled = controlPort.isGlobalEnabled();
        aiEnableSubscription = controlPort.observeGlobalEnable(enabled -> {
            latestAiEnabled = Boolean.TRUE.equals(enabled);
            if (settingsLoaded) {
                publish(latestSettings, latestAiEnabled, false);
            }
        });
        controlPort.refreshGlobalEnable();
        subscription = observeSettings.execute(settings -> {
            latestSettings = settings;
            settingsLoaded = true;
            publish(settings, latestAiEnabled, false);
        });
        CompletableFuture<AiSettings> initial = loadSettings.executeAsync();
        if (initial.isDone() && !initial.isCompletedExceptionally()) {
            AiSettings cached = initial.getNow(null);
            if (cached != null) {
                latestSettings = cached;
                settingsLoaded = true;
                publish(cached, latestAiEnabled, true);
                return;
            }
        }
        initial.whenComplete((settings, failure) -> {
            if (failure != null) {
                toasts.postValue(AiMessages.failure(AiFailureKind.STORAGE));
                latestSettings = AiSettings.EMPTY;
                settingsLoaded = true;
                publish(AiSettings.EMPTY, latestAiEnabled, false);
                return;
            }
            latestSettings = settings;
            settingsLoaded = true;
            publish(settings, latestAiEnabled, false);
        });
    }

    public void setAiEnabled(boolean enabled) {
        latestAiEnabled = enabled;
        controlPort.setGlobalEnabled(enabled);
        if (settingsLoaded) {
            publish(latestSettings, latestAiEnabled, true);
        }
    }

    public void setShowUserBubbleWithReply(boolean enabled) {
        if (!settingsLoaded) {
            return;
        }
        try {
            saveSettings.execute(AiSettingsChanges.showUserBubbleWithReply(enabled));
        } catch (AiFailure failure) {
            toasts.postValue(AiMessages.failure(failure.kind()));
        }
    }

    public void selectModel(@NonNull String modelId) {
        if (!latestAiEnabled) {
            return;
        }
        AiVoiceModel model = AiVoiceModel.fromId(modelId).orElse(null);
        if (model == null) {
            toasts.postValue(R.string.ai_settings_value_invalid);
            return;
        }
        try {
            saveSettings.execute(AiSettingsChanges.voiceModel(model));
        } catch (AiFailure failure) {
            toasts.postValue(AiMessages.failure(failure.kind()));
            return;
        }
        openCall.setValue(Boolean.TRUE);
    }

    private void publish(@NonNull AiSettings settings, boolean aiEnabled, boolean sync) {
        List<AgentModelOption> routed = controlPort.compatibleVoiceModels();
        List<AiVoiceModelSelectUiState.Option> options;
        if (!routed.isEmpty()) {
            options = new ArrayList<>(routed.size());
            for (AgentModelOption candidate : routed) {
                options.add(new AiVoiceModelSelectUiState.Option(
                        candidate.providerId(),
                        candidate.displayName(),
                        candidate.subtitle() != null ? candidate.subtitle() : candidate.modelId(),
                        candidate.configured(),
                        candidate.selected(),
                        iconFor(candidate.providerId())));
            }
        } else {
            AiVoiceConfig voice = settings.voice();
            options = new ArrayList<>(AiVoiceModel.values().length);
            for (AiVoiceModel model : AiVoiceModel.values()) {
                AiVoiceConfig scoped = voice.withModel(model);
                options.add(new AiVoiceModelSelectUiState.Option(
                        model.id(),
                        model.displayName(),
                        scoped.resolvedRealtimeModel(),
                        voice.configuredProviders().contains(model),
                        voice.model() == model,
                        iconFor(model.id())));
            }
        }
        boolean showUserBubble = settings.preferences().showUserBubbleWithReply();
        AiVoiceModelSelectUiState next = new AiVoiceModelSelectUiState(
                true, aiEnabled, showUserBubble, options);
        if (!Objects.equals(uiState.getValue(), next)) {
            if (sync) {
                uiState.setValue(next);
            } else {
                uiState.postValue(next);
            }
        }
    }

    @DrawableRes
    private static int iconFor(@NonNull String providerId) {
        AiVoiceModel preset = AiVoiceModel.fromId(providerId).orElse(AiVoiceModel.CHATGPT);
        return switch (preset) {
            case CHATGPT -> R.drawable.ic_ai_provider_chatgpt;
            case QWEN -> R.drawable.ic_ai_provider_qwen;
        };
    }

    @Override
    protected void onCleared() {
        if (subscription != null) {
            subscription.cancel();
            subscription = null;
        }
        if (aiEnableSubscription != null) {
            aiEnableSubscription.cancel();
            aiEnableSubscription = null;
        }
    }
}
