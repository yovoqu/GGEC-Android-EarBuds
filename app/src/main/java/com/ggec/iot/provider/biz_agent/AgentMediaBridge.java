package com.ggec.iot.provider.biz_agent;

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
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * 包私有媒体流适配桥：将外部设备音视频流、手机麦克风与播报路由统一包装为 `:biz_agent` 抽象感知与音频流端口。
 */
final class AgentMediaBridge {

    private final AiAudioCapture phoneMicCapture;
    private final Function<Boolean, AiAudioPlayback> playbackFactory;
    private final AiAudioRoutePort audioRoutePort;

    AgentMediaBridge(
            @NonNull AiAudioCapture phoneMicCapture,
            @NonNull Function<Boolean, AiAudioPlayback> playbackFactory,
            @NonNull AiAudioRoutePort audioRoutePort) {
        this.phoneMicCapture = Objects.requireNonNull(phoneMicCapture, "phoneMicCapture");
        this.playbackFactory = Objects.requireNonNull(playbackFactory, "playbackFactory");
        this.audioRoutePort = Objects.requireNonNull(audioRoutePort, "audioRoutePort");
    }

    @NonNull
    static String endpointImageSourceId(@NonNull AgentEndpointPort endpoint) {
        return endpoint.endpointId() + ":image";
    }

    @NonNull
    AudioInputStream wrapEndpointAudioStream(@NonNull AgentEndpointPort endpoint) {
        return new AudioInputStream() {
            @NonNull
            @Override
            public AudioStreamDescriptor descriptor() {
                return new AudioStreamDescriptor(
                        endpoint.endpointId() + ":audio", 16_000, 1, endpoint.supportsHardwareVad());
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
    MediaInputSource wrapEndpointImageSource(@NonNull AgentEndpointPort endpoint) {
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
                Subscription sub = endpoint.subscribeImageStream((jpeg, ts) ->
                        onFrame.accept(MediaFrame.image(sourceId, jpeg, "image/jpeg", ts)));
                return sub::unsubscribe;
            }
        };
    }

    @NonNull
    AudioInputStream wrapPhoneMicStream() {
        return new AudioInputStream() {
            @NonNull
            @Override
            public AudioStreamDescriptor descriptor() {
                return new AudioStreamDescriptor("phone_mic", 16_000, 1, true);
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
                        consumer.onError(AgentError.of(AgentError.Kind.INTERNAL, detail));
                    }
                });
                return phoneMicCapture::stop;
            }
        };
    }

    @NonNull
    AudioOutputSink wrapAudioPlayback(boolean mediaUsage) {
        AiAudioPlayback playback = playbackFactory.apply(mediaUsage);
        return new AudioOutputSink() {
            private boolean started;

            @Override
            public void start(int sampleRateHz, @NonNull AudioOutputProfile profile) {
                if (!mediaUsage) {
                    audioRoutePort.activate();
                }
                playback.start(sampleRateHz);
                started = true;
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
                AiAudioPlayback.Heard heard = playback.captureHeard();
                return heard != null ? heard.elapsedMs() : 0;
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
                if (!mediaUsage) {
                    audioRoutePort.release();
                }
            }
        };
    }
}
