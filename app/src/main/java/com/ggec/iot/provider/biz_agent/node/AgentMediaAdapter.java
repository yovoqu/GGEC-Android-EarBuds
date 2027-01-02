package com.ggec.iot.provider.biz_agent.node;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.model.AiFailureKind;
import com.ggec.iot.domain.ai.port.AiAudioCapture;
import com.ggec.iot.domain.ai.port.AiAudioPlayback;
import com.ggec.iot.domain.ai.port.AiAudioRoutePort;
import com.ggec.iot.domain.ai.port.AudioStreamInterceptor;
import com.ggec.iot.domain.device.port.AgentEndpointPort;
import com.ggec.iot.domain.device.port.Subscription;
import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.AudioInputStream;
import com.yovo.biz_agent.api.AudioOutputSink;
import com.yovo.biz_agent.api.MediaInputSource;
import com.yovo.biz_agent.model.media.AudioOutputProfile;
import com.yovo.biz_agent.model.media.AudioStreamDescriptor;
import com.yovo.biz_agent.model.media.MediaFrame;
import com.yovo.biz_agent.model.media.MediaModality;
import com.yovo.biz_agent.model.media.MediaSourceDescriptor;
import com.yovo.biz_agent.model.session.AgentError;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * 媒体流薄适配器：将外部设备音视频流、手机麦克风与播报路由精确翻译为 {@code :biz_agent} 抽象媒体端口。
 * <ul>
 *   <li>严格使用 7 参数 {@link AudioStreamDescriptor}：{@code isLocalMicrophone} 仅对本地手机麦克风为 {@code true}；</li>
 *   <li>端点音视频均委托至 {@link EndpointMediaHub} 统一单订阅中继，手机麦克风通过 {@link AudioStreamInterceptor} 挂载；</li>
 *   <li>播报进度通过非破坏性 {@link AiAudioPlayback#currentPlayedDurationMs()} 读取；</li>
 *   <li>准确映射 {@link AiFailureKind#PERMISSION} 等采集失败原因。</li>
 * </ul>
 */
public final class AgentMediaAdapter {

    private final AiAudioCapture phoneMicCapture;
    private final Function<Boolean, AiAudioPlayback> playbackFactory;
    private final AiAudioRoutePort audioRoutePort;
    private final AudioStreamInterceptor audioStreamInterceptor;
    @Nullable
    private final EndpointMediaHub endpointMediaHub;

    public AgentMediaAdapter(
            @NonNull AiAudioCapture phoneMicCapture,
            @NonNull Function<Boolean, AiAudioPlayback> playbackFactory,
            @NonNull AiAudioRoutePort audioRoutePort) {
        this(phoneMicCapture, playbackFactory, audioRoutePort, AudioStreamInterceptor.NO_OP, null);
    }

    public AgentMediaAdapter(
            @NonNull AiAudioCapture phoneMicCapture,
            @NonNull Function<Boolean, AiAudioPlayback> playbackFactory,
            @NonNull AiAudioRoutePort audioRoutePort,
            @NonNull AudioStreamInterceptor audioStreamInterceptor) {
        this(phoneMicCapture, playbackFactory, audioRoutePort, audioStreamInterceptor, null);
    }

    public AgentMediaAdapter(
            @NonNull AiAudioCapture phoneMicCapture,
            @NonNull Function<Boolean, AiAudioPlayback> playbackFactory,
            @NonNull AiAudioRoutePort audioRoutePort,
            @NonNull AudioStreamInterceptor audioStreamInterceptor,
            @Nullable EndpointMediaHub endpointMediaHub) {
        this.phoneMicCapture = Objects.requireNonNull(phoneMicCapture, "phoneMicCapture");
        this.playbackFactory = Objects.requireNonNull(playbackFactory, "playbackFactory");
        this.audioRoutePort = Objects.requireNonNull(audioRoutePort, "audioRoutePort");
        this.audioStreamInterceptor = Objects.requireNonNull(audioStreamInterceptor, "audioStreamInterceptor");
        this.endpointMediaHub = endpointMediaHub;
    }

    @NonNull
    public static String endpointImageSourceId(@NonNull AgentEndpointPort endpoint) {
        return ImageFramePerceptionMapper.endpointImageSourceId(endpoint);
    }

    @NonNull
    public static MediaFrame buildPerceivedImageFrame(
            @NonNull String sourceId,
            @NonNull byte[] jpegBytes,
            long timestampMs) {
        return ImageFramePerceptionMapper.buildPerceivedImageFrame(sourceId, jpegBytes, timestampMs);
    }

    @NonNull
    static MediaFrame buildPerceivedImageFrame(
            @NonNull String sourceId,
            @NonNull ImageFrameCompressor.ProcessedImage processed,
            long timestampMs) {
        return ImageFramePerceptionMapper.buildPerceivedImageFrame(sourceId, processed, timestampMs);
    }

    @NonNull
    public Subscription attachStandbyAudioConsumer(
            @NonNull AgentEndpointPort endpoint,
            @NonNull AgentEndpointPort.PcmConsumer consumer) {
        Objects.requireNonNull(endpoint, "endpoint");
        Objects.requireNonNull(consumer, "consumer");
        if (endpointMediaHub != null) {
            EndpointAudioStreamRelay relay = endpointMediaHub.audioRelay(endpoint);
            if (relay != null) {
                return relay.attachStandbyConsumer(consumer);
            }
        }
        String streamId = EndpointAudioStreamRelay.endpointAudioStreamId(endpoint);
        AudioStreamInterceptor.InterceptedSink sink = audioStreamInterceptor.attach(
                streamId,
                (pcm16, sampleRateHz, timestampMs) -> consumer.onPcm16(pcm16, sampleRateHz));
        Subscription sub;
        try {
            sub = endpoint.subscribeAudioStream(
                    (pcm, rate) -> sink.onPcm16(pcm, rate, System.currentTimeMillis()));
        } catch (RuntimeException ex) {
            sink.close();
            throw ex;
        }
        AtomicBoolean unsubscribed = new AtomicBoolean(false);
        return () -> {
            if (unsubscribed.compareAndSet(false, true)) {
                sub.unsubscribe();
                sink.close();
            }
        };
    }

    @NonNull
    public AudioInputStream wrapEndpointAudioStream(@NonNull AgentEndpointPort endpoint) {
        Objects.requireNonNull(endpoint, "endpoint");
        if (endpointMediaHub != null) {
            EndpointAudioStreamRelay relay = endpointMediaHub.audioRelay(endpoint);
            if (relay != null) {
                return relay.asRealtimeAudioInputStream();
            }
        }
        boolean hwVad = endpoint.supportsHardwareVad();
        String streamId = EndpointAudioStreamRelay.endpointAudioStreamId(endpoint);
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
                Objects.requireNonNull(consumer, "consumer");
                AudioStreamInterceptor.InterceptedSink sink =
                        audioStreamInterceptor.attach(streamId, consumer::onPcm16);
                Subscription sub;
                try {
                    sub = endpoint.subscribeAudioStream(
                            (pcm, rate) -> sink.onPcm16(pcm, rate, System.currentTimeMillis()));
                } catch (RuntimeException ex) {
                    sink.close();
                    throw ex;
                }
                AtomicBoolean cancelled = new AtomicBoolean(false);
                return () -> {
                    if (cancelled.compareAndSet(false, true)) {
                        sub.unsubscribe();
                        sink.close();
                    }
                };
            }
        };
    }

    @NonNull
    public MediaInputSource wrapEndpointImageSource(@NonNull AgentEndpointPort endpoint) {
        Objects.requireNonNull(endpoint, "endpoint");
        if (endpointMediaHub != null) {
            EndpointVisualStreamRelay relay = endpointMediaHub.visualRelay(endpoint);
            if (relay != null) {
                return relay.asRealtimeMediaInputSource();
            }
        }
        String sourceId = ImageFramePerceptionMapper.endpointImageSourceId(endpoint);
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
                Subscription sub = endpoint.subscribeImageStream((jpegBytes, timestampMs) -> {
                    if (jpegBytes != null && jpegBytes.length > 0) {
                        onFrame.accept(ImageFramePerceptionMapper.buildPerceivedImageFrame(
                                sourceId, jpegBytes, timestampMs));
                    }
                });
                return sub::unsubscribe;
            }
        };
    }

    @NonNull
    public AudioInputStream wrapPhoneMicStream() {
        AudioStreamDescriptor descriptor = new AudioStreamDescriptor(
                "phone_mic",
                16_000,
                1,
                true,
                false,
                true,
                false);
        return new AudioInputStream() {
            @NonNull
            @Override
            public AudioStreamDescriptor descriptor() {
                return descriptor;
            }

            @NonNull
            @Override
            public AgentSubscription open(@NonNull AudioFrameConsumer consumer) {
                Objects.requireNonNull(consumer, "consumer");
                AudioStreamInterceptor.InterceptedSink sink =
                        audioStreamInterceptor.attach("phone_mic", consumer::onPcm16);
                try {
                    phoneMicCapture.start(new AiAudioCapture.Listener() {
                        @Override
                        public void onPcm(@NonNull byte[] pcm16, int sampleRateHz) {
                            sink.onPcm16(pcm16, sampleRateHz, System.currentTimeMillis());
                        }

                        @Override
                        public void onFailure(@NonNull AiFailureKind kind, @NonNull String detail) {
                            consumer.onError(AgentError.of(mapCaptureErrorKind(kind), detail));
                        }
                    });
                } catch (RuntimeException ex) {
                    sink.close();
                    throw ex;
                }
                AtomicBoolean cancelled = new AtomicBoolean(false);
                return () -> {
                    if (cancelled.compareAndSet(false, true)) {
                        phoneMicCapture.stop();
                        sink.close();
                    }
                };
            }
        };
    }

    @NonNull
    public AudioOutputSink wrapAudioPlayback(boolean mediaUsage) {
        AiAudioPlayback playback = playbackFactory.apply(mediaUsage);
        return new AudioOutputSink() {
            private final AtomicBoolean routeHeld = new AtomicBoolean(false);
            private volatile boolean started;

            @Override
            public void start(int sampleRateHz, @NonNull AudioOutputProfile profile) {
                if (!mediaUsage && routeHeld.compareAndSet(false, true)) {
                    audioRoutePort.activate();
                }
                try {
                    playback.start(sampleRateHz);
                    started = true;
                } catch (RuntimeException ex) {
                    if (!mediaUsage && routeHeld.compareAndSet(true, false)) {
                        audioRoutePort.release();
                    }
                    throw ex;
                }
            }

            @Override
            public void writePcm16(@NonNull byte[] pcm16) {
                playback.write(pcm16, "live", 0);
            }

            @Override
            public void writePcm16(@NonNull byte[] pcm16, @NonNull String itemId, int contentIndex) {
                playback.write(pcm16, itemId, contentIndex);
            }

            @Override
            public int playedDurationMs() {
                return playback.currentPlayedDurationMs();
            }

            @Override
            public void clearBuffer() {
                playback.flush();
            }

            @Override
            public boolean isPlaying() {
                return started && playback.isPlaying();
            }

            @Override
            public void stop() {
                started = false;
                playback.stop();
                if (!mediaUsage && routeHeld.compareAndSet(true, false)) {
                    audioRoutePort.release();
                }
            }
        };
    }

    @NonNull
    private static AgentError.Kind mapCaptureErrorKind(@NonNull AiFailureKind kind) {
        return switch (kind) {
            case PERMISSION, CANCELLED -> AgentError.Kind.AUDIO_FOCUS_LOST;
            case TIMEOUT -> AgentError.Kind.UPSTREAM_UNAVAILABLE;
            case NETWORK -> AgentError.Kind.NETWORK_OFFLINE;
            default -> AgentError.Kind.INTERNAL;
        };
    }
}
