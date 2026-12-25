package com.yovo.biz_agent.internal.port;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.spi.ToolExecutor;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.tool.ToolPolicy;
import com.yovo.biz_agent.model.tool.ToolSpec;

import java.util.List;

/** 公共与外部动态工具注册中心。 */
public interface ToolRegistry {

    @NonNull
    AgentSubscription register(@NonNull ToolExecutor executor);

    @Nullable
    ToolExecutor find(@NonNull String name);

    @NonNull
    List<ToolExecutor> resolveFor(@NonNull ToolPolicy policy, @NonNull List<ToolExecutor> privateTools);

    @NonNull
    List<ToolSpec> listAllSpecs();
}
