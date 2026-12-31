package com.ggec.iot.ui.ai.call;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import com.ggec.iot.domain.ai.agent.AgentRealtimePort;
import com.ggec.iot.domain.ai.agent.AgentRealtimeSnapshot;
import com.ggec.iot.domain.ai.agent.AgentRealtimeView;
import com.ggec.iot.domain.ai.agent.AgentTurnView;
import com.ggec.iot.domain.ai.agent.AgentUiActivity;
import com.ggec.iot.domain.ai.model.AiAudioInputSource;
import com.ggec.iot.domain.ai.model.AiProcessDisplayMode;
import com.ggec.iot.domain.ai.model.AiSettings;
import com.ggec.iot.domain.ai.model.AiVoiceModel;
import com.ggec.iot.domain.ai.port.AiAudioRoute;
import com.ggec.iot.domain.ai.port.AiAudioRoutePort;
import com.ggec.iot.domain.ai.port.AiAudioRouteSnapshot;
import com.ggec.iot.domain.ai.port.Subscription;
import com.ggec.iot.domain.ai.usecase.LoadAiSettings;
import com.ggec.iot.domain.ai.usecase.ObserveAiSettings;
import com.ggec.iot.domain.ai.voice.VoiceTurnPolicy;
import com.ggec.iot.ui.ai.call.subtitle.AiSubtitleItem;
import com.ggec.iot.ui.ai.call.subtitle.AiSubtitleMapper;
import com.yovo.lib_common.event.OneShotLiveData;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * 通话页 ViewModel：严格单向数据流，零 {@code R.string} 引用：
 * <ul>
 *   <li>使用单一 {@link AttachState} 收敛会话附着生命周期，消除多重重叠布尔标志；</li>
 *   <li>即便在空闲态也响应外部物理键拉起的活跃会话快照；</li>
 *   <li>{@link AiCallUiState.Phase#PAUSED} 期间冻结通话计时器；</li>
 *   <li>一次性提示以结构化 {@link Notice} 枚举发出，文案由 Activity 层解析。</li>
 * </ul>
 */
public final class AiCallViewModel extends ViewModel {

    public interface Ticker {
        void post(@NonNull Runnable r);
        void postDelayed(@NonNull Runnable r, long delayMs);
        void removeCallbacks(@NonNull Runnable r);
    }

    /** 结构化一次性界面提示（零 Android 资源 ID 耦合）。 */
    public enum Notice {
        TURN_POLICY_BARGE_IN,
        TURN_POLICY_TURN_BY_TURN
    }

    private enum AttachState {
        IDLE,
        CONNECTING_ATTACHED,
        LIVE_ATTACHED,
        DETACHED
    }

    private final AgentRealtimePort realtimePort;
    private final Ticker ticker;
    private final AiAudioRoutePort audioRoutePort;
    private final Subscription settingsSubscription;
    private final Subscription hostSubscription;
    private final AiAudioRoutePort.Observer routeObserver = this::onAudioRouteChanged;

    private final MutableLiveData<AiCallUiState> uiState =
            new MutableLiveData<>(AiCallUiState.idle(VoiceTurnPolicy.defaultMode()));
    private final OneShotLiveData<Notice> notices = new OneShotLiveData<>();

    private AttachState attachState = AttachState.IDLE;
    private AiAudioInputSource selectedInputSource;
    private boolean userModifiedTurnPolicy;
    private boolean settingsHydrated;
    private long activeSessionStartedAtMs;
    private long pausedSinceMs;
    private long accumulatedPausedMs;
    @Nullable
    private List<AgentTurnView> lastSubtitleSourceTurns;
    @Nullable
    private AiProcessDisplayMode lastSubtitleProcessMode;
    @NonNull
    private List<AiSubtitleItem> cachedSubtitleItems = List.of();

    private final Runnable timerRunnable = new Runnable() {
        @Override
        public void run() {
            AiCallUiState current = requireState(uiState.getValue());
            if (!shouldRunTimer(current)) {
                return;
            }
            int elapsed = computeDurationSeconds(current.durationSeconds() + 1);
            uiState.setValue(current.withDurationSeconds(elapsed));
            ticker.postDelayed(this, 1000L);
        }
    };

    private static boolean shouldRunTimer(@NonNull AiCallUiState state) {
        return state.cloudConnected()
                && state.live()
                && state.phase() != AiCallUiState.Phase.CONNECTING
                && state.phase() != AiCallUiState.Phase.PAUSED;
    }

    private int computeDurationSeconds(int fallbackSeconds) {
        if (activeSessionStartedAtMs <= 0L) {
            return Math.max(0, fallbackSeconds);
        }
        long now = System.currentTimeMillis();
        long activeMs = Math.max(0L, now - activeSessionStartedAtMs - accumulatedPausedMs);
        return (int) (activeMs / 1000L);
    }

    public AiCallViewModel(@NonNull AgentRealtimePort realtimePort,
                           @NonNull Ticker ticker,
                           @NonNull LoadAiSettings loadSettings,
                           @NonNull ObserveAiSettings observeSettings,
                           @NonNull AiAudioRoutePort audioRoutePort) {
        this.realtimePort = Objects.requireNonNull(realtimePort, "realtimePort");
        this.ticker = Objects.requireNonNull(ticker, "ticker");
        this.audioRoutePort = Objects.requireNonNull(audioRoutePort, "audioRoutePort");
        this.audioRoutePort.addObserver(routeObserver);

        boolean privateCapable = this.realtimePort.canUseExternalDeviceAudio();
        this.selectedInputSource = privateCapable
                ? AiAudioInputSource.BLUETOOTH_DEVICE
                : AiAudioInputSource.PHONE_MIC;
        uiState.setValue(requireState(uiState.getValue())
                .withAudioRoute(this.audioRoutePort.snapshot())
                .withPrivateStreamCapable(privateCapable)
                .withInputSource(selectedInputSource));

        this.settingsSubscription = Objects.requireNonNull(observeSettings, "observeSettings")
                .execute(this::onSettings);
        CompletableFuture<AiSettings> initial = Objects.requireNonNull(loadSettings, "loadSettings")
                .executeAsync();
        if (initial.isDone()) {
            if (!initial.isCompletedExceptionally()) {
                AiSettings loaded = initial.getNow(null);
                if (loaded != null) {
                    applySettings(loaded);
                }
            }
        } else {
            initial.whenComplete((loaded, failure) -> {
                if (failure == null && loaded != null) {
                    ticker.post(() -> applySettings(loaded));
                }
            });
        }
        this.hostSubscription = this.realtimePort.observeRealtime(snapshot ->
                ticker.post(() -> onRealtimeSnapshot(snapshot)));
    }

    @NonNull
    public LiveData<AiCallUiState> uiState() {
        return uiState;
    }

    @NonNull
    public LiveData<Notice> notices() {
        return notices;
    }

    public boolean canUseExternalDeviceAudio() {
        return realtimePort.canUseExternalDeviceAudio();
    }

    public boolean hasActiveRealtimeSession() {
        AgentRealtimeView rt = realtimePort.realtimeSnapshot().activeRealtime();
        return rt != null && rt.running();
    }

    public void retry() {
        stopTimer();
        attachState = AttachState.IDLE;
        realtimePort.hangUpVoiceCall();
        start();
    }

    /** 启动或无缝接管当前活着的实时会话（统一 YoBot Personal Agent 原地切换模式，零断连）。 */
    public void start() {
        if (isStarted()) {
            return;
        }
        AiCallUiState current = requireState(uiState.getValue());
        boolean privateCapable = realtimePort.canUseExternalDeviceAudio();
        AgentRealtimeView existing = realtimePort.realtimeSnapshot().activeRealtime();
        boolean alreadyLive = existing != null && existing.running();
        attachState = alreadyLive ? AttachState.LIVE_ATTACHED : AttachState.CONNECTING_ATTACHED;
        VoiceTurnPolicy effectiveTurnPolicy = alreadyLive ? existing.turnPolicy() : current.turnPolicy();
        if (!alreadyLive) {
            uiState.setValue(AiCallUiState.connecting(effectiveTurnPolicy)
                    .withMicMuted(current.micMuted())
                    .withAudioRoute(audioRoutePort.snapshot())
                    .withCaptionsVisible(current.captionsVisible())
                    .withPrivateStreamCapable(privateCapable)
                    .withProcessDisplayMode(current.processDisplayMode())
                    .withInputSource(selectedInputSource)
                    .withActiveVoiceModel(current.activeVoiceModel())
                    .withConfiguredVoiceModels(current.configuredVoiceModels())
                    .withDurationSeconds(0)
                    .withMeter(0f)
                    .withSubtitleItems(List.of()));
        }
        realtimePort.openOrAttachVoiceCall(effectiveTurnPolicy);
        if (current.micMuted()) {
            realtimePort.setVoiceMuted(true);
        }
        if (alreadyLive && existing.cloudConnected() && !existing.paused()
                && existing.activity() != AgentUiActivity.CONNECTING) {
            startTimer();
        } else {
            stopTimer();
        }
    }

    public boolean isStarted() {
        return attachState == AttachState.CONNECTING_ATTACHED || attachState == AttachState.LIVE_ATTACHED;
    }

    public void permissionDenied() {
        AiCallUiState current = requireState(uiState.getValue());
        stopTimer();
        attachState = AttachState.IDLE;
        uiState.setValue(AiCallUiState.permissionDenied(current.turnPolicy())
                .withMicMuted(current.micMuted())
                .withAudioRoute(current.audioRoute())
                .withCaptionsVisible(current.captionsVisible())
                .withPrivateStreamCapable(current.privateStreamCapable())
                .withDurationSeconds(current.durationSeconds())
                .withMeter(0f)
                .withSubtitleItems(List.of()));
    }

    public void setMicMuted(boolean muted) {
        uiState.setValue(requireState(uiState.getValue()).withMicMuted(muted));
        realtimePort.setVoiceMuted(muted);
    }

    public void toggleMicMute() {
        setMicMuted(!requireState(uiState.getValue()).micMuted());
    }

    public void setPaused(boolean paused) {
        if (paused) {
            stopTimer();
        } else if (shouldRunTimer(requireState(uiState.getValue()))) {
            startTimer();
        }
        realtimePort.setVoicePaused(paused);
    }

    public void togglePause() {
        AgentRealtimeView rt = realtimePort.realtimeSnapshot().activeRealtime();
        setPaused(rt == null || !rt.paused());
    }

    public void setInputSource(@NonNull AiAudioInputSource source) {
        Objects.requireNonNull(source, "source");
        if (source != AiAudioInputSource.MUTED) {
            selectedInputSource = source;
        }
        uiState.setValue(requireState(uiState.getValue()).withInputSource(source));
        realtimePort.setAudioInputSource(source);
    }

    public void setAudioRoute(@NonNull AiAudioRoute route) {
        Objects.requireNonNull(route, "route");
        AiCallUiState current = requireState(uiState.getValue());
        if (route == AiAudioRoute.BLUETOOTH && !current.bluetoothAvailable()) {
            return;
        }
        audioRoutePort.selectRoute(route);
    }

    public void setTurnPolicy(@NonNull VoiceTurnPolicy policy) {
        Objects.requireNonNull(policy, "policy");
        userModifiedTurnPolicy = true;
        uiState.setValue(requireState(uiState.getValue()).withTurnPolicy(policy));
        realtimePort.setVoiceTurnPolicy(policy);
    }

    public void toggleTurnPolicy() {
        userModifiedTurnPolicy = true;
        VoiceTurnPolicy next = turnPolicy() == VoiceTurnPolicy.BARGE_IN
                ? VoiceTurnPolicy.TURN_BY_TURN
                : VoiceTurnPolicy.BARGE_IN;
        setTurnPolicy(next);
        notices.setValue(next == VoiceTurnPolicy.BARGE_IN
                ? Notice.TURN_POLICY_BARGE_IN
                : Notice.TURN_POLICY_TURN_BY_TURN);
    }

    @NonNull
    public VoiceTurnPolicy turnPolicy() {
        return requireState(uiState.getValue()).turnPolicy();
    }

    public void toggleCaptions() {
        AiCallUiState current = requireState(uiState.getValue());
        uiState.setValue(current.withCaptionsVisible(!current.captionsVisible()));
    }

    public void switchVoiceModel(@NonNull AiVoiceModel model) {
        Objects.requireNonNull(model, "model");
        AiCallUiState current = requireState(uiState.getValue());
        if (current.activeVoiceModel() == model) {
            return;
        }
        uiState.setValue(current.withActiveVoiceModel(model));
        realtimePort.switchVoiceModel(model);
    }

    public void interrupt() {
        realtimePort.interruptVoice();
    }

    /** 按住中央 AI 形象发起用户即时消息（强制打断当前播报/静默态并开启上行音频采集）。 */
    public void beginInstantMessage() {
        if (!isStarted()) {
            return;
        }
        realtimePort.beginInstantMessage();
    }

    /** 松手提交用户即时消息。 */
    public void commitInstantMessage() {
        if (!isStarted()) {
            return;
        }
        realtimePort.commitInstantMessage();
    }

    /** 上滑或意外取消用户即时消息，丢弃当前音频并恢复原态。 */
    public void cancelInstantMessage() {
        if (!isStarted()) {
            return;
        }
        realtimePort.cancelInstantMessage();
    }

    public void commitTurn() {
        realtimePort.commitVoiceTurn();
    }

    public void sendText(@NonNull String text) {
        Objects.requireNonNull(text, "text");
        realtimePort.sendVoiceText(text);
    }

    /** 退出全屏页但不强行挂断底层持续感知流：如有外设流运行，自动热交回悬浮球陪伴态。 */
    public void detachUi() {
        if (attachState == AttachState.DETACHED) {
            return;
        }
        boolean wasStarted = isStarted();
        attachState = AttachState.DETACHED;
        stopTimer();
        if (wasStarted) {
            realtimePort.releaseVoiceCallUi();
        }
    }

    /** 用户显式点击挂断：彻底结束底层实时会话，呈现静谧 ENDED 态（回到 IDLE 以继续响应物理键唤醒）。 */
    public void hangUp() {
        attachState = AttachState.IDLE;
        stopTimer();
        clearSubtitleMemo();
        activeSessionStartedAtMs = 0L;
        pausedSinceMs = 0L;
        accumulatedPausedMs = 0L;
        realtimePort.hangUpVoiceCall();
        AiCallUiState current = requireState(uiState.getValue());
        if (current.live()) {
            uiState.setValue(current.withNormalEnded(audioRoutePort.snapshot()));
        }
    }

    @Override
    protected void onCleared() {
        audioRoutePort.removeObserver(routeObserver);
        settingsSubscription.cancel();
        hostSubscription.cancel();
        stopTimer();
        clearSubtitleMemo();
        if (isStarted()) {
            attachState = AttachState.DETACHED;
            realtimePort.releaseVoiceCallUi();
        }
    }

    private void onAudioRouteChanged(@NonNull AiAudioRouteSnapshot snapshot) {
        ticker.post(() -> {
            AiCallUiState current = requireState(uiState.getValue());
            if (!Objects.equals(current.audioRoute(), snapshot)) {
                uiState.setValue(current.withAudioRoute(snapshot));
            }
        });
    }

    private void onSettings(@NonNull AiSettings settings) {
        ticker.post(() -> applySettings(settings));
    }

    private void applySettings(@NonNull AiSettings settings) {
        boolean firstHydration = !settingsHydrated;
        settingsHydrated = true;
        AiCallUiState current = requireState(uiState.getValue());
        AiProcessDisplayMode nextProcessMode = settings.preferences().processDisplayMode();
        AiCallUiState next = current
                .withActiveVoiceModel(settings.voice().model())
                .withConfiguredVoiceModels(settings.voice().configuredProviders())
                .withProcessDisplayMode(nextProcessMode);
        if (nextProcessMode != current.processDisplayMode()) {
            AgentRealtimeView rt = realtimePort.realtimeSnapshot().activeRealtime();
            if (rt != null) {
                next = next.withSubtitleItems(mapSubtitleItems(rt.turns(), nextProcessMode));
            }
        }
        VoiceTurnPolicy configured = settings.voice().turnPolicy();
        boolean syncConnectingTurnPolicy = false;
        if (!userModifiedTurnPolicy && current.turnPolicy() != configured) {
            if (!isStarted() && !current.live()) {
                next = next.withTurnPolicy(configured);
            } else if (attachState == AttachState.CONNECTING_ATTACHED && firstHydration) {
                next = next.withTurnPolicy(configured);
                syncConnectingTurnPolicy = true;
            }
        }
        if (!Objects.equals(current, next)) {
            uiState.setValue(next);
        }
        if (syncConnectingTurnPolicy) {
            realtimePort.setVoiceTurnPolicy(configured);
        }
    }

    private void onRealtimeSnapshot(@NonNull AgentRealtimeSnapshot snapshot) {
        AgentRealtimeView rt = snapshot.activeRealtime();
        // 空闲态也感知外部物理按键拉起的活跃会话，避免状态盲区。
        if (attachState == AttachState.IDLE) {
            if (rt != null && rt.running()) {
                attachState = AttachState.LIVE_ATTACHED;
            } else {
                return;
            }
        } else if (attachState == AttachState.DETACHED) {
            return;
        }

        AiCallUiState previous = requireState(uiState.getValue());
        boolean privateCapable = realtimePort.canUseExternalDeviceAudio();
        if (rt == null) {
            // 尚未收到本次 open() 对应的首次活跃会话快照前，忽略中间的 wakeup/idle 空快照。
            if (attachState == AttachState.CONNECTING_ATTACHED) {
                return;
            }
            stopTimer();
            clearSubtitleMemo();
            attachState = AttachState.IDLE;
            if (previous.live()) {
                uiState.setValue(previous.withNormalEnded(audioRoutePort.snapshot()));
            }
            return;
        }
        if (rt.running()) {
            attachState = AttachState.LIVE_ATTACHED;
        }
        if (!privateCapable && selectedInputSource == AiAudioInputSource.BLUETOOTH_DEVICE) {
            selectedInputSource = AiAudioInputSource.PHONE_MIC;
        }
        float level = (rt.activity() == AgentUiActivity.LISTENING
                || rt.activity() == AgentUiActivity.SILENT_LISTENING)
                ? rt.audioLevel() : 0f;
        if (rt.cloudConnected() && rt.startedAtMs() > 0L && rt.startedAtMs() != activeSessionStartedAtMs) {
            activeSessionStartedAtMs = rt.startedAtMs();
            pausedSinceMs = 0L;
            accumulatedPausedMs = 0L;
        }
        int duration = (!rt.cloudConnected() || rt.activity() == AgentUiActivity.CONNECTING)
                ? 0
                : (rt.paused()
                        ? previous.durationSeconds()
                        : computeDurationSeconds(previous.durationSeconds()));
        AiVoiceModel resolvedModel = rt.activeVoiceModel() != null
                ? rt.activeVoiceModel()
                : previous.activeVoiceModel();
        AiCallUiState mapped = AiCallUiState.fromRealtime(
                rt,
                audioRoutePort.snapshot(),
                privateCapable,
                selectedInputSource,
                duration,
                previous.captionsVisible(),
                level,
                mapSubtitleItems(rt.turns(), previous.processDisplayMode()),
                resolvedModel,
                previous.configuredVoiceModels(),
                previous.processDisplayMode());

        if (!mapped.live()) {
            stopTimer();
            attachState = AttachState.IDLE;
            activeSessionStartedAtMs = 0L;
            pausedSinceMs = 0L;
            accumulatedPausedMs = 0L;
        } else if (mapped.phase() == AiCallUiState.Phase.PAUSED) {
            if (pausedSinceMs == 0L) {
                pausedSinceMs = System.currentTimeMillis();
            }
            stopTimer();
        } else if (!shouldRunTimer(mapped)) {
            stopTimer();
        } else if (!shouldRunTimer(previous)) {
            if (pausedSinceMs > 0L) {
                accumulatedPausedMs += Math.max(0L, System.currentTimeMillis() - pausedSinceMs);
                pausedSinceMs = 0L;
            }
            startTimer();
        }
        if (!Objects.equals(previous, mapped)) {
            uiState.setValue(mapped);
        }
    }

    private void startTimer() {
        ticker.removeCallbacks(timerRunnable);
        ticker.postDelayed(timerRunnable, 1000L);
    }

    private void stopTimer() {
        ticker.removeCallbacks(timerRunnable);
    }

    @NonNull
    private List<AiSubtitleItem> mapSubtitleItems(
            @NonNull List<AgentTurnView> turns,
            @NonNull AiProcessDisplayMode processMode) {
        if (lastSubtitleSourceTurns == turns && lastSubtitleProcessMode == processMode) {
            return cachedSubtitleItems;
        }
        List<AiSubtitleItem> mapped = List.copyOf(AiSubtitleMapper.fromAgentTurns(turns, processMode));
        lastSubtitleSourceTurns = turns;
        lastSubtitleProcessMode = processMode;
        cachedSubtitleItems = mapped;
        return mapped;
    }

    private void clearSubtitleMemo() {
        lastSubtitleSourceTurns = null;
        lastSubtitleProcessMode = null;
        cachedSubtitleItems = List.of();
    }

    @NonNull
    private static AiCallUiState requireState(@Nullable AiCallUiState state) {
        if (state == null) {
            throw new IllegalStateException("uiState 由构造期初始化，必不为空");
        }
        return state;
    }
}
