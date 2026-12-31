package com.yovo.lib_ai.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_ai.api.YoAiDiagnostics;
import com.yovo.lib_ai.error.YoAiErrorKind;
import com.yovo.lib_ai.error.YoAiErrors;
import com.yovo.lib_ai.error.YoAiHttpException;
import com.yovo.lib_ai.error.YoAiProtocolException;
import com.yovo.lib_ai.error.YoAiTransportException;
import com.yovo.lib_ai.internal.security.YoRedactor;

import com.yovo.lib_ai.provider.lib_common.network.AiWebSocket;
import com.yovo.lib_ai.provider.lib_common.network.AiWebSocketListener;
import com.yovo.lib_ai.provider.lib_common.network.LibCommonNetworkProvider;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * {@link YoRealtime.Connection} 的纯传输 WebSocket 实现。
 * 所有方言/协议细节（URL、握手头、建连首包、帧编解码与优雅关闭帧）一律委托给
 * {@link RealtimeWireProtocol} 策略对象，本类只维护连接生命周期、音频暂存闸门与单线程串行派发。
 */
final class RealtimeWebSocketLink implements YoRealtime.Connection {

    private static final String TAG = "YoRealtime";
    private static final long QWEN_HANDSHAKE_FALLBACK_MILLIS = 1_500L;
    private static final long SERVER_ERROR_CLOSE_SUPPRESS_NANOS = TimeUnit.SECONDS.toNanos(5L);
    private static final long AUDIO_DROP_WARN_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(5L);
    private static final int MAX_BUFFERED_AUDIO_BYTES = 512 * 1024;
    static final long MAX_OUTBOUND_AUDIO_QUEUE_BYTES = 256L * 1024L;
    private static final int QWEN_MAX_IMAGE_BYTES = YoRealtimeCapabilities.QWEN_MAX_IMAGE_BYTES;
    private static final ScheduledExecutorService HANDSHAKE_TIMER =
            Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "lib_ai-realtime-timer");
                thread.setDaemon(true);
                return thread;
            });

    private final AtomicBoolean opened = new AtomicBoolean();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicBoolean gracefulClosed = new AtomicBoolean();
    private final AtomicBoolean sessionReady = new AtomicBoolean();
    private final AtomicBoolean openedEmitted = new AtomicBoolean();
    private final AtomicBoolean serverErrorSeen = new AtomicBoolean();
    private final AtomicReference<Long> serverErrorAtNanos = new AtomicReference<>();
    private final AtomicReference<AiWebSocket> socket = new AtomicReference<>();

    private final Object audioLock = new Object();
    private final ArrayDeque<byte[]> pendingAudio = new ArrayDeque<>();
    private int pendingAudioBytes;
    private boolean audioReady;
    private boolean drainingAudio;
    private final AtomicLong lastAudioDropWarnNanos = new AtomicLong();
    private final AtomicInteger droppedAudioFramesSinceWarn = new AtomicInteger();
    private final AtomicBoolean audioPendingSinceCommit = new AtomicBoolean();
    private final AtomicBoolean qwenManualImagePendingCommit = new AtomicBoolean();
    private final AtomicBoolean everAppendedAudio = new AtomicBoolean();
    private final Object turnDetectionLock = new Object();
    @Nullable
    private volatile YoRealtimeTurnDetection activeTurnDetection;
    @Nullable
    private YoRealtimeTurnDetection pendingTurnDetectionUpdate;
    @Nullable
    private volatile ScheduledFuture<?> qwenHandshakeFallback;

    /**
     * 同响应文本通道去重锁：当 {@code modalities: ["text","audio"]} 时，部分网关/模型会同时下发
     * {@code response.audio_transcript.delta} 与 {@code response.text.delta}。
     * 同一 {@code response_id} 内只锁定最先到达的通道，杜绝双倍叠字。
     */
    private final Object textDedupLock = new Object();
    @Nullable
    private String activeTextResponseId;
    @NonNull
    private RealtimeWireProtocol.InboundAction.TextChannel activeTextChannel =
            RealtimeWireProtocol.InboundAction.TextChannel.NONE;

    /**
     * 协议层单活响应闸门：Realtime 协议要求同一连接上同时最多存在一个活跃 response。
     * 收到 {@code response.created} 后到 {@code response.done} 前，若上层发送 {@code response.create}，
     * 先挂起并在 {@code response.done} 到达后自动补发，避免触发 {@code conversation_already_has_active_response}。
     */
    private final Object responseLock = new Object();
    private boolean responseInProgress;
    private boolean toolOutputSentSinceResponse;
    @Nullable
    private YoRealtimeInput.CreateResponse pendingCreateResponse;

    private final ExecutorService callbacks = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "lib_ai-realtime");
        thread.setDaemon(true);
        return thread;
    });

    @Nullable
    private volatile YoRealtimeConfig config;
    @Nullable
    private volatile RealtimeWireProtocol protocol;
    @Nullable
    private volatile YoRealtimeListener listener;

    private final AiWebSocketListener socketListener = new AiWebSocketListener() {
        @Override
        public void onOpen(@NonNull AiWebSocket webSocket) {
            socket.set(webSocket);
            if (closed.get()) {
                socket.compareAndSet(webSocket, null);
                webSocket.cancel();
                return;
            }
            YoAiDiagnostics.i(TAG, "websocket opened");
            sendStartupFrames(webSocket);
        }

        @Override
        public void onTextMessage(@NonNull AiWebSocket webSocket, @NonNull String text) {
            onFrame(text);
        }

        @Override
        public void onBinaryMessage(@NonNull AiWebSocket webSocket, @NonNull byte[] bytes) {
            onBinaryFrame(bytes);
        }

        @Override
        public void onFailure(
                @NonNull AiWebSocket webSocket,
                int httpStatusCode,
                @NonNull Throwable throwable) {
            onFailure(webSocket, httpStatusCode, -1L, throwable);
        }

        @Override
        public void onFailure(
                @NonNull AiWebSocket webSocket,
                int httpStatusCode,
                long retryAfterMs,
                @NonNull Throwable throwable) {
            if (closed.get()) {
                return;
            }
            if (isRecentServerError()) {
                terminate(false, null, null);
                return;
            }
            YoAiDiagnostics.e(TAG, "websocket failure", throwable);
            terminate(
                    false,
                    failureKind(httpStatusCode, retryAfterMs, throwable),
                    failureMessage(httpStatusCode, throwable),
                    retryAfterMs);
        }

        @Override
        public void onClosing(@NonNull AiWebSocket webSocket, int code, @NonNull String reason) {
            if (closed.get() || isRecentServerError()) {
                return;
            }
            YoAiDiagnostics.w(TAG, "websocket closing code=" + code
                    + (reason.isEmpty() ? "" : " reason=" + reason));
        }

        @Override
        public void onClosed(@NonNull AiWebSocket webSocket, int code, @NonNull String reason) {
            if (closed.get()) {
                return;
            }
            if (isRecentServerError()) {
                terminate(false, null, null, -1L, false);
                return;
            }
            YoAiDiagnostics.i(TAG, "websocket closed code=" + code
                    + (reason.isEmpty() ? "" : " reason=" + reason));
            terminate(false, YoAiErrorKind.NETWORK, "连接被服务端关闭（" + code
                    + (reason.isEmpty() ? "" : " " + reason) + "）", -1L, false);
        }
    };

    RealtimeWebSocketLink() {
    }

    void open(@NonNull YoRealtimeConfig config, @NonNull YoRealtimeListener listener) {
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(listener, "listener");
        if (closed.get()) {
            throw new IllegalStateException("这个链接已经关闭，重开请新建一个实例");
        }
        if (!opened.compareAndSet(false, true)) {
            throw new IllegalStateException("同一个链接只能 open 一次");
        }
        RealtimeWireProtocol wire = config.dialect().createProtocol();
        this.config = config;
        this.activeTurnDetection = config.turnDetection();
        this.protocol = wire;
        this.listener = listener;
        String url = wire.webSocketUrl(config);
        YoAiDiagnostics.i(TAG, "realtime open: " + RealtimeWireCodec.redactUrl(url));
        try {
            AiWebSocket handle = LibCommonNetworkProvider.sharedRealtimePort().openWebSocket(
                    url, wire.handshakeHeaders(config), socketListener);
            socket.compareAndSet(null, handle);
            if (closed.get()) {
                socket.compareAndSet(handle, null);
                handle.cancel();
            }
        } catch (RuntimeException exception) {
            YoAiDiagnostics.e(TAG, "realtime open failed", exception);
            terminate(false, YoAiErrorKind.PROTOCOL, "建立 WebSocket 失败：" + messageOf(exception));
        }
    }

    @Override
    public void send(@NonNull YoRealtimeInput input) {
        Objects.requireNonNull(input, "input");
        if (closed.get()) {
            return;
        }
        if (input instanceof YoRealtimeInput.Audio audio) {
            synchronized (responseLock) {
                if (!responseInProgress) {
                    toolOutputSentSinceResponse = false;
                }
            }
            appendAudio(audio.pcm16());
            return;
        }
        YoRealtimeConfig cfg = config;
        if (input instanceof YoRealtimeInput.Clear
                && cfg != null
                && cfg.dialect() == YoRealtimeDialect.QWEN
                && !(activeTurnDetection instanceof YoRealtimeTurnDetection.Disabled)) {
            YoAiDiagnostics.d(TAG, "skip input_audio_buffer.clear under Qwen VAD mode");
            return;
        }
        if (input instanceof YoRealtimeInput.Image image) {
            if (!sessionReady.get()) {
                YoAiDiagnostics.d(TAG, "drop pre-handshake image frame before session ready");
                return;
            }
            if (cfg != null && cfg.dialect() == YoRealtimeDialect.QWEN) {
                if (image.data().length > QWEN_MAX_IMAGE_BYTES) {
                    String detail = "Qwen image payload exceeds safe wire budget ("
                            + image.data().length + " > " + QWEN_MAX_IMAGE_BYTES + " bytes); frame rejected";
                    YoAiDiagnostics.w(TAG, detail);
                    post(new YoRealtimeOutput.Failed(YoAiErrorKind.BAD_REQUEST, detail, -1L));
                    return;
                }
                // 百炼官方约束：每次 commit/clear 清空缓冲后，input_image_buffer.append 前必须至少存在一帧音频，否则返回 BAD_REQUEST
                if (!audioPendingSinceCommit.get()) {
                    int rate = cfg.inputWireFormat().sampleRateHz();
                    int bytes100ms = Math.max(320, (rate * 2) / 10);
                    sendAudio(new byte[bytes100ms]);
                }
                if (activeTurnDetection instanceof YoRealtimeTurnDetection.Disabled) {
                    qwenManualImagePendingCommit.set(true);
                }
            }
        }
        YoRealtimeInput effectiveInput = input;
        if (input instanceof YoRealtimeInput.UpdateSession update && update.turnDetection() != null) {
            YoRealtimeTurnDetection nextTd = update.turnDetection();
            boolean shouldClearQwenBeforeSwitch = false;
            synchronized (turnDetectionLock) {
                boolean tdChanged = !Objects.equals(activeTurnDetection, nextTd);
                if (!tdChanged) {
                    pendingTurnDetectionUpdate = null;
                    effectiveInput = new YoRealtimeInput.UpdateSession(
                            null, update.voice(), update.instructions(), update.tools());
                } else if (cfg != null && cfg.dialect() == YoRealtimeDialect.QWEN && audioPendingSinceCommit.get()) {
                    if (activeTurnDetection instanceof YoRealtimeTurnDetection.Disabled) {
                        shouldClearQwenBeforeSwitch = true;
                        audioPendingSinceCommit.set(false);
                        qwenManualImagePendingCommit.set(false);
                        activeTurnDetection = nextTd;
                        pendingTurnDetectionUpdate = null;
                    } else {
                        // VAD 模式下通义服务端忽略 clear，暂存待切换的 turn_detection，待本轮音频提交/结束后自动补发
                        pendingTurnDetectionUpdate = nextTd;
                        YoAiDiagnostics.i(TAG, "defer Qwen turn_detection change ("
                                + nextTd.getClass().getSimpleName() + ") while input audio is pending");
                        effectiveInput = new YoRealtimeInput.UpdateSession(
                                null, update.voice(), update.instructions(), update.tools());
                    }
                } else {
                    activeTurnDetection = nextTd;
                    pendingTurnDetectionUpdate = null;
                }
            }
            if (shouldClearQwenBeforeSwitch) {
                // 手动模式下切回 VAD 前先清空残留未提交音频，避免 Qwen 报 Cannot change turn_detection while input audio is pending
                try {
                    JSONObject clearFrame = protocol != null ? protocol.encodeInput(new YoRealtimeInput.Clear()) : null;
                    if (clearFrame != null) {
                        sendFrame(clearFrame);
                    }
                } catch (JSONException ex) {
                    YoAiDiagnostics.w(TAG, "encode Qwen clear frame failed: " + ex.getMessage());
                }
            }
        }
        if (effectiveInput instanceof YoRealtimeInput.Clear || effectiveInput instanceof YoRealtimeInput.Commit) {
            audioPendingSinceCommit.set(false);
            qwenManualImagePendingCommit.set(false);
        }
        if (effectiveInput instanceof YoRealtimeInput.Cancel || effectiveInput instanceof YoRealtimeInput.Clear) {
            synchronized (responseLock) {
                pendingCreateResponse = null;
                toolOutputSentSinceResponse = false;
            }
        }
        if (effectiveInput instanceof YoRealtimeInput.TextMessage
                || effectiveInput instanceof YoRealtimeInput.Commit) {
            synchronized (responseLock) {
                toolOutputSentSinceResponse = false;
            }
        }
        if (effectiveInput instanceof YoRealtimeInput.ToolOutput) {
            if (cfg != null
                    && cfg.dialect() == YoRealtimeDialect.QWEN
                    && activeTurnDetection instanceof YoRealtimeTurnDetection.Disabled
                    && qwenManualImagePendingCommit.compareAndSet(true, false)) {
                audioPendingSinceCommit.set(false);
                RealtimeWireProtocol commitWire = protocol;
                if (commitWire != null) {
                    try {
                        JSONObject commitFrame = commitWire.encodeInput(new YoRealtimeInput.Commit());
                        if (commitFrame != null) {
                            YoAiDiagnostics.d(TAG, "TX control type=" + commitFrame.optString("type", "frame")
                                    + " (materialize Qwen manual-commit image before ToolOutput)");
                            sendFrame(commitFrame);
                        }
                    } catch (JSONException ex) {
                        YoAiDiagnostics.w(TAG, "encode Qwen manual image commit frame failed: " + ex.getMessage());
                    }
                }
            }
            synchronized (responseLock) {
                toolOutputSentSinceResponse = true;
            }
        }
        if (effectiveInput instanceof YoRealtimeInput.CreateResponse create) {
            boolean geminiLive = cfg != null && cfg.dialect() == YoRealtimeDialect.GEMINI_LIVE;
            boolean emptyInstructions = create.instructions() == null || create.instructions().isBlank();
            synchronized (responseLock) {
                // Gemini Live 的 toolResponse 会自动续播模型回复，无需再发空 clientContent.turnComplete
                if (geminiLive && emptyInstructions && toolOutputSentSinceResponse) {
                    toolOutputSentSinceResponse = false;
                    YoAiDiagnostics.d(TAG, "skip redundant Gemini Live CreateResponse after ToolOutput");
                    return;
                }
                if (responseInProgress) {
                    if (toolOutputSentSinceResponse && !geminiLive) {
                        pendingCreateResponse = create;
                        YoAiDiagnostics.d(TAG, "defer tool-followup response.create until active response completes");
                    } else {
                        YoAiDiagnostics.d(TAG, "drop duplicate response.create while response in progress");
                    }
                    return;
                }
                toolOutputSentSinceResponse = false;
            }
        }
        if (effectiveInput instanceof YoRealtimeInput.CreateResponse
                || effectiveInput instanceof YoRealtimeInput.TextMessage
                || effectiveInput instanceof YoRealtimeInput.Commit) {
            clearServerErrorState();
        }
        RealtimeWireProtocol wire = protocol;
        if (wire == null) {
            return;
        }
        try {
            List<JSONObject> frames = wire.encodeInputs(effectiveInput, cfg);
            for (JSONObject frame : frames) {
                String payload = frame.toString();
                String frameType = frame.optString("type", "frame");
                if (BaseRealtimeProtocol.TYPE_SESSION_UPDATE.equals(frameType)) {
                    YoAiDiagnostics.i(TAG, "TX control type=" + frameType
                            + " " + summarizeSessionUpdate(frame)
                            + " bytes=" + payload.length());
                } else if (payload.length() >= 4096) {
                    YoAiDiagnostics.d(TAG, "TX control type=" + frameType
                            + " bytes=" + payload.length());
                } else {
                    YoAiDiagnostics.d(TAG, "TX control type=" + frameType);
                }
                sendTextPayload(payload);
            }
        } catch (JSONException exception) {
            terminate(false, YoAiErrorKind.PROTOCOL,
                    effectiveInput.getClass().getSimpleName() + " 编码失败：" + messageOf(exception));
        }
    }

    @Override
    public boolean supportsLiveUpdate(@NonNull YoRealtimeInput.UpdateSession update) {
        Objects.requireNonNull(update, "update");
        YoRealtimeConfig cfg = config;
        if (cfg == null || !cfg.dialect().supportsDynamicSessionUpdate()) {
            return false;
        }
        if (cfg.dialect() == YoRealtimeDialect.QWEN
                && update.turnDetection() != null
                && everAppendedAudio.get()) {
            synchronized (turnDetectionLock) {
                if (!Objects.equals(activeTurnDetection, update.turnDetection())) {
                    return false;
                }
            }
        }
        return true;
    }

    @Override
    public void close() {
        YoAiDiagnostics.d(TAG, "close requested");
        terminate(true, null, null);
    }

    // ---------------------------------------------------------------- 上行

    private void sendStartupFrames(@NonNull AiWebSocket webSocket) {
        YoRealtimeConfig snapshot = config;
        RealtimeWireProtocol wire = protocol;
        if (snapshot == null || wire == null) {
            return;
        }
        try {
            List<JSONObject> startupFrames = wire.onTransportOpen(snapshot);
            for (JSONObject frame : startupFrames) {
                if (closed.get()) {
                    return;
                }
                if (!webSocket.sendText(frame.toString())) {
                    terminate(false, YoAiErrorKind.NETWORK, "会话启动帧发送失败");
                    return;
                }
            }
        } catch (JSONException exception) {
            terminate(false, YoAiErrorKind.PROTOCOL, "会话启动帧编码失败：" + messageOf(exception));
        }
    }

    private void appendAudio(@NonNull byte[] pcm16) {
        if (pcm16.length < 2 || closed.get()) {
            return;
        }
        byte[] frame = (pcm16.length & 1) == 0 ? pcm16 : Arrays.copyOf(pcm16, pcm16.length - 1);
        boolean shouldDrain = false;
        synchronized (audioLock) {
            if (closed.get()) {
                return;
            }
            enqueueAudioLocked(frame);
            if (audioReady && !drainingAudio) {
                drainingAudio = true;
                shouldDrain = true;
            }
        }
        if (shouldDrain) {
            drainPendingAudio();
        }
    }

    private void sendAudio(@NonNull byte[] pcm16) {
        if (closed.get()) {
            return;
        }
        RealtimeWireProtocol wire = protocol;
        YoRealtimeConfig snapshot = config;
        AiWebSocket current = socket.get();
        if (wire == null || snapshot == null || current == null) {
            return;
        }
        long queued = current.queueSize();
        if (queued > MAX_OUTBOUND_AUDIO_QUEUE_BYTES) {
            recordDroppedAudioFrame(queued);
            return;
        }
        String fastFrame = wire.encodeAudioFrame(pcm16, snapshot);
        if (fastFrame != null) {
            everAppendedAudio.set(true);
            audioPendingSinceCommit.set(true);
            if (!current.sendText(fastFrame) && !closed.get()) {
                terminate(false, YoAiErrorKind.NETWORK, "上行音频发送失败");
            }
            return;
        }
        try {
            List<JSONObject> frames = wire.encodeInputs(new YoRealtimeInput.Audio(pcm16), snapshot);
            if (!frames.isEmpty()) {
                everAppendedAudio.set(true);
                audioPendingSinceCommit.set(true);
                for (JSONObject frame : frames) {
                    if (!current.sendText(frame.toString()) && !closed.get()) {
                        terminate(false, YoAiErrorKind.NETWORK, "上行音频发送失败");
                        return;
                    }
                }
            }
        } catch (JSONException exception) {
            terminate(false, YoAiErrorKind.PROTOCOL, "上行音频编码失败：" + messageOf(exception));
        }
    }

    private void recordDroppedAudioFrame(long queuedBytes) {
        int dropped = droppedAudioFramesSinceWarn.incrementAndGet();
        long now = System.nanoTime();
        long prev = lastAudioDropWarnNanos.get();
        if (prev == 0L || now - prev >= AUDIO_DROP_WARN_INTERVAL_NANOS) {
            if (lastAudioDropWarnNanos.compareAndSet(prev, now)) {
                int reported = droppedAudioFramesSinceWarn.getAndSet(0);
                YoAiDiagnostics.w(TAG, "dropping outbound audio due to WebSocket queue pressure ("
                        + queuedBytes + " > " + MAX_OUTBOUND_AUDIO_QUEUE_BYTES
                        + " bytes, droppedFrames=" + Math.max(dropped, reported) + ")");
            }
        }
    }

    // ---------------------------------------------------------------- 收帧

    private void onFrame(@NonNull String text) {
        if (closed.get()) {
            return;
        }
        YoRealtimeConfig snapshot = config;
        RealtimeWireProtocol wire = protocol;
        if (snapshot == null || wire == null) {
            return;
        }
        RealtimeWireProtocol.InboundAction action;
        try {
            action = wire.onTextFrame(text, snapshot);
        } catch (YoAiProtocolException | JSONException exception) {
            terminate(false, YoAiErrorKind.PROTOCOL, messageOf(exception));
            return;
        }
        logInboundProtocolSummaryIfRelevant(text);
        dispatchAction(action, snapshot);
    }

    private void onBinaryFrame(@NonNull byte[] bytes) {
        if (closed.get()) {
            return;
        }
        YoRealtimeConfig snapshot = config;
        RealtimeWireProtocol wire = protocol;
        if (snapshot == null || wire == null) {
            return;
        }
        RealtimeWireProtocol.InboundAction action;
        try {
            action = wire.onBinaryFrame(bytes, snapshot);
        } catch (YoAiProtocolException exception) {
            terminate(false, YoAiErrorKind.PROTOCOL, messageOf(exception));
            return;
        }
        dispatchAction(action, snapshot);
    }

    private void dispatchAction(
            @NonNull RealtimeWireProtocol.InboundAction action,
            @NonNull YoRealtimeConfig snapshot) {
        switch (action) {
            case RealtimeWireProtocol.InboundAction.Ignore ignored -> {
            }
            case RealtimeWireProtocol.InboundAction.Handshake handshake -> {
                for (JSONObject reply : handshake.replyFrames()) {
                    String replyType = reply.optString("type", "unknown");
                    if (BaseRealtimeProtocol.TYPE_SESSION_UPDATE.equals(replyType)) {
                        YoAiDiagnostics.i(TAG, "TX handshake type=" + replyType
                                + " " + summarizeSessionUpdate(reply));
                    } else {
                        YoAiDiagnostics.i(TAG, "TX handshake type=" + replyType);
                    }
                    if (!sendFrame(reply)) {
                        terminate(false, YoAiErrorKind.NETWORK, "握手响应帧发送失败");
                        return;
                    }
                }
                if (handshake.markReady() || handshake.emitOpened()) {
                    cancelQwenHandshakeFallback();
                    markSessionReadyAndOpen(snapshot, handshake.markReady(), handshake.emitOpened());
                } else if (snapshot.dialect() == YoRealtimeDialect.QWEN && !handshake.replyFrames().isEmpty()) {
                    scheduleQwenHandshakeFallback(snapshot);
                }
            }
            case RealtimeWireProtocol.InboundAction.Emit emit -> handleEmit(emit);
            case RealtimeWireProtocol.InboundAction.EmitAll emitAll -> {
                for (RealtimeWireProtocol.InboundAction.Emit emit : emitAll.events()) {
                    if (closed.get()) {
                        return;
                    }
                    handleEmit(emit);
                }
            }
            case RealtimeWireProtocol.InboundAction.ServerClosed serverClosed -> {
                if (serverClosed.usage() != null) {
                    post(new YoRealtimeOutput.ResponseDone("completed", serverClosed.usage(), null));
                }
                String reason = serverClosed.reason();
                if ("close_requested".equalsIgnoreCase(reason) || isRecentServerError()) {
                    terminate(false, null, null);
                } else {
                    String detail = reason == null || reason.isBlank()
                            ? "会话已由服务端结束"
                            : "会话已结束（" + reason + "）";
                    terminate(false, YoAiErrorKind.NETWORK, detail);
                }
            }
        }
    }

    private void handleEmit(@NonNull RealtimeWireProtocol.InboundAction.Emit emit) {
        if (emit.output() instanceof YoRealtimeOutput.Failed failed) {
            YoAiDiagnostics.e(TAG, "server error [" + failed.kind() + "]: " + failed.message());
            synchronized (responseLock) {
                responseInProgress = false;
                pendingCreateResponse = null;
                toolOutputSentSinceResponse = false;
            }
            resetTextDedup();
            markServerErrorSeen();
            post(failed);
            return;
        }
        clearServerErrorState();
        if (emit.textChannel() != RealtimeWireProtocol.InboundAction.TextChannel.NONE
                && emit.output() instanceof YoRealtimeOutput.AssistantText assistantText) {
            if (!acceptTextChannel(assistantText.responseId(), emit.textChannel())) {
                return;
            }
        }
        YoRealtimeInput.CreateResponse flushCreateResponse = null;
        boolean flushPendingTurnDetection = false;
        if (emit.output() instanceof YoRealtimeOutput.ToolCall toolCall) {
            YoAiDiagnostics.i(TAG, "RX ToolCall callId=" + toolCall.callId()
                    + " name=" + toolCall.name()
                    + " argsLen=" + toolCall.arguments().length());
        }
        if (emit.output() instanceof YoRealtimeOutput.InputCommitted
                || emit.output() instanceof YoRealtimeOutput.SpeechStopped) {
            audioPendingSinceCommit.set(false);
            qwenManualImagePendingCommit.set(false);
            flushPendingTurnDetection = true;
        }
        if (emit.output() instanceof YoRealtimeOutput.SpeechStarted) {
            synchronized (responseLock) {
                // 工具结果已提交且正等待 Response #1 结束补发续播时，不得因短暂环境声丢弃 pendingCreateResponse
                if (!toolOutputSentSinceResponse) {
                    pendingCreateResponse = null;
                }
            }
        } else if (emit.output() instanceof YoRealtimeOutput.ResponseCreated created) {
            audioPendingSinceCommit.set(false);
            qwenManualImagePendingCommit.set(false);
            flushPendingTurnDetection = true;
            synchronized (responseLock) {
                responseInProgress = true;
                pendingCreateResponse = null;
                toolOutputSentSinceResponse = false;
            }
            synchronized (textDedupLock) {
                activeTextResponseId = created.responseId();
                activeTextChannel = RealtimeWireProtocol.InboundAction.TextChannel.NONE;
            }
        } else if (emit.output() instanceof YoRealtimeOutput.ResponseDone done) {
            String st = done.status();
            boolean cancelledOrFailed = "cancelled".equalsIgnoreCase(st)
                    || "failed".equalsIgnoreCase(st);
            synchronized (responseLock) {
                responseInProgress = false;
                if (!cancelledOrFailed) {
                    flushCreateResponse = pendingCreateResponse;
                }
                pendingCreateResponse = null;
                toolOutputSentSinceResponse = false;
            }
            resetTextDedup();
            if (!audioPendingSinceCommit.get()) {
                flushPendingTurnDetection = true;
            }
        }
        post(emit.output());
        if (flushPendingTurnDetection && !closed.get()) {
            flushDeferredTurnDetection();
        }
        if (flushCreateResponse != null && !closed.get()) {
            send(flushCreateResponse);
        }
    }

    private void flushDeferredTurnDetection() {
        YoRealtimeTurnDetection deferred;
        synchronized (turnDetectionLock) {
            if (pendingTurnDetectionUpdate == null || audioPendingSinceCommit.get()) {
                return;
            }
            deferred = pendingTurnDetectionUpdate;
            pendingTurnDetectionUpdate = null;
            if (Objects.equals(activeTurnDetection, deferred)) {
                return;
            }
        }
        YoAiDiagnostics.i(TAG, "flushing deferred Qwen turn_detection change ("
                + deferred.getClass().getSimpleName() + ")");
        send(new YoRealtimeInput.UpdateSession(deferred, null, null, null));
    }

    @NonNull
    private static String summarizeSessionUpdate(@NonNull JSONObject frame) {
        JSONObject session = frame.optJSONObject("session");
        if (session == null) {
            return "tools=none";
        }
        String toolsSummary;
        if (!session.has("tools")) {
            toolsSummary = "tools=omitted";
        } else {
            org.json.JSONArray arr = session.optJSONArray("tools");
            toolsSummary = "tools=" + (arr == null ? 0 : arr.length());
        }
        String tdSummary = "td=omitted";
        if (session.has("turn_detection")) {
            if (session.isNull("turn_detection")) {
                tdSummary = "td=null";
            } else {
                JSONObject td = session.optJSONObject("turn_detection");
                tdSummary = "td=" + (td == null ? "custom" : td.optString("type", "custom"));
            }
        } else {
            JSONObject audio = session.optJSONObject("audio");
            JSONObject input = audio == null ? null : audio.optJSONObject("input");
            if (input != null && input.has("turn_detection")) {
                if (input.isNull("turn_detection")) {
                    tdSummary = "td=null";
                } else {
                    JSONObject td = input.optJSONObject("turn_detection");
                    tdSummary = "td=" + (td == null ? "custom" : td.optString("type", "custom"));
                }
            }
        }
        return toolsSummary + " " + tdSummary;
    }

    private static void logInboundProtocolSummaryIfRelevant(@NonNull String raw) {
        if (!raw.contains("\"session.updated\"")
                && !raw.contains("\"function_call\"")) {
            return;
        }
        try {
            JSONObject obj = new JSONObject(raw);
            String type = obj.optString("type", "");
            if (BaseRealtimeProtocol.TYPE_SESSION_UPDATED.equals(type)) {
                YoAiDiagnostics.i(TAG, "RX session.updated " + summarizeSessionUpdate(obj));
            } else if (BaseRealtimeProtocol.TYPE_OUTPUT_ITEM_ADDED.equals(type)
                    || BaseRealtimeProtocol.TYPE_OUTPUT_ITEM_DONE.equals(type)) {
                JSONObject item = obj.optJSONObject("item");
                if (item != null && "function_call".equals(item.optString("type", ""))) {
                    YoAiDiagnostics.i(TAG, "RX " + type + " function_call id="
                            + item.optString("call_id", item.optString("id", ""))
                            + " name=" + item.optString("name", ""));
                }
            }
        } catch (JSONException ignored) {
            // 仅诊断日志，不影响主流程
        }
    }

    private boolean sendFrame(@NonNull JSONObject frame) {
        return sendTextPayload(frame.toString());
    }

    private boolean sendTextPayload(@NonNull String payload) {
        AiWebSocket current = socket.get();
        if (current == null) {
            return false;
        }
        return current.sendText(payload);
    }

    private void enqueueAudioLocked(@NonNull byte[] frame) {
        pendingAudio.addLast(frame);
        pendingAudioBytes += frame.length;
        while (pendingAudioBytes > MAX_BUFFERED_AUDIO_BYTES) {
            byte[] oldest = pendingAudio.pollFirst();
            if (oldest == null) {
                break;
            }
            pendingAudioBytes -= oldest.length;
        }
    }

    private void markSessionReadyAndOpen(
            @NonNull YoRealtimeConfig snapshot,
            boolean markReady,
            boolean emitOpened) {
        if (closed.get()) {
            return;
        }
        if (markReady && sessionReady.compareAndSet(false, true)) {
            int bufferedBytes;
            boolean shouldDrain = false;
            synchronized (audioLock) {
                bufferedBytes = pendingAudioBytes;
                audioReady = true;
                if (!drainingAudio && !pendingAudio.isEmpty()) {
                    drainingAudio = true;
                    shouldDrain = true;
                }
            }
            YoAiDiagnostics.i(TAG, "session ready, flushing buffered audio bytes=" + bufferedBytes);
            if (shouldDrain) {
                drainPendingAudio();
            }
        }
        if (emitOpened && openedEmitted.compareAndSet(false, true)) {
            clearServerErrorState();
            post(new YoRealtimeOutput.Opened(
                    snapshot.inputWireFormat().sampleRateHz(),
                    snapshot.outputWireFormat().sampleRateHz(),
                    snapshot.dialect().nativeFullDuplex()));
        }
    }

    private void markServerErrorSeen() {
        serverErrorAtNanos.set(System.nanoTime());
        serverErrorSeen.set(true);
    }

    private void clearServerErrorState() {
        serverErrorSeen.set(false);
        serverErrorAtNanos.set(null);
    }

    private boolean isRecentServerError() {
        if (!serverErrorSeen.get()) {
            return false;
        }
        Long recordedAt = serverErrorAtNanos.get();
        if (recordedAt == null) {
            return false;
        }
        if (System.nanoTime() - recordedAt <= SERVER_ERROR_CLOSE_SUPPRESS_NANOS) {
            return true;
        }
        clearServerErrorState();
        return false;
    }

    private void scheduleQwenHandshakeFallback(@NonNull YoRealtimeConfig snapshot) {
        cancelQwenHandshakeFallback();
        qwenHandshakeFallback = HANDSHAKE_TIMER.schedule(() -> {
            if (!closed.get() && !sessionReady.get()) {
                YoAiDiagnostics.w(TAG, "Qwen session.updated timeout ("
                        + QWEN_HANDSHAKE_FALLBACK_MILLIS + "ms), releasing handshake gate");
                markSessionReadyAndOpen(snapshot, true, true);
            }
        }, QWEN_HANDSHAKE_FALLBACK_MILLIS, TimeUnit.MILLISECONDS);
    }

    private void cancelQwenHandshakeFallback() {
        ScheduledFuture<?> future = qwenHandshakeFallback;
        qwenHandshakeFallback = null;
        if (future != null) {
            future.cancel(false);
        }
    }

    private boolean acceptTextChannel(
            @Nullable String responseId,
            @NonNull RealtimeWireProtocol.InboundAction.TextChannel channel) {
        synchronized (textDedupLock) {
            if (activeTextChannel == RealtimeWireProtocol.InboundAction.TextChannel.NONE
                    || (responseId != null && !responseId.equals(activeTextResponseId))) {
                activeTextResponseId = responseId;
                activeTextChannel = channel;
                return true;
            }
            return activeTextChannel == channel;
        }
    }

    private void resetTextDedup() {
        synchronized (textDedupLock) {
            activeTextResponseId = null;
            activeTextChannel = RealtimeWireProtocol.InboundAction.TextChannel.NONE;
        }
    }

    private void drainPendingAudio() {
        boolean finishedCleanly = false;
        try {
            while (!closed.get()) {
                byte[] next;
                synchronized (audioLock) {
                    if (closed.get() || !audioReady) {
                        drainingAudio = false;
                        finishedCleanly = true;
                        return;
                    }
                    next = pendingAudio.pollFirst();
                    if (next == null) {
                        drainingAudio = false;
                        finishedCleanly = true;
                        return;
                    }
                    pendingAudioBytes -= next.length;
                }
                sendAudio(next);
            }
        } finally {
            if (!finishedCleanly) {
                synchronized (audioLock) {
                    drainingAudio = false;
                }
            }
        }
    }

    // ---------------------------------------------------------------- 收尾

    private void terminate(boolean graceful, @Nullable YoAiErrorKind kind, @Nullable String message) {
        terminate(graceful, kind, message, -1L, true);
    }

    private void terminate(
            boolean graceful,
            @Nullable YoAiErrorKind kind,
            @Nullable String message,
            long retryAfterMs) {
        terminate(graceful, kind, message, retryAfterMs, true);
    }

    private void terminate(
            boolean graceful,
            @Nullable YoAiErrorKind kind,
            @Nullable String message,
            long retryAfterMs,
            boolean cancelTransport) {
        if (graceful) {
            gracefulClosed.set(true);
            listener = null;
        }
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        cancelQwenHandshakeFallback();
        resetTextDedup();
        audioPendingSinceCommit.set(false);
        qwenManualImagePendingCommit.set(false);
        RealtimeWireProtocol wire = protocol;
        if (wire != null) {
            wire.reset();
        }
        boolean wasReady = sessionReady.getAndSet(false);
        AiWebSocket current = socket.getAndSet(null);
        if (current != null) {
            if (graceful && wasReady) {
                if (wire != null) {
                    try {
                        JSONObject closeFrame = wire.encodeGracefulClose();
                        if (closeFrame != null) {
                            current.sendText(closeFrame.toString());
                        }
                    } catch (JSONException ex) {
                        YoAiDiagnostics.w(TAG, "encode graceful close frame failed: " + ex.getMessage());
                    }
                }
                current.close(1000, "bye");
            } else if (cancelTransport) {
                current.cancel();
            }
        }
        synchronized (audioLock) {
            audioReady = false;
            pendingAudio.clear();
            pendingAudioBytes = 0;
        }
        synchronized (responseLock) {
            responseInProgress = false;
            pendingCreateResponse = null;
            toolOutputSentSinceResponse = false;
        }
        if (!graceful) {
            if (kind != null) {
                post(new YoRealtimeOutput.Failed(kind, message == null ? "" : message, retryAfterMs));
            }
            post(new YoRealtimeOutput.Closed());
        }
        callbacks.shutdown();
    }

    private void post(@NonNull YoRealtimeOutput output) {
        try {
            callbacks.execute(() -> deliver(output));
        } catch (RejectedExecutionException ex) {
            YoAiDiagnostics.d(TAG, "drop realtime callback after shutdown: " + output.getClass().getSimpleName());
        }
    }

    private void deliver(@NonNull YoRealtimeOutput output) {
        if (gracefulClosed.get()) {
            return;
        }
        YoRealtimeListener target = listener;
        if (target == null) {
            return;
        }
        try {
            target.onOutput(output);
        } catch (RuntimeException ex) {
            YoAiDiagnostics.w(TAG, "realtime listener callback threw: " + ex.getMessage());
        }
    }

    // ---------------------------------------------------------------- 失败分类

    @NonNull
    private static YoAiErrorKind failureKind(
            int httpStatusCode,
            long retryAfterMs,
            @NonNull Throwable throwable) {
        if (httpStatusCode > 0) {
            return YoAiErrors.kindOf(new YoAiHttpException(
                    "WebSocket 握手被拒绝", httpStatusCode, null, null, null, retryAfterMs));
        }
        return YoAiErrors.kindOf(new YoAiTransportException(messageOf(throwable), throwable));
    }

    @NonNull
    private static String failureMessage(int httpStatusCode, @NonNull Throwable throwable) {
        String detail = YoRedactor.redact(messageOf(throwable));
        if (httpStatusCode <= 0) {
            return detail;
        }
        return "WebSocket 握手被拒绝（HTTP " + httpStatusCode + "）：" + detail;
    }

    @NonNull
    private static String messageOf(@Nullable Throwable throwable) {
        if (throwable == null) {
            return "未知错误";
        }
        String message = throwable.getMessage();
        return message == null || message.isBlank()
                ? throwable.getClass().getSimpleName()
                : message;
    }
}
