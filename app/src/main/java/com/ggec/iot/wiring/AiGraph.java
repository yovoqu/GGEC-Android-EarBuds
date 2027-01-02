package com.ggec.iot.wiring;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.lifecycle.ViewModel;
import androidx.lifecycle.ViewModelProvider;
import androidx.lifecycle.viewmodel.CreationExtras;

import com.ggec.iot.BuildConfig;
import com.ggec.iot.data.ai.json.AiSettingsJson;
import com.ggec.iot.data.ai.settings.AiSettingsRepositoryImpl;
import com.ggec.iot.data.ai.store.EncryptedCredentialStore;
import com.ggec.iot.data.ai.store.EncryptedSecretStore;
import com.ggec.iot.data.ai.store.SecretStore;
import com.ggec.iot.data.ai.store.SeededSecretStore;
import com.ggec.iot.data.store.DocumentStore;
import com.ggec.iot.data.store.FileDocumentStore;
import com.ggec.iot.domain.ai.model.AiSettings;
import com.ggec.iot.domain.ai.model.AiVoiceModel;
import com.ggec.iot.domain.ai.voice.VoiceTurnPolicy;
import com.ggec.iot.domain.ai.policy.AiApiKeyPolicy;
import com.ggec.iot.domain.ai.policy.AiBaseUrlPolicy;
import com.ggec.iot.domain.ai.policy.AiModelIdPolicy;
import com.ggec.iot.domain.ai.port.AiAlbumImageSaver;
import com.ggec.iot.domain.ai.port.AiClock;
import com.ggec.iot.domain.ai.port.AiCredentialStore;
import com.ggec.iot.domain.ai.port.AiIdGenerator;
import com.ggec.iot.domain.ai.port.AiSettingsRepository;
import com.ggec.iot.domain.ai.port.ProactiveNotificationPort;
import com.ggec.iot.domain.ai.usecase.AddManualModel;
import com.ggec.iot.domain.ai.usecase.FetchPlatformModels;
import com.ggec.iot.domain.ai.usecase.FetchVoiceModels;
import com.ggec.iot.domain.ai.usecase.LoadAiSettings;
import com.ggec.iot.domain.ai.usecase.LoadPlatformTemplates;
import com.ggec.iot.domain.ai.usecase.ObserveAiSettings;
import com.ggec.iot.domain.ai.usecase.ObserveAiSettingsPersistence;
import com.ggec.iot.domain.ai.usecase.RemoveModel;
import com.ggec.iot.domain.ai.usecase.RemovePlatform;
import com.ggec.iot.domain.ai.usecase.RunSpeedTest;
import com.ggec.iot.domain.ai.usecase.SaveAiSettings;
import com.ggec.iot.domain.ai.usecase.SavePlatform;
import com.ggec.iot.domain.ai.usecase.SaveVoiceApiKey;
import com.ggec.iot.domain.ai.usecase.SelectModel;
import com.ggec.iot.domain.device.port.AgentEndpointPort;
import com.ggec.iot.platform.ai.KeystoreSecretCipher;
import com.ggec.iot.platform.ai.media.AlbumImageSaver;
import com.ggec.iot.platform.ai.notification.ProactiveNotificationHost;
import com.ggec.iot.platform.ai.voice.AndroidAudioPlayback;
import com.ggec.iot.platform.ai.voice.AndroidAudioRouter;
import com.ggec.iot.platform.ai.voice.AndroidVoiceCapture;
import com.ggec.iot.provider.biz_agent.AgentPlatformProviders;
import com.ggec.iot.ui.ai.agent.AiAgentSettingsUiMapper;
import com.ggec.iot.ui.ai.agent.AiAgentSettingsViewModel;
import com.ggec.iot.ui.ai.call.AiCallViewModel;
import com.ggec.iot.ui.ai.call.AiVoiceModelSelectViewModel;
import com.ggec.iot.ui.ai.chat.AiChatUiMapper;
import com.ggec.iot.ui.ai.chat.AiChatViewModel;
import com.ggec.iot.ui.ai.history.AiHistoryUiMapper;
import com.ggec.iot.ui.ai.history.AiHistoryViewModel;
import com.ggec.iot.ui.ai.settings.AiPlatformUiMapper;
import com.ggec.iot.ui.ai.settings.AiPlatformViewModel;
import com.ggec.iot.ui.ai.settings.AiSettingsUiMapper;
import com.ggec.iot.ui.ai.settings.AiSettingsViewModel;

import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executor;

/**
 * AI 功能装配根：全面基于 `:biz_agent`（{@link AgentPlatformProviders}）提供多 Agent 实时与文本对话能力。
 */
public final class AiGraph {

    private static final String BUILTIN_CHATGPT_VOICE_API_KEY = BuildConfig.OPENAI_API_KEY;
    private static final String BUILTIN_QWEN_VOICE_API_KEY = BuildConfig.QWEN_API_KEY;

    private final AiSettingsRepository settings;
    private final AiCredentialStore credentials;
    private final AiClock clock;
    private final Executor settingsOperation;
    private final Executor realtimeFetch;
    private final AndroidAudioRouter audioRouter;
    private final AiAlbumImageSaver albumImageSaver;
    private final ProactiveNotificationPort proactiveNotificationPort;
    private final AiIdGenerator ids;
    private final AgentPlatformProviders agentProviders;
    private final ViewModelProvider.Factory factory = new Factory();

    public AiGraph(
            @NonNull Context context,
            @NonNull AppExecutors executors,
            @NonNull List<AgentEndpointPort> endpoints) {
        this(context, executors, endpoints, AppVariantHooks.NO_OP);
    }

    public AiGraph(
            @NonNull Context context,
            @NonNull AppExecutors executors,
            @NonNull List<AgentEndpointPort> endpoints,
            @NonNull AppVariantHooks variantHooks) {
        Objects.requireNonNull(variantHooks, "variantHooks");
        this.clock = System::currentTimeMillis;
        DocumentStore documents = new FileDocumentStore(new File(context.getFilesDir(), "ai"));
        DocumentStore secretDocuments =
                new FileDocumentStore(new File(context.getNoBackupFilesDir(), "ai"));
        SecretStore encryptedSecrets = new EncryptedSecretStore(secretDocuments, new KeystoreSecretCipher());
        SecretStore secrets = variantHooks.allowSeededDevSecrets()
                ? new SeededSecretStore(
                        encryptedSecrets,
                        Map.of(
                                EncryptedCredentialStore.voiceAlias(AiVoiceModel.CHATGPT),
                                BUILTIN_CHATGPT_VOICE_API_KEY,
                                EncryptedCredentialStore.voiceAlias(AiVoiceModel.QWEN),
                                BUILTIN_QWEN_VOICE_API_KEY))
                : encryptedSecrets;
        this.credentials = new EncryptedCredentialStore(secrets);
        this.settings = new AiSettingsRepositoryImpl(
                documents, secrets, new AiSettingsJson(), executors.settingsPersistence());
        this.ids = () -> UUID.randomUUID().toString();
        this.settingsOperation = executors.settingsOperation();
        this.realtimeFetch = executors.realtimeFetch();
        this.audioRouter = new AndroidAudioRouter(context);
        Context appContext = context.getApplicationContext();
        this.albumImageSaver = (imageBytes, caption) -> {
            AlbumImageSaver.SaveResult saved = AlbumImageSaver.saveJpegToAlbum(appContext, imageBytes, caption);
            return new AiAlbumImageSaver.SaveResult(
                    saved.saved(), saved.albumName(), saved.mediaUri(), saved.errorReason());
        };
        this.proactiveNotificationPort = new ProactiveNotificationHost(appContext);
        this.agentProviders = new AgentPlatformProviders(
                context,
                settings,
                credentials,
                new AndroidVoiceCapture(context),
                mediaUsage -> new AndroidAudioPlayback(audioRouter, mediaUsage),
                audioRouter,
                audioRouter,
                albumImageSaver,
                new AgentPlatformProviders.PersistenceCallbacks() {
                    @Override
                    public void persistTurnPolicy(@NonNull VoiceTurnPolicy turnPolicy) {
                        try {
                            settings.update(cur -> cur.withVoice(cur.voice().withTurnPolicy(turnPolicy)));
                        } catch (RuntimeException ignored) {
                        }
                    }

                    @NonNull
                    @Override
                    public String persistVoiceModel(@NonNull AiVoiceModel model) {
                        AiSettings updated = AiSettings.EMPTY;
                        try {
                            AiSettings next = settings.update(cur -> cur.withVoice(cur.voice().withModel(model)));
                            if (next != null) {
                                updated = next;
                            }
                        } catch (RuntimeException ignored) {
                        }
                        return updated.voice().resolvedRealtimeModel();
                    }
                },
                endpoints,
                variantHooks.audioStreamInterceptor(),
                variantHooks.visualFrameInterceptor());
    }

    @NonNull
    public ViewModelProvider.Factory factory() {
        return factory;
    }

    @NonNull
    public AiSettingsRepository settingsRepository() {
        return settings;
    }

    @NonNull
    public AgentPlatformProviders agentProviders() {
        return agentProviders;
    }

    @NonNull
    public AiAlbumImageSaver albumImageSaver() {
        return albumImageSaver;
    }

    @NonNull
    public ProactiveNotificationPort proactiveNotificationPort() {
        return proactiveNotificationPort;
    }

    @NonNull
    public AiHistoryViewModel historyViewModel() {
        return new AiHistoryViewModel(agentProviders.textChat(), clock, new AiHistoryUiMapper());
    }

    public void close() {
        audioRouter.close();
    }

    private final class Factory implements ViewModelProvider.Factory {

        @NonNull
        @Override
        public <T extends ViewModel> T create(@NonNull Class<T> modelClass, @NonNull CreationExtras extras) {
            if (AiChatViewModel.class.equals(modelClass)) {
                return modelClass.cast(new AiChatViewModel(
                        agentProviders.textChat(), agentProviders.control(), new AiChatUiMapper()));
            }
            if (AiCallViewModel.class.equals(modelClass)) {
                return modelClass.cast(new AiCallViewModel(
                        agentProviders.realtime(),
                        new MainThreadTicker(),
                        new LoadAiSettings(settings),
                        new ObserveAiSettings(settings),
                        audioRouter));
            }
            if (AiVoiceModelSelectViewModel.class.equals(modelClass)) {
                return modelClass.cast(new AiVoiceModelSelectViewModel(
                        new LoadAiSettings(settings),
                        new ObserveAiSettings(settings),
                        new SaveAiSettings(settings),
                        agentProviders.control(),
                        agentProviders.realtime()));
            }
            if (AiAgentSettingsViewModel.class.equals(modelClass)) {
                return modelClass.cast(new AiAgentSettingsViewModel(
                        new LoadAiSettings(settings),
                        new ObserveAiSettings(settings),
                        new ObserveAiSettingsPersistence(settings),
                        new SaveAiSettings(settings),
                        new AiAgentSettingsUiMapper()));
            }
            if (AiSettingsViewModel.class.equals(modelClass)) {
                return modelClass.cast(new AiSettingsViewModel(
                        new LoadAiSettings(settings), new ObserveAiSettings(settings),
                        new ObserveAiSettingsPersistence(settings),
                        new FetchVoiceModels(settings, agentProviders.voiceModelGateway(), credentials),
                        new SaveAiSettings(settings),
                        realtimeFetch,
                        new LoadPlatformTemplates(agentProviders.platformCatalog()),
                        new SaveVoiceApiKey(settings),
                        new AiSettingsUiMapper()));
            }
            if (AiPlatformViewModel.class.equals(modelClass)) {
                return modelClass.cast(new AiPlatformViewModel(
                        new LoadAiSettings(settings), new ObserveAiSettings(settings),
                        new LoadPlatformTemplates(agentProviders.platformCatalog()),
                        new SavePlatform(settings, agentProviders.platformCatalog(), new AiApiKeyPolicy(),
                                new AiBaseUrlPolicy(agentProviders.platformCatalog()), ids),
                        new FetchPlatformModels(settings, agentProviders.modelGateway(), clock),
                        new AddManualModel(settings, new AiModelIdPolicy()),
                        new RemoveModel(settings), new SelectModel(settings),
                        new RunSpeedTest(settings, agentProviders.speedTestGateway(), clock),
                        new RemovePlatform(settings),
                        settingsOperation, new AiPlatformUiMapper()));
            }
            throw new IllegalArgumentException("Unknown model: " + modelClass.getName());
        }
    }
}
