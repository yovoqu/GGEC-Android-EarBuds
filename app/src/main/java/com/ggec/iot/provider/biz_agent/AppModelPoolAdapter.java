package com.ggec.iot.provider.biz_agent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.model.AiModel;
import com.ggec.iot.domain.ai.model.AiModelFeature;
import com.ggec.iot.domain.ai.model.AiPlatformConfig;
import com.ggec.iot.domain.ai.model.AiSelection;
import com.ggec.iot.domain.ai.model.AiSettings;
import com.ggec.iot.domain.ai.model.AiVoiceConfig;
import com.ggec.iot.domain.ai.model.AiVoiceModel;
import com.ggec.iot.domain.ai.port.AiCredentialStore;
import com.ggec.iot.domain.ai.port.AiSettingsRepository;
import com.yovo.biz_agent.api.ModelPoolPort;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelCapabilitySlot;
import com.yovo.biz_agent.model.model.ModelDescriptor;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ModelTier;
import com.yovo.biz_agent.model.model.ModelTransportKind;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 包私有模型池适配器：将宿主 {@link AiSettingsRepository} + {@link AiCredentialStore}
 * 投影为 `:biz_agent` 的 {@link ModelPoolPort}（凭据仅在解析瞬间读取）。
 */
final class AppModelPoolAdapter implements ModelPoolPort {

    private static final String REALTIME_PROVIDER_PREFIX = "voice_preset:";

    private final AiSettingsRepository settingsRepository;
    private final AiCredentialStore credentialStore;
    private final Map<String, ModelRef> agentBindings = new ConcurrentHashMap<>();

    AppModelPoolAdapter(
            @NonNull AiSettingsRepository settingsRepository,
            @NonNull AiCredentialStore credentialStore) {
        this.settingsRepository = Objects.requireNonNull(settingsRepository, "settingsRepository");
        this.credentialStore = Objects.requireNonNull(credentialStore, "credentialStore");
    }

    @NonNull
    @Override
    public List<ModelDescriptor> listModels() {
        AiSettings settings = currentSettings();
        List<ModelDescriptor> out = new ArrayList<>();

        AiVoiceConfig voice = settings.voice();
        for (AiVoiceModel preset : AiVoiceModel.values()) {
            AiVoiceConfig scoped = voice.withModel(preset);
            String modelId = scoped.resolvedRealtimeModel();
            boolean configured = voice.configuredProviders().contains(preset)
                    || credentialStore.hasVoiceKey(preset);
            boolean isOpenAiLive = preset == AiVoiceModel.CHATGPT
                    && modelId.toLowerCase(java.util.Locale.ROOT).startsWith("gpt-live");
            Set<ModelCapability> caps;
            if (isOpenAiLive) {
                // OpenAI Live Sessions 原生全双工不支持工具下发与 session.update，避免误报能力导致静默降级。
                caps = EnumSet.of(ModelCapability.AUDIO_BIDI);
            } else if (preset == AiVoiceModel.CHATGPT) {
                caps = EnumSet.of(
                        ModelCapability.AUDIO_BIDI,
                        ModelCapability.VISION_IMAGE,
                        ModelCapability.TOOL_CALLING,
                        ModelCapability.SEMANTIC_VAD,
                        ModelCapability.PER_TURN_INSTRUCTION_OVERRIDE);
            } else {
                String lowerModel = modelId.toLowerCase(java.util.Locale.ROOT);
                if (lowerModel.startsWith("qwen3.8-omni") || lowerModel.startsWith("qwen3.5-omni")) {
                    caps = EnumSet.of(
                            ModelCapability.AUDIO_BIDI,
                            ModelCapability.VISION_IMAGE,
                            ModelCapability.TOOL_CALLING,
                            ModelCapability.SEMANTIC_VAD);
                } else if (lowerModel.contains("omni")) {
                    caps = EnumSet.of(
                            ModelCapability.AUDIO_BIDI,
                            ModelCapability.VISION_IMAGE,
                            ModelCapability.TOOL_CALLING);
                } else {
                    caps = EnumSet.of(ModelCapability.AUDIO_BIDI);
                }
            }
            out.add(new ModelDescriptor(
                    realtimeRef(preset, modelId),
                    preset.displayName(),
                    modelId,
                    ModelTransportKind.WEBSOCKET_REALTIME,
                    ModelTier.REALTIME_OMNI,
                    caps,
                    null,
                    null,
                    configured));
        }

        for (AiPlatformConfig platform : settings.platforms()) {
            boolean configured = platform.configured() && credentialStore.platformKey(platform.id()) != null;
            for (AiModel model : platform.models()) {
                Set<ModelCapability> caps = EnumSet.of(
                        ModelCapability.TEXT_STREAM,
                        ModelCapability.TOOL_CALLING);
                if (model.features().contains(AiModelFeature.REASONING)) {
                    caps.add(ModelCapability.REASONING);
                }
                if (model.features().contains(AiModelFeature.VISION)) {
                    caps.add(ModelCapability.VISION_IMAGE);
                }
                ModelTier tier = caps.contains(ModelCapability.REASONING)
                        ? ModelTier.REASONING : ModelTier.BALANCED;
                out.add(new ModelDescriptor(
                        new ModelRef(platform.id(), model.id()),
                        platform.name() + " · " + model.name(),
                        model.id(),
                        ModelTransportKind.HTTP_CHAT,
                        tier,
                        caps,
                        model.contextWindow(),
                        model.maxOutputTokens(),
                        configured));
            }
        }
        return List.copyOf(out);
    }

    @NonNull
    @Override
    public Map<ModelCapabilitySlot, ModelRef> globalDefaults() {
        AiSettings settings = currentSettings();
        Map<ModelCapabilitySlot, ModelRef> defaults = new EnumMap<>(ModelCapabilitySlot.class);
        AiVoiceConfig voice = settings.voice();
        AiVoiceModel selectedVoice = voice.model();
        defaults.put(ModelCapabilitySlot.DEFAULT_REALTIME,
                realtimeRef(selectedVoice, voice.resolvedRealtimeModel()));
        AiSelection textSel = settings.textSelection();
        if (textSel != null) {
            defaults.put(ModelCapabilitySlot.DEFAULT_CHAT,
                    new ModelRef(textSel.platformId(), textSel.modelId()));
            defaults.put(ModelCapabilitySlot.DEFAULT_FAST_UTILITY,
                    new ModelRef(textSel.platformId(), textSel.modelId()));
        }
        return Map.copyOf(defaults);
    }

    @NonNull
    @Override
    public Map<String, ModelRef> perAgentBindings() {
        return Map.copyOf(agentBindings);
    }

    @Override
    public void setPerAgentBinding(@NonNull String agentId, @Nullable ModelRef ref) {
        if (ref == null) {
            agentBindings.remove(agentId);
            return;
        }
        agentBindings.put(agentId, ref);
        AiVoiceModel preset = voicePresetFromProviderId(ref.providerId());
        if (preset != null) {
            try {
                settingsRepository.update(cur -> cur.withVoice(cur.voice().withModel(preset)));
            } catch (RuntimeException ignored) {
            }
        }
    }

    @Nullable
    @Override
    public ResolvedModelEndpoint resolveEndpoint(@NonNull ModelRef ref) {
        AiSettings settings = currentSettings();
        if (ref.providerId().startsWith(REALTIME_PROVIDER_PREFIX)) {
            String presetId = ref.providerId().substring(REALTIME_PROVIDER_PREFIX.length());
            AiVoiceModel preset = AiVoiceModel.fromId(presetId).orElse(null);
            if (preset == null) {
                return null;
            }
            String apiKey = credentialStore.voiceKey(preset);
            if (apiKey == null || apiKey.isBlank()) {
                return null;
            }
            ModelDescriptor descriptor = findDescriptor(ref);
            if (descriptor == null) {
                return null;
            }
            return new ResolvedModelEndpoint(
                    descriptor,
                    settings.voice().withModel(preset).effectiveBaseUrl(),
                    apiKey,
                    "realtime|" + preset.id(),
                    null);
        }
        AiPlatformConfig platform = settings.platform(ref.providerId()).orElse(null);
        if (platform == null) {
            return null;
        }
        String apiKey = credentialStore.platformKey(platform.id());
        if (apiKey == null || apiKey.isBlank()) {
            return null;
        }
        ModelDescriptor descriptor = findDescriptor(ref);
        if (descriptor == null) {
            return null;
        }
        return new ResolvedModelEndpoint(
                descriptor,
                platform.baseUrl(),
                apiKey,
                platform.templateId() + "|" + platform.protocol().id(),
                null);
    }

    @Nullable
    @Override
    public String userCustomInstructions() {
        return currentSettings().preferences().systemPrompt();
    }

    @Override
    public boolean isMemoryEnabled() {
        return false;
    }

    @NonNull
    static ModelRef realtimeRef(@NonNull AiVoiceModel preset, @NonNull String modelId) {
        return new ModelRef(REALTIME_PROVIDER_PREFIX + preset.id(), modelId);
    }

    @Nullable
    static AiVoiceModel voicePresetFromProviderId(@NonNull String providerId) {
        if (!providerId.startsWith(REALTIME_PROVIDER_PREFIX)) {
            return null;
        }
        return AiVoiceModel.fromId(providerId.substring(REALTIME_PROVIDER_PREFIX.length())).orElse(null);
    }

    @Nullable
    private ModelDescriptor findDescriptor(@NonNull ModelRef ref) {
        for (ModelDescriptor d : listModels()) {
            if (d.ref().equals(ref)) {
                return d;
            }
        }
        return null;
    }

    @NonNull
    private AiSettings currentSettings() {
        try {
            AiSettings loaded = settingsRepository.load();
            return loaded != null ? loaded : AiSettings.EMPTY;
        } catch (RuntimeException ignored) {
            return AiSettings.EMPTY;
        }
    }
}
