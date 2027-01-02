package com.ggec.iot.provider.biz_agent.runtime;

import android.content.Context;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.port.AiAudioFocusPort;
import com.ggec.iot.domain.ai.session.DeviceNodeFederation;
import com.ggec.iot.domain.device.port.AgentEndpointPort;
import com.yovo.biz_agent.YoAgentPlatform;
import com.yovo.biz_agent.agents.memory_curator.MemoryCuratorPlugin;
import com.yovo.biz_agent.agents.yobot.YoBotAgentPlugin;
import com.yovo.biz_agent.api.ModelPoolPort;
import com.yovo.biz_agent.model.media.MediaModality;
import com.yovo.biz_agent.model.memory.MemoryBackendMode;
import com.yovo.biz_agent.model.wakeup.EndpointCapabilities;
import com.yovo.biz_agent.model.wakeup.WakeupPolicy;
import com.yovo.biz_agent.spi.AgentCapabilities;
import com.yovo.biz_agent.spi.AmbientPolicySpi;
import com.yovo.biz_agent.spi.AudioFocusProvider;

import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/**
 * {@link YoAgentPlatform} 运行时唯一插件装配根（{@code :app} 中唯一允许 import {@code com.yovo.biz_agent.agents.*} 的类）：
 * <ul>
 *   <li>注册通用个人智能体插件与记忆整理插件，并对外通过 {@link #resolvePrimaryAgentId(YoAgentPlatform)} 基于能力发现主智能体；</li>
 *   <li>显式启用 {@link MemoryBackendMode#DOCUMENT_VAULT} + {@code memoryEnabled(true)}；</li>
 *   <li>委托 {@link GgecBotPersonaPolicy} 注入 GGEC Bot 人格、硬件工具协作规则与静默仲裁策略；</li>
 *   <li>注入 {@link AudioFocusProvider} 代理至宿主单一音频焦点所有者（{@link AiAudioFocusPort}）。</li>
 * </ul>
 */
public final class AgentRuntimeAssembler {

    public static final String HOST_DISPLAY_NAME = GgecBotPersonaPolicy.HOST_DISPLAY_NAME;

    private AgentRuntimeAssembler() {
    }

    @NonNull
    public static AmbientPolicySpi createAmbientPolicy() {
        return GgecBotPersonaPolicy.createAmbientPolicy();
    }

    @NonNull
    public static String resolvePrimaryAgentId(@NonNull YoAgentPlatform platform) {
        Objects.requireNonNull(platform, "platform");
        String resolved = platform.agents().resolveDefaultPersonalAgentId();
        if (resolved == null || resolved.isBlank()) {
            resolved = platform.agents().findAgentIdByCapability(AgentCapabilities.PERSONAL_AGENT);
        }
        if (resolved == null || resolved.isBlank()) {
            throw new IllegalStateException(
                    "No registered agent provides capability: " + AgentCapabilities.PERSONAL_AGENT);
        }
        return resolved;
    }

    @NonNull
    public static YoAgentPlatform assemble(
            @NonNull Context context,
            @NonNull ModelPoolPort modelPool,
            @NonNull AiAudioFocusPort audioFocusPort,
            @NonNull List<AgentEndpointPort> endpoints) {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(modelPool, "modelPool");
        Objects.requireNonNull(audioFocusPort, "audioFocusPort");
        Objects.requireNonNull(endpoints, "endpoints");

        AudioFocusProvider focusProvider = new AudioFocusProvider() {
            @Override
            public boolean requestFocus() {
                return audioFocusPort.requestFocus();
            }

            @Override
            public void abandonFocus() {
                audioFocusPort.abandonFocus();
            }

            @Override
            public void observeFocusChanges(@NonNull Consumer<Boolean> listener) {
                audioFocusPort.observeFocusChanges(listener);
            }
        };

        YoAgentPlatform platform = YoAgentPlatform.builder(context, modelPool)
                .memoryMode(MemoryBackendMode.DOCUMENT_VAULT)
                .memoryEnabled(true)
                .hostPersona(GgecBotPersonaPolicy.createHostPersona())
                .ambientPolicy(GgecBotPersonaPolicy.createAmbientPolicy())
                .audioFocusProvider(focusProvider)
                .registerPlugin(new YoBotAgentPlugin())
                .registerPlugin(new MemoryCuratorPlugin())
                .build();

        registerEndpoints(platform, endpoints);
        return platform;
    }

    private static void registerEndpoints(
            @NonNull YoAgentPlatform platform,
            @NonNull List<AgentEndpointPort> endpoints) {
        platform.wakeup().registerEndpoint(
                DeviceNodeFederation.LOCAL_PHONE_ENDPOINT_ID,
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
                    ep.deviceSkill() != null || !ep.tools().isEmpty());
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
            platform.wakeup().registerEndpoint(ep.endpointId(), caps, policy);
        }
    }
}
