package com.ggec.iot.provider.biz_agent.node;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.port.AudioStreamInterceptor;
import com.ggec.iot.domain.ai.port.VisualFrameInterceptor;
import com.ggec.iot.domain.device.port.AgentEndpointPort;
import com.yovo.biz_agent.model.media.MediaFrame;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * 统一管理每个硬件端点的音频与视觉单一中继实例（{@link EndpointAudioStreamRelay} 与
 * {@link EndpointVisualStreamRelay}），集中负责生命周期、断连清理与退出关闭。
 */
public final class EndpointMediaHub {

    private final AudioStreamInterceptor audioStreamInterceptor;
    private final VisualFrameInterceptor visualFrameInterceptor;
    private final BooleanSupplier ambientVisualEnabledSupplier;
    private final Consumer<MediaFrame> ambientVisualFrameSink;

    private final Object relaysLock = new Object();
    private final Map<String, EndpointAudioStreamRelay> audioRelays = new LinkedHashMap<>();
    private final Map<String, EndpointVisualStreamRelay> visualRelays = new LinkedHashMap<>();
    private volatile boolean closed;

    public EndpointMediaHub(
            @NonNull AudioStreamInterceptor audioStreamInterceptor,
            @NonNull VisualFrameInterceptor visualFrameInterceptor,
            @NonNull BooleanSupplier ambientVisualEnabledSupplier,
            @NonNull Consumer<MediaFrame> ambientVisualFrameSink) {
        this.audioStreamInterceptor = Objects.requireNonNull(audioStreamInterceptor, "audioStreamInterceptor");
        this.visualFrameInterceptor = Objects.requireNonNull(visualFrameInterceptor, "visualFrameInterceptor");
        this.ambientVisualEnabledSupplier = Objects.requireNonNull(
                ambientVisualEnabledSupplier, "ambientVisualEnabledSupplier");
        this.ambientVisualFrameSink = Objects.requireNonNull(
                ambientVisualFrameSink, "ambientVisualFrameSink");
    }

    @Nullable
    public EndpointAudioStreamRelay audioRelay(@NonNull AgentEndpointPort endpoint) {
        Objects.requireNonNull(endpoint, "endpoint");
        if (closed) {
            return null;
        }
        String endpointId = endpoint.endpointId();
        synchronized (relaysLock) {
            if (closed) {
                return null;
            }
            EndpointAudioStreamRelay relay = audioRelays.get(endpointId);
            if (relay == null) {
                relay = new EndpointAudioStreamRelay(endpoint, audioStreamInterceptor);
                audioRelays.put(endpointId, relay);
            }
            return relay;
        }
    }

    @Nullable
    public EndpointVisualStreamRelay visualRelay(@NonNull AgentEndpointPort endpoint) {
        Objects.requireNonNull(endpoint, "endpoint");
        if (closed || !endpoint.supportsVision()) {
            return null;
        }
        String endpointId = endpoint.endpointId();
        synchronized (relaysLock) {
            if (closed) {
                return null;
            }
            EndpointVisualStreamRelay relay = visualRelays.get(endpointId);
            if (relay == null) {
                relay = new EndpointVisualStreamRelay(
                        endpoint,
                        ambientVisualEnabledSupplier,
                        ambientVisualFrameSink,
                        visualFrameInterceptor);
                visualRelays.put(endpointId, relay);
            }
            return relay;
        }
    }

    public void ensureAmbientVisualSubscribed(@NonNull AgentEndpointPort endpoint) {
        Objects.requireNonNull(endpoint, "endpoint");
        if (closed || !endpoint.supportsVision() || !endpoint.isConnected()) {
            return;
        }
        EndpointVisualStreamRelay relay = visualRelay(endpoint);
        if (relay != null) {
            relay.ensureAmbientSubscribed();
        }
    }

    public void onEndpointDisconnected(@NonNull String endpointId) {
        Objects.requireNonNull(endpointId, "endpointId");
        EndpointAudioStreamRelay audio;
        EndpointVisualStreamRelay visual;
        synchronized (relaysLock) {
            audio = audioRelays.get(endpointId);
            visual = visualRelays.get(endpointId);
        }
        if (audio != null) {
            audio.onEndpointDisconnected();
        }
        if (visual != null) {
            visual.onEndpointDisconnected();
        }
    }

    public void close(@NonNull String endpointId) {
        Objects.requireNonNull(endpointId, "endpointId");
        EndpointAudioStreamRelay audio;
        EndpointVisualStreamRelay visual;
        synchronized (relaysLock) {
            audio = audioRelays.remove(endpointId);
            visual = visualRelays.remove(endpointId);
        }
        if (audio != null) {
            audio.close();
        }
        if (visual != null) {
            visual.close();
        }
    }

    public void closeAll() {
        closed = true;
        List<EndpointAudioStreamRelay> audios;
        List<EndpointVisualStreamRelay> visuals;
        synchronized (relaysLock) {
            audios = List.copyOf(audioRelays.values());
            visuals = List.copyOf(visualRelays.values());
            audioRelays.clear();
            visualRelays.clear();
        }
        for (EndpointAudioStreamRelay relay : audios) {
            relay.close();
        }
        for (EndpointVisualStreamRelay relay : visuals) {
            relay.close();
        }
    }
}
