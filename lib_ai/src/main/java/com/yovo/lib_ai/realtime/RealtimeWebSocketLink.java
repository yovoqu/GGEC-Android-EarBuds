package com.yovo.lib_ai.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_ai.api.YoAiDiagnostics;
import com.yovo.lib_ai.error.YoAiErrorKind;
import com.yovo.lib_ai.error.YoAiErrors;
import com.yovo.lib_ai.error.YoAiHttpException;
import com.yovo.lib_ai.error.YoAiProtocolException;
import com.yovo.lib_ai.error.YoAiTransportException;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

/**
 * {@link YoRealtime.Connection} 的纯传输 WebSocket 实现。
 * 所有方言/协议细节（URL、握手头、建连首包、帧编解码与优雅关闭帧）一律委托给
 * {@link RealtimeWireProtocol} 策略对象，本类只维护连接生命周期、音频暂存闸门与单线程串行派发。
 */
final class RealtimeWebSocketLink implements YoRealtime.Connection {

    private static final String TAG = "YoRealtime";
    private static final long CONNECT_TIMEOUT_MILLIS = 25_000L;
    private static final long WRITE_TIMEOUT_MILLIS = 15_000L;
    private static final long PING_INTERVAL_MILLIS = 45_000L;
    private static final long QWEN_HANDSHAKE_FALLBACK_MILLIS = 1_500L;
    private static final int MAX_BUFFERED_AUDIO_BYTES = 512 * 1024;
    private static final int QWEN_MAX_IMAGE_BYTES = 256 * 1024;
    private static final ScheduledExecutorService HANDSHAKE_TIMER =
            Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "lib_ai-realtime-timer");
                thread.setDaemon(true);
                return thread;
            });

    static final OkHttpClient SHARED_CLIENT = new OkHttpClient.Builder()
            .connectTimeout(CONNECT_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .writeTimeout(WRITE_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
            .pingInterval(PING_INTERVAL_MILLIS, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)
            .build();

    private final AtomicBoolean opened = new AtomicBoolean();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicBoolean gracefulClosed = new AtomicBoolean();
    private final AtomicBoolean sessionReady = new AtomicBoolean();
    private final AtomicBoolean openedEmitted = new AtomicBoolean();
    private final AtomicBoolean serverErrorSeen = new AtomicBoolean();
    private final AtomicReference<WebSocket> socket = new AtomicReference<>();

    private final Object audioLock = new Object();
    private final ArrayDeque<byte[]> pendingAudio = new ArrayDeque<>();
    private int pendingAudioBytes;
    private final AtomicBoolean audioFrameSentInSession = new AtomicBoolean();
    private final AtomicBoolean audioPendingSinceCommit = new AtomicBoolean();
    @Nullable
    private volatile YoRealtimeTurnDetection activeTurnDetection;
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

    private final WebSocketListener socketListener = new WebSocketListener() {
        @Override
        public void onOpen(@NonNull WebSocket webSocket, @NonNull Response response) {
            socket.set(webSocket);
            YoAiDiagnostics.i(TAG, "websocket opened");
            if (closed.get()) {
                webSocket.close(1000, "bye");
                return;
            }
            sendStartupFrames(webSocket);
        }

        @Override
        public void onMessage(@NonNull WebSocket webSocket, @NonNull String text) {
            onFrame(text);
        }

        @Override
        public void onFailure(
                @NonNull WebSocket webSocket,
                @NonNull Throwable throwable,
                @Nullable Response response) {
            if (closed.get()) {
                return;
            }
            if (serverErrorSeen.get()) {
                terminate(false, null, null);
                return;
            }
            YoAiDiagnostics.e(TAG, "websocket failure", throwable);
            terminate(false, failureKind(response, throwable), failureMessage(response, throwable));
        }

        @Override
        public void onClosing(@NonNull WebSocket webSocket, int code, @NonNull String reason) {
            webSocket.close(1000, "bye");
            if (closed.get()) {
                return;
            }
            if (serverErrorSeen.get()) {
                terminate(false, null, null);
                return;
            }
            YoAiDiagnostics.w(TAG, "websocket closing code=" + code
                    + (reason.isEmpty() ? "" : " reason=" + reason));
            terminate(false, YoAiErrorKind.NETWORK, "连接被服务端关闭（" + code
                    + (reason.isEmpty() ? "" : " " + reason) + "）");
        }

        @Override
        public void onClosed(@NonNull WebSocket webSocket, int code, @NonNull String reason) {
            if (closed.get()) {
                return;
            }
            if (serverErrorSeen.get()) {
                terminate(false, null, null);
                return;
            }
            YoAiDiagnostics.i(TAG, "websocket closed code=" + code
                    + (reason.isEmpty() ? "" : " reason=" + reason));
            terminate(false, YoAiErrorKind.NETWORK, "连接被服务端关闭（" + code
                    + (reason.isEmpty() ? "" : " " + reason) + "）");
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
        RealtimeWireProtocol wire = RealtimeWireProtocol.forDialect(config.dialect());
        this.config = config;
        this.activeTurnDetection = config.turnDetection();
        this.protocol = wire;
        this.listener = listener;
        String url = wire.webSocketUrl(config);
        YoAiDiagnostics.i(TAG, "realtime open: " + url);
        try {
            Request.Builder builder = new Request.Builder().url(url);
            for (Map.Entry<String, String> header : wire.handshakeHeaders(config).entrySet()) {
                builder.header(header.getKey(), header.getValue());
            }
            WebSocket handle = SHARED_CLIENT.newWebSocket(builder.build(), socketListener);
            socket.compareAndSet(null, handle);
            if (closed.get()) {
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
                    YoAiDiagnostics.w(TAG, "Qwen image payload exceeds 256KB (" + image.data().length + " bytes)");
                }
                // 百炼官方约束：input_image_buffer.append 前必须至少发送过一帧音频，否则服务端返回 BAD_REQUEST
                if (audioFrameSentInSession.compareAndSet(false, true)) {
                    int rate = cfg.inputWireFormat().sampleRateHz();
                    int bytes100ms = Math.max(320, (rate * 2) / 10);
                    sendAudio(new byte[bytes100ms]);
                }
            }
        }
        YoRealtimeInput effectiveInput = input;
        if (input instanceof YoRealtimeInput.UpdateSession update && update.turnDetection() != null) {
            YoRealtimeTurnDetection nextTd = update.turnDetection();
            boolean tdChanged = !Objects.equals(activeTurnDetection, nextTd);
            if (!tdChanged) {
                effectiveInput = new YoRealtimeInput.UpdateSession(
                        null, update.voice(), update.instructions(), update.tools());
            } else if (cfg != null && cfg.dialect() == YoRealtimeDialect.QWEN && audioPendingSinceCommit.get()) {
                if (activeTurnDetection instanceof YoRealtimeTurnDetection.Disabled) {
                    // 手动模式下切回 VAD 前先清空残留未提交音频，避免 Qwen 报 Cannot change turn_detection while input audio is pending
                    try {
                        JSONObject clearFrame = protocol != null ? protocol.encodeInput(new YoRealtimeInput.Clear()) : null;
                        if (clearFrame != null) {
                            sendFrame(clearFrame);
                        }
                    } catch (JSONException ignored) {
                    }
                    audioPendingSinceCommit.set(false);
                    activeTurnDetection = nextTd;
                } else {
                    // VAD 模式下通义服务端忽略 clear，若已有未提交音频则本次仅同步指令/工具，跳过 turn_detection 变更防 BAD_REQUEST
                    YoAiDiagnostics.d(TAG, "omit Qwen turn_detection change while input audio is pending");
                    effectiveInput = new YoRealtimeInput.UpdateSession(
                            null, update.voice(), update.instructions(), update.tools());
                }
            } else {
                activeTurnDetection = nextTd;
            }
        }
        if (effectiveInput instanceof YoRealtimeInput.Clear || effectiveInput instanceof YoRealtimeInput.Commit) {
            audioPendingSinceCommit.set(false);
        }
        if (effectiveInput instanceof YoRealtimeInput.Cancel || effectiveInput instanceof YoRealtimeInput.Clear) {
            synchronized (responseLock) {
                pendingCreateResponse = null;
                toolOutputSentSinceResponse = false;
            }
        }
        if (effectiveInput instanceof YoRealtimeInput.ToolOutput) {
            synchronized (responseLock) {
                toolOutputSentSinceResponse = true;
            }
        }
        if (effectiveInput instanceof YoRealtimeInput.CreateResponse create) {
            synchronized (responseLock) {
                if (responseInProgress) {
                    if (toolOutputSentSinceResponse) {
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
        RealtimeWireProtocol wire = protocol;
        if (wire == null) {
            return;
        }
        try {
            JSONObject frame = wire.encodeInput(effectiveInput);
            if (frame != null) {
                YoAiDiagnostics.d(TAG, "TX control type=" + frame.optString("type", "unknown"));
                sendFrame(frame);
            }
        } catch (JSONException exception) {
            terminate(false, YoAiErrorKind.PROTOCOL,
                    effectiveInput.getClass().getSimpleName() + " 编码失败：" + messageOf(exception));
        }
    }

    @Override
    public void close() {
        YoAiDiagnostics.d(TAG, "close requested");
        terminate(true, null, null);
    }

    // ---------------------------------------------------------------- 上行

    private void sendStartupFrames(@NonNull WebSocket webSocket) {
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
                if (!webSocket.send(frame.toString())) {
                    terminate(false, YoAiErrorKind.NETWORK, "会话启动帧发送失败");
                    return;
                }
            }
        } catch (JSONException exception) {
            terminate(false, YoAiErrorKind.PROTOCOL, "会话启动帧编码失败：" + messageOf(exception));
        }
    }

    private void appendAudio(@NonNull byte[] pcm16) {
        if (pcm16.length < 2) {
            return;
        }
        byte[] frame = (pcm16.length & 1) == 0 ? pcm16 : Arrays.copyOf(pcm16, pcm16.length - 1);
        if (!sessionReady.get()) {
            buffer(frame);
            return;
        }
        sendAudio(frame);
    }

    private void sendAudio(@NonNull byte[] pcm16) {
        RealtimeWireProtocol wire = protocol;
        if (wire == null) {
            return;
        }
        try {
            JSONObject frame = wire.encodeInput(new YoRealtimeInput.Audio(pcm16));
            if (frame != null) {
                audioFrameSentInSession.set(true);
                audioPendingSinceCommit.set(true);
                if (!sendFrame(frame)) {
                    terminate(false, YoAiErrorKind.NETWORK, "上行音频发送失败");
                }
            }
        } catch (JSONException exception) {
            terminate(false, YoAiErrorKind.PROTOCOL, "上行音频编码失败：" + messageOf(exception));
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
        switch (action) {
            case RealtimeWireProtocol.InboundAction.Ignore ignored -> {
            }
            case RealtimeWireProtocol.InboundAction.Handshake handshake -> {
                for (JSONObject reply : handshake.replyFrames()) {
                    YoAiDiagnostics.i(TAG, "TX handshake type=" + reply.optString("type", "unknown"));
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
            case RealtimeWireProtocol.InboundAction.Emit emit -> {
                if (emit.output() instanceof YoRealtimeOutput.Failed failed) {
                    YoAiDiagnostics.e(TAG, "server error [" + failed.kind() + "]: " + failed.message());
                    synchronized (responseLock) {
                        responseInProgress = false;
                        pendingCreateResponse = null;
                        toolOutputSentSinceResponse = false;
                    }
                    resetTextDedup();
                    serverErrorSeen.set(true);
                    post(failed);
                } else {
                    serverErrorSeen.set(false);
                    if (emit.textChannel() != RealtimeWireProtocol.InboundAction.TextChannel.NONE
                            && emit.output() instanceof YoRealtimeOutput.AssistantText assistantText) {
                        if (!acceptTextChannel(assistantText.responseId(), emit.textChannel())) {
                            return;
                        }
                    }
                    YoRealtimeInput.CreateResponse flushCreateResponse = null;
                    if (emit.output() instanceof YoRealtimeOutput.InputCommitted
                            || emit.output() instanceof YoRealtimeOutput.SpeechStopped) {
                        audioPendingSinceCommit.set(false);
                    }
                    if (emit.output() instanceof YoRealtimeOutput.SpeechStarted) {
                        synchronized (responseLock) {
                            pendingCreateResponse = null;
                            toolOutputSentSinceResponse = false;
                        }
                    } else if (emit.output() instanceof YoRealtimeOutput.ResponseCreated created) {
                        audioPendingSinceCommit.set(false);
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
                    }
                    post(emit.output());
                    if (flushCreateResponse != null && !closed.get()) {
                        send(flushCreateResponse);
                    }
                }
            }
            case RealtimeWireProtocol.InboundAction.ServerClosed serverClosed -> {
                String reason = serverClosed.reason();
                if ("close_requested".equalsIgnoreCase(reason) || serverErrorSeen.get()) {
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

    private boolean sendFrame(@NonNull JSONObject frame) {
        WebSocket current = socket.get();
        if (current == null) {
            return false;
        }
        return current.send(frame.toString());
    }

    private void buffer(@NonNull byte[] frame) {
        synchronized (audioLock) {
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
    }

    private void markSessionReadyAndOpen(
            @NonNull YoRealtimeConfig snapshot,
            boolean markReady,
            boolean emitOpened) {
        if (closed.get()) {
            return;
        }
        if (markReady && sessionReady.compareAndSet(false, true)) {
            YoAiDiagnostics.i(TAG, "session ready, flushing buffered audio bytes=" + pendingAudioBytes);
            flushBufferedAudio();
        }
        if (emitOpened && openedEmitted.compareAndSet(false, true)) {
            serverErrorSeen.set(false);
            post(new YoRealtimeOutput.Opened(
                    snapshot.inputWireFormat().sampleRateHz(),
                    snapshot.outputWireFormat().sampleRateHz(),
                    snapshot.dialect().nativeFullDuplex()));
        }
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

    private void flushBufferedAudio() {
        while (!closed.get()) {
            byte[] next;
            synchronized (audioLock) {
                next = pendingAudio.pollFirst();
                if (next != null) {
                    pendingAudioBytes -= next.length;
                }
            }
            if (next == null) {
                return;
            }
            sendAudio(next);
        }
    }

    // ---------------------------------------------------------------- 收尾

    private void terminate(boolean graceful, @Nullable YoAiErrorKind kind, @Nullable String message) {
        if (graceful) {
            gracefulClosed.set(true);
            listener = null;
        }
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        cancelQwenHandshakeFallback();
        resetTextDedup();
        boolean wasReady = sessionReady.getAndSet(false);
        WebSocket current = socket.getAndSet(null);
        if (current != null) {
            if (graceful && wasReady) {
                if (protocol != null) {
                    try {
                        JSONObject closeFrame = protocol.encodeGracefulClose();
                        if (closeFrame != null) {
                            current.send(closeFrame.toString());
                        }
                    } catch (JSONException ignored) {
                    }
                }
                current.close(1000, "bye");
            } else {
                current.cancel();
            }
        }
        synchronized (audioLock) {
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
                post(new YoRealtimeOutput.Failed(kind, message == null ? "" : message));
            }
            post(new YoRealtimeOutput.Closed());
        }
        callbacks.shutdown();
    }

    private void post(@NonNull YoRealtimeOutput output) {
        try {
            callbacks.execute(() -> deliver(output));
        } catch (RejectedExecutionException ignored) {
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
        } catch (RuntimeException ignored) {
        }
    }

    // ---------------------------------------------------------------- 失败分类

    @NonNull
    private static YoAiErrorKind failureKind(@Nullable Response response, @NonNull Throwable throwable) {
        if (response != null) {
            return YoAiErrors.kindOf(new YoAiHttpException(
                    "WebSocket 握手被拒绝", response.code(), null, null, null));
        }
        return YoAiErrors.kindOf(new YoAiTransportException(messageOf(throwable), throwable));
    }

    @NonNull
    private static String failureMessage(@Nullable Response response, @NonNull Throwable throwable) {
        String detail = messageOf(throwable);
        if (response == null) {
            return detail;
        }
        return "WebSocket 握手被拒绝（HTTP " + response.code() + "）：" + detail;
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
