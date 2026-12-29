package com.ggec.iot.domain.device.port;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.model.AiAudioTransportMode;
import com.ggec.iot.domain.device.model.ConnectionState;
import com.ggec.iot.domain.device.skill.DomainDeviceSkill;

import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 标准蓝牙音频交互耳机（{@link EndpointKind#AUDIO_EARBUDS}）共用 {@link AgentEndpointPort} 实现：
 * <ul>
 *   <li>统一收口系统通信音频通道能力声明、事件派发、手势启停与 {@code ToolsChanged} 热通知；</li>
 *   <li>消除各耳机 provider 适配器之间的重复样板代码，且严格零跨 provider 依赖。</li>
 * </ul>
 */
public abstract class AudioEarbudsAgentEndpoint implements AgentEndpointPort {

    private final String endpointId;
    private final Supplier<ConnectionState> connectionStateSupplier;
    @Nullable
    private final DomainDeviceSkill deviceSkill;
    private final CopyOnWriteArrayList<Consumer<EndpointEvent>> listeners = new CopyOnWriteArrayList<>();

    protected AudioEarbudsAgentEndpoint(
            @NonNull String endpointId,
            @NonNull Supplier<ConnectionState> connectionStateSupplier,
            @Nullable DomainDeviceSkill deviceSkill) {
        this.endpointId = Objects.requireNonNull(endpointId, "endpointId");
        this.connectionStateSupplier = Objects.requireNonNull(connectionStateSupplier, "connectionStateSupplier");
        this.deviceSkill = deviceSkill;
    }

    @Nullable
    @Override
    public final DomainDeviceSkill deviceSkill() {
        return deviceSkill;
    }

    @NonNull
    @Override
    public final String endpointId() {
        return endpointId;
    }

    @NonNull
    @Override
    public final EndpointKind kind() {
        return EndpointKind.AUDIO_EARBUDS;
    }

    @NonNull
    @Override
    public final AiAudioTransportMode audioTransportMode() {
        return AiAudioTransportMode.SYSTEM_COMMUNICATION;
    }

    @Override
    public final boolean isConnected() {
        return connectionStateSupplier.get() == ConnectionState.READY;
    }

    @Override
    public final boolean supportsExplicitCommand() {
        return true;
    }

    @Override
    public final boolean supportsContinuousAmbientStream() {
        return false;
    }

    @NonNull
    @Override
    public final Subscription observeEvents(@NonNull Consumer<EndpointEvent> listener) {
        Objects.requireNonNull(listener, "listener");
        listeners.addIfAbsent(listener);
        return () -> listeners.remove(listener);
    }

    /** 耳机按键/手势发起显式 AI 会话流。 */
    public final void emitGestureSessionStart() {
        dispatch(new EndpointEvent.SessionStartRequested(false));
    }

    /** 耳机按键/手势结束显式 AI 会话流。 */
    public final void emitGestureSessionStop() {
        dispatch(new EndpointEvent.SessionStopRequested());
    }

    public final void notifyConnected() {
        dispatch(new EndpointEvent.Connected());
    }

    /** 当设备型号或能力清单在连接后刷新时通知上层增量重同步工具/技能。 */
    public final void notifyToolsChanged() {
        dispatch(new EndpointEvent.ToolsChanged());
    }

    public final void notifyDisconnected() {
        dispatch(new EndpointEvent.Disconnected());
    }

    public final void close() {
        listeners.clear();
    }

    private void dispatch(@NonNull EndpointEvent event) {
        for (Consumer<EndpointEvent> listener : listeners) {
            listener.accept(event);
        }
    }
}
