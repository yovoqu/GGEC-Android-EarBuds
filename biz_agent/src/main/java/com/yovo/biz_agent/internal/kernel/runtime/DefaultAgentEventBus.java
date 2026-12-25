package com.yovo.biz_agent.internal.kernel.runtime;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.internal.port.AgentEventBus;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.model.telemetry.EventEnvelope;
import com.yovo.biz_agent.model.telemetry.TopicId;

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/** AutoGen v0.4 风格类型化事件总线实现（异常死信隔离，单个订阅者崩溃绝不影响 Actor）。 */
public final class DefaultAgentEventBus implements AgentEventBus {

    private static final String TAG = "AgentEventBus";

    private final AgentLogger logger;
    private final ConcurrentHashMap<String, CopyOnWriteArrayList<Consumer<EventEnvelope<?>>>> subscribers =
            new ConcurrentHashMap<>();

    public DefaultAgentEventBus(@NonNull AgentLogger logger) {
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    @Override
    public <T> void publish(@NonNull EventEnvelope<T> envelope) {
        Objects.requireNonNull(envelope, "envelope");
        CopyOnWriteArrayList<Consumer<EventEnvelope<?>>> list = subscribers.get(envelope.topic().key());
        if (list == null || list.isEmpty()) {
            return;
        }
        for (Consumer<EventEnvelope<?>> listener : list) {
            try {
                listener.accept(envelope);
            } catch (RuntimeException ex) {
                logger.e(TAG, "Dead-letter subscriber error on topic=" + envelope.topic().key()
                        + " eventId=" + envelope.eventId(), ex);
            }
        }
    }

    @NonNull
    @Override
    public AgentSubscription subscribe(
            @NonNull TopicId topic,
            @NonNull Consumer<EventEnvelope<?>> listener) {
        Objects.requireNonNull(topic, "topic");
        Objects.requireNonNull(listener, "listener");
        String key = topic.key();
        CopyOnWriteArrayList<Consumer<EventEnvelope<?>>> list =
                subscribers.computeIfAbsent(key, k -> new CopyOnWriteArrayList<>());
        list.addIfAbsent(listener);
        return () -> {
            CopyOnWriteArrayList<Consumer<EventEnvelope<?>>> current = subscribers.get(key);
            if (current != null) {
                current.remove(listener);
            }
        };
    }
}
