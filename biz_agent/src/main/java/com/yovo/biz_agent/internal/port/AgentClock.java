package com.yovo.biz_agent.internal.port;

/** 纯 Java 时钟端口（便于确定性单测）。 */
@FunctionalInterface
public interface AgentClock {
    long nowMs();
}
