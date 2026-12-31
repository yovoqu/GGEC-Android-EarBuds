package com.ggec.iot.provider.biz_agent;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.agent.AgentControlPort;
import com.ggec.iot.domain.ai.agent.AgentRealtimePort;
import com.ggec.iot.domain.ai.agent.AgentRealtimeSnapshot;
import com.ggec.iot.domain.ai.agent.AgentRealtimeView;
import com.ggec.iot.domain.ai.agent.AgentTextChatPort;
import com.ggec.iot.domain.ai.agent.AgentTurnView;
import com.ggec.iot.domain.ai.agent.DeviceSignalBridgePort;
import com.ggec.iot.domain.ai.model.AiSettings;
import com.ggec.iot.domain.ai.model.AiVoiceModel;
import com.ggec.iot.domain.ai.port.AiAudioCapture;
import com.ggec.iot.domain.ai.port.AiAudioFocusPort;
import com.ggec.iot.domain.ai.port.AiAudioPlayback;
import com.ggec.iot.domain.ai.port.AiAudioRoutePort;
import com.ggec.iot.domain.ai.port.AiCredentialStore;
import com.ggec.iot.domain.ai.port.AiModelGateway;
import com.ggec.iot.domain.ai.port.AiPlatformCatalog;
import com.ggec.iot.domain.ai.port.AiSettingsRepository;
import com.ggec.iot.domain.ai.port.AiSpeedTestGateway;
import com.ggec.iot.domain.ai.port.AiVoiceModelGateway;
import com.ggec.iot.domain.ai.port.Subscription;
import com.ggec.iot.domain.ai.session.AgentSessionOrchestrator;
import com.ggec.iot.domain.ai.session.DeviceNodeFederation;
import com.ggec.iot.domain.ai.voice.VoiceTurnPolicy;
import com.ggec.iot.domain.device.port.AgentEndpointPort;
import com.ggec.iot.domain.diagnostics.AppLog;
import com.ggec.iot.provider.biz_agent.catalog.AgentCatalogAdapter;
import com.ggec.iot.provider.biz_agent.catalog.AgentValueMapper;
import com.ggec.iot.provider.biz_agent.catalog.AppModelPoolAdapter;
import com.ggec.iot.provider.biz_agent.chat.TextChatAdapter;
import com.ggec.iot.provider.biz_agent.governance.AgentControlAdapter;
import com.ggec.iot.provider.biz_agent.node.AgentMediaAdapter;
import com.ggec.iot.provider.biz_agent.node.DeviceNodeBridgeAdapter;
import com.ggec.iot.provider.biz_agent.realtime.RealtimeChannelAdapter;
import com.ggec.iot.provider.biz_agent.runtime.AgentRuntimeAssembler;
import com.yovo.biz_agent.YoAgentPlatform;
import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentRuntimeSnapshot;
import com.yovo.biz_agent.model.session.AgentSessionSnapshot;
import com.yovo.biz_agent.model.session.AgentSessionSummary;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.wakeup.WakeupStandbyStatus;

import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * {@code :biz_agent} 在 {@code :app} 中的唯一公开组合门面（仅由 {@code wiring/AiGraph} 装配）：
 * <ul>
 *   <li>全部子职责按包隔离在 {@code runtime / realtime / chat / node / governance / catalog} 六个薄适配包内；</li>
 *   <li>全部实时会话状态机、多设备节点联邦与持久化副作用回调统一收口在纯 Java 领域层
 *       {@link AgentSessionOrchestrator} + {@link DeviceNodeFederation}，Provider 层保持零写盘纯翻译。</li>
 * </ul>
 */
public final class AgentPlatformProviders {

    public static final String HOST_DISPLAY_NAME = AgentRuntimeAssembler.HOST_DISPLAY_NAME;

    /** 持久化副作用由装配根注入 Domain 用例执行，严禁 Provider 层直接写盘。 */
    public interface PersistenceCallbacks {
        void persistTurnPolicy(@NonNull VoiceTurnPolicy turnPolicy);

        @NonNull
        String persistVoiceModel(@NonNull AiVoiceModel model);
    }

    private final YoAgentPlatform platform;
    private final AppModelPoolAdapter modelPool;
    private final DeviceNodeBridgeAdapter nodeBridge;
    private final RealtimeChannelAdapter realtimeChannel;
    private final AgentSessionOrchestrator orchestrator;
    private final DeviceSignalBridgePort deviceSignalBridge;
    private final TextChatAdapter textChatAdapter;
    private final AgentControlAdapter controlAdapter;
    private final AgentCatalogAdapter catalogAdapter;
    private final AgentSubscription runtimeSub;
    private final Subscription settingsSub;
    private volatile boolean closed;

    private final RealtimePublishSignature lastRealtimePublishSignature = new RealtimePublishSignature();
    private final RealtimeTurnsMemoizer realtimeTurnsMemoizer = new RealtimeTurnsMemoizer();
    private final TextPublishSignature lastTextPublishSignature = new TextPublishSignature();
    private volatile AiSettings latestSettings = AiSettings.EMPTY;

    private static final class RealtimeTurnsMemoizer {
        @Nullable
        private List<AgentMessage> lastMessagesRef;
        @Nullable
        private String lastLiveUserText;
        @Nullable
        private String lastLiveAssistantText;
        @Nullable
        private List<AgentTurnView> cachedTurns;

        @NonNull
        synchronized AgentRealtimeSnapshot map(@NonNull AgentRuntimeSnapshot raw) {
            AgentSessionSnapshot session = raw.activeRealtimeSession();
            if (session == null) {
                clear();
                return AgentValueMapper.mapRealtimeSnapshot(raw, null);
            }
            List<AgentTurnView> reusable = null;
            if (cachedTurns != null
                    && lastMessagesRef == session.messages()
                    && Objects.equals(lastLiveUserText, session.liveUserText())
                    && Objects.equals(lastLiveAssistantText, session.liveAssistantText())) {
                reusable = cachedTurns;
            }
            AgentRealtimeSnapshot mapped = AgentValueMapper.mapRealtimeSnapshot(raw, reusable);
            AgentRealtimeView mappedRt = mapped.activeRealtime();
            if (reusable == null && mappedRt != null) {
                lastMessagesRef = session.messages();
                lastLiveUserText = session.liveUserText();
                lastLiveAssistantText = session.liveAssistantText();
                cachedTurns = mappedRt.turns();
            }
            return mapped;
        }

        synchronized void clear() {
            lastMessagesRef = null;
            lastLiveUserText = null;
            lastLiveAssistantText = null;
            cachedTurns = null;
        }
    }

    private static final class RealtimePublishSignature {
        boolean initialized;
        boolean lastGlobalEnabled;
        boolean lastNetworkAvailable;
        @Nullable
        WakeupStandbyStatus lastStandbyStatus;
        @Nullable
        AgentSessionSnapshot lastRealtimeSession;
        long lastBeliefVersion = -1L;

        synchronized boolean shouldPublish(@NonNull AgentRuntimeSnapshot raw) {
            boolean changed = !initialized
                    || lastGlobalEnabled != raw.globalEnabled()
                    || lastNetworkAvailable != raw.networkAvailable()
                    || lastStandbyStatus != raw.wakeupStandbyStatus()
                    || lastRealtimeSession != raw.activeRealtimeSession()
                    || lastBeliefVersion != raw.workingBelief().version();
            if (changed) {
                initialized = true;
                lastGlobalEnabled = raw.globalEnabled();
                lastNetworkAvailable = raw.networkAvailable();
                lastStandbyStatus = raw.wakeupStandbyStatus();
                lastRealtimeSession = raw.activeRealtimeSession();
                lastBeliefVersion = raw.workingBelief().version();
            }
            return changed;
        }
    }

    private static final class TextPublishSignature {
        @Nullable
        AgentSessionSnapshot lastTextSession;
        @Nullable
        List<AgentSessionSummary> lastHistory;
        @Nullable
        List<PendingApproval> lastApprovals;
        long lastBeliefVersion = -1L;

        synchronized boolean shouldPublish(@NonNull AgentRuntimeSnapshot raw) {
            boolean changed = lastTextSession != raw.activeTextSession()
                    || !Objects.equals(lastHistory, raw.sessionHistory())
                    || !Objects.equals(lastApprovals, raw.pendingApprovals())
                    || lastBeliefVersion != raw.workingBelief().version();
            if (changed) {
                lastTextSession = raw.activeTextSession();
                lastHistory = raw.sessionHistory();
                lastApprovals = raw.pendingApprovals();
                lastBeliefVersion = raw.workingBelief().version();
            }
            return changed;
        }
    }

    public AgentPlatformProviders(
            @NonNull Context context,
            @NonNull AiSettingsRepository settingsRepository,
            @NonNull AiCredentialStore credentialStore,
            @NonNull AiAudioCapture phoneMicCapture,
            @NonNull Function<Boolean, AiAudioPlayback> playbackFactory,
            @NonNull AiAudioRoutePort audioRoutePort,
            @NonNull AiAudioFocusPort audioFocusPort,
            @NonNull PersistenceCallbacks persistenceCallbacks,
            @NonNull List<AgentEndpointPort> endpoints) {
        Objects.requireNonNull(settingsRepository, "settingsRepository");
        Objects.requireNonNull(persistenceCallbacks, "persistenceCallbacks");

        this.modelPool = new AppModelPoolAdapter(settingsRepository, credentialStore);
        this.platform = AgentRuntimeAssembler.assemble(context, modelPool, audioFocusPort, endpoints);
        this.modelPool.attachCatalog(this.platform.catalog());

        AgentMediaAdapter mediaAdapter = new AgentMediaAdapter(phoneMicCapture, playbackFactory, audioRoutePort);
        this.nodeBridge = new DeviceNodeBridgeAdapter(platform.extensions(), endpoints);
        this.controlAdapter = new AgentControlAdapter(
                platform.models(),
                platform.governance(),
                platform.runs(),
                platform.memory(),
                platform.skills(),
                platform.mcp(),
                endpoints);
        this.catalogAdapter = new AgentCatalogAdapter(platform.catalog(), credentialStore);
        this.realtimeChannel = new RealtimeChannelAdapter(
                platform.realtime(),
                platform.governance(),
                platform.wakeup(),
                mediaAdapter);

        DeviceNodeFederation federation = new DeviceNodeFederation(endpoints);
        Supplier<AiSettings> settingsSupplier = () -> latestSettings;
        this.orchestrator = new AgentSessionOrchestrator(
                federation,
                realtimeChannel,
                settingsSupplier,
                new AgentSessionOrchestrator.HostCallbacks() {
                    @Override
                    public void onPersistTurnPolicy(@NonNull VoiceTurnPolicy turnPolicy) {
                        persistenceCallbacks.persistTurnPolicy(turnPolicy);
                    }

                    @NonNull
                    @Override
                    public String onPersistVoiceModel(@NonNull AiVoiceModel model) {
                        return persistenceCallbacks.persistVoiceModel(model);
                    }

                    @Override
                    public void onDeviceAvailabilityChanged() {
                        controlAdapter.notifyDeviceSwitchAvailabilityChanged();
                    }

                    @Override
                    public void onGlobalEnabledSyncedFromEndpoint(boolean enabled) {
                        controlAdapter.syncGlobalEnabledFromEndpoint(enabled);
                    }
                });
        this.realtimeChannel.attachWakeupCallbacks(this.orchestrator);

        this.deviceSignalBridge = (endpoint, event) -> {
            if (event instanceof AgentEndpointPort.EndpointEvent.Disconnected) {
                nodeBridge.clearEndpoint(endpoint.endpointId());
            } else if (event instanceof AgentEndpointPort.EndpointEvent.Connected
                    || event instanceof AgentEndpointPort.EndpointEvent.ToolsChanged) {
                nodeBridge.syncEndpoint(endpoint);
            } else if (endpoint.isConnected() && (endpoint.deviceSkill() != null || !endpoint.tools().isEmpty())) {
                nodeBridge.syncEndpoint(endpoint);
            }
            orchestrator.onEndpointEvent(endpoint, event);
        };
        this.textChatAdapter = new TextChatAdapter(platform.conversations(), platform.governance());

        if (settingsRepository.ready()) {
            try {
                AiSettings loaded = settingsRepository.load();
                if (loaded != null) {
                    this.latestSettings = loaded;
                }
            } catch (RuntimeException ex) {
                AppLog.w("AgentPlatformProviders", "Failed to load ready AiSettings", ex);
            }
        } else {
            settingsRepository.loadAsync().whenComplete((loaded, failure) -> {
                if (failure != null) {
                    AppLog.w("AgentPlatformProviders", "Async initial AiSettings load failed", failure);
                    return;
                }
                if (!closed && loaded != null && latestSettings == AiSettings.EMPTY) {
                    latestSettings = loaded;
                    modelPool.invalidateCache();
                    textChatAdapter.publish(platform.governance().snapshot(), loaded);
                }
            });
        }

        this.settingsSub = settingsRepository.observe(s -> {
            AiSettings previous = latestSettings;
            latestSettings = s;
            modelPool.invalidateCache();
            orchestrator.onVoiceSettingsChanged(previous, s);
            textChatAdapter.publish(platform.governance().snapshot(), s);
        });
        this.runtimeSub = platform.governance().observe(raw -> {
            controlAdapter.onRuntimeSnapshot(raw);
            if (lastRealtimePublishSignature.shouldPublish(raw)) {
                orchestrator.onRuntimeSnapshot(realtimeTurnsMemoizer.map(raw));
            }
            if (lastTextPublishSignature.shouldPublish(raw)) {
                textChatAdapter.publish(raw, latestSettings);
            }
        });
    }

    @NonNull
    public AgentRealtimePort realtime() {
        return orchestrator;
    }

    @NonNull
    public AgentTextChatPort textChat() {
        return textChatAdapter;
    }

    @NonNull
    public AgentControlPort control() {
        return controlAdapter;
    }

    @NonNull
    public DeviceSignalBridgePort deviceBridge() {
        return deviceSignalBridge;
    }

    @NonNull
    public AiPlatformCatalog platformCatalog() {
        return catalogAdapter;
    }

    @NonNull
    public AiModelGateway modelGateway() {
        return catalogAdapter;
    }

    @NonNull
    public AiVoiceModelGateway voiceModelGateway() {
        return catalogAdapter;
    }

    @NonNull
    public AiSpeedTestGateway speedTestGateway() {
        return catalogAdapter;
    }

    public void close() {
        closed = true;
        runtimeSub.cancel();
        settingsSub.cancel();
        realtimeTurnsMemoizer.clear();
        realtimeChannel.clear();
        nodeBridge.clearAll();
        orchestrator.clear();
        textChatAdapter.clear();
        controlAdapter.clear();
        platform.close();
    }
}
