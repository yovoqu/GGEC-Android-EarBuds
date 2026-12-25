package com.yovo.biz_agent.internal.port;

import com.yovo.biz_agent.api.AgentSubscription;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.telemetry.EventEnvelope;
import com.yovo.biz_agent.model.telemetry.TopicId;

import java.util.function.Consumer;

/** AutoGen v0.4 风格类型化事件总线（支持按主题订阅与异常死信隔离）。 */
public interface AgentEventBus {

    <T> void publish(@NonNull EventEnvelope<T> envelope);

    @NonNull
    AgentSubscription subscribe(@NonNull TopicId topic, @NonNull Consumer<EventEnvelope<?>> listener);
}
