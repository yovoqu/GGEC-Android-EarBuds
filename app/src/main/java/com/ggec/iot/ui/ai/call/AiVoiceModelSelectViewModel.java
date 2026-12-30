package com.ggec.iot.ui.ai.call;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import com.ggec.iot.R;
import com.ggec.iot.domain.ai.agent.AgentControlPort;
import com.ggec.iot.domain.ai.agent.AgentRealtimePort;
import com.ggec.iot.domain.ai.model.AiFailure;
import com.ggec.iot.domain.ai.model.AiFailureKind;
import com.ggec.iot.domain.ai.model.AiMessageTiming;
import com.ggec.iot.domain.ai.model.AiProcessDisplayMode;
import com.ggec.iot.domain.ai.model.AiSettings;
import com.ggec.iot.domain.ai.model.AiSettingsChanges;
import com.ggec.iot.domain.ai.model.AiVoiceConfig;
import com.ggec.iot.domain.ai.model.AiVoiceModel;
import com.ggec.iot.domain.ai.port.Subscription;
import com.ggec.iot.domain.ai.usecase.LoadAiSettings;
import com.ggec.iot.domain.ai.usecase.ObserveAiSettings;
import com.ggec.iot.domain.ai.usecase.SaveAiSettings;
import com.ggec.iot.domain.ai.voice.VoiceDuplex;
import com.ggec.iot.ui.ai.common.AiMessages;
import com.yovo.lib_common.event.OneShotLiveData;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * AI 对话页 ViewModel（单一数据源 + 响应声明式设备能力投影）：
 * <ul>
 *   <li>模型选择、AI 消息时机（触摸时 / 主动陪伴 / 实时对话）、默认双工模式、气泡显示偏好全部直接读写 {@code AiSettingsRepository}；</li>
 *   <li>AI 消息时机按当前已连接终端形态自动映射默认项（穿戴陪伴终端如 AI 吊坠默认「触摸时」，AI 耳机/手机默认「实时对话」），
 *       用户手动切换后立即持久化并零断连热同步至活跃实时会话；</li>
 *   <li>「设备控制 / AI 开关」完全按 {@link AgentControlPort#supportsDeviceAiSwitch()} 动态声明。</li>
 * </ul>
 */
public final class AiVoiceModelSelectViewModel extends ViewModel {

    private final LoadAiSettings loadSettings;
    private final ObserveAiSettings observeSettings;
    private final SaveAiSettings saveSettings;
    private final AgentControlPort controlPort;
    @Nullable
    private final AgentRealtimePort realtimePort;

    private final MutableLiveData<AiVoiceModelSelectUiState> uiState =
            new MutableLiveData<>(AiVoiceModelSelectUiState.empty());
    private final OneShotLiveData<Boolean> openCall = new OneShotLiveData<>();
    private final OneShotLiveData<Integer> toasts = new OneShotLiveData<>();

    private boolean started;
    private volatile boolean settingsLoaded;
    private Subscription subscription;
    private Subscription aiEnableSubscription;
    private Subscription deviceSwitchAvailableSubscription;
    private Subscription wearableProfileSubscription;
    private volatile AiSettings latestSettings = AiSettings.EMPTY;
    private volatile boolean latestAiEnabled;
    private volatile boolean deviceAiSwitchAvailable;
    private volatile boolean wearableProfileConnected;

    public AiVoiceModelSelectViewModel(@NonNull LoadAiSettings loadSettings,
                                       @NonNull ObserveAiSettings observeSettings,
                                       @NonNull SaveAiSettings saveSettings,
                                       @NonNull AgentControlPort controlPort) {
        this(loadSettings, observeSettings, saveSettings, controlPort, null);
    }

    public AiVoiceModelSelectViewModel(@NonNull LoadAiSettings loadSettings,
                                       @NonNull ObserveAiSettings observeSettings,
                                       @NonNull SaveAiSettings saveSettings,
                                       @NonNull AgentControlPort controlPort,
                                       @Nullable AgentRealtimePort realtimePort) {
        this.loadSettings = Objects.requireNonNull(loadSettings, "loadSettings");
        this.observeSettings = Objects.requireNonNull(observeSettings, "observeSettings");
        this.saveSettings = Objects.requireNonNull(saveSettings, "saveSettings");
        this.controlPort = Objects.requireNonNull(controlPort, "controlPort");
        this.realtimePort = realtimePort;
        this.latestAiEnabled = this.controlPort.isGlobalEnabled();
        this.deviceAiSwitchAvailable = this.controlPort.supportsDeviceAiSwitch();
        this.wearableProfileConnected = this.controlPort.isWearableCompanionConnected();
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
        deviceAiSwitchAvailable = controlPort.supportsDeviceAiSwitch();
        wearableProfileConnected = controlPort.isWearableCompanionConnected();
        aiEnableSubscription = controlPort.observeGlobalEnable(enabled -> {
            latestAiEnabled = Boolean.TRUE.equals(enabled);
            if (settingsLoaded) {
                publish(latestSettings, false);
            }
        });
        deviceSwitchAvailableSubscription = controlPort.observeDeviceAiSwitchAvailable(available -> {
            deviceAiSwitchAvailable = Boolean.TRUE.equals(available);
            if (settingsLoaded) {
                publish(latestSettings, false);
            }
        });
        wearableProfileSubscription = controlPort.observeWearableProfileConnected(connected -> {
            wearableProfileConnected = Boolean.TRUE.equals(connected);
            if (settingsLoaded) {
                publish(latestSettings, false);
            }
        });
        subscription = observeSettings.execute(settings -> {
            latestSettings = settings;
            settingsLoaded = true;
            publish(settings, false);
        });
        CompletableFuture<AiSettings> initial = loadSettings.executeAsync();
        if (initial.isDone() && !initial.isCompletedExceptionally()) {
            AiSettings cached = initial.getNow(null);
            if (cached != null) {
                latestSettings = cached;
                settingsLoaded = true;
                publish(cached, true);
                return;
            }
        }
        initial.whenComplete((settings, failure) -> {
            if (failure != null) {
                toasts.postValue(AiMessages.failure(AiFailureKind.STORAGE));
                latestSettings = AiSettings.EMPTY;
                settingsLoaded = true;
                publish(AiSettings.EMPTY, false);
                return;
            }
            latestSettings = settings;
            settingsLoaded = true;
            publish(settings, false);
        });
    }

    /** 页面回到前台时刷新已连接终端的设备控制能力与形态画像。 */
    public void refreshDeviceCapabilities() {
        if (!started) {
            return;
        }
        controlPort.refreshGlobalEnable();
        boolean available = controlPort.supportsDeviceAiSwitch();
        boolean wearable = controlPort.isWearableCompanionConnected();
        if (available != deviceAiSwitchAvailable || wearable != wearableProfileConnected) {
            deviceAiSwitchAvailable = available;
            wearableProfileConnected = wearable;
            if (settingsLoaded) {
                publish(latestSettings, true);
            }
        }
    }

    public void setAiEnabled(boolean enabled) {
        if (!deviceAiSwitchAvailable) {
            return;
        }
        latestAiEnabled = enabled;
        controlPort.setGlobalEnabled(enabled);
        if (settingsLoaded) {
            publish(latestSettings, true);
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

    public void selectMessageTiming(@NonNull String timingId) {
        if (!settingsLoaded) {
            return;
        }
        AiMessageTiming timing = AiMessageTiming.fromId(timingId).orElse(null);
        if (timing == null) {
            toasts.postValue(R.string.ai_settings_value_invalid);
            return;
        }
        try {
            saveSettings.execute(AiSettingsChanges.voiceMessageTiming(wearableProfileConnected, timing));
            if (realtimePort != null) {
                realtimePort.setMessageTiming(timing);
            }
        } catch (AiFailure failure) {
            toasts.postValue(AiMessages.failure(failure.kind()));
        }
    }

    public void selectDefaultDuplex(@NonNull String duplexId) {
        if (!settingsLoaded) {
            return;
        }
        VoiceDuplex duplex = VoiceDuplex.fromId(duplexId).orElse(null);
        if (duplex == null) {
            toasts.postValue(R.string.ai_settings_value_invalid);
            return;
        }
        try {
            saveSettings.execute(AiSettingsChanges.voiceDefaultDuplex(duplex));
            if (realtimePort != null) {
                realtimePort.setVoiceDuplex(duplex);
            }
        } catch (AiFailure failure) {
            toasts.postValue(AiMessages.failure(failure.kind()));
        }
    }

    public void selectProcessDisplayMode(@NonNull String modeId) {
        if (!settingsLoaded) {
            return;
        }
        AiProcessDisplayMode mode = AiProcessDisplayMode.fromId(modeId).orElse(null);
        if (mode == null) {
            toasts.postValue(R.string.ai_settings_value_invalid);
            return;
        }
        try {
            saveSettings.execute(AiSettingsChanges.processDisplayMode(mode));
        } catch (AiFailure failure) {
            toasts.postValue(AiMessages.failure(failure.kind()));
        }
    }

    /** 在 GGEC Bot 卡片内切换当前活跃语音模型，直接写入单一设置数据源。 */
    public void selectVoiceModel(@NonNull String modelId) {
        if (!settingsLoaded) {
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
        }
    }

    /** 统一入口：直接进入 AI 实时语音对话。 */
    public void enterAiChat() {
        openCall.setValue(Boolean.TRUE);
    }

    private void publish(@NonNull AiSettings settings, boolean sync) {
        AiVoiceConfig voice = settings.voice();
        AiVoiceModel active = voice.model();
        VoiceDuplex defaultDuplex = voice.defaultDuplex();
        AiMessageTiming activeTiming = voice.messageTimingForWearable(wearableProfileConnected);
        AiProcessDisplayMode processMode = settings.preferences().processDisplayMode();
        boolean showUserBubble = settings.preferences().showUserBubbleWithReply();
        List<AiVoiceModelSelectUiState.VoiceOption> voiceOptions =
                new ArrayList<>(AiVoiceModel.values().length);
        for (AiVoiceModel model : AiVoiceModel.values()) {
            voiceOptions.add(new AiVoiceModelSelectUiState.VoiceOption(
                    model.id(), model.displayName(), model == active, iconFor(model)));
        }
        AiVoiceModelSelectUiState.DeviceControl deviceControl = deviceAiSwitchAvailable
                ? new AiVoiceModelSelectUiState.DeviceControl(latestAiEnabled)
                : null;
        AiVoiceModelSelectUiState next = new AiVoiceModelSelectUiState(
                true,
                deviceControl,
                showUserBubble,
                active.id(),
                active.displayName(),
                iconFor(active),
                voiceOptions,
                activeTiming.id(),
                timingDesc(activeTiming),
                timingOptions(activeTiming),
                defaultDuplex.id(),
                duplexOptions(defaultDuplex),
                processMode.id(),
                processDisplayDesc(processMode),
                processDisplayOptions(processMode));
        if (!Objects.equals(uiState.getValue(), next)) {
            if (sync) {
                uiState.setValue(next);
            } else {
                uiState.postValue(next);
            }
        }
    }

    @NonNull
    private static List<AiVoiceModelSelectUiState.TimingOption> timingOptions(@NonNull AiMessageTiming selected) {
        AiMessageTiming[] ordered = {
                AiMessageTiming.ON_TOUCH,
                AiMessageTiming.PROACTIVE_COMPANION,
                AiMessageTiming.REALTIME_CONVERSATION
        };
        List<AiVoiceModelSelectUiState.TimingOption> items = new ArrayList<>(ordered.length);
        for (AiMessageTiming timing : ordered) {
            items.add(new AiVoiceModelSelectUiState.TimingOption(
                    timing.id(), timingLabel(timing), timing == selected));
        }
        return items;
    }

    @StringRes
    private static int timingLabel(@NonNull AiMessageTiming timing) {
        return switch (timing) {
            case ON_TOUCH -> R.string.ai_settings_voice_timing_on_touch;
            case PROACTIVE_COMPANION -> R.string.ai_settings_voice_timing_proactive;
            case REALTIME_CONVERSATION -> R.string.ai_settings_voice_timing_realtime;
        };
    }

    @StringRes
    private static int timingDesc(@NonNull AiMessageTiming timing) {
        return switch (timing) {
            case ON_TOUCH -> R.string.ai_settings_voice_timing_on_touch_desc;
            case PROACTIVE_COMPANION -> R.string.ai_settings_voice_timing_proactive_desc;
            case REALTIME_CONVERSATION -> R.string.ai_settings_voice_timing_realtime_desc;
        };
    }

    @NonNull
    private static List<AiVoiceModelSelectUiState.DuplexOption> duplexOptions(@NonNull VoiceDuplex selected) {
        VoiceDuplex[] ordered = {VoiceDuplex.FULL_DUPLEX, VoiceDuplex.HALF_DUPLEX};
        List<AiVoiceModelSelectUiState.DuplexOption> items = new ArrayList<>(ordered.length);
        for (VoiceDuplex mode : ordered) {
            items.add(new AiVoiceModelSelectUiState.DuplexOption(
                    mode.id(), duplexLabel(mode), mode == selected));
        }
        return items;
    }

    @StringRes
    private static int duplexLabel(@NonNull VoiceDuplex mode) {
        return switch (mode) {
            case FULL_DUPLEX -> R.string.ai_settings_voice_duplex_full;
            case HALF_DUPLEX -> R.string.ai_settings_voice_duplex_half;
        };
    }

    @NonNull
    private static List<AiVoiceModelSelectUiState.ProcessDisplayOption> processDisplayOptions(
            @NonNull AiProcessDisplayMode selected) {
        AiProcessDisplayMode[] ordered = {
                AiProcessDisplayMode.DEFAULT,
                AiProcessDisplayMode.DETAILED
        };
        List<AiVoiceModelSelectUiState.ProcessDisplayOption> items = new ArrayList<>(ordered.length);
        for (AiProcessDisplayMode mode : ordered) {
            items.add(new AiVoiceModelSelectUiState.ProcessDisplayOption(
                    mode.id(), processDisplayLabel(mode), mode == selected));
        }
        return items;
    }

    @StringRes
    private static int processDisplayLabel(@NonNull AiProcessDisplayMode mode) {
        return switch (mode) {
            case DEFAULT -> R.string.ai_settings_voice_process_default;
            case DETAILED -> R.string.ai_settings_voice_process_detailed;
        };
    }

    @StringRes
    private static int processDisplayDesc(@NonNull AiProcessDisplayMode mode) {
        return switch (mode) {
            case DEFAULT -> R.string.ai_settings_voice_process_default_desc;
            case DETAILED -> R.string.ai_settings_voice_process_detailed_desc;
        };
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
        if (aiEnableSubscription != null) {
            aiEnableSubscription.cancel();
            aiEnableSubscription = null;
        }
        if (deviceSwitchAvailableSubscription != null) {
            deviceSwitchAvailableSubscription.cancel();
            deviceSwitchAvailableSubscription = null;
        }
        if (wearableProfileSubscription != null) {
            wearableProfileSubscription.cancel();
            wearableProfileSubscription = null;
        }
    }
}
