package com.ggec.iot.ui.ai.call;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import com.ggec.iot.R;
import com.ggec.iot.domain.ai.agent.AgentRealtimePort;
import com.ggec.iot.domain.ai.agent.AgentRealtimeSnapshot;
import com.ggec.iot.domain.ai.agent.AgentRealtimeView;
import com.ggec.iot.domain.ai.agent.AgentUiActivity;
import com.ggec.iot.domain.ai.model.AiAudioInputSource;
import com.ggec.iot.domain.ai.model.AiSettings;
import com.ggec.iot.domain.ai.model.AiVoiceModel;
import com.ggec.iot.domain.ai.port.AiAudioRoute;
import com.ggec.iot.domain.ai.port.AiAudioRoutePort;
import com.ggec.iot.domain.ai.port.AiAudioRouteSnapshot;
import com.ggec.iot.domain.ai.port.Subscription;
import com.ggec.iot.domain.ai.usecase.LoadAiSettings;
import com.ggec.iot.domain.ai.usecase.ObserveAiSettings;
import com.ggec.iot.domain.ai.voice.VoiceDuplex;
import com.ggec.iot.ui.ai.call.subtitle.AiSubtitleMapper;
import com.yovo.lib_common.event.OneShotLiveData;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * 通话页 ViewModel：严格单向数据流，仅依赖窄端口 {@link AgentRealtimePort}，
 * 与悬浮球共享底层 `:biz_agent` 同一条活连接并支持零断连热交接。
 */
public final class AiCallViewModel extends ViewModel {

    public interface Ticker {
        void post(@NonNull Runnable r);
        void postDelayed(@NonNull Runnable r, long delayMs);
        void removeCallbacks(@NonNull Runnable r);
    }

    private final AgentRealtimePort realtimePort;
    private final Ticker ticker;
    private final AiAudioRoutePort audioRoutePort;
    private final Subscription settingsSubscription;
    private final Subscription hostSubscription;
    private final AiAudioRoutePort.Observer routeObserver = this::onAudioRouteChanged;

    private final MutableLiveData<AiCallUiState> uiState =
            new MutableLiveData<>(AiCallUiState.idle(VoiceDuplex.defaultMode()));
    private final OneShotLiveData<Integer> toasts = new OneShotLiveData<>();

    private boolean attached;
    private boolean sessionObservedLive;
    private boolean detachedByUser;
    private AiAudioInputSource selectedInputSource;

    private final Runnable timerRunnable = new Runnable() {
        @Override
        public void run() {
            AiCallUiState current = requireState(uiState.getValue());
            if (!current.live()) {
                return;
            }
            uiState.setValue(current.withDurationSeconds(current.durationSeconds() + 1));
            ticker.postDelayed(this, 1000L);
        }
    };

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
    public LiveData<Integer> toasts() {
        return toasts;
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
        attached = false;
        sessionObservedLive = false;
        realtimePort.hangUpVoiceCall();
        start();
    }

    /** 启动或无缝接管当前活着的实时会话（统一 YoBot Personal Agent 原地切换模式，零断连）。 */
    public void start() {
        if (attached) {
            return;
        }
        attached = true;
        detachedByUser = false;
        AiCallUiState current = requireState(uiState.getValue());
        boolean privateCapable = realtimePort.canUseExternalDeviceAudio();
        AgentRealtimeView existing = realtimePort.realtimeSnapshot().activeRealtime();
        sessionObservedLive = existing != null && existing.running();
        if (!sessionObservedLive) {
            uiState.setValue(AiCallUiState.connecting(current.duplex())
                    .withMicMuted(current.micMuted())
                    .withAudioRoute(audioRoutePort.snapshot())
                    .withCaptionsVisible(current.captionsVisible())
                    .withPrivateStreamCapable(privateCapable)
                    .withInputSource(selectedInputSource)
                    .withActiveVoiceModel(current.activeVoiceModel())
                    .withConfiguredVoiceModels(current.configuredVoiceModels())
                    .withDurationSeconds(0)
                    .withMeter(0f)
                    .withSubtitleItems(List.of()));
        }
        realtimePort.openOrAttachVoiceCall(current.duplex());
        if (current.micMuted()) {
            realtimePort.setVoiceMuted(true);
        }
        startTimer();
    }

    public boolean isStarted() {
        return attached;
    }

    public void permissionDenied() {
        AiCallUiState current = requireState(uiState.getValue());
        stopTimer();
        attached = false;
        uiState.setValue(AiCallUiState.permissionDenied(current.duplex())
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

    public void setDuplex(@NonNull VoiceDuplex mode) {
        Objects.requireNonNull(mode, "mode");
        uiState.setValue(requireState(uiState.getValue()).withDuplex(mode));
        realtimePort.setVoiceDuplex(mode);
    }

    public void toggleDuplex() {
        VoiceDuplex active = duplex();
        setDuplex(active == VoiceDuplex.FULL_DUPLEX ? VoiceDuplex.HALF_DUPLEX : VoiceDuplex.FULL_DUPLEX);
        toasts.setValue(duplex() == VoiceDuplex.FULL_DUPLEX
                ? R.string.ai_call_duplex_full_hint
                : R.string.ai_call_duplex_half_hint);
    }

    @NonNull
    public VoiceDuplex duplex() {
        return requireState(uiState.getValue()).duplex();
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
        if (!attached) {
            return;
        }
        realtimePort.beginInstantMessage();
    }

    /** 松手提交用户即时消息。 */
    public void commitInstantMessage() {
        if (!attached) {
            return;
        }
        realtimePort.commitInstantMessage();
    }

    /** 上滑或意外取消用户即时消息，丢弃当前音频并恢复原态。 */
    public void cancelInstantMessage() {
        if (!attached) {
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
        if (detachedByUser) {
            return;
        }
        detachedByUser = true;
        stopTimer();
        if (attached) {
            attached = false;
            sessionObservedLive = false;
            realtimePort.releaseVoiceCallUi();
        }
    }

    /** 用户显式点击挂断：彻底结束底层实时会话，呈现静谧 ENDED 态（非红球异常态）。 */
    public void hangUp() {
        detachedByUser = true;
        stopTimer();
        attached = false;
        sessionObservedLive = false;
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
        if (attached && !detachedByUser) {
            attached = false;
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
        AiCallUiState current = requireState(uiState.getValue());
        AiCallUiState next = current
                .withActiveVoiceModel(settings.voice().model())
                .withConfiguredVoiceModels(settings.voice().configuredProviders());
        VoiceDuplex configured = settings.voice().defaultDuplex();
        if (!attached && !current.live() && current.duplex() != configured) {
            next = next.withDuplex(configured);
        }
        if (!Objects.equals(current, next)) {
            uiState.setValue(next);
        }
    }

    private void onRealtimeSnapshot(@NonNull AgentRealtimeSnapshot snapshot) {
        if (!attached) {
            return;
        }
        AgentRealtimeView rt = snapshot.activeRealtime();
        AiCallUiState previous = requireState(uiState.getValue());
        boolean privateCapable = realtimePort.canUseExternalDeviceAudio();
        if (rt == null) {
            // 尚未收到本次 open() 对应的首次活跃会话快照前，忽略中间的 wakeup/idle 空快照，避免抢跑置为 ENDED
            if (!sessionObservedLive) {
                return;
            }
            stopTimer();
            attached = false;
            sessionObservedLive = false;
            if (previous.live()) {
                uiState.setValue(previous.withNormalEnded(audioRoutePort.snapshot()));
            }
            return;
        }
        if (rt.running()) {
            sessionObservedLive = true;
        }
        float level = (rt.activity() == AgentUiActivity.LISTENING || rt.activity() == AgentUiActivity.SILENT_LISTENING)
                ? rt.audioLevel() : 0f;
        int duration = previous.durationSeconds();
        if (duration == 0 && rt.startedAtMs() > 0L) {
            duration = (int) Math.max(0L, (System.currentTimeMillis() - rt.startedAtMs()) / 1000L);
        }
        AiVoiceModel resolvedModel = rt.activeVoiceModel() != null
                ? rt.activeVoiceModel()
                : previous.activeVoiceModel();
        AiCallUiState mapped = AiCallUiState.fromRealtime(
                        rt, audioRoutePort.snapshot(), privateCapable, selectedInputSource)
                .withCaptionsVisible(previous.captionsVisible())
                .withActiveVoiceModel(resolvedModel)
                .withConfiguredVoiceModels(previous.configuredVoiceModels())
                .withDurationSeconds(duration)
                .withMeter(level)
                .withSubtitleItems(AiSubtitleMapper.fromAgentTurns(rt.turns()));

        if (!mapped.live()) {
            stopTimer();
            attached = false;
        } else if (!previous.live()) {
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
    private static AiCallUiState requireState(@Nullable AiCallUiState state) {
        if (state == null) {
            throw new IllegalStateException("uiState 由构造期初始化，必不为空");
        }
        return state;
    }
}
