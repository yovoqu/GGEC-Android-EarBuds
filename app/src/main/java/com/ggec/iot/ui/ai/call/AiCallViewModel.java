package com.ggec.iot.ui.ai.call;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import com.ggec.iot.R;
import com.ggec.iot.domain.ai.model.AiAudioInputSource;
import com.ggec.iot.domain.ai.model.AiSettings;
import com.ggec.iot.domain.ai.port.AiAudioRoute;
import com.ggec.iot.domain.ai.port.AiAudioRoutePort;
import com.ggec.iot.domain.ai.port.AiAudioRouteSnapshot;
import com.ggec.iot.domain.ai.port.Subscription;
import com.ggec.iot.domain.ai.usecase.LoadAiSettings;
import com.ggec.iot.domain.ai.usecase.ObserveAiSettings;
import com.ggec.iot.domain.ai.voice.AiVoiceSession;
import com.ggec.iot.domain.ai.voice.AiVoiceSnapshot;
import com.ggec.iot.domain.ai.voice.VoiceDuplex;
import com.ggec.iot.ui.ai.call.subtitle.AiSubtitleMapper;
import com.yovo.lib_common.event.OneShotLiveData;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * 通话页 ViewModel：严格单向数据流，{@link AiCallUiState} 是通话的唯一状态真源。
 *
 * <p>音频输入与输出由 {@link AiAudioRoutePort} 统一按标准系统通信通道驱动：
 * 蓝牙通话耳机连入时自动切换、拔出时自动回退，用户也可随时在蓝牙耳机、扬声器、
 * 听筒与静音之间切换，麦克风控制仅作本机静音开关。</p>
 */
public final class AiCallViewModel extends ViewModel {

    public interface Ticker {
        void post(@NonNull Runnable r);
        void postDelayed(@NonNull Runnable r, long delayMs);
        void removeCallbacks(@NonNull Runnable r);
    }

    private final AiVoiceSessionFactory factory;
    private final Ticker ticker;
    private final AiAudioRoutePort audioRoutePort;
    private final Subscription settingsSubscription;
    private final AiAudioRoutePort.Observer routeObserver = this::onAudioRouteChanged;

    private final MutableLiveData<AiCallUiState> uiState =
            new MutableLiveData<>(AiCallUiState.idle(VoiceDuplex.defaultMode()));
    /** 一次性提示（双工切换说明），由页面消费后清空。 */
    private final OneShotLiveData<Integer> toasts = new OneShotLiveData<>();

    private final Object sessionLock = new Object();

    private boolean duplexOverridden;

    @Nullable
    private AiVoiceSession session;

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

    public AiCallViewModel(@NonNull AiVoiceSessionFactory factory,
                           @NonNull Ticker ticker,
                           @NonNull LoadAiSettings loadSettings,
                           @NonNull ObserveAiSettings observeSettings,
                           @NonNull AiAudioRoutePort audioRoutePort) {
        this.factory = Objects.requireNonNull(factory, "factory");
        this.ticker = Objects.requireNonNull(ticker, "ticker");
        this.audioRoutePort = Objects.requireNonNull(audioRoutePort, "audioRoutePort");
        this.audioRoutePort.addObserver(routeObserver);
        uiState.setValue(requireState(uiState.getValue())
                .withAudioRoute(this.audioRoutePort.snapshot()));

        this.settingsSubscription = Objects.requireNonNull(observeSettings, "observeSettings")
                .execute(this::onSettings);
        CompletableFuture<AiSettings> initial = Objects.requireNonNull(loadSettings, "loadSettings")
                .executeAsync();
        if (initial.isDone()) {
            if (!initial.isCompletedExceptionally()) {
                AiSettings loaded = initial.getNow(null);
                if (loaded != null) {
                    applyConfiguredDuplex(loaded.voice().defaultDuplex());
                }
            }
        } else {
            initial.whenComplete((loaded, failure) -> {
                if (failure == null && loaded != null) {
                    VoiceDuplex configured = loaded.voice().defaultDuplex();
                    ticker.post(() -> applyConfiguredDuplex(configured));
                }
            });
        }
    }

    /** 页面唯一界面状态流：阶段、按钮、双工、双向路由、电平与字幕都在这里。 */
    @NonNull
    public LiveData<AiCallUiState> uiState() {
        return uiState;
    }

    @NonNull
    public LiveData<Integer> toasts() {
        return toasts;
    }

    /** 失败后重试：先结束当前会话再起一条，供页面一键调用。 */
    public void retry() {
        stopTimer();
        release();
        AiCallUiState current = requireState(uiState.getValue());
        if (current.live()) {
            uiState.setValue(current.withPhase(AiCallUiState.Phase.OFFLINE, R.string.ai_call_phase_ended)
                    .withMeter(0f));
        }
        start();
    }

    /** 起一路通话会话。 */
    public void start() {
        AiCallUiState current = requireState(uiState.getValue());
        AiVoiceSession created;
        synchronized (sessionLock) {
            if (session != null) {
                return;
            }
            created = factory.create(current.duplex());
            session = created;
        }

        uiState.setValue(AiCallUiState.connecting(current.duplex())
                .withMicMuted(current.micMuted())
                .withAudioRoute(audioRoutePort.snapshot())
                .withCaptionsVisible(current.captionsVisible())
                .withDurationSeconds(0)
                .withMeter(0f)
                .withSubtitleItems(List.of()));

        if (current.micMuted()) {
            created.setMicMuted(true);
        }
        created.start(snapshot -> ticker.post(() -> applySnapshot(created, snapshot)));
        startTimer();
    }

    public boolean isStarted() {
        synchronized (sessionLock) {
            return session != null;
        }
    }

    /**
     * 麦克风权限被拒：通话根本不存在，界面进入显式的不可用阶段。
     */
    public void permissionDenied() {
        AiCallUiState current = requireState(uiState.getValue());
        stopTimer();
        uiState.setValue(AiCallUiState.permissionDenied(current.duplex())
                .withMicMuted(current.micMuted())
                .withAudioRoute(current.audioRoute())
                .withCaptionsVisible(current.captionsVisible())
                .withDurationSeconds(current.durationSeconds())
                .withMeter(0f)
                .withSubtitleItems(List.of()));
    }

    /** 本地输入静音门禁切换操作。 */
    public void setMicMuted(boolean muted) {
        AiVoiceSession running;
        synchronized (sessionLock) {
            running = session;
        }
        uiState.setValue(requireState(uiState.getValue()).withMicMuted(muted));
        if (running != null) {
            running.setMicMuted(muted);
        }
    }

    public void toggleMicMute() {
        setMicMuted(!requireState(uiState.getValue()).micMuted());
    }

    /** 私有协议模式下切换上行音频流输入源（蓝牙设备 / 手机麦克风 / 静音）。 */
    public void setInputSource(@NonNull AiAudioInputSource source) {
        Objects.requireNonNull(source, "source");
        AiVoiceSession running;
        synchronized (sessionLock) {
            running = session;
        }
        uiState.setValue(requireState(uiState.getValue()).withInputSource(source));
        if (running != null) {
            running.setInputSource(source);
        }
    }

    /** 蓝牙耳机 / 听筒 / 扬声器 / 静音 双向音频路由切换。 */
    public void setAudioRoute(@NonNull AiAudioRoute route) {
        Objects.requireNonNull(route, "route");
        AiCallUiState current = requireState(uiState.getValue());
        if (route == AiAudioRoute.BLUETOOTH && !current.bluetoothAvailable()) {
            return;
        }
        AiVoiceSession running;
        synchronized (sessionLock) {
            running = session;
        }
        if (running != null) {
            running.setAudioRoute(route);
        } else {
            audioRoutePort.selectRoute(route);
        }
    }

    /** 双工通信方式切换操作（全双工/半双工，严格单点控制）。 */
    public void setDuplex(@NonNull VoiceDuplex mode) {
        Objects.requireNonNull(mode, "mode");
        AiVoiceSession running;
        synchronized (sessionLock) {
            duplexOverridden = true;
            running = session;
        }
        uiState.setValue(requireState(uiState.getValue()).withDuplex(mode));
        if (running != null) {
            running.setDuplex(mode);
        }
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

    /** 实时字幕浮层卡片显示/隐藏切换。 */
    public void toggleCaptions() {
        AiCallUiState current = requireState(uiState.getValue());
        uiState.setValue(current.withCaptionsVisible(!current.captionsVisible()));
    }

    /** 用户轻触光晕或按键插话打断。 */
    public void interrupt() {
        AiVoiceSession current;
        synchronized (sessionLock) {
            current = session;
        }
        if (current != null) {
            current.interrupt();
        }
    }

    /** 半双工 / 按住说话模式下显式提交当前发言并触发模型回复。 */
    public void commitTurn() {
        AiVoiceSession current;
        synchronized (sessionLock) {
            current = session;
        }
        if (current != null) {
            current.commitTurn();
        }
    }

    /** 通话中注入一条文本消息并请求语音回复（统一语音+文本交互）。 */
    public void sendText(@NonNull String text) {
        Objects.requireNonNull(text, "text");
        AiVoiceSession current;
        synchronized (sessionLock) {
            current = session;
        }
        if (current != null) {
            current.sendText(text);
        }
    }

    /** 挂断通话：彻底停止会话并释放通信路由。 */
    public void hangUp() {
        stopTimer();
        release();
        AiCallUiState current = requireState(uiState.getValue());
        if (current.live()) {
            uiState.setValue(current.withPhase(AiCallUiState.Phase.OFFLINE, R.string.ai_call_phase_ended)
                    .withAudioRoute(audioRoutePort.snapshot())
                    .withMeter(0f));
        }
    }

    @Override
    protected void onCleared() {
        audioRoutePort.removeObserver(routeObserver);
        settingsSubscription.cancel();
        stopTimer();
        release();
    }

    private void onAudioRouteChanged(@NonNull AiAudioRouteSnapshot snapshot) {
        ticker.post(() -> applyAudioRoute(snapshot));
    }

    private void applyAudioRoute(@NonNull AiAudioRouteSnapshot snapshot) {
        if (isStarted()) {
            return;
        }
        AiCallUiState current = requireState(uiState.getValue());
        if (!Objects.equals(current.audioRoute(), snapshot)) {
            uiState.setValue(current.withAudioRoute(snapshot));
        }
    }

    private void onSettings(@NonNull AiSettings settings) {
        VoiceDuplex configured = settings.voice().defaultDuplex();
        ticker.post(() -> applyConfiguredDuplex(configured));
    }

    private void applyConfiguredDuplex(@NonNull VoiceDuplex configured) {
        synchronized (sessionLock) {
            if (duplexOverridden || session != null) {
                return;
            }
        }
        AiCallUiState current = requireState(uiState.getValue());
        if (current.live() || current.duplex() == configured) {
            return;
        }
        uiState.setValue(current.withDuplex(configured));
    }

    private void release() {
        AiVoiceSession current;
        synchronized (sessionLock) {
            current = session;
            session = null;
        }
        if (current != null) {
            current.stop();
        }
    }

    private void applySnapshot(@NonNull AiVoiceSession source, @NonNull AiVoiceSnapshot snapshot) {
        synchronized (sessionLock) {
            if (session != source) {
                return;
            }
        }
        AiCallUiState previous = requireState(uiState.getValue());
        float level = snapshot.state() == AiVoiceSnapshot.State.LISTENING
                ? snapshot.inputLevel() : 0f;
        AiCallUiState mapped = AiCallUiState.fromSnapshot(snapshot)
                .withCaptionsVisible(previous.captionsVisible())
                .withDurationSeconds(previous.durationSeconds())
                .withMeter(level)
                .withSubtitleItems(AiSubtitleMapper.fromDomainTurns(snapshot.turns()));

        if (!mapped.live()) {
            stopTimer();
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
