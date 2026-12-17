package com.ggec.iot.ui.ai.call;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import com.ggec.iot.R;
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

/**
 * 语音对话模型选择页 ViewModel：展示 ChatGPT / Qwen 两项预设，点击后保存所选服务商并通知宿主进入通话页。
 */
public final class AiVoiceModelSelectViewModel extends ViewModel {

    private final LoadAiSettings loadSettings;
    private final ObserveAiSettings observeSettings;
    private final SaveAiSettings saveSettings;

    private final MutableLiveData<AiVoiceModelSelectUiState> uiState =
            new MutableLiveData<>(AiVoiceModelSelectUiState.empty());
    private final OneShotLiveData<Boolean> openCall = new OneShotLiveData<>();
    private final OneShotLiveData<Integer> toasts = new OneShotLiveData<>();

    private boolean started;
    private Subscription subscription;

    public AiVoiceModelSelectViewModel(@NonNull LoadAiSettings loadSettings,
                                       @NonNull ObserveAiSettings observeSettings,
                                       @NonNull SaveAiSettings saveSettings) {
        this.loadSettings = Objects.requireNonNull(loadSettings, "loadSettings");
        this.observeSettings = Objects.requireNonNull(observeSettings, "observeSettings");
        this.saveSettings = Objects.requireNonNull(saveSettings, "saveSettings");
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
        subscription = observeSettings.execute(this::publish);
        loadSettings.executeAsync().whenComplete((settings, failure) -> {
            if (failure != null) {
                toasts.postValue(AiMessages.failure(AiFailureKind.STORAGE));
                publish(AiSettings.EMPTY);
                return;
            }
            publish(settings);
        });
    }

    public void selectModel(@NonNull String modelId) {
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

    private void publish(@NonNull AiSettings settings) {
        AiVoiceConfig voice = settings.voice();
        List<AiVoiceModelSelectUiState.Option> options = new ArrayList<>(AiVoiceModel.values().length);
        for (AiVoiceModel model : AiVoiceModel.values()) {
            AiVoiceConfig scoped = voice.withModel(model);
            options.add(new AiVoiceModelSelectUiState.Option(
                    model.id(),
                    model.displayName(),
                    scoped.resolvedRealtimeModel(),
                    voice.configuredProviders().contains(model),
                    voice.model() == model,
                    iconFor(model)));
        }
        AiVoiceModelSelectUiState next = new AiVoiceModelSelectUiState(true, options);
        if (!Objects.equals(uiState.getValue(), next)) {
            uiState.postValue(next);
        }
    }

    @DrawableRes
    private static int iconFor(@NonNull AiVoiceModel model) {
        return switch (model) {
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
    }
}
