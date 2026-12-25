package com.yovo.biz_agent.model.telemetry;

import androidx.annotation.NonNull;

import java.util.Objects;

/** AutoGen v0.4 风格事件总线主题标识。 */
public record TopicId(@NonNull String namespace, @NonNull String name) {

    public static final TopicId SESSION = new TopicId("topic.session", "lifecycle");
    public static final TopicId AGENT = new TopicId("topic.agent", "lifecycle");
    public static final TopicId TOOL = new TopicId("topic.tool", "execution");
    public static final TopicId MEMORY = new TopicId("topic.memory", "mutation");
    public static final TopicId STREAM = new TopicId("topic.stream", "telemetry");
    public static final TopicId SYSTEM = new TopicId("topic.system", "state");

    public TopicId {
        Objects.requireNonNull(namespace, "namespace");
        Objects.requireNonNull(name, "name");
    }

    @NonNull
    public String key() {
        return namespace + "." + name;
    }
}
