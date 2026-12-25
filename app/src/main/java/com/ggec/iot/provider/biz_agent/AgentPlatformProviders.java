package com.ggec.iot.provider.biz_agent;

import android.content.Context;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.agent.AgentControlPort;
import com.ggec.iot.domain.ai.agent.AgentRealtimePort;
import com.ggec.iot.domain.ai.agent.AgentTextChatPort;
import com.ggec.iot.domain.ai.agent.DeviceSignalBridgePort;
import com.ggec.iot.domain.ai.model.AiSettings;
import com.ggec.iot.domain.ai.port.AiAudioCapture;
import com.ggec.iot.domain.ai.port.AiAudioPlayback;
import com.ggec.iot.domain.ai.port.AiAudioRoutePort;
import com.ggec.iot.domain.ai.port.AiCredentialStore;
import com.ggec.iot.domain.ai.port.AiSettingsRepository;
import com.ggec.iot.domain.ai.port.Subscription;
import com.ggec.iot.domain.device.port.DeviceAiPort;
import com.yovo.biz_agent.YoAgentPlatform;
import com.yovo.biz_agent.agents.chat.GeneralChatPlugin;
import com.yovo.biz_agent.agents.companion.ProactiveCompanionPlugin;
import com.yovo.biz_agent.agents.memory_curator.MemoryCuratorPlugin;
import com.yovo.biz_agent.agents.voice.VoiceDialogPlugin;
import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.model.memory.MemoryBackendMode;

import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * `:biz_agent` 在 `:app` 中的唯一公开组合门面（精简高内聚，仅对外暴露 4 个 ISP 窄端口）：
 * <ul>
 *   <li>显式配置 {@link MemoryBackendMode#DOCUMENT_VAULT}，本项目绝不启用或实例化 SQLite</li>
 *   <li>所有适配细节拆解为 6 个包私有单职责协作者（ModelPool / Media / DeviceTool / Realtime / TextChat / Control）</li>
 * </ul>
 */
public final class AgentPlatformProviders {

    private final YoAgentPlatform platform;
    private final RealtimeSessionBridge realtimeBridge;
    private final TextChatBridge textChatBridge;
    private final AgentControlBridge controlBridge;
    private final AgentSubscription runtimeSub;
    private final Subscription settingsSub;

    private volatile AiSettings latestSettings = AiSettings.EMPTY;

    public AgentPlatformProviders(
            @NonNull Context context,
            @NonNull AiSettingsRepository settingsRepository,
            @NonNull AiCredentialStore credentialStore,
            @NonNull AiAudioCapture phoneMicCapture,
            @NonNull Function<Boolean, AiAudioPlayback> playbackFactory,
            @NonNull AiAudioRoutePort audioRoutePort,
            @NonNull List<DeviceAiPort> devicePorts) {
        Objects.requireNonNull(settingsRepository, "settingsRepository");
        AppModelPoolAdapter modelPool = new AppModelPoolAdapter(settingsRepository, credentialStore);

        // 本项目显式使用本地文档记忆架构（DOCUMENT_VAULT），严禁启用 SQLite
        this.platform = YoAgentPlatform.builder(context, modelPool)
                .memoryMode(MemoryBackendMode.DOCUMENT_VAULT)
                .memoryEnabled(false)
                .registerPlugin(new ProactiveCompanionPlugin())
                .registerPlugin(new VoiceDialogPlugin())
                .registerPlugin(new GeneralChatPlugin())
                .registerPlugin(new MemoryCuratorPlugin())
                .build();

        AgentMediaBridge mediaBridge = new AgentMediaBridge(phoneMicCapture, playbackFactory, audioRoutePort);
        DeviceToolRegistrar toolRegistrar = new DeviceToolRegistrar(platform.extensions());
        this.controlBridge = new AgentControlBridge(platform.models(), platform.governance(), devicePorts);
        this.realtimeBridge = new RealtimeSessionBridge(
                platform.realtime(), platform.governance(), mediaBridge, toolRegistrar, controlBridge, devicePorts);
        this.textChatBridge = new TextChatBridge(platform.conversations(), platform.governance());

        try {
            AiSettings loaded = settingsRepository.load();
            if (loaded != null) {
                this.latestSettings = loaded;
            }
        } catch (RuntimeException ignored) {
        }

        this.settingsSub = settingsRepository.observe(s -> {
            latestSettings = s;
            textChatBridge.publish(platform.governance().snapshot(), s);
        });
        this.runtimeSub = platform.governance().observe(raw -> {
            realtimeBridge.onRuntimeSnapshot(raw);
            textChatBridge.publish(raw, latestSettings);
        });
    }

    @NonNull
    public AgentRealtimePort realtime() {
        return realtimeBridge;
    }

    @NonNull
    public AgentTextChatPort textChat() {
        return textChatBridge;
    }

    @NonNull
    public AgentControlPort control() {
        return controlBridge;
    }

    @NonNull
    public DeviceSignalBridgePort deviceBridge() {
        return realtimeBridge;
    }

    public void close() {
        runtimeSub.cancel();
        settingsSub.cancel();
        realtimeBridge.clear();
        textChatBridge.clear();
        controlBridge.clear();
        platform.close();
    }
}
