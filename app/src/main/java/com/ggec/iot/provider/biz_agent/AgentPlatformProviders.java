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
import com.ggec.iot.domain.ai.port.AiModelGateway;
import com.ggec.iot.domain.ai.port.AiPlatformCatalog;
import com.ggec.iot.domain.ai.port.AiSettingsRepository;
import com.ggec.iot.domain.ai.port.AiSpeedTestGateway;
import com.ggec.iot.domain.ai.port.AiVoiceModelGateway;
import com.ggec.iot.domain.ai.port.Subscription;
import com.ggec.iot.domain.device.port.AgentEndpointPort;
import com.yovo.biz_agent.YoAgentPlatform;
import com.yovo.biz_agent.agents.chat.GeneralChatPlugin;
import com.yovo.biz_agent.agents.lingmou.LingmouAgentPlugin;
import com.yovo.biz_agent.agents.memory_curator.MemoryCuratorPlugin;
import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.model.agent.HostPersonaOverride;
import com.yovo.biz_agent.model.memory.MemoryBackendMode;
import com.yovo.biz_agent.model.wakeup.EndpointCapabilities;
import com.yovo.biz_agent.model.wakeup.WakeupPolicy;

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

    public static final String HOST_DISPLAY_NAME = "GGEC Bot";

    private final YoAgentPlatform platform;
    private final RealtimeSessionBridge realtimeBridge;
    private final TextChatBridge textChatBridge;
    private final AgentControlBridge controlBridge;
    private final AgentCatalogBridge catalogBridge;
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
            @NonNull List<AgentEndpointPort> endpoints) {
        Objects.requireNonNull(settingsRepository, "settingsRepository");
        AppModelPoolAdapter modelPool = new AppModelPoolAdapter(settingsRepository, credentialStore);

        // 本项目显式使用本地文档记忆架构（DOCUMENT_VAULT），严禁启用 SQLite；
        // SDK 内部仅注册唯一多模态实时 Agent「灵眸」（彻底清理双轨 VoiceDialogPlugin），
        // 对外品牌通过 HostPersonaOverride 统一呈现为 GGEC Bot。
        this.platform = YoAgentPlatform.builder(context, modelPool)
                .memoryMode(MemoryBackendMode.DOCUMENT_VAULT)
                .memoryEnabled(false)
                .hostPersona(HostPersonaOverride.named(HOST_DISPLAY_NAME))
                .registerPlugin(new LingmouAgentPlugin())
                .registerPlugin(new GeneralChatPlugin())
                .registerPlugin(new MemoryCuratorPlugin())
                .build();

        // 按各终端能力向平台注册解耦后的唤醒与流绑定策略（单一/正交皆由能力与策略决定，零具体设备硬编码）
        this.platform.wakeup().registerEndpoint(
                "endpoint.local_phone",
                EndpointCapabilities.LOCAL_PHONE_ENDPOINT,
                WakeupPolicy.MODEL_VAD_ONLY);
        for (AgentEndpointPort ep : endpoints) {
            EndpointCapabilities caps = new EndpointCapabilities(
                    ep.supportsExplicitCommand(),
                    ep.supportsContinuousAmbientStream(),
                    ep.supportsHardwareVad(),
                    ep.supportsVision(),
                    !ep.tools().isEmpty());
            WakeupPolicy policy;
            if (ep.supportsContinuousAmbientStream() && ep.supportsHardwareVad()) {
                policy = WakeupPolicy.PROACTIVE_WITH_PHYSICAL_VAD;
            } else if (ep.supportsContinuousAmbientStream()) {
                policy = WakeupPolicy.PROACTIVE_AMBIENT_ONLY;
            } else if (ep.supportsHardwareVad()) {
                policy = WakeupPolicy.PHYSICAL_VAD_ONLY;
            } else {
                policy = WakeupPolicy.EXPLICIT_ONLY;
            }
            this.platform.wakeup().registerEndpoint(ep.endpointId(), caps, policy);
        }

        AgentMediaBridge mediaBridge = new AgentMediaBridge(phoneMicCapture, playbackFactory, audioRoutePort);
        DeviceToolRegistrar toolRegistrar = new DeviceToolRegistrar(platform.extensions());
        this.controlBridge = new AgentControlBridge(platform.models(), platform.governance(), endpoints);
        this.catalogBridge = new AgentCatalogBridge(platform.catalog(), credentialStore);
        this.realtimeBridge = new RealtimeSessionBridge(
                platform.realtime(), platform.governance(), platform.wakeup(), settingsRepository,
                mediaBridge, toolRegistrar, controlBridge, endpoints);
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

    @NonNull
    public AiPlatformCatalog platformCatalog() {
        return catalogBridge;
    }

    @NonNull
    public AiModelGateway modelGateway() {
        return catalogBridge;
    }

    @NonNull
    public AiVoiceModelGateway voiceModelGateway() {
        return catalogBridge;
    }

    @NonNull
    public AiSpeedTestGateway speedTestGateway() {
        return catalogBridge;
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
