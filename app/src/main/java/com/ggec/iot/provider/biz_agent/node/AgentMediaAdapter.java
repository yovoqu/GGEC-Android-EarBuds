package com.ggec.iot.provider.biz_agent.node;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.model.AiFailureKind;
import com.ggec.iot.domain.ai.port.AiAudioCapture;
import com.ggec.iot.domain.ai.port.AiAudioPlayback;
import com.ggec.iot.domain.ai.port.AiAudioRoutePort;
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
 *   <li>播报进度通过非破坏性 {@link AiAudioPlayback#currentPlayedDurationMs()} 读取；</li>
 *   <li>准确映射 {@link AiFailureKind#PERMISSION} 等采集失败原因。</li>
 * </ul>
 */
public final class AgentMediaAdapter {

    private final AiAudioCapture phoneMicCapture;
    private final Function<Boolean, AiAudioPlayback> playbackFactory;
    private final AiAudioRoutePort audioRoutePort;

    public AgentMediaAdapter(
            @NonNull AiAudioCapture phoneMicCapture,
            @NonNull Function<Boolean, AiAudioPlayback> playbackFactory,
            @NonNull AiAudioRoutePort audioRoutePort) {
        this.phoneMicCapture = Objects.requireNonNull(phoneMicCapture, "phoneMicCapture");
        this.playbackFactory = Objects.requireNonNull(playbackFactory, "playbackFactory");
        this.audioRoutePort = Objects.requireNonNull(audioRoutePort, "audioRoutePort");
    }

    @NonNull
    public static String endpointImageSourceId(@NonNull AgentEndpointPort endpoint) {
        return endpoint.endpointId() + ":image";
    }

    @NonNull
    public AudioInputStream wrapEndpointAudioStream(@NonNull AgentEndpointPort endpoint) {
        boolean hwVad = endpoint.supportsHardwareVad();
        AudioStreamDescriptor descriptor = new AudioStreamDescriptor(
                endpoint.endpointId() + ":audio",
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
                Subscription sub = endpoint.subscribeAudioStream((pcm, rate) ->
                        consumer.onPcm16(pcm, rate, System.currentTimeMillis()));
                return sub::unsubscribe;
            }
        };
    }

    @NonNull
    public MediaInputSource wrapEndpointImageSource(@NonNull AgentEndpointPort endpoint) {
        String sourceId = endpointImageSourceId(endpoint);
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
                Subscription sub = endpoint.subscribeImageStream((jpeg, ts) -> {
                    byte[] payload = ImageFrameCompressor.compressForRealtime(jpeg, "image/jpeg");
                    onFrame.accept(MediaFrame.image(sourceId, payload, "image/jpeg", ts));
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
                phoneMicCapture.start(new AiAudioCapture.Listener() {
                    @Override
                    public void onPcm(@NonNull byte[] pcm16, int sampleRateHz) {
                        consumer.onPcm16(pcm16, sampleRateHz, System.currentTimeMillis());
                    }

                    @Override
                    public void onFailure(@NonNull AiFailureKind kind, @NonNull String detail) {
                        consumer.onError(AgentError.of(mapCaptureErrorKind(kind), detail));
                    }
                });
                return phoneMicCapture::stop;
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
