package com.ggec.iot.provider.biz_agent.catalog;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.model.AiChatPreferences;
import com.ggec.iot.domain.ai.model.AiModel;
import com.ggec.iot.domain.ai.model.AiModelCategory;
import com.ggec.iot.domain.ai.model.AiModelFeature;
import com.ggec.iot.domain.ai.model.AiPlatformConfig;
import com.ggec.iot.domain.ai.model.AiSelection;
import com.ggec.iot.domain.ai.model.AiSettings;
import com.ggec.iot.domain.ai.model.AiVoiceConfig;
import com.ggec.iot.domain.ai.model.AiVoiceModel;
import com.ggec.iot.domain.ai.port.AiCredentialStore;
import com.ggec.iot.domain.ai.port.AiSettingsRepository;
import com.yovo.biz_agent.api.ModelPoolPort;
import com.yovo.biz_agent.api.ProviderCatalogApi;
import com.yovo.biz_agent.model.catalog.RealtimeModelProfile;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 模型池只读投影适配器：将宿主 {@link AiSettingsRepository} + {@link AiCredentialStore}
 * 投影为 {@code :biz_agent} 的 {@link ModelPoolPort}（凭据仅在解析瞬间读取，零持久化写盘副作用）。
 */
public final class AppModelPoolAdapter implements ModelPoolPort {

    private static final String REALTIME_PROVIDER_PREFIX = "voice_preset:";

    private final AiSettingsRepository settingsRepository;
    private final AiCredentialStore credentialStore;
    private final Map<String, ModelRef> agentBindings = new ConcurrentHashMap<>();
    private final Object cacheLock = new Object();
    private final AtomicLong cacheGeneration = new AtomicLong();
    @Nullable
    private volatile ProviderCatalogApi catalogApi;
    private volatile List<ModelDescriptor> cachedDescriptors = List.of();
    private volatile Map<ModelRef, ModelDescriptor> cachedByRef = Map.of();

    public AppModelPoolAdapter(
            @NonNull AiSettingsRepository settingsRepository,
            @NonNull AiCredentialStore credentialStore) {
        this.settingsRepository = Objects.requireNonNull(settingsRepository, "settingsRepository");
        this.credentialStore = Objects.requireNonNull(credentialStore, "credentialStore");
    }

    public void attachCatalog(@NonNull ProviderCatalogApi catalogApi) {
        this.catalogApi = Objects.requireNonNull(catalogApi, "catalogApi");
        invalidateCache();
    }

    public void invalidateCache() {
        synchronized (cacheLock) {
            cacheGeneration.incrementAndGet();
            cachedDescriptors = List.of();
            cachedByRef = Map.of();
        }
    }

    @NonNull
    @Override
    public List<ModelDescriptor> listModels() {
        List<ModelDescriptor> cached = cachedDescriptors;
        if (!cached.isEmpty()) {
            return cached;
        }
        return refreshDescriptorCache();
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
        ModelRef textRef = textSel != null ? new ModelRef(textSel.platformId(), textSel.modelId()) : null;
        if (textRef != null) {
            defaults.put(ModelCapabilitySlot.DEFAULT_CHAT, textRef);
        }

        // 从已配置模型中自动匹配推理、高速轻量工具与向量嵌入槽位（不回写设置仓库）。
        List<ModelDescriptor> all = listModels();
        for (ModelDescriptor d : all) {
            if (!d.configured()) {
                continue;
            }
            if (!defaults.containsKey(ModelCapabilitySlot.DEFAULT_EMBEDDING)
                    && d.supports(ModelCapability.EMBEDDING)) {
                defaults.put(ModelCapabilitySlot.DEFAULT_EMBEDDING, d.ref());
            }
            if (!defaults.containsKey(ModelCapabilitySlot.DEFAULT_REASONER)
                    && d.transportKind() == ModelTransportKind.HTTP_CHAT
                    && d.supports(ModelCapability.REASONING)) {
                defaults.put(ModelCapabilitySlot.DEFAULT_REASONER, d.ref());
            }
            if (!defaults.containsKey(ModelCapabilitySlot.DEFAULT_FAST_UTILITY)
                    && d.transportKind() == ModelTransportKind.HTTP_CHAT
                    && d.supports(ModelCapability.JSON_SCHEMA)
                    && !d.supports(ModelCapability.REASONING)) {
                defaults.put(ModelCapabilitySlot.DEFAULT_FAST_UTILITY, d.ref());
            }
        }
        if (textRef != null) {
            defaults.putIfAbsent(ModelCapabilitySlot.DEFAULT_REASONER, textRef);
            defaults.putIfAbsent(ModelCapabilitySlot.DEFAULT_FAST_UTILITY, textRef);
        }
        return Map.copyOf(defaults);
    }

    @NonNull
    @Override
    public Map<String, ModelRef> perAgentBindings() {
        return Map.copyOf(agentBindings);
    }

    /**
     * 仅更新运行时内存绑定表，绝不在 Provider 适配器中直接调用 {@code settingsRepository.update(...)}。
     */
    @Override
    public void setPerAgentBinding(@NonNull String agentId, @Nullable ModelRef ref) {
        if (ref == null) {
            agentBindings.remove(agentId);
            return;
        }
        agentBindings.put(agentId, ref);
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
            ModelDescriptor descriptor = findDescriptorCached(ref);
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
        ModelDescriptor descriptor = findDescriptorCached(ref);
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
        String prompt = currentSettings().preferences().systemPrompt();
        if (prompt == null) {
            return null;
        }
        String trimmed = prompt.trim();
        if (trimmed.isEmpty() || trimmed.equals(AiChatPreferences.LEGACY_DEFAULT_SYSTEM_PROMPT.trim())) {
            return null;
        }
        return trimmed;
    }

    @Override
    public boolean isMemoryEnabled() {
        return true;
    }

    @NonNull
    public static ModelRef realtimeRef(@NonNull AiVoiceModel preset, @NonNull String modelId) {
        return new ModelRef(REALTIME_PROVIDER_PREFIX + preset.id(), modelId);
    }

    @Nullable
    public static AiVoiceModel voicePresetFromProviderId(@NonNull String providerId) {
        if (!providerId.startsWith(REALTIME_PROVIDER_PREFIX)) {
            return null;
        }
        return AiVoiceModel.fromId(providerId.substring(REALTIME_PROVIDER_PREFIX.length())).orElse(null);
    }

    @NonNull
    private List<ModelDescriptor> refreshDescriptorCache() {
        long generation = cacheGeneration.get();
        AiSettings settings = currentSettings();
        List<ModelDescriptor> out = new ArrayList<>();
        Map<ModelRef, ModelDescriptor> byRef = new HashMap<>();

        AiVoiceConfig voice = settings.voice();
        ProviderCatalogApi catalog = this.catalogApi;
        for (AiVoiceModel preset : AiVoiceModel.values()) {
            AiVoiceConfig scoped = voice.withModel(preset);
            String modelId = scoped.resolvedRealtimeModel();
            String baseUrl = scoped.effectiveBaseUrl();
            boolean configured = voice.configuredProviders().contains(preset)
                    || credentialStore.hasVoiceKey(preset);
            Set<ModelCapability> caps;
            if (catalog != null) {
                RealtimeModelProfile profile = catalog.describeRealtimeModel(baseUrl, modelId);
                caps = profile.toModelCapabilities();
            } else {
                caps = EnumSet.of(
                        ModelCapability.AUDIO_BIDI,
                        ModelCapability.VISION_IMAGE,
                        ModelCapability.TOOL_CALLING);
            }
            ModelDescriptor descriptor = new ModelDescriptor(
                    realtimeRef(preset, modelId),
                    preset.displayName(),
                    modelId,
                    ModelTransportKind.WEBSOCKET_REALTIME,
                    ModelTier.REALTIME_OMNI,
                    caps,
                    null,
                    null,
                    configured);
            out.add(descriptor);
            byRef.put(descriptor.ref(), descriptor);
        }

        for (AiPlatformConfig platform : settings.platforms()) {
            boolean configured = platform.configured() && credentialStore.platformKey(platform.id()) != null;
            for (AiModel model : platform.models()) {
                Set<ModelCapability> caps;
                ModelTier tier;
                if (model.category() == AiModelCategory.EMBEDDING) {
                    caps = EnumSet.of(ModelCapability.EMBEDDING);
                    tier = ModelTier.BALANCED;
                } else {
                    caps = EnumSet.of(
                            ModelCapability.TEXT_STREAM,
                            ModelCapability.JSON_SCHEMA);
                    if (model.features().contains(AiModelFeature.TOOLS)) {
                        caps.add(ModelCapability.TOOL_CALLING);
                    }
                    if (model.features().contains(AiModelFeature.REASONING)) {
                        caps.add(ModelCapability.REASONING);
                    }
                    if (model.features().contains(AiModelFeature.VISION)) {
                        caps.add(ModelCapability.VISION_IMAGE);
                    }
                    tier = caps.contains(ModelCapability.REASONING)
                            ? ModelTier.REASONING : ModelTier.BALANCED;
                }
                ModelDescriptor descriptor = new ModelDescriptor(
                        new ModelRef(platform.id(), model.id()),
                        platform.name() + " · " + model.name(),
                        model.id(),
                        ModelTransportKind.HTTP_CHAT,
                        tier,
                        caps,
                        model.contextWindow(),
                        model.maxOutputTokens(),
                        configured);
                out.add(descriptor);
                byRef.put(descriptor.ref(), descriptor);
            }
        }
        List<ModelDescriptor> immutable = List.copyOf(out);
        Map<ModelRef, ModelDescriptor> immutableMap = Map.copyOf(byRef);
        synchronized (cacheLock) {
            if (cacheGeneration.get() == generation) {
                cachedDescriptors = immutable;
                cachedByRef = immutableMap;
            }
        }
        return immutable;
    }

    @Nullable
    private ModelDescriptor findDescriptorCached(@NonNull ModelRef ref) {
        ModelDescriptor hit = cachedByRef.get(ref);
        if (hit != null) {
            return hit;
        }
        refreshDescriptorCache();
        return cachedByRef.get(ref);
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
