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
import com.yovo.biz_agent.model.agent.HostPersonaOverride;
import com.yovo.biz_agent.model.media.MediaModality;
import com.yovo.biz_agent.model.memory.MemoryBackendMode;
import com.yovo.biz_agent.model.wakeup.EndpointCapabilities;
import com.yovo.biz_agent.model.wakeup.WakeupPolicy;
import com.yovo.biz_agent.spi.AudioFocusProvider;

import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/**
 * {@link YoAgentPlatform} 运行时薄装配器：
 * <ul>
 *   <li>单轨统一注册 {@link YoBotAgentPlugin}（全覆盖文本、语音、主动陪伴与后台任务，移除冗余聊天插件）；</li>
 *   <li>显式启用 {@link MemoryBackendMode#DOCUMENT_VAULT} + {@code memoryEnabled(true)}；</li>
 *   <li>通过 5 参数 {@link HostPersonaOverride} 分离语音通道与文本通道表达风格；</li>
 *   <li>注入 {@link AudioFocusProvider} 代理至宿主单一音频焦点所有者（{@link AiAudioFocusPort}）。</li>
 * </ul>
 */
public final class AgentRuntimeAssembler {

    public static final String HOST_DISPLAY_NAME = "GGEC Bot";

    private static final String BRAND_IDENTITY =
            "You are GGEC Bot, a personal companion AI agent living across the user's wearable and smart audio hardware ecosystem.";

    private static final String CORE_STYLE =
            "Listen attentively with warm, calm companionship. Avoid robotic pleasantries and never lecture. "
                    + "When the user asks about surroundings, hardware status, or device controls, invoke the connected Device Skills directly and report the real result plainly without guessing. "
                    + "Only invoke tools currently exposed in your active tool list; if a hardware device is listed as DISCONNECTED in <endpoint_topology>, never pretend to execute its action — tell the user concisely that the device is disconnected.";

    private static final String VOICE_CHANNEL_STYLE =
            "Keep spoken answers concise and natural (usually 1-3 short sentences), conversational, and free of markdown or bullet lists.";

    private static final String TEXT_CHANNEL_STYLE =
            "Give clear, structured, well-formatted responses tailored to reading on screen; use concise headings or lists when helpful.";

    private AgentRuntimeAssembler() {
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

        HostPersonaOverride persona = new HostPersonaOverride(
                HOST_DISPLAY_NAME,
                BRAND_IDENTITY,
                CORE_STYLE,
                VOICE_CHANNEL_STYLE,
                TEXT_CHANNEL_STYLE);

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
                .hostPersona(persona)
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
