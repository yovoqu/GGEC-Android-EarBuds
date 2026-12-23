package com.ggec.iot.data.ai.voice;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.model.AiAudioInputSource;
import com.ggec.iot.domain.ai.model.AiFailure;
import com.ggec.iot.domain.ai.model.AiFailureKind;
import com.ggec.iot.domain.ai.model.AiRole;
import com.ggec.iot.domain.ai.model.AiSettings;
import com.ggec.iot.domain.ai.model.AiToolResult;
import com.ggec.iot.domain.ai.model.AiVoiceConfig;
import com.ggec.iot.domain.ai.port.AiAudioCapture;
import com.ggec.iot.domain.ai.port.AiAudioPlayback;
import com.ggec.iot.domain.ai.port.AiAudioRoute;
import com.ggec.iot.domain.ai.port.AiAudioRoutePort;
import com.ggec.iot.domain.ai.port.AiChatTurn;
import com.ggec.iot.domain.ai.port.AiClock;
import com.ggec.iot.domain.ai.port.AiCredentialStore;
import com.ggec.iot.domain.ai.port.AiRealtimeInput;
import com.ggec.iot.domain.ai.port.AiRealtimeLink;
import com.ggec.iot.domain.ai.port.AiRealtimeOutput;
import com.ggec.iot.domain.ai.port.AiSettingsRepository;
import com.ggec.iot.domain.ai.port.AiToolRuntime;
import com.ggec.iot.domain.ai.voice.AiVoiceSession;
import com.ggec.iot.domain.ai.voice.AiVoiceSnapshot;
import com.ggec.iot.domain.ai.voice.VoiceCallEffect;
import com.ggec.iot.domain.ai.voice.VoiceCallEvent;
import com.ggec.iot.domain.ai.voice.VoiceCallReducer;
import com.ggec.iot.domain.ai.voice.VoiceCallState;
import com.ggec.iot.domain.ai.voice.VoiceCallTrace;
import com.ggec.iot.domain.ai.voice.VoiceDuplex;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

/**
 * 语音通话 actor：串行处理 {@link VoiceCallEvent}，调用纯 {@link VoiceCallReducer}
 * 计算下一状态与副作用，再按顺序调度 {@link AudioUplinkPipeline}、{@link AiAudioPlayback}、
 * {@link AiAudioRoutePort} 与 {@link AiRealtimeLink}。
 *
 * <p>音频输入与输出统一走系统通信通道（蓝牙通话耳机 / 扬声器 / 听筒），
 * 由 {@link AiAudioRoutePort} 单点协调，通话与设备私有协议完全解耦。</p>
 */
public final class RealtimeVoiceSession implements AiVoiceSession {

    /** CONNECTING 等不到服务端建连就绪的容忍上限；超时由本类调度器投递 {@link VoiceCallEvent.Timeout}。 */
    static final long CONNECTING_TIMEOUT_MS = 15_000L;

    /** THINKING 等不到服务端回答的容忍上限；超时由本类调度器投递 {@link VoiceCallEvent.Timeout}。 */
    static final long THINKING_TIMEOUT_MS = 15_000L;

    private final AiSettingsRepository settings;
    private final AiCredentialStore credentials;
    private final AiAudioCapture capture;
    private final AiAudioRoutePort routePort;
    private final AiAudioPlayback playback;
    private final AiRealtimeLink link;
    private final AiToolRuntime toolRuntime;
    private final boolean useCommunicationRoute;
    private final AiClock clock;
    /** 所有状态字段只在它的线程上读写。 */
    private final Executor executor;
    /**
     * 播放排空延时与建连/THINKING 超时的定时器。由装配根注入，本会话不拥有线程池：
     * 挂断时只取消自己排下的任务，线程池随进程回收。
     */
    private final ScheduledExecutorService timer;
    private final long connectingTimeoutMillis;
    private final long thinkingTimeoutMillis;
    private final List<AiChatTurn> initialContext;
    @Nullable
    private final BiConsumer<List<AiVoiceSnapshot.Turn>, String> onPersistTurns;
    private final VoiceCallTrace trace = new VoiceCallTrace();

    private final AudioUplinkPipeline uplink;
    private final AiAudioRoutePort.Observer routeObserver;
    private final AiRealtimeLink.Listener linkListener;

    // ---- 只在 executor 线程上读写 ----
    @Nullable
    private Listener listener;
    private boolean observingRoute;
    private VoiceCallReducer.Model model;
    private final boolean privateStreamCapable;
    private AiAudioInputSource activeInputSource;
    @Nullable
    private String activeModelLabel;
    private boolean turnsPersisted;
    /** 本轮并行 Function Calling 尚未返回结果的 callId 集合，全部到齐后再统一发 CreateResponse。 */
    private final Set<String> pendingToolCalls = new LinkedHashSet<>();
    @Nullable
    private ScheduledFuture<?> drainFuture;
    @Nullable
    private ScheduledFuture<?> connectingFuture;
    @Nullable
    private ScheduledFuture<?> thinkingFuture;
    @Nullable
    private ScheduledFuture<?> outputIdleFuture;

    public RealtimeVoiceSession(
            @NonNull AiSettingsRepository settings,
            @NonNull AiCredentialStore credentials,
            @NonNull AiAudioCapture capture,
            @NonNull AiAudioRoutePort routePort,
            @NonNull AiAudioPlayback playback,
            @NonNull AiRealtimeLink link,
            @NonNull AiClock clock,
            @NonNull Executor executor,
            @NonNull ScheduledExecutorService timer,
            @NonNull VoiceDuplex duplex) {
        this(settings, credentials, capture, routePort, playback, link, AiToolRuntime.NONE, true,
                clock, executor, timer, duplex, CONNECTING_TIMEOUT_MS, THINKING_TIMEOUT_MS);
    }

    public RealtimeVoiceSession(
            @NonNull AiSettingsRepository settings,
            @NonNull AiCredentialStore credentials,
            @NonNull AiAudioCapture capture,
            @NonNull AiAudioRoutePort routePort,
            @NonNull AiAudioPlayback playback,
            @NonNull AiRealtimeLink link,
            @NonNull AiToolRuntime toolRuntime,
            @NonNull AiClock clock,
            @NonNull Executor executor,
            @NonNull ScheduledExecutorService timer,
            @NonNull VoiceDuplex duplex) {
        this(settings, credentials, capture, routePort, playback, link, toolRuntime, true,
                clock, executor, timer, duplex, CONNECTING_TIMEOUT_MS, THINKING_TIMEOUT_MS);
    }

    public RealtimeVoiceSession(
            @NonNull AiSettingsRepository settings,
            @NonNull AiCredentialStore credentials,
            @NonNull AiAudioCapture capture,
            @NonNull AiAudioRoutePort routePort,
            @NonNull AiAudioPlayback playback,
            @NonNull AiRealtimeLink link,
            @NonNull AiToolRuntime toolRuntime,
            boolean useCommunicationRoute,
            @NonNull AiClock clock,
            @NonNull Executor executor,
            @NonNull ScheduledExecutorService timer,
            @NonNull VoiceDuplex duplex) {
        this(settings, credentials, capture, routePort, playback, link, toolRuntime,
                useCommunicationRoute, clock, executor, timer, duplex,
                CONNECTING_TIMEOUT_MS, THINKING_TIMEOUT_MS, List.of(), null);
    }

    public RealtimeVoiceSession(
            @NonNull AiSettingsRepository settings,
            @NonNull AiCredentialStore credentials,
            @NonNull AiAudioCapture capture,
            @NonNull AiAudioRoutePort routePort,
            @NonNull AiAudioPlayback playback,
            @NonNull AiRealtimeLink link,
            @NonNull AiToolRuntime toolRuntime,
            boolean useCommunicationRoute,
            @NonNull AiClock clock,
            @NonNull Executor executor,
            @NonNull ScheduledExecutorService timer,
            @NonNull VoiceDuplex duplex,
            @NonNull List<AiChatTurn> initialContext,
            @Nullable BiConsumer<List<AiVoiceSnapshot.Turn>, String> onPersistTurns) {
        this(settings, credentials, capture, routePort, playback, link, toolRuntime,
                useCommunicationRoute, clock, executor, timer, duplex,
                CONNECTING_TIMEOUT_MS, THINKING_TIMEOUT_MS, initialContext, onPersistTurns);
    }

    /** 单测可直接用它把 THINKING 超时压到毫秒级；生产只走上面构造器。 */
    RealtimeVoiceSession(
            @NonNull AiSettingsRepository settings,
            @NonNull AiCredentialStore credentials,
            @NonNull AiAudioCapture capture,
            @NonNull AiAudioRoutePort routePort,
            @NonNull AiAudioPlayback playback,
            @NonNull AiRealtimeLink link,
            @NonNull AiClock clock,
            @NonNull Executor executor,
            @NonNull ScheduledExecutorService timer,
            @NonNull VoiceDuplex duplex,
            long thinkingTimeoutMillis) {
        this(settings, credentials, capture, routePort, playback, link, AiToolRuntime.NONE, true,
                clock, executor, timer, duplex, CONNECTING_TIMEOUT_MS, thinkingTimeoutMillis);
    }

    /** 单测可直接用它把 CONNECTING / THINKING 超时压到毫秒级；生产只走 10/11/12 参构造器。 */
    RealtimeVoiceSession(
            @NonNull AiSettingsRepository settings,
            @NonNull AiCredentialStore credentials,
            @NonNull AiAudioCapture capture,
            @NonNull AiAudioRoutePort routePort,
            @NonNull AiAudioPlayback playback,
            @NonNull AiRealtimeLink link,
            @NonNull AiClock clock,
            @NonNull Executor executor,
            @NonNull ScheduledExecutorService timer,
            @NonNull VoiceDuplex duplex,
            long connectingTimeoutMillis,
            long thinkingTimeoutMillis) {
        this(settings, credentials, capture, routePort, playback, link, AiToolRuntime.NONE, true,
                clock, executor, timer, duplex, connectingTimeoutMillis, thinkingTimeoutMillis);
    }

    RealtimeVoiceSession(
            @NonNull AiSettingsRepository settings,
            @NonNull AiCredentialStore credentials,
            @NonNull AiAudioCapture capture,
            @NonNull AiAudioRoutePort routePort,
            @NonNull AiAudioPlayback playback,
            @NonNull AiRealtimeLink link,
            @NonNull AiToolRuntime toolRuntime,
            boolean useCommunicationRoute,
            @NonNull AiClock clock,
            @NonNull Executor executor,
            @NonNull ScheduledExecutorService timer,
            @NonNull VoiceDuplex duplex,
            long connectingTimeoutMillis,
            long thinkingTimeoutMillis) {
        this(settings, credentials, capture, routePort, playback, link, toolRuntime,
                useCommunicationRoute, clock, executor, timer, duplex,
                connectingTimeoutMillis, thinkingTimeoutMillis, List.of(), null);
    }

    RealtimeVoiceSession(
            @NonNull AiSettingsRepository settings,
            @NonNull AiCredentialStore credentials,
            @NonNull AiAudioCapture capture,
            @NonNull AiAudioRoutePort routePort,
            @NonNull AiAudioPlayback playback,
            @NonNull AiRealtimeLink link,
            @NonNull AiToolRuntime toolRuntime,
            boolean useCommunicationRoute,
            @NonNull AiClock clock,
            @NonNull Executor executor,
            @NonNull ScheduledExecutorService timer,
            @NonNull VoiceDuplex duplex,
            long connectingTimeoutMillis,
            long thinkingTimeoutMillis,
            @NonNull List<AiChatTurn> initialContext,
            @Nullable BiConsumer<List<AiVoiceSnapshot.Turn>, String> onPersistTurns) {
        if (connectingTimeoutMillis <= 0L) {
            throw new IllegalArgumentException("connectingTimeoutMillis must be positive");
        }
        if (thinkingTimeoutMillis <= 0L) {
            throw new IllegalArgumentException("thinkingTimeoutMillis must be positive");
        }
        this.settings = Objects.requireNonNull(settings, "settings");
        this.credentials = Objects.requireNonNull(credentials, "credentials");
        this.capture = Objects.requireNonNull(capture, "capture");
        this.routePort = Objects.requireNonNull(routePort, "routePort");
        this.privateStreamCapable = capture instanceof SwitchableAudioCapture;
        this.activeInputSource = capture instanceof SwitchableAudioCapture switchable
                ? switchable.activeSource()
                : AiAudioInputSource.PHONE_MIC;
        this.playback = Objects.requireNonNull(playback, "playback");
        this.link = Objects.requireNonNull(link, "link");
        this.toolRuntime = Objects.requireNonNull(toolRuntime, "toolRuntime");
        this.useCommunicationRoute = useCommunicationRoute;
        this.clock = Objects.requireNonNull(clock, "clock");
        this.executor = Objects.requireNonNull(executor, "executor");
        this.timer = Objects.requireNonNull(timer, "timer");
        this.connectingTimeoutMillis = connectingTimeoutMillis;
        this.thinkingTimeoutMillis = thinkingTimeoutMillis;
        this.initialContext = List.copyOf(Objects.requireNonNull(initialContext, "initialContext"));
        this.onPersistTurns = onPersistTurns;
        this.model = VoiceCallReducer.Model.initial(
                Objects.requireNonNull(duplex, "duplex"),
                routePort.snapshot());
        this.uplink = new AudioUplinkPipeline(
                Objects.requireNonNull(capture, "capture"),
                link,
                clock,
                level -> dispatch(() -> apply(new VoiceCallEvent.CaptureLevel(level))),
                (kind, detail) -> dispatch(() -> apply(new VoiceCallEvent.Failed(
                        new AiFailure(kind, detail.isEmpty() ? null : detail)))));
        this.routeObserver = snapshot -> dispatch(() -> apply(new VoiceCallEvent.AudioRouteChanged(snapshot)));
        this.linkListener = output -> dispatch(() -> onLinkOutput(output));
    }

    /**
     * 所有入队入口。执行器已关停时机器无法再推进，把分类写进轨迹而不是空 catch。
     */
    private void dispatch(@NonNull Runnable work) {
        try {
            executor.execute(work);
        } catch (RuntimeException rejected) {
            recordFailure("dispatch", rejected);
        }
    }

    // ---- AiVoiceSession ----

    @Override
    public void start(@NonNull Listener target) {
        Objects.requireNonNull(target, "listener");
        dispatch(() -> doStart(target));
    }

    @Override
    public void setMicMuted(boolean value) {
        dispatch(() -> apply(new VoiceCallEvent.SetMicMuted(value)));
    }

    @Override
    public void setDuplex(@NonNull VoiceDuplex duplex) {
        Objects.requireNonNull(duplex, "duplex");
        dispatch(() -> apply(new VoiceCallEvent.SetDuplex(duplex)));
    }

    @Override
    public void setAudioRoute(@NonNull AiAudioRoute route) {
        Objects.requireNonNull(route, "route");
        dispatch(() -> apply(new VoiceCallEvent.SelectAudioRoute(route)));
    }

    @Override
    public void setInputSource(@NonNull AiAudioInputSource source) {
        Objects.requireNonNull(source, "source");
        dispatch(() -> {
            if (source == AiAudioInputSource.MUTED) {
                apply(new VoiceCallEvent.SetMicMuted(true));
                publish();
                return;
            }
            activeInputSource = source;
            if (capture instanceof SwitchableAudioCapture switchable) {
                switchable.switchTo(source);
            }
            apply(new VoiceCallEvent.SetMicMuted(false));
            publish();
        });
    }

    @Override
    public void interrupt() {
        dispatch(() -> apply(new VoiceCallEvent.Interrupt()));
    }

    @Override
    public void commitTurn() {
        dispatch(() -> apply(new VoiceCallEvent.CommitTurn()));
    }

    @Override
    public void sendText(@NonNull String text) {
        Objects.requireNonNull(text, "text");
        dispatch(() -> apply(new VoiceCallEvent.SendText(text)));
    }

    @Override
    public void stop() {
        dispatch(this::doStop);
    }

    // ---- 生命周期 ----

    private void doStart(Listener target) {
        if (listener != null || model.terminal()) {
            return;
        }
        listener = target;
        if (useCommunicationRoute && !observingRoute) {
            routePort.addObserver(routeObserver);
            observingRoute = true;
        }
        model = model.withAudioRoute(routePort.snapshot());

        RealtimePlan plan;
        try {
            plan = planFor();
        } catch (AiFailure unusable) {
            stopRouteObservation();
            apply(new VoiceCallEvent.Failed(unusable));
            return;
        }
        apply(new VoiceCallEvent.Start());
        activeModelLabel = plan.model();
        try {
            boolean allowBargeIn = model.duplex() == VoiceDuplex.FULL_DUPLEX;
            link.open(new AiRealtimeLink.Config(
                            plan.baseUrl(), plan.apiKey(), plan.model(),
                            allowBargeIn, plan.instructions(), toolRuntime.tools()),
                    linkListener);
        } catch (RuntimeException broken) {
            apply(new VoiceCallEvent.Failed(classify(broken)));
        }
    }

    private void doStop() {
        persistVoiceTurnsOnce();
        apply(new VoiceCallEvent.Stop());
        stopRouteObservation();
        pendingToolCalls.clear();
        listener = null;
        cancelConnectingTimeout();
        cancelThinkingTimeout();
        cancelDrain();
        cancelOutputIdle();
    }

    private void persistVoiceTurnsOnce() {
        if (turnsPersisted || onPersistTurns == null) {
            return;
        }
        turnsPersisted = true;
        List<AiVoiceSnapshot.Turn> turns = model.turns();
        if (turns.isEmpty()) {
            return;
        }
        try {
            onPersistTurns.accept(turns, activeModelLabel);
        } catch (RuntimeException broken) {
            recordFailure("persistVoiceTurns", broken);
        }
    }

    private void hydrateInitialContext() {
        if (initialContext.isEmpty() || model.nativeFullDuplex()) {
            return;
        }
        for (AiChatTurn turn : initialContext) {
            String text = turn.text() == null ? "" : turn.text().strip();
            if (!text.isEmpty()) {
                sendLink(new AiRealtimeInput.TextMessage(turn.role() == AiRole.ASSISTANT, text));
            }
        }
    }

    private void onLinkOutput(@NonNull AiRealtimeOutput output) {
        switch (output) {
            case AiRealtimeOutput.Opened opened -> {
                apply(new VoiceCallEvent.Opened(
                        opened.inputSampleRateHz(), opened.nativeFullDuplex()));
                hydrateInitialContext();
            }
            case AiRealtimeOutput.InputCommitted committed ->
                    apply(new VoiceCallEvent.InputCommitted(committed.itemId()));
            case AiRealtimeOutput.ResponseCreated created ->
                    apply(new VoiceCallEvent.ResponseCreated(created.responseId()));
            case AiRealtimeOutput.AssistantText text ->
                    apply(new VoiceCallEvent.AssistantText(text.delta(), text.responseId()));
            case AiRealtimeOutput.AssistantAudio audio -> {
                boolean audible = !model.nativeFullDuplex()
                        || PcmLevelMeter.isAudible(audio.pcm16());
                apply(new VoiceCallEvent.AssistantAudio(
                        audio.pcm16(), audio.sampleRateHz(), audio.itemId(),
                        audio.contentIndex(), audible, audio.responseId()));
            }
            case AiRealtimeOutput.UserSpeechStarted ignored ->
                    apply(new VoiceCallEvent.SpeechStarted());
            case AiRealtimeOutput.UserSpeechStopped ignored ->
                    apply(new VoiceCallEvent.SpeechStopped());
            case AiRealtimeOutput.UserTranscript transcript ->
                    apply(new VoiceCallEvent.UserTranscript(transcript.transcript(), transcript.itemId()));
            case AiRealtimeOutput.UserTranscriptDelta delta ->
                    apply(new VoiceCallEvent.UserTranscriptDelta(delta.delta(), delta.itemId()));
            case AiRealtimeOutput.ResponseDone done ->
                    apply(new VoiceCallEvent.ResponseDone(done.responseId()));
            case AiRealtimeOutput.ToolCall toolCall -> handleToolCall(toolCall);
            case AiRealtimeOutput.Failed failed -> {
                persistVoiceTurnsOnce();
                apply(new VoiceCallEvent.Failed(failed.failure()));
            }
        }
    }

    private void handleToolCall(@NonNull AiRealtimeOutput.ToolCall toolCall) {
        if (model.terminal()) {
            return;
        }
        pendingToolCalls.add(toolCall.callId());
        try {
            toolRuntime.execute(toolCall.name(), toolCall.arguments(),
                    result -> dispatch(() -> deliverToolResult(toolCall.callId(), result)));
        } catch (RuntimeException broken) {
            deliverToolResult(toolCall.callId(), AiToolResult.error(detailOf(broken)));
        }
    }

    private void deliverToolResult(@NonNull String callId, @NonNull AiToolResult result) {
        if (model.terminal()) {
            pendingToolCalls.clear();
            return;
        }
        // 严格顺序：function_call_output 必须紧跟 function_call，再附带图片上下文；
        // 多工具并发调用时等本批全部 callId 返回后再统一触发一次 CreateResponse，避免冲突。
        sendLink(new AiRealtimeInput.ToolOutput(callId, result.outputJson()));
        if (result.hasImage() && result.imageBytes() != null && result.imageMimeType() != null) {
            sendLink(new AiRealtimeInput.Image(result.imageBytes(), result.imageMimeType()));
            apply(new VoiceCallEvent.ImageMessage(result.imageBytes(), result.imageMimeType(), null));
        }
        pendingToolCalls.remove(callId);
        if (pendingToolCalls.isEmpty()) {
            sendLink(new AiRealtimeInput.CreateResponse());
        }
    }

    // ---- actor ----

    private void apply(@NonNull VoiceCallEvent event) {
        long now = clock.now();
        VoiceCallState before = model.state();
        VoiceCallReducer.Transition transition = VoiceCallReducer.reduce(model, event, now);
        model = transition.model();
        if (before != model.state() || !transition.effects().isEmpty()) {
            trace.record(now, before, event, model.state());
        }
        syncStateDeadlines(before);
        runEffects(transition.effects());
    }

    /** 供测试与现场排障导出：最近的状态转移轨迹与分类失败。 */
    @NonNull
    public VoiceCallTrace trace() {
        return trace;
    }

    private void syncStateDeadlines(@NonNull VoiceCallState before) {
        if (before == VoiceCallState.CONNECTING && model.state() != VoiceCallState.CONNECTING) {
            cancelConnectingTimeout();
        } else if (before != VoiceCallState.CONNECTING && model.state() == VoiceCallState.CONNECTING) {
            scheduleConnectingTimeout();
        }
        if (before == VoiceCallState.THINKING && model.state() != VoiceCallState.THINKING) {
            cancelThinkingTimeout();
        } else if (before != VoiceCallState.THINKING && model.state() == VoiceCallState.THINKING) {
            scheduleThinkingTimeout();
        }
    }

    private void scheduleConnectingTimeout() {
        cancelConnectingTimeout();
        try {
            connectingFuture = timer.schedule(
                    () -> dispatch(() -> apply(new VoiceCallEvent.Timeout())),
                    connectingTimeoutMillis, TimeUnit.MILLISECONDS);
        } catch (RuntimeException rejected) {
            recordFailure("scheduleConnectingTimeout", rejected);
        }
    }

    private void cancelConnectingTimeout() {
        ScheduledFuture<?> current = connectingFuture;
        connectingFuture = null;
        if (current != null) {
            current.cancel(false);
        }
    }

    private void scheduleThinkingTimeout() {
        cancelThinkingTimeout();
        try {
            thinkingFuture = timer.schedule(
                    () -> dispatch(() -> apply(new VoiceCallEvent.Timeout())),
                    thinkingTimeoutMillis, TimeUnit.MILLISECONDS);
        } catch (RuntimeException rejected) {
            recordFailure("scheduleThinkingTimeout", rejected);
        }
    }

    private void cancelThinkingTimeout() {
        ScheduledFuture<?> current = thinkingFuture;
        thinkingFuture = null;
        if (current != null) {
            current.cancel(false);
        }
    }

    /**
     * 按序执行一批 effect。任一步失败只把「分类后的失败事件重新入队」并丢弃本批剩余 effect，
     * 状态机因此只会从完整批次边界上迁移一次。
     */
    private void runEffects(@NonNull List<VoiceCallEffect> effects) {
        for (VoiceCallEffect effect : effects) {
            AiFailure failure = execute(effect);
            if (failure != null) {
                failBatch(effect, failure);
                return;
            }
        }
    }

    @Nullable
    private AiFailure execute(@NonNull VoiceCallEffect effect) {
        try {
            if (effect instanceof VoiceCallEffect.Publish) {
                publish();
            } else if (effect instanceof VoiceCallEffect.StartUplink start) {
                uplink.start(start.wireSampleRateHz());
            } else if (effect instanceof VoiceCallEffect.StopUplink) {
                uplink.stop();
            } else if (effect instanceof VoiceCallEffect.SetUplinkEnabled gate) {
                uplink.setEnabled(gate.enabled());
            } else if (effect instanceof VoiceCallEffect.StartPlayback start) {
                cancelDrain();
                cancelOutputIdle();
                playback.start(start.sampleRateHz());
            } else if (effect instanceof VoiceCallEffect.ActivateAudioRoute) {
                if (useCommunicationRoute) {
                    routePort.activate();
                }
            } else if (effect instanceof VoiceCallEffect.SelectAudioRoute selectRoute) {
                if (useCommunicationRoute) {
                    routePort.selectRoute(selectRoute.route());
                }
            } else if (effect instanceof VoiceCallEffect.ReleaseAudioRoute) {
                stopRouteObservation();
                if (useCommunicationRoute) {
                    routePort.release();
                }
            } else if (effect instanceof VoiceCallEffect.PlayAudio audio) {
                playback.write(audio.pcm16(), audio.itemId(), audio.contentIndex());
            } else if (effect instanceof VoiceCallEffect.StopAssistant stop) {
                cancelOutputIdle();
                stopAssistant(stop.cancelGeneration(), stop.clearUplink());
            } else if (effect instanceof VoiceCallEffect.ScheduleDrain drain) {
                cancelDrain();
                drainFuture = timer.schedule(
                        () -> dispatch(() -> apply(new VoiceCallEvent.PlaybackDrained())),
                        Math.max(0L, drain.delayMillis()), TimeUnit.MILLISECONDS);
            } else if (effect instanceof VoiceCallEffect.ScheduleOutputIdle idle) {
                cancelOutputIdle();
                outputIdleFuture = timer.schedule(
                        () -> dispatch(() -> apply(new VoiceCallEvent.OutputIdle())),
                        Math.max(0L, idle.delayMillis()), TimeUnit.MILLISECONDS);
            } else if (effect instanceof VoiceCallEffect.SyncRemoteMute mute) {
                sendLink(new AiRealtimeInput.MuteInput(mute.muted()));
            } else if (effect instanceof VoiceCallEffect.SyncRemoteTurnDetection sync) {
                sendLink(new AiRealtimeInput.UpdateTurnDetection(
                        sync.allowBargeIn(), sync.manualTurnControl()));
            } else if (effect instanceof VoiceCallEffect.CommitUplink) {
                sendLink(new AiRealtimeInput.Commit());
                sendLink(new AiRealtimeInput.CreateResponse());
            } else if (effect instanceof VoiceCallEffect.SendTextMessage message) {
                sendLink(new AiRealtimeInput.TextMessage(message.assistant(), message.text()));
                if (message.triggerResponse()) {
                    sendLink(new AiRealtimeInput.CreateResponse());
                }
            } else if (effect instanceof VoiceCallEffect.StopPlayback) {
                cancelDrain();
                cancelOutputIdle();
                playback.stop();
            } else if (effect instanceof VoiceCallEffect.CloseLink) {
                link.close();
            }
            return null;
        } catch (RuntimeException broken) {
            return classify(broken);
        }
    }

    private void failBatch(@NonNull VoiceCallEffect effect, @NonNull AiFailure failure) {
        recordFailure(effect.getClass().getSimpleName(), failure);
        dispatch(() -> apply(new VoiceCallEvent.Failed(failure)));
    }

    private void stopAssistant(boolean cancelGeneration, boolean clearUplink) {
        AiAudioPlayback.Heard heard = captureHeard();
        flushPlayback();
        if (clearUplink) {
            sendLink(new AiRealtimeInput.Clear());
        }
        if (cancelGeneration) {
            sendLink(new AiRealtimeInput.Cancel());
        }
        if (heard != null && heard.itemId() != null && !heard.itemId().isBlank()
                && heard.elapsedMs() > 0) {
            sendLink(new AiRealtimeInput.Truncate(
                    heard.itemId(), heard.contentIndex(), heard.elapsedMs()));
        }
    }

    @Nullable
    private AiAudioPlayback.Heard captureHeard() {
        try {
            return playback.captureHeard();
        } catch (RuntimeException broken) {
            recordFailure("playback.captureHeard", broken);
            return null;
        }
    }

    private void flushPlayback() {
        try {
            playback.flush();
        } catch (RuntimeException broken) {
            recordFailure("playback.flush", broken);
        }
    }

    private void sendLink(@NonNull AiRealtimeInput input) {
        try {
            link.send(input);
        } catch (RuntimeException broken) {
            recordFailure("link." + input.getClass().getSimpleName(), broken);
        }
    }

    private void cancelDrain() {
        ScheduledFuture<?> current = drainFuture;
        drainFuture = null;
        if (current != null) {
            current.cancel(false);
        }
    }

    private void cancelOutputIdle() {
        ScheduledFuture<?> current = outputIdleFuture;
        outputIdleFuture = null;
        if (current != null) {
            current.cancel(false);
        }
    }

    private void stopRouteObservation() {
        if (observingRoute) {
            observingRoute = false;
            try {
                routePort.removeObserver(routeObserver);
            } catch (RuntimeException broken) {
                recordFailure("routePort.removeObserver", broken);
            }
        }
    }

    // ---- 分类上报 ----

    private void recordFailure(@NonNull String site, @NonNull Throwable error) {
        recordFailure(site, classify(error));
    }

    private void recordFailure(@NonNull String site, @NonNull AiFailure failure) {
        trace.recordFailure(clock.now(), site, failure);
    }

    @NonNull
    private static AiFailure classify(@NonNull Throwable error) {
        if (error instanceof AiFailure domainFailure) {
            return domainFailure;
        }
        AiFailureKind kind = error instanceof RejectedExecutionException
                ? AiFailureKind.CANCELLED
                : AiFailureKind.UNKNOWN;
        return new AiFailure(kind, detailOf(error), error);
    }

    // ---- 对外快照 ----

    private void publish() {
        Listener target = listener;
        if (target == null) {
            return;
        }
        AiAudioInputSource effectiveInput = model.micMuted()
                ? AiAudioInputSource.MUTED
                : activeInputSource;
        AiVoiceSnapshot snapshot = new AiVoiceSnapshot(
                snapshotState(model.state()),
                model.turns(),
                model.level(),
                model.failure(),
                model.duplex(),
                model.micMuted(),
                model.audioRoute(),
                model.interruptible(),
                privateStreamCapable,
                effectiveInput
        );
        try {
            target.onSnapshot(snapshot);
        } catch (RuntimeException fromPage) {
            // 页面回调自己抛异常不能反过来打断通话，但必须留痕。
            recordFailure("listener.onSnapshot", fromPage);
        }
    }

    @NonNull
    private static AiVoiceSnapshot.State snapshotState(@NonNull VoiceCallState state) {
        return switch (state) {
            case IDLE, CONNECTING -> AiVoiceSnapshot.State.CONNECTING;
            case LISTENING -> AiVoiceSnapshot.State.LISTENING;
            case THINKING -> AiVoiceSnapshot.State.THINKING;
            case SPEAKING, DRAINING -> AiVoiceSnapshot.State.SPEAKING;
            case FAILED -> AiVoiceSnapshot.State.FAILED;
            case ENDED -> AiVoiceSnapshot.State.ENDED;
        };
    }

    // ---- 连接目标 ----

    @NonNull
    private RealtimePlan planFor() {
        AiSettings current = settings.load();
        AiVoiceConfig voice = current.voice();
        String apiKey = credentials.voiceKey(voice.model());
        if (apiKey == null || apiKey.isBlank()) {
            throw new AiFailure(AiFailureKind.VOICE_NOT_CONFIGURED, null);
        }
        return new RealtimePlan(
                voice.effectiveBaseUrl(),
                apiKey,
                voice.resolvedRealtimeModel(),
                current.preferences().systemPrompt());
    }

    @NonNull
    private static String detailOf(Throwable error) {
        String detail = error.getMessage();
        return detail == null || detail.isBlank() ? error.getClass().getSimpleName() : detail;
    }

    private record RealtimePlan(
            String baseUrl, String apiKey, String model, @Nullable String instructions) {
    }
}
