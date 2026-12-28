package com.ggec.iot.provider.biz_ggec_hs.device;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.model.AiAudioTransportMode;
import com.ggec.iot.domain.device.model.ConnectionState;
import com.ggec.iot.domain.device.port.AgentEndpointPort;
import com.ggec.iot.domain.device.port.Subscription;
import com.ggec.iot.domain.device.skill.DomainDeviceSkill;

import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * AIClip AI 耳机（HS02 / biz_ggec_hs）标准 {@link AgentEndpointPort} 适配器：
 * <ul>
 *   <li>直接通过系统蓝牙通信音频通道发起/结束 AI 会话流（EXPLICIT_SESSION），零私有吊坠协议；</li>
 *   <li>预留 {@link #emitGestureSessionStart()} / {@link #emitGestureSessionStop()} 标准扩展口，
 *       便于后续直接接入耳机按键或手势触发 AI 对话。</li>
 * </ul>
 */
public final class HsAiClipEndpoint implements AgentEndpointPort {

    public static final String ENDPOINT_ID = "endpoint.aiclip_hs";

    private final Supplier<ConnectionState> connectionStateSupplier;
    @androidx.annotation.Nullable
    private final DomainDeviceSkill deviceSkill;
    private final CopyOnWriteArrayList<Consumer<EndpointEvent>> listeners = new CopyOnWriteArrayList<>();

    public HsAiClipEndpoint(@NonNull Supplier<ConnectionState> connectionStateSupplier) {
        this(connectionStateSupplier, null);
    }

    public HsAiClipEndpoint(
            @NonNull Supplier<ConnectionState> connectionStateSupplier,
            @androidx.annotation.Nullable DomainDeviceSkill deviceSkill) {
        this.connectionStateSupplier = Objects.requireNonNull(connectionStateSupplier, "connectionStateSupplier");
        this.deviceSkill = deviceSkill;
    }

    @androidx.annotation.Nullable
    @Override
    public DomainDeviceSkill deviceSkill() {
        return deviceSkill;
    }

    @NonNull
    @Override
    public String endpointId() {
        return ENDPOINT_ID;
    }

    @NonNull
    @Override
    public EndpointKind kind() {
        return EndpointKind.AUDIO_EARBUDS;
    }

    @NonNull
    @Override
    public AiAudioTransportMode audioTransportMode() {
        return AiAudioTransportMode.SYSTEM_COMMUNICATION;
    }

    @Override
    public boolean isConnected() {
        return connectionStateSupplier.get() == ConnectionState.READY;
    }

    @Override
    public boolean supportsExplicitCommand() {
        return true;
    }

    @Override
    public boolean supportsContinuousAmbientStream() {
        return false;
    }

    @NonNull
    @Override
    public Subscription observeEvents(@NonNull Consumer<EndpointEvent> listener) {
        Objects.requireNonNull(listener, "listener");
        listeners.addIfAbsent(listener);
        return () -> listeners.remove(listener);
    }

    /** 预留：耳机按键/手势发起显式 AI 会话流。 */
    public void emitGestureSessionStart() {
        dispatch(new EndpointEvent.SessionStartRequested(false));
    }

    /** 预留：耳机按键/手势结束显式 AI 会话流。 */
    public void emitGestureSessionStop() {
        dispatch(new EndpointEvent.SessionStopRequested());
    }

    public void notifyConnected() {
        dispatch(new EndpointEvent.Connected());
    }

    public void notifyDisconnected() {
        dispatch(new EndpointEvent.Disconnected());
    }

    public void close() {
        listeners.clear();
    }

    private void dispatch(@NonNull EndpointEvent event) {
        for (Consumer<EndpointEvent> listener : listeners) {
            listener.accept(event);
        }
    }
}
