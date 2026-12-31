package com.ggec.iot.provider.biz_agent.catalog;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.model.AiChatPreferences;
import com.ggec.iot.domain.ai.model.AiFailure;
import com.ggec.iot.domain.ai.model.AiPlatformConfig;
import com.ggec.iot.domain.ai.model.AiSettings;
import com.ggec.iot.domain.ai.model.AiSettingsPersistenceStatus;
import com.ggec.iot.domain.ai.model.AiVoiceModel;
import com.ggec.iot.domain.ai.port.AiCredentialStore;
import com.ggec.iot.domain.ai.port.AiSettingsRepository;
import com.ggec.iot.domain.ai.port.Subscription;
import com.ggec.iot.testing.ai.AiFixtures;
import com.yovo.biz_agent.model.model.ModelDescriptor;

import org.junit.Test;

import java.util.List;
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
