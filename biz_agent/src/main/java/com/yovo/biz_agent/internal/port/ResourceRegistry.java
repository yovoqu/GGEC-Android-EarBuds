package com.yovo.biz_agent.internal.port;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.spi.ResourceProvider;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.tool.ResourceDescriptor;

import java.util.List;

/** 外部只读数据源注册中心。 */
public interface ResourceRegistry {

    @NonNull
    AgentSubscription register(@NonNull ResourceProvider provider);

    @NonNull
    List<ResourceDescriptor> listAll();

    void read(@NonNull String uri, @NonNull ResourceProvider.ResourceCallback callback);
}
