package com.yovo.biz_agent.api;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.session.AgentRuntimeSnapshot;

/** 平台级不可变快照订阅者。 */
@FunctionalInterface
public interface RuntimeObserver {
    void onSnapshot(@NonNull AgentRuntimeSnapshot snapshot);
}
