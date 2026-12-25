package com.yovo.biz_agent.api;

/** 统一可取消订阅句柄。 */
@FunctionalInterface
public interface AgentSubscription {
    AgentSubscription NO_OP = () -> {
    };

    void cancel();
}
