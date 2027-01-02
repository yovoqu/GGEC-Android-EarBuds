package com.ggec.iot.provider.biz_agent.catalog;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.model.AiChatPreferences;
import com.ggec.iot.domain.ai.model.AiFailure;
import com.ggec.iot.domain.ai.model.AiModel;
import com.ggec.iot.domain.ai.model.AiModelCategory;
import com.ggec.iot.domain.ai.model.AiModelFeature;
import com.ggec.iot.domain.ai.model.AiPlatformConfig;
import com.ggec.iot.domain.ai.model.AiProtocol;
import com.ggec.iot.domain.ai.model.AiSelection;
import com.ggec.iot.domain.ai.model.AiSettings;
import com.ggec.iot.domain.ai.model.AiSettingsPersistenceStatus;
import com.ggec.iot.domain.ai.model.AiVoiceConfig;
import com.ggec.iot.domain.ai.model.AiVoiceModel;
import com.ggec.iot.domain.ai.port.AiCredentialStore;
import com.ggec.iot.domain.ai.port.AiSettingsRepository;
import com.ggec.iot.domain.ai.port.Subscription;
import com.ggec.iot.testing.ai.AiFixtures;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelCapabilitySlot;
import com.yovo.biz_agent.model.model.ModelDescriptor;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ModelTier;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;

import org.junit.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

public final class AppModelPoolAdapterTest {

    @Test
    public void listModelsAndGlobalDefaultsReuseCacheUntilInvalidated() {
        AtomicInteger settingsLoads = new AtomicInteger();
        AtomicInteger voiceKeyLookups = new AtomicInteger();
        AtomicInteger platformKeyLookups = new AtomicInteger();

        AiSettings fixture = AiFixtures.readySettings();
        AiSettingsRepository countingRepo = new CountingSettingsRepository(fixture, settingsLoads);
        AiCredentialStore countingCreds = new AiCredentialStore() {
            @Nullable
            @Override
            public String platformKey(@NonNull String platformId) {
                platformKeyLookups.incrementAndGet();
                return "sk-platform";
            }

            @Nullable
            @Override
            public String voiceKey(@NonNull AiVoiceModel model) {
                voiceKeyLookups.incrementAndGet();
                return "sk-voice";
            }

            @Override
            public boolean hasPlatformKey(@NonNull String platformId) {
                platformKeyLookups.incrementAndGet();
                return true;
            }

            @Override
            public boolean hasVoiceKey(@NonNull AiVoiceModel model) {
                voiceKeyLookups.incrementAndGet();
                return true;
            }
        };

        AppModelPoolAdapter pool = new AppModelPoolAdapter(countingRepo, countingCreds);

        List<ModelDescriptor> first = pool.listModels();
        int loadsAfterFirst = settingsLoads.get();
        int voiceAfterFirst = voiceKeyLookups.get();
        int platformAfterFirst = platformKeyLookups.get();

        // 二次 listModels() 必须直接命中缓存，零重复读盘/Keystore 解密
        List<ModelDescriptor> second = pool.listModels();
        assertSame(first, second);
        assertEquals(loadsAfterFirst, settingsLoads.get());
        assertEquals(voiceAfterFirst, voiceKeyLookups.get());
        assertEquals(platformAfterFirst, platformKeyLookups.get());

        // globalDefaults() 也复用已缓存描述符，不额外查 Keystore
        pool.globalDefaults();
        assertEquals(voiceAfterFirst, voiceKeyLookups.get());
        assertEquals(platformAfterFirst, platformKeyLookups.get());

        // 失效缓存后下次 listModels() 重新构建
        pool.invalidateCache();
        List<ModelDescriptor> rebuilt = pool.listModels();
        assertEquals(first.size(), rebuilt.size());
        assertEquals(voiceAfterFirst * 2, voiceKeyLookups.get());
        assertEquals(platformAfterFirst * 2, platformKeyLookups.get());
    }

    @Test
    public void userCustomInstructionsSuppressesEmptyAndLegacyDefaultPrompt() {
        AiCredentialStore noopCreds = new AiCredentialStore() {
            @Nullable
            @Override
            public String platformKey(@NonNull String platformId) {
                return null;
            }

            @Nullable
            @Override
            public String voiceKey(@NonNull AiVoiceModel model) {
                return null;
            }

            @Override
            public boolean hasPlatformKey(@NonNull String platformId) {
                return false;
            }

            @Override
            public boolean hasVoiceKey(@NonNull AiVoiceModel model) {
                return false;
            }
        };

        AiSettings defaultSettings = AiFixtures.readySettings()
                .withPreferences(AiChatPreferences.DEFAULT);
        AppModelPoolAdapter defaultPool = new AppModelPoolAdapter(
                new CountingSettingsRepository(defaultSettings, new AtomicInteger()), noopCreds);
        assertNull(defaultPool.userCustomInstructions());

        AiSettings legacySettings = AiFixtures.readySettings()
                .withPreferences(AiChatPreferences.DEFAULT.withSystemPrompt(AiChatPreferences.LEGACY_DEFAULT_SYSTEM_PROMPT));
        AppModelPoolAdapter legacyPool = new AppModelPoolAdapter(
                new CountingSettingsRepository(legacySettings, new AtomicInteger()), noopCreds);
        assertNull(legacyPool.userCustomInstructions());

        AiSettings customSettings = AiFixtures.readySettings()
                .withPreferences(AiChatPreferences.DEFAULT.withSystemPrompt("  请始终用简短粤语风格回复  "));
        AppModelPoolAdapter customPool = new AppModelPoolAdapter(
                new CountingSettingsRepository(customSettings, new AtomicInteger()), noopCreds);
        assertEquals("请始终用简短粤语风格回复", customPool.userCustomInstructions());
    }

    @Test
    public void globalDefaultsPrefersFastVisionJsonModelAndTagsLightweightTiers() {
        AiPlatformConfig platform = new AiPlatformConfig(
                "openai",
                "OpenAI",
                "openai",
                "https://api.openai.com/v1",
                true,
                AiProtocol.CHAT_COMPLETIONS,
                List.of(
                        new AiModel("deepseek-chat", "DeepSeek Chat", 64_000, 4096,
                                Set.of(AiModelFeature.TOOLS), false, AiModelCategory.TEXT),
                        new AiModel("o3-mini", "o3-mini", 128_000, 16_000,
                                Set.of(AiModelFeature.REASONING, AiModelFeature.VISION), false, AiModelCategory.TEXT),
                        new AiModel("gpt-4o", "GPT-4o", 128_000, 8192,
                                Set.of(AiModelFeature.VISION, AiModelFeature.TOOLS), false, AiModelCategory.VISION),
                        new AiModel("gpt-4o-mini", "GPT-4o Mini", 128_000, 8192,
                                Set.of(AiModelFeature.VISION, AiModelFeature.TOOLS), false, AiModelCategory.VISION),
                        new AiModel("gemini-2.5-flash", "Gemini Flash", 128_000, 8192,
                                Set.of(AiModelFeature.TOOLS), false, AiModelCategory.TEXT)),
                0L,
                Map.of());
        AiSettings settings = new AiSettings(
                List.of(platform),
                new AiSelection("openai", "deepseek-chat"),
                AiVoiceConfig.DEFAULT,
                AiChatPreferences.DEFAULT);
        AiCredentialStore creds = new AiCredentialStore() {
            @Nullable
            @Override
            public String platformKey(@NonNull String platformId) {
                return "sk-live";
            }

            @Nullable
            @Override
            public String voiceKey(@NonNull AiVoiceModel model) {
                return null;
            }

            @Override
            public boolean hasPlatformKey(@NonNull String platformId) {
                return true;
            }

            @Override
            public boolean hasVoiceKey(@NonNull AiVoiceModel model) {
                return false;
            }
        };

        AppModelPoolAdapter pool = new AppModelPoolAdapter(
                new CountingSettingsRepository(settings, new AtomicInteger()), creds);
        Map<ModelCapabilitySlot, ModelRef> defaults = pool.globalDefaults();

        assertEquals(new ModelRef("openai", "gpt-4o-mini"),
                defaults.get(ModelCapabilitySlot.DEFAULT_FAST_UTILITY));
        assertEquals(new ModelRef("openai", "o3-mini"),
                defaults.get(ModelCapabilitySlot.DEFAULT_REASONER));
        assertEquals(new ModelRef("openai", "deepseek-chat"),
                defaults.get(ModelCapabilitySlot.DEFAULT_CHAT));

        Map<String, ModelTier> tiersById = new HashMap<>();
        for (ModelDescriptor descriptor : pool.listModels()) {
            tiersById.put(descriptor.ref().modelId(), descriptor.tier());
        }
        assertEquals(ModelTier.FAST, tiersById.get("gpt-4o-mini"));
        assertEquals(ModelTier.FAST, tiersById.get("gemini-2.5-flash"));
        assertEquals(ModelTier.BALANCED, tiersById.get("gpt-4o"));
        assertEquals(ModelTier.REASONING, tiersById.get("o3-mini"));
    }

    @Test
    public void voiceOnlyQwenConfigProvidesVisionFastUtilityEndpoint() {
        AiVoiceConfig voice = AiVoiceConfig.DEFAULT
                .withModel(AiVoiceModel.QWEN)
                .withConfiguredProviders(Set.of(AiVoiceModel.QWEN));
        AiSettings settings = new AiSettings(
                List.of(),
                null,
                voice,
                AiChatPreferences.DEFAULT);
        AiCredentialStore creds = new AiCredentialStore() {
            @Nullable
            @Override
            public String platformKey(@NonNull String platformId) {
                return null;
            }

            @Nullable
            @Override
            public String voiceKey(@NonNull AiVoiceModel model) {
                return model == AiVoiceModel.QWEN ? "sk-qwen-voice" : null;
            }

            @Override
            public boolean hasPlatformKey(@NonNull String platformId) {
                return false;
            }

            @Override
            public boolean hasVoiceKey(@NonNull AiVoiceModel model) {
                return model == AiVoiceModel.QWEN;
            }
        };

        AppModelPoolAdapter pool = new AppModelPoolAdapter(
                new CountingSettingsRepository(settings, new AtomicInteger()), creds);
        Map<ModelCapabilitySlot, ModelRef> defaults = pool.globalDefaults();

        ModelRef utilityRef = defaults.get(ModelCapabilitySlot.DEFAULT_FAST_UTILITY);
        assertEquals(AppModelPoolAdapter.voiceUtilityRef(AiVoiceModel.QWEN, "qwen3.5-flash"), utilityRef);

        ResolvedModelEndpoint resolved = pool.resolveEndpoint(utilityRef);
        assertEquals("https://dashscope.aliyuncs.com/compatible-mode/v1", resolved.baseUrl());
        assertEquals("qwen|chat_completions", resolved.protocolId());
        assertEquals("sk-qwen-voice", resolved.apiKey());
        assertEquals(ModelTier.FAST, resolved.descriptor().tier());
        assertEquals(true, resolved.descriptor().supports(ModelCapability.VISION_IMAGE));
        assertEquals(true, resolved.descriptor().supports(ModelCapability.JSON_SCHEMA));
    }

    private static final class CountingSettingsRepository implements AiSettingsRepository {
        private final AiSettings settings;
        private final AtomicInteger loadCount;

        CountingSettingsRepository(AiSettings settings, AtomicInteger loadCount) {
            this.settings = settings;
            this.loadCount = loadCount;
        }

        @Override
        public AiSettings load() {
            loadCount.incrementAndGet();
            return settings;
        }

        @Override
        public CompletableFuture<AiSettings> loadAsync() {
            return CompletableFuture.completedFuture(load());
        }

        @Override
        public boolean ready() {
            return true;
        }

        @Override
        public AiSettings update(UnaryOperator<AiSettings> change) {
            return change.apply(settings);
        }

        @Override
        public AiPlatformConfig savePlatform(AiPlatformConfig platform, String apiKey) {
            return platform;
        }

        @Override
        public AiSettings saveVoiceKey(AiVoiceModel model, String apiKey) {
            return settings;
        }

        @Override
        public Subscription observe(Consumer<AiSettings> observer) {
            return () -> {
            };
        }

        @Override
        public Subscription observePersistenceStatus(Consumer<AiSettingsPersistenceStatus> observer) {
            return () -> {
            };
        }

        @Override
        public Subscription observePersistenceFailures(Consumer<AiFailure> observer) {
            return () -> {
            };
        }

        @Override
        public CompletableFuture<Void> flush() {
            return CompletableFuture.completedFuture(null);
        }
    }
}
