package com.yovo.biz_agent.spi;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.tool.ResourceDescriptor;

import java.util.List;

/** MCP Resources 风格只读外部数据源提供者（按 URI 解耦任意外部数据）。 */
public interface ResourceProvider {

    @NonNull
    List<ResourceDescriptor> listResources();

    void read(@NonNull String uri, @NonNull ResourceCallback callback);

    interface ResourceCallback {
        void onResult(@NonNull List<ContentPart> parts);

        void onError(@NonNull String reason);
    }
}
