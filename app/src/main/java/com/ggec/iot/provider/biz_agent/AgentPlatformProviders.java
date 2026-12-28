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
import com.yovo.biz_agent.agents.memory_curator.MemoryCuratorPlugin;
import com.yovo.biz_agent.agents.yobot.YoBotAgentPlugin;
import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.model.agent.HostPersonaOverride;
import com.yovo.biz_agent.model.media.MediaModality;
import com.yovo.biz_agent.model.memory.MemoryBackendMode;
import com.yovo.biz_agent.model.wakeup.EndpointCapabilities;
import com.yovo.biz_agent.model.wakeup.WakeupPolicy;

import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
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
    private final DeviceToolRegistrar toolRegistrar;
    private final RealtimeSessionBridge realtimeBridge;
    private final DeviceSignalBridgePort deviceSignalBridge;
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
        // 按需向 YoAgent 基座注册 YoBot Personal Agent 与辅助插件，对外品牌通过 HostPersonaOverride 覆写为 GGEC Bot。
        this.platform = YoAgentPlatform.builder(context, modelPool)
                .memoryMode(MemoryBackendMode.DOCUMENT_VAULT)
                .memoryEnabled(false)
                .hostPersona(HostPersonaOverride.named(HOST_DISPLAY_NAME))
                .registerPlugin(new YoBotAgentPlugin())
                .registerPlugin(new GeneralChatPlugin())
                .registerPlugin(new MemoryCuratorPlugin())
                .build();
        modelPool.attachCatalog(this.platform.catalog());

        // 按各终端能力向平台注册解耦后的唤醒与感知模态策略（零具体设备硬编码）
        this.platform.wakeup().registerEndpoint(
                "endpoint.local_phone",
                EndpointCapabilities.LOCAL_PHONE_ENDPOINT,
                WakeupPolicy.MODEL_VAD_ONLY);
        for (AgentEndpointPort ep : endpoints) {
            AgentEndpointPort.DispatchProfile profile = ep.dispatchProfile();
            Set<MediaModality> modalities = EnumSet.of(MediaModality.AUDIO);
            if (ep.supportsVision()) {
                modalities.add(MediaModality.IMAGE);
            }
            EndpointCapabilities caps = new EndpointCapabilities(
                    ep.supportsExplicitCommand(),
                    profile.proactiveAmbientWakeup(),
                    profile.physicalVadInstantTurn(),
                    modalities,
                    !ep.tools().isEmpty());
            WakeupPolicy policy;
            if (profile.proactiveAmbientWakeup() && profile.physicalVadInstantTurn()) {
                policy = WakeupPolicy.PROACTIVE_WITH_PHYSICAL_VAD;
            } else if (profile.proactiveAmbientWakeup()) {
                policy = WakeupPolicy.PROACTIVE_AMBIENT_ONLY;
            } else if (profile.physicalVadInstantTurn()) {
                policy = WakeupPolicy.PHYSICAL_VAD_ONLY;
            } else {
                policy = WakeupPolicy.EXPLICIT_ONLY;
            }
            this.platform.wakeup().registerEndpoint(ep.endpointId(), caps, policy);
        }

        AgentMediaBridge mediaBridge = new AgentMediaBridge(phoneMicCapture, playbackFactory, audioRoutePort);
        this.toolRegistrar = new DeviceToolRegistrar(platform.extensions());
        this.controlBridge = new AgentControlBridge(platform.models(), platform.governance(), endpoints);
        this.catalogBridge = new AgentCatalogBridge(platform.catalog(), credentialStore);
        this.realtimeBridge = new RealtimeSessionBridge(
                platform.realtime(), platform.governance(), platform.wakeup(), settingsRepository,
                mediaBridge, controlBridge, endpoints);
        // 设备事件入口独立协调两件正交事务：
        // 1) 外设工具命名空间生命周期（Connected / ToolsChanged / Disconnected，同时服务实时语音与文本对话）；
        // 2) 实时会话与物理唤醒信号路由（RealtimeSessionBridge）。
        this.deviceSignalBridge = (endpoint, event) -> {
            if (event instanceof AgentEndpointPort.EndpointEvent.Disconnected) {
                toolRegistrar.clearEndpoint(endpoint.endpointId());
            } else if (event instanceof AgentEndpointPort.EndpointEvent.Connected
                    || event instanceof AgentEndpointPort.EndpointEvent.ToolsChanged) {
                toolRegistrar.syncEndpointTools(endpoint);
            } else if (endpoint.isConnected() && !endpoint.tools().isEmpty()) {
                toolRegistrar.syncEndpointTools(endpoint);
            }
            realtimeBridge.onEndpointEvent(endpoint, event);
        };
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
        return deviceSignalBridge;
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
        toolRegistrar.clearAll();
        realtimeBridge.clear();
        textChatBridge.clear();
        controlBridge.clear();
        platform.close();
    }
}
