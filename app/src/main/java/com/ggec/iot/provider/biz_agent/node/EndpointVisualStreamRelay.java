package com.ggec.iot.provider.biz_agent.node;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.port.VisualFrameInterceptor;
import com.ggec.iot.domain.device.port.AgentEndpointPort;
import com.ggec.iot.domain.device.port.Subscription;
import com.ggec.iot.domain.diagnostics.AppLog;
import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.MediaInputSource;
import com.yovo.biz_agent.model.media.MediaFrame;
import com.yovo.biz_agent.model.media.MediaModality;
import com.yovo.biz_agent.model.media.MediaSourceDescriptor;
import com.yovo.biz_agent.model.session.AgentError;

import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * 单个硬件视觉端点的「单订阅、单压缩、原子扇出」中继器：
 * <ul>
 *   <li>每个视觉端点至多持有一次 {@link AgentEndpointPort#subscribeImageStream} 订阅，彻底消除重复订阅；</li>
 *   <li>蓝牙媒体回调线程仅执行 O(1) 无锁最新帧覆盖（drop-oldest），绝不阻塞 BLE 线程；</li>
 *   <li>在独立有界单工作线程上执行一次压缩与视觉特征提取（{@link ImageFrameCompressor#processForPerception}），
 *       避免实时会话与环境感知重复解码压缩；</li>
 *   <li>压缩后的 {@link MediaFrame} 原子路由至当前挂载的实时视觉消费者（若已打开），
 *       否则在环境感知启用时路由至 {@code ambientFrameSink}（例如 {@code platform.wakeup().ingestAmbientVisualFrame}）。</li>
 * </ul>
 */
public final class EndpointVisualStreamRelay {

    private static final String TAG = "EndpointVisualStreamRelay";

    @FunctionalInterface
    interface FrameProcessor {
        @NonNull
        MediaFrame process(@NonNull String sourceId, @NonNull byte[] jpegBytes, long timestampMs);
    }

    private record RawFrame(@NonNull byte[] jpegBytes, long timestampMs) {
    }

    private final AgentEndpointPort endpoint;
    private final String sourceId;
    private final BooleanSupplier ambientEnabledSupplier;
    private final Consumer<MediaFrame> ambientFrameSink;
    private final FrameProcessor frameProcessor;
    private final VisualFrameInterceptor visualFrameInterceptor;
    private final Executor workerExecutor;
    @Nullable
    private final ExecutorService ownedExecutor;

    private final Object subscriptionLock = new Object();
    @Nullable
    private Subscription endpointSubscription;
    @Nullable
    private VisualFrameInterceptor.InterceptedSink interceptedSink;
    private volatile boolean ambientActive;
    private volatile boolean closed;

    private final AtomicReference<Consumer<MediaFrame>> activeRealtimeConsumer = new AtomicReference<>();
    private final AtomicReference<RawFrame> latestPending = new AtomicReference<>();
    private final AtomicBoolean workerScheduled = new AtomicBoolean(false);

    public EndpointVisualStreamRelay(
            @NonNull AgentEndpointPort endpoint,
            @NonNull BooleanSupplier ambientEnabledSupplier,
            @NonNull Consumer<MediaFrame> ambientFrameSink) {
        this(endpoint, ambientEnabledSupplier, ambientFrameSink, VisualFrameInterceptor.NO_OP);
    }

    public EndpointVisualStreamRelay(
            @NonNull AgentEndpointPort endpoint,
            @NonNull BooleanSupplier ambientEnabledSupplier,
            @NonNull Consumer<MediaFrame> ambientFrameSink,
            @NonNull VisualFrameInterceptor visualFrameInterceptor) {
        this(
                endpoint,
                ambientEnabledSupplier,
                ambientFrameSink,
                ImageFramePerceptionMapper::buildPerceivedImageFrame,
                visualFrameInterceptor,
                createDefaultWorkerExecutor(endpoint.endpointId()),
                true);
    }

    EndpointVisualStreamRelay(
            @NonNull AgentEndpointPort endpoint,
            @NonNull BooleanSupplier ambientEnabledSupplier,
            @NonNull Consumer<MediaFrame> ambientFrameSink,
            @NonNull FrameProcessor frameProcessor,
            @NonNull Executor workerExecutor) {
        this(
                endpoint,
                ambientEnabledSupplier,
                ambientFrameSink,
                frameProcessor,
                VisualFrameInterceptor.NO_OP,
                workerExecutor,
                false);
    }

    EndpointVisualStreamRelay(
            @NonNull AgentEndpointPort endpoint,
            @NonNull BooleanSupplier ambientEnabledSupplier,
            @NonNull Consumer<MediaFrame> ambientFrameSink,
            @NonNull FrameProcessor frameProcessor,
            @NonNull VisualFrameInterceptor visualFrameInterceptor,
            @NonNull Executor workerExecutor) {
        this(
                endpoint,
                ambientEnabledSupplier,
                ambientFrameSink,
                frameProcessor,
                visualFrameInterceptor,
                workerExecutor,
                false);
    }

    private EndpointVisualStreamRelay(
            @NonNull AgentEndpointPort endpoint,
            @NonNull BooleanSupplier ambientEnabledSupplier,
            @NonNull Consumer<MediaFrame> ambientFrameSink,
            @NonNull FrameProcessor frameProcessor,
            @NonNull VisualFrameInterceptor visualFrameInterceptor,
            @NonNull Executor workerExecutor,
            boolean ownsExecutor) {
        this.endpoint = Objects.requireNonNull(endpoint, "endpoint");
        this.sourceId = ImageFramePerceptionMapper.endpointImageSourceId(endpoint);
        this.ambientEnabledSupplier = Objects.requireNonNull(ambientEnabledSupplier, "ambientEnabledSupplier");
        this.ambientFrameSink = Objects.requireNonNull(ambientFrameSink, "ambientFrameSink");
        this.frameProcessor = Objects.requireNonNull(frameProcessor, "frameProcessor");
        this.visualFrameInterceptor = Objects.requireNonNull(visualFrameInterceptor, "visualFrameInterceptor");
        this.workerExecutor = Objects.requireNonNull(workerExecutor, "workerExecutor");
        this.ownedExecutor = (ownsExecutor && workerExecutor instanceof ExecutorService svc) ? svc : null;
    }

    @NonNull
    private static ExecutorService createDefaultWorkerExecutor(@NonNull String endpointId) {
        return Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, "VisualRelay-" + endpointId);
            thread.setDaemon(true);
            return thread;
        });
    }

    @NonNull
    public String sourceId() {
        return sourceId;
    }

    /** 开启该端点的持续环境视觉中继（幂等，若实时会话已建立订阅则直接复用）。 */
    public void ensureAmbientSubscribed() {
        if (closed || !endpoint.supportsVision() || !endpoint.isConnected()) {
            return;
        }
        synchronized (subscriptionLock) {
            if (closed || !endpoint.isConnected()) {
                return;
            }
            ambientActive = true;
            ensureEndpointSubscribedLocked();
        }
    }

    /** 端点断连时调用：立即退订底层图像流并丢弃未处理缓存帧，保留中继实例供重连后复用。 */
    public void onEndpointDisconnected() {
        Subscription toCancel;
        VisualFrameInterceptor.InterceptedSink sinkToClose;
        synchronized (subscriptionLock) {
            ambientActive = false;
            toCancel = endpointSubscription;
            endpointSubscription = null;
            sinkToClose = interceptedSink;
            interceptedSink = null;
        }
        latestPending.set(null);
        if (toCancel != null) {
            toCancel.unsubscribe();
        }
        if (sinkToClose != null) {
            sinkToClose.close();
        }
    }

    /** 构造共享此单一底层订阅的实时视觉 {@link MediaInputSource}。 */
    @NonNull
    public MediaInputSource asRealtimeMediaInputSource() {
        MediaSourceDescriptor descriptor = new MediaSourceDescriptor(sourceId, MediaModality.IMAGE, true, false);
        return new MediaInputSource() {
            @NonNull
            @Override
            public MediaSourceDescriptor descriptor() {
                return descriptor;
            }

            @NonNull
            @Override
            public AgentSubscription open(
                    @NonNull Consumer<MediaFrame> onFrame,
                    @NonNull Consumer<AgentError> onError) {
                Objects.requireNonNull(onFrame, "onFrame");
                Objects.requireNonNull(onError, "onError");
                return attachRealtimeConsumer(onFrame);
            }
        };
    }

    @NonNull
    AgentSubscription attachRealtimeConsumer(@NonNull Consumer<MediaFrame> onFrame) {
        Objects.requireNonNull(onFrame, "onFrame");
        if (closed) {
            return () -> {
            };
        }
        synchronized (subscriptionLock) {
            if (closed) {
                return () -> {
                };
            }
            activeRealtimeConsumer.set(onFrame);
            ensureEndpointSubscribedLocked();
        }
        return () -> detachRealtimeConsumer(onFrame);
    }

    private void detachRealtimeConsumer(@NonNull Consumer<MediaFrame> onFrame) {
        Subscription toCancel = null;
        VisualFrameInterceptor.InterceptedSink sinkToClose = null;
        synchronized (subscriptionLock) {
            activeRealtimeConsumer.compareAndSet(onFrame, null);
            if (!ambientActive && activeRealtimeConsumer.get() == null) {
                toCancel = endpointSubscription;
                endpointSubscription = null;
                sinkToClose = interceptedSink;
                interceptedSink = null;
            }
        }
        if (toCancel != null) {
            latestPending.set(null);
            toCancel.unsubscribe();
        }
        if (sinkToClose != null) {
            sinkToClose.close();
        }
    }

    public boolean hasActiveRealtimeConsumer() {
        return activeRealtimeConsumer.get() != null;
    }

    public boolean isEndpointSubscribed() {
        synchronized (subscriptionLock) {
            return endpointSubscription != null;
        }
    }

    /** 永久关闭中继器：退订底层图像流并关闭自持工作线程。 */
    public void close() {
        closed = true;
        Subscription toCancel;
        VisualFrameInterceptor.InterceptedSink sinkToClose;
        synchronized (subscriptionLock) {
            ambientActive = false;
            activeRealtimeConsumer.set(null);
            toCancel = endpointSubscription;
            endpointSubscription = null;
            sinkToClose = interceptedSink;
            interceptedSink = null;
        }
        latestPending.set(null);
        if (toCancel != null) {
            toCancel.unsubscribe();
        }
        if (sinkToClose != null) {
            sinkToClose.close();
        }
        if (ownedExecutor != null) {
            ownedExecutor.shutdownNow();
        }
    }

    private void ensureEndpointSubscribedLocked() {
        if (endpointSubscription != null || closed) {
            return;
        }
        VisualFrameInterceptor.InterceptedSink sink =
                visualFrameInterceptor.attach(sourceId, this::onRawJpegArrived);
        try {
            endpointSubscription = endpoint.subscribeImageStream(sink::onJpeg);
            interceptedSink = sink;
        } catch (RuntimeException ex) {
            sink.close();
            throw ex;
        }
    }

    private void onRawJpegArrived(@NonNull byte[] jpegBytes, long timestampMs) {
        if (closed || jpegBytes == null || jpegBytes.length == 0) {
            return;
        }
        if (activeRealtimeConsumer.get() == null
                && (!ambientActive || !ambientEnabledSupplier.getAsBoolean())) {
            return;
        }
        // O(1) 无锁 drop-oldest：若工作线程仍在压缩上一帧，直接覆盖待处理槽位，绝不阻塞 BLE 线程。
        latestPending.set(new RawFrame(jpegBytes, timestampMs));
        scheduleDrainIfNeeded();
    }

    private void scheduleDrainIfNeeded() {
        if (closed || !workerScheduled.compareAndSet(false, true)) {
            return;
        }
        try {
            workerExecutor.execute(this::drainLoop);
        } catch (RejectedExecutionException ex) {
            workerScheduled.set(false);
        }
    }

    private void drainLoop() {
        boolean exitedCleanly = false;
        try {
            while (!closed) {
                RawFrame next = latestPending.getAndSet(null);
                if (next == null) {
                    workerScheduled.set(false);
                    if (closed || latestPending.get() == null || !workerScheduled.compareAndSet(false, true)) {
                        exitedCleanly = true;
                        return;
                    }
                    continue;
                }
                try {
                    processAndRoute(next);
                } catch (RuntimeException ex) {
                    AppLog.w(TAG, "Visual frame processing failed for " + sourceId, ex);
                }
            }
            latestPending.set(null);
            workerScheduled.set(false);
            exitedCleanly = true;
        } finally {
            if (!exitedCleanly) {
                workerScheduled.set(false);
            }
        }
    }

    private void processAndRoute(@NonNull RawFrame raw) {
        Consumer<MediaFrame> preCheckRealtime = activeRealtimeConsumer.get();
        boolean preCheckAmbient = preCheckRealtime == null && ambientActive && ambientEnabledSupplier.getAsBoolean();
        if (preCheckRealtime == null && !preCheckAmbient) {
            return;
        }
        MediaFrame compressedFrame = frameProcessor.process(sourceId, raw.jpegBytes(), raw.timestampMs());
        if (closed) {
            return;
        }
        Consumer<MediaFrame> realtimeTarget = activeRealtimeConsumer.get();
        if (realtimeTarget != null) {
            realtimeTarget.accept(compressedFrame);
        } else if (ambientActive && ambientEnabledSupplier.getAsBoolean()) {
            ambientFrameSink.accept(compressedFrame);
        }
    }
}
