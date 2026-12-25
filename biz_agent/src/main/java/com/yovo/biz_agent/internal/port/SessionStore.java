package com.yovo.biz_agent.internal.port;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.session.AgentSessionSummary;

import java.util.List;

/** 跨 Agent 统一会话持久化端口。 */
public interface SessionStore {

    @NonNull
    List<AgentSessionSummary> listSummaries();

    @Nullable
    AgentSessionRecord load(@NonNull String sessionId);

    void save(@NonNull AgentSessionRecord record);

    void delete(@NonNull String sessionId);
}
