package com.ggec.iot.provider.biz_agent.node;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.port.AudioStreamInterceptor;
import com.ggec.iot.domain.device.port.AgentEndpointPort;
import com.ggec.iot.domain.device.port.Subscription;
import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.AudioInputStream;
import com.yovo.biz_agent.model.media.AudioStreamDescriptor;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 单个硬件音频端点的「单订阅、单拦截、优先级互斥路由」中继器（与 {@link EndpointVisualStreamRelay} 对称）：
 * <ul>
 *   <li>每个音频端点至多持有一次 {@link AgentEndpointPort#subscribeAudioStream} 订阅，彻底消除实时与待机 VAD 的重复订阅；</li>
 *   <li>唯一上行回调仅经过一次 {@link AudioStreamInterceptor#attach} 包装（Release 零开销 {@code NO_OP}）；</li>
 *   <li>实时消费者挂载时，PCM 帧独占路由至实时消费者；实时消费者卸载后无缝回落至待机唤醒消费者，杜绝过渡期重叠消费。</li>
 * </ul>
 */
public final class EndpointAudioStreamRelay {

    private final AgentEndpointPort endpoint;
    private final String streamId;
    private final AudioStreamInterceptor audioStreamInterceptor;

    private final Object subscriptionLock = new Object();
    @Nullable
    private Subscription endpointSubscription;
    @Nullable
    private AudioStreamInterceptor.InterceptedSink interceptedSink;
    private volatile boolean closed;

    private final AtomicReference<AudioInputStream.AudioFrameConsumer> activeRealtimeConsumer =
            new AtomicReference<>();
    private final AtomicReference<AgentEndpointPort.PcmConsumer> activeStandbyConsumer =
            new AtomicReference<>();

    public EndpointAudioStreamRelay(@NonNull AgentEndpointPort endpoint) {
        this(endpoint, AudioStreamInterceptor.NO_OP);
    }

    public EndpointAudioStreamRelay(
            @NonNull AgentEndpointPort endpoint,
            @NonNull AudioStreamInterceptor audioStreamInterceptor) {
        this.endpoint = Objects.requireNonNull(endpoint, "endpoint");
        this.streamId = endpointAudioStreamId(endpoint);
        this.audioStreamInterceptor = Objects.requireNonNull(audioStreamInterceptor, "audioStreamInterceptor");
    }

    @NonNull
    public static String endpointAudioStreamId(@NonNull AgentEndpointPort endpoint) {
        Objects.requireNonNull(endpoint, "endpoint");
        return endpoint.endpointId() + ":audio";
    }

    @NonNull
    public String streamId() {
        return streamId;
    }

    /** 构造共享此单一底层订阅的实时音频 {@link AudioInputStream}。 */
    @NonNull
    public AudioInputStream asRealtimeAudioInputStream() {
        boolean hwVad = endpoint.supportsHardwareVad();
        AudioStreamDescriptor descriptor = new AudioStreamDescriptor(
                streamId,
                16_000,
                1,
                false,
                hwVad,
                true,
                hwVad);
        return new AudioInputStream() {
            @NonNull
            @Override
            public AudioStreamDescriptor descriptor() {
                return descriptor;
            }

            @NonNull
            @Override
            public AgentSubscription open(@NonNull AudioFrameConsumer consumer) {
                return attachRealtimeConsumer(consumer);
            }
        };
    }

    /** 挂载待机唤醒音频消费者；当存在实时消费者时待机消费者自动静默让路。 */
    @NonNull
    public Subscription attachStandbyConsumer(@NonNull AgentEndpointPort.PcmConsumer consumer) {
        Objects.requireNonNull(consumer, "consumer");
        if (closed) {
            return () -> {
            };
        }
        synchronized (subscriptionLock) {
            if (closed) {
                return () -> {
                };
            }
            activeStandbyConsumer.set(consumer);
            ensureEndpointSubscribedLocked();
        }
        AtomicBoolean unsubscribed = new AtomicBoolean(false);
        return () -> {
            if (unsubscribed.compareAndSet(false, true)) {
                detachStandbyConsumer(consumer);
            }
        };
    }

    /** 端点断连时调用：立即退订底层音频流并关闭拦截点，保留中继实例供重连后复用。 */
    public void onEndpointDisconnected() {
        Subscription toCancel;
        AudioStreamInterceptor.InterceptedSink sinkToClose;
        synchronized (subscriptionLock) {
            activeStandbyConsumer.set(null);
            toCancel = endpointSubscription;
            endpointSubscription = null;
            sinkToClose = interceptedSink;
            interceptedSink = null;
        }
        if (toCancel != null) {
            toCancel.unsubscribe();
        }
        if (sinkToClose != null) {
            sinkToClose.close();
        }
    }

    public boolean hasActiveRealtimeConsumer() {
        return activeRealtimeConsumer.get() != null;
    }

    public boolean hasActiveStandbyConsumer() {
        return activeStandbyConsumer.get() != null;
    }

    public boolean isEndpointSubscribed() {
        synchronized (subscriptionLock) {
            return endpointSubscription != null;
        }
    }

    /** 永久关闭中继器：清空全部消费者、退订底层音频流并释放拦截点。 */
    public void close() {
        closed = true;
        Subscription toCancel;
        AudioStreamInterceptor.InterceptedSink sinkToClose;
        synchronized (subscriptionLock) {
            activeRealtimeConsumer.set(null);
            activeStandbyConsumer.set(null);
            toCancel = endpointSubscription;
            endpointSubscription = null;
            sinkToClose = interceptedSink;
            interceptedSink = null;
        }
        if (toCancel != null) {
            toCancel.unsubscribe();
        }
        if (sinkToClose != null) {
            sinkToClose.close();
        }
    }

    @NonNull
    private AgentSubscription attachRealtimeConsumer(@NonNull AudioInputStream.AudioFrameConsumer consumer) {
        Objects.requireNonNull(consumer, "consumer");
        if (closed) {
            return () -> {
            };
        }
        synchronized (subscriptionLock) {
            if (closed) {
                return () -> {
                };
            }
            activeRealtimeConsumer.set(consumer);
            ensureEndpointSubscribedLocked();
        }
        AtomicBoolean cancelled = new AtomicBoolean(false);
        return () -> {
            if (cancelled.compareAndSet(false, true)) {
                detachRealtimeConsumer(consumer);
            }
        };
    }

    private void detachRealtimeConsumer(@NonNull AudioInputStream.AudioFrameConsumer consumer) {
        Subscription toCancel = null;
        AudioStreamInterceptor.InterceptedSink sinkToClose = null;
        synchronized (subscriptionLock) {
            activeRealtimeConsumer.compareAndSet(consumer, null);
            if (activeRealtimeConsumer.get() == null && activeStandbyConsumer.get() == null) {
                toCancel = endpointSubscription;
                endpointSubscription = null;
                sinkToClose = interceptedSink;
                interceptedSink = null;
            }
        }
        if (toCancel != null) {
            toCancel.unsubscribe();
        }
        if (sinkToClose != null) {
            sinkToClose.close();
        }
    }

    private void detachStandbyConsumer(@NonNull AgentEndpointPort.PcmConsumer consumer) {
        Subscription toCancel = null;
        AudioStreamInterceptor.InterceptedSink sinkToClose = null;
        synchronized (subscriptionLock) {
            activeStandbyConsumer.compareAndSet(consumer, null);
            if (activeRealtimeConsumer.get() == null && activeStandbyConsumer.get() == null) {
                toCancel = endpointSubscription;
                endpointSubscription = null;
                sinkToClose = interceptedSink;
                interceptedSink = null;
            }
        }
        if (toCancel != null) {
            toCancel.unsubscribe();
        }
        if (sinkToClose != null) {
            sinkToClose.close();
        }
    }

    private void ensureEndpointSubscribedLocked() {
        if (endpointSubscription != null || closed) {
            return;
        }
        AudioStreamInterceptor.InterceptedSink sink =
                audioStreamInterceptor.attach(streamId, this::onInterceptedPcm);
        try {
            endpointSubscription = endpoint.subscribeAudioStream(
                    (pcm, rate) -> sink.onPcm16(pcm, rate, System.currentTimeMillis()));
            interceptedSink = sink;
        } catch (RuntimeException ex) {
            sink.close();
            throw ex;
        }
    }

    private void onInterceptedPcm(@NonNull byte[] pcm16, int sampleRateHz, long timestampMs) {
        if (closed || pcm16 == null || pcm16.length == 0) {
            return;
        }
        AudioInputStream.AudioFrameConsumer realtime = activeRealtimeConsumer.get();
        if (realtime != null) {
            realtime.onPcm16(pcm16, sampleRateHz, timestampMs);
            return;
        }
        AgentEndpointPort.PcmConsumer standby = activeStandbyConsumer.get();
        if (standby != null) {
            standby.onPcm16(pcm16, sampleRateHz);
        }
    }
}
