package com.yovo.biz_agent.api;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.model.ModelCandidate;
import com.yovo.biz_agent.model.model.ModelRef;

import java.util.List;

/**
 * 模型能力路由与单 Agent 偏好绑定控制面。
 */
public interface ModelRoutingApi {

    @NonNull
    List<ModelCandidate> compatibleModelsFor(@NonNull String agentId);

    void bindAgentModel(@NonNull String agentId, @Nullable ModelRef ref);
}
