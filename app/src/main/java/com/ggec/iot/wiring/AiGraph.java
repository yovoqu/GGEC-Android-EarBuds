package com.ggec.iot.wiring;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.lifecycle.ViewModel;
import androidx.lifecycle.ViewModelProvider;
import androidx.lifecycle.viewmodel.CreationExtras;

import com.ggec.iot.BuildConfig;
import com.ggec.iot.provider.lib_ai.platform.LibAiProvider;
import com.ggec.iot.data.ai.conversation.AiConversationRepositoryImpl;
import com.ggec.iot.provider.lib_ai.chat.LibAiChatGateway;
import com.ggec.iot.provider.lib_ai.platform.LibAiClientPool;
import com.ggec.iot.provider.lib_ai.platform.LibAiModelGateway;
import com.ggec.iot.provider.lib_ai.platform.LibAiPlatformCatalog;
import com.ggec.iot.provider.lib_ai.chat.LibAiSpeedTestGateway;
import com.ggec.iot.provider.lib_ai.platform.LibAiVoiceModelGateway;
import com.ggec.iot.data.ai.json.AiConversationJson;
import com.ggec.iot.data.ai.json.AiSettingsJson;
import com.ggec.iot.data.ai.settings.AiSettingsRepositoryImpl;
import com.ggec.iot.data.ai.store.EncryptedCredentialStore;
import com.ggec.iot.data.ai.store.EncryptedSecretStore;
import com.ggec.iot.data.ai.store.SecretStore;
import com.ggec.iot.data.ai.store.SeededSecretStore;
import com.ggec.iot.data.store.DocumentStore;
import com.ggec.iot.data.store.FileDocumentStore;
import com.ggec.iot.provider.lib_ai.realtime.RealtimeLinkAdapter;
import com.ggec.iot.data.ai.voice.DeviceStreamAudioCapture;
import com.ggec.iot.data.ai.voice.RealtimeVoiceSession;
import com.ggec.iot.data.ai.voice.SwitchableAudioCapture;
import com.ggec.iot.domain.ai.chat.AiChatSession;
import com.ggec.iot.domain.ai.model.AiAudioTransportMode;
import com.ggec.iot.domain.ai.model.AiVoiceModel;
import com.ggec.iot.domain.ai.policy.AiApiKeyPolicy;
import com.ggec.iot.domain.ai.policy.AiBaseUrlPolicy;
import com.ggec.iot.domain.ai.policy.AiModelIdPolicy;
import com.ggec.iot.domain.ai.port.AiAudioCapture;
import com.ggec.iot.domain.ai.port.AiClock;
import com.ggec.iot.domain.ai.port.AiConversationRepository;
import com.ggec.iot.domain.ai.port.AiCredentialStore;
import com.ggec.iot.domain.ai.port.AiIdGenerator;
import com.ggec.iot.domain.ai.port.AiSettingsRepository;
import com.ggec.iot.domain.ai.port.AiToolRuntime;
import com.ggec.iot.domain.device.port.DeviceAiPort;
import com.ggec.iot.platform.ai.DeviceAiSessionCoordinator;
import com.ggec.iot.domain.ai.usecase.AddManualModel;
import com.ggec.iot.domain.ai.usecase.FetchPlatformModels;
import com.ggec.iot.domain.ai.usecase.FetchVoiceModels;
import com.ggec.iot.domain.ai.usecase.ListConversations;
import com.ggec.iot.domain.ai.usecase.LoadAiSettings;
import com.ggec.iot.domain.ai.usecase.LoadPlatformTemplates;
import com.ggec.iot.domain.ai.usecase.ObserveAiSettings;
import com.ggec.iot.domain.ai.usecase.ObserveAiSettingsPersistence;
import com.ggec.iot.domain.ai.usecase.RemoveModel;
import com.ggec.iot.domain.ai.usecase.RemovePlatform;
import com.ggec.iot.domain.ai.usecase.RunSpeedTest;
import com.ggec.iot.domain.ai.usecase.SaveAiSettings;
import com.ggec.iot.domain.ai.usecase.SaveVoiceApiKey;
import com.ggec.iot.domain.ai.usecase.SavePlatform;
import com.ggec.iot.domain.ai.usecase.SelectModel;
import com.ggec.iot.platform.ai.KeystoreSecretCipher;
import com.ggec.iot.platform.ai.voice.AndroidAudioPlayback;
import com.ggec.iot.platform.ai.voice.AndroidAudioRouter;
import com.ggec.iot.platform.ai.voice.AndroidVoiceCapture;
import com.ggec.iot.ui.ai.call.AiCallViewModel;
import com.ggec.iot.ui.ai.call.AiVoiceModelSelectViewModel;
import com.ggec.iot.ui.ai.call.AiVoiceSessionFactory;
import com.ggec.iot.ui.ai.chat.AiChatUiMapper;
import com.ggec.iot.ui.ai.chat.AiChatViewModel;
import com.ggec.iot.ui.ai.history.AiHistoryUiMapper;
import com.ggec.iot.ui.ai.history.AiHistoryViewModel;
import com.ggec.iot.ui.ai.settings.AiPlatformUiMapper;
import com.ggec.iot.ui.ai.settings.AiPlatformViewModel;
import com.ggec.iot.ui.ai.settings.AiSettingsUiMapper;
import com.ggec.iot.ui.ai.settings.AiSettingsViewModel;

import java.io.File;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;

/**
 * AI 功能的装配根：应用里只有一份，创建存储、网关和对话会话，再按需造出对话页的 ViewModel。
 * 对话会话和设置仓库必须是应用级单例——生成过程不能因为界面销毁而中断。
 *
 * <p>整个 AI 功能里只有这里知道各层的具体实现：音频输入源目录、播放、实时链路都在此装配并注入端口。</p>
 */
public final class AiGraph {

    /** 首次运行自动种入的内置 ChatGPT API Key（来自 local.properties 的 OPENAI_API_KEY，经 BuildConfig 注入），用户可在 AI 设置页中修改或清除。 */
    private static final String BUILTIN_CHATGPT_VOICE_API_KEY = BuildConfig.OPENAI_API_KEY;

    private final AiSettingsRepository settings;
    private final AiCredentialStore credentials;
    private final AiConversationRepository conversations;
    private final AiChatSession session;
    private final Context context;
    private final AiClock clock;
    private final Executor voiceState;
    /** 语音会话的定时器：由装配根持有，会话只取消自己的定时任务。 */
    private final ScheduledExecutorService voiceTimer;
    /** 历史列表读取单独一条串行执行器；不与会话写盘、网络或音频线程共享。 */
    private final Executor historyIo;
    private final Executor settingsOperation;
    private final Executor realtimeFetch;
    private final DocumentStore documents;
    private final LibAiClientPool clients;
    private final LibAiPlatformCatalog catalog = new LibAiPlatformCatalog();
    private final AndroidAudioRouter audioRouter;
    private final AiIdGenerator ids;
    private final ViewModelProvider.Factory factory = new Factory();
    @androidx.annotation.Nullable
    private volatile DeviceAiSessionCoordinator deviceAiCoordinator;

    public AiGraph(@NonNull Context context, @NonNull AppExecutors executors) {
        this.context = context;
        LibAiProvider.bootstrap(context);
        AiClock clock = System::currentTimeMillis;
        this.clock = clock;
        this.voiceState = executors.voiceState();
        this.voiceTimer = executors.voiceTimer();
        this.historyIo = executors.historyIo();
        this.documents = new FileDocumentStore(new File(context.getFilesDir(), "ai"));
        // 密钥文档放在 noBackup 根：它不参与备份，恢复出厂后 Keystore 里的密钥也没了，
        // 备份里的密文只会变成解不开的残片。
        DocumentStore secretDocuments =
                new FileDocumentStore(new File(context.getNoBackupFilesDir(), "ai"));
        SecretStore secrets = new SeededSecretStore(
                new EncryptedSecretStore(secretDocuments, new KeystoreSecretCipher()),
                Map.of(EncryptedCredentialStore.voiceAlias(AiVoiceModel.CHATGPT),
                        BUILTIN_CHATGPT_VOICE_API_KEY));
        this.credentials = new EncryptedCredentialStore(secrets);
        settings = new AiSettingsRepositoryImpl(
                documents, secrets, new AiSettingsJson(), executors.settingsPersistence());
        conversations = new AiConversationRepositoryImpl(documents, new AiConversationJson());

        clients = new LibAiClientPool(executors.aiCallbacks());
        ids = () -> UUID.randomUUID().toString();
        session = new AiChatSession(settings, conversations, new LibAiChatGateway(clients, credentials), clock, ids,
                executors.chatState());
        this.settingsOperation = executors.settingsOperation();
        this.realtimeFetch = executors.realtimeFetch();
        this.audioRouter = new AndroidAudioRouter(context);
    }

    /** 创建对话页的 ViewModel。 */
    @NonNull
    public ViewModelProvider.Factory factory() {
        return factory;
    }

    /** 历史面板要用的两个东西：会话本身（所有会话操作在它上面）与列表读取用例。 */
    @NonNull
    public AiChatSession chatSession() {
        return session;
    }

    @NonNull
    public ListConversations listConversations() {
        return new ListConversations(conversations);
    }

    /** 每次打开历史面板创建一份页面级 ViewModel；面板关闭时由面板释放。 */
    @NonNull
    public AiHistoryViewModel historyViewModel() {
        return new AiHistoryViewModel(session, listConversations(), historyIo,
                clock, new AiHistoryUiMapper());
    }

    private AiChatViewModel newChatViewModel() {
        return new AiChatViewModel(session, new AiChatUiMapper());
    }

    /** 注入设备 AI 会话协调器（由 {@link AppContainer} 在装配期绑定）。 */
    public void attachDeviceAiCoordinator(@NonNull DeviceAiSessionCoordinator coordinator) {
        this.deviceAiCoordinator = coordinator;
    }

    @androidx.annotation.Nullable
    public DeviceAiSessionCoordinator deviceAiCoordinator() {
        return deviceAiCoordinator;
    }

    /**
     * 通话页的会话工厂：根据当前活跃设备的 {@link AiAudioTransportMode} 自动选择
     * 系统通信麦（HFP）或设备私有协议音频流（如 AI 吊坠），并注入该设备的 Function Calling 工具。
     */
    @NonNull
    public AiVoiceSessionFactory voiceSessions() {
        return initialDuplex -> {
            DeviceAiSessionCoordinator coordinator = deviceAiCoordinator;
            DeviceAiPort activePort = coordinator != null ? coordinator.activeSessionPort() : null;
            boolean privateStream = activePort != null
                    && activePort.audioTransportMode() == AiAudioTransportMode.DEVICE_PRIVATE_STREAM;
            AiAudioCapture capture = privateStream
                    ? new SwitchableAudioCapture(
                            new DeviceStreamAudioCapture(activePort),
                            new AndroidVoiceCapture(context))
                    : new AndroidVoiceCapture(context);
            AiToolRuntime toolRuntime = coordinator != null
                    ? coordinator.activeToolRuntime()
                    : AiToolRuntime.NONE;
            return new RealtimeVoiceSession(
                    settings,
                    credentials,
                    capture,
                    audioRouter,
                    new AndroidAudioPlayback(audioRouter, privateStream),
                    new RealtimeLinkAdapter(),
                    toolRuntime,
                    !privateStream,
                    clock,
                    voiceState,
                    voiceTimer,
                    initialDuplex,
                    session.recentVoiceContext(8),
                    session::importVoiceTurns);
        };
    }

    private final class Factory implements ViewModelProvider.Factory {

        @NonNull
        @Override
        public <T extends ViewModel> T create(@NonNull Class<T> modelClass, @NonNull CreationExtras extras) {
            if (AiChatViewModel.class.equals(modelClass)) {
                return modelClass.cast(newChatViewModel());
            }
            if (AiCallViewModel.class.equals(modelClass)) {
                return modelClass.cast(new AiCallViewModel(
                        voiceSessions(),
                        new MainThreadTicker(),
                        new LoadAiSettings(settings),
                        new ObserveAiSettings(settings),
                        audioRouter));
            }
            if (AiVoiceModelSelectViewModel.class.equals(modelClass)) {
                return modelClass.cast(new AiVoiceModelSelectViewModel(
                        new LoadAiSettings(settings),
                        new ObserveAiSettings(settings),
                        new SaveAiSettings(settings)));
            }
            if (AiSettingsViewModel.class.equals(modelClass)) {
                return modelClass.cast(new AiSettingsViewModel(
                        new LoadAiSettings(settings), new ObserveAiSettings(settings),
                        new ObserveAiSettingsPersistence(settings),
                        new FetchVoiceModels(settings, new LibAiVoiceModelGateway(), credentials),
                        new SaveAiSettings(settings),
                        realtimeFetch,
                        new LoadPlatformTemplates(catalog),
                        new SaveVoiceApiKey(settings),
                        new AiSettingsUiMapper()));
            }
            if (AiPlatformViewModel.class.equals(modelClass)) {
                return modelClass.cast(new AiPlatformViewModel(
                        new LoadAiSettings(settings), new ObserveAiSettings(settings),
                        new LoadPlatformTemplates(catalog),
                        new SavePlatform(settings, catalog, new AiApiKeyPolicy(),
                                new AiBaseUrlPolicy(catalog), ids),
                        new FetchPlatformModels(settings, new LibAiModelGateway(clients, credentials), clock),
                        new AddManualModel(settings, new AiModelIdPolicy()),
                        new RemoveModel(settings), new SelectModel(settings),
                        new RunSpeedTest(settings, new LibAiSpeedTestGateway(clients, credentials), clock),
                        new RemovePlatform(settings),
                        settingsOperation, new AiPlatformUiMapper()));
            }
            throw new IllegalArgumentException("Unknown model: " + modelClass.getName());
        }
    }
}
