package com.yovo.biz_agent.api;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.catalog.LatencyProbeListener;
import com.yovo.biz_agent.model.catalog.ProviderEndpointSpec;
import com.yovo.biz_agent.model.catalog.ProviderException;
import com.yovo.biz_agent.model.catalog.ProviderTemplate;
import com.yovo.biz_agent.model.catalog.RealtimeModelProfile;
import com.yovo.biz_agent.model.catalog.RemoteModelInfo;

import java.util.List;

/**
 * 平台模板目录、远端模型拉取与延迟测速控制面。
 * <p>收口所有原本需要宿主直调底层 AI SDK 的平台元信息与探针操作，确保宿主仅依赖 `:biz_agent`。</p>
 */
public interface ProviderCatalogApi {

    @NonNull
    List<ProviderTemplate> templates();

    @NonNull
    String normalizeBaseUrl(@Nullable String raw);

    @NonNull
    List<RemoteModelInfo> fetchModels(@NonNull ProviderEndpointSpec endpoint) throws ProviderException;

    @NonNull
    List<RemoteModelInfo> fetchVoiceModels(@NonNull String baseUrl, @NonNull String apiKey) throws ProviderException;

    /** 根据端点与模型 ID 查询权威实时协议能力画像（单一真源，供路由与 UI 能力标签共用）。 */
    @NonNull
    RealtimeModelProfile describeRealtimeModel(@NonNull String baseUrl, @NonNull String modelId);

    @NonNull
    AgentSubscription probeLatency(
            @NonNull ProviderEndpointSpec endpoint,
            @NonNull List<String> modelIds,
            @NonNull LatencyProbeListener listener) throws ProviderException;
}
